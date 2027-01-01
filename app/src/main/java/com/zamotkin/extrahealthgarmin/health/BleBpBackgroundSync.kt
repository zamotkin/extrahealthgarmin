package com.zamotkin.extrahealthgarmin.health

import android.content.Context
import android.util.Log
import com.zamotkin.extrahealthgarmin.data.GarminRepository
import com.zamotkin.extrahealthgarmin.data.UploadOutcome
import com.zamotkin.extrahealthgarmin.devices.SourceReadOutcome
import com.zamotkin.extrahealthgarmin.devices.SourceReadUseCase
import com.zamotkin.extrahealthgarmin.devices.SourceRegistry
import com.zamotkin.extrahealthgarmin.devices.api.BleBpSourceType
import com.zamotkin.extrahealthgarmin.devices.api.BpReading
import com.zamotkin.extrahealthgarmin.devices.api.SourceReadResult
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSource
import com.zamotkin.extrahealthgarmin.omron.data.BpSyncCoordinator
import com.zamotkin.extrahealthgarmin.omron.data.OmronBpRepository
import com.zamotkin.extrahealthgarmin.ui.screens.measurements.MeasurementsViewModelFactory
import kotlinx.coroutines.CancellationException

/**
 * The BLE blood-pressure phase of the periodic [SyncWorker] (task
 * tefal2garmin-3uq, epic tefal2garmin-rgu "Omron auto-read Phase 1"):
 * every connected BLE source ([BleBpSourceType]) whose stored row has
 * autosync on and a picked user slot is read unattended - no "Read now"
 * tap - and its new readings ride the SAME production path the
 * Measurements tab uses: [SourceReadUseCase.read], then one
 * [BpSyncCoordinator.syncOnce] upload of that source's slot.
 *
 * Research verdict this rides on: the monitor advertises on its own after
 * each measurement, and the 20-s discovery scan inside
 * omron.ble.OmronGattConnection.connect already returns a clean
 * [SourceReadResult.Timeout] when it is not advertising - so the common
 * background case (the monitor asleep, nothing new) costs one quiet skip,
 * never an error storm. Reads are unattended once bonded+keyed (bug
 * tefal2garmin-20e): the one failure that needs a human is a rejected
 * pairing key, and the source-detail UI surfaces that repair the next
 * time the user opens the source.
 *
 * Per-source outcome policy:
 *  - Success whose store step confirmed the rows (the tab's "successful
 *    read" rule - [SourceReadOutcome.stored] null-or-success) proceeds to
 *    the autosync upload, logging the stored counts;
 *  - Timeout and Disconnected are silent skips (Log.i): the monitor is
 *    not advertising or went away mid-pass - EXPECTED in the background;
 *  - KeyRejected is terminal for this source's pass (Log.w): never
 *    upload, never retry - a wrong key leaves the monitor in a sticky
 *    error state until power-cycled, so hammering it would only pile up;
 *  - ConnectionRequired and Failed log a warning and move on;
 *  - an exception escaping one source's read never stops the others (and
 *    the worker's phase wrapper guarantees a BP problem never fails or
 *    retries the worker itself).
 *
 * Every environment dependency is a constructor-injected seam, so the
 * whole policy is plain-JVM unit-testable (BleBpBackgroundSyncTest);
 * [create] builds the production instances exactly like the Measurements
 * tab's MeasurementsViewModelFactory.createInstance - the shared Room
 * database, the never-throws repository, the same read use case, the same
 * slot-scoped upload coordinator. No new singletons, no DI framework.
 */
class BleBpBackgroundSync(
    private val sources: suspend () -> List<ConnectedSource>,
    private val registry: SourceRegistry,
    private val readSource: suspend (ConnectedSource) -> SourceReadOutcome,
    private val upload: suspend (userSlot: Int) -> UploadOutcome,
) {

    /** Runs one background pass over every autosync BLE source with a slot. */
    suspend fun runPass() {
        val candidates = sources().filter { source ->
            registry.type(source.sourceTypeId) is BleBpSourceType &&
                source.autoSync &&
                source.userSlot != null
        }
        for (source in candidates) {
            try {
                readOne(source)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Background read of source '${source.name}' failed; continuing", e)
            }
        }
    }

    /**
     * One source's read-then-maybe-upload pass; see the class KDoc for the
     * outcome policy. The upload mirrors the Measurements tab exactly: the
     * CURRENT stored row (re-read after the pass) decides autosync and slot,
     * so a toggle or slot change mid-pass is honored and a removed source
     * uploads nothing.
     */
    private suspend fun readOne(source: ConnectedSource) {
        val outcome = readSource(source)
        when (val result = outcome.result) {
            is SourceReadResult.Success -> Unit

            is SourceReadResult.Timeout -> {
                Log.i(TAG, "Source '${source.name}' is not advertising; skipped (expected in background)")
                return
            }

            is SourceReadResult.Disconnected -> {
                Log.i(TAG, "Source '${source.name}' went away mid-pass; skipped")
                return
            }

            is SourceReadResult.KeyRejected -> {
                // Terminal for this pass: the sticky monitor error state
                // clears only on power-cycle; the source-detail UI owns the
                // repair (bug tefal2garmin-20e).
                Log.w(TAG, "Source '${source.name}' rejected the pairing key; not uploading, waiting for repair")
                return
            }

            is SourceReadResult.ConnectionRequired -> {
                Log.w(TAG, "Source '${source.name}' needs a user-side connect step: ${result.reason}")
                return
            }

            is SourceReadResult.Failed -> {
                Log.w(TAG, "Background read of source '${source.name}' failed: ${result.reason}")
                return
            }
        }
        // The tab's rule: Success alone is not a "successful read" - the
        // store step must have confirmed the rows are in Room (a DAO
        // failure wrote nothing; the readings stay re-deliverable, and an
        // upload now would race the recovery re-read).
        val stored = outcome.stored
        if (stored != null && !stored.success) {
            Log.w(TAG, "Source '${source.name}' pass stored nothing (DAO failure); no upload")
            return
        }
        Log.i(
            TAG,
            "Background read of '${source.name}': ${stored?.insertedCount ?: 0} new, " +
                "${stored?.duplicatesCount ?: 0} duplicate readings"
        )
        val current = sources().firstOrNull { it.id == source.id } ?: return
        if (!current.autoSync) return
        val slot = current.userSlot ?: BpReading.APP_OWNER_SLOT
        Log.i(TAG, "Autosync upload of '${current.name}' (slot $slot): ${upload(slot)}")
    }

    companion object {
        private const val TAG = "BleBpBackgroundSync"

        /**
         * Production wiring (manual, no DI framework): the same instances
         * the Measurements tab builds in
         * [MeasurementsViewModelFactory.createInstance] - the shared Room
         * database (one SQLite connection per process, memoized by the
         * factory), the never-throws [OmronBpRepository], the same
         * [SourceReadUseCase] and the same slot-scoped [BpSyncCoordinator]
         * over one [GarminRepository].
         */
        fun create(context: Context): BleBpBackgroundSync {
            val repository = OmronBpRepository(
                dao = MeasurementsViewModelFactory.database(context).dao(),
                onError = { e -> Log.w(TAG, "BP repository failure: ${e.message}") }
            )
            val registry = HealthSyncWiring.sourceRegistry()
            val store = HealthSyncWiring.connectedSourceStore(context)
            val readUseCase = SourceReadUseCase.create(
                context = context,
                registry = registry,
                repository = repository,
                store = store,
            )
            val garminRepository = GarminRepository(context)
            val coordinator = BpSyncCoordinator(
                repository = repository,
                upload = { garminRepository.uploadBloodPressure(it) },
                onError = { e -> Log.w(TAG, "BP sync failure: ${e.message}") }
            )
            return BleBpBackgroundSync(
                sources = { store.load() },
                registry = registry,
                readSource = { source -> readUseCase.read(source) },
                upload = { userSlot -> coordinator.syncOnce(userSlot) },
            )
        }
    }
}
