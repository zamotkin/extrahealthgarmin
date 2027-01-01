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
import com.zamotkin.extrahealthgarmin.omron.data.BloodPressureDatabase
import com.zamotkin.extrahealthgarmin.omron.data.BpSyncCoordinator
import com.zamotkin.extrahealthgarmin.omron.data.OmronBpRepository
import kotlinx.coroutines.CancellationException

/**
 * The BLE blood-pressure phase of the periodic [SyncWorker] (task
 * tefal2garmin-3uq, epic tefal2garmin-rgu "Omron auto-read Phase 1"):
 * every connected BLE source ([BleBpSourceType]) whose stored row has
 * autosync on is read unattended - no "Read now" tap - and its new
 * readings ride the SAME production path the Measurements tab uses:
 * [SourceReadUseCase.read], then one [BpSyncCoordinator.syncOnce] upload
 * of that source's slot. The slot is OPTIONAL in the selection (task
 * tefal2garmin-szf): a standard 0x1810 source is NONE-attribution and its
 * row can never carry a user slot (the add flow stores null), so a slot
 * requirement would exclude it from every background pass while its
 * detail screen carries the same autosync toggle - its readings are stored
 * and uploaded under [BpReading.APP_OWNER_SLOT]. Health Connect stays out
 * by type shape, not by the slot clause: it is a
 * [com.zamotkin.extrahealthgarmin.devices.api.SingletonBpSourceType], not
 * a [BleBpSourceType].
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
 * [create] wires the SAME shared state the Measurements tab and the rest
 * of the process hold - one Room database, one ConnectedSourceStore, one
 * GarminRepository - through the process-wide accessors (see [create] for
 * exactly what is shared and what is per-pass). No DI framework.
 */
class BleBpBackgroundSync(
    private val sources: suspend () -> List<ConnectedSource>,
    private val registry: SourceRegistry,
    private val readSource: suspend (ConnectedSource) -> SourceReadOutcome,
    private val upload: suspend (userSlot: Int) -> UploadOutcome,
) {

    /** Runs one background pass over every autosync BLE source. */
    suspend fun runPass() {
        val candidates = sources().filter { source ->
            registry.type(source.sourceTypeId) is BleBpSourceType && source.autoSync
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
        // Counts only - never the readings themselves (epic tefal2garmin-gar
        // R1); BpUploaded.toString() is the same backstop elsewhere.
        when (val outcome = upload(slot)) {
            is UploadOutcome.BpUploaded -> Log.i(
                TAG,
                "Autosync upload of '${current.name}' (slot $slot): " +
                    "${outcome.confirmedRecords.size} confirmed, ${outcome.failureMessages.size} rejected"
            )
            is UploadOutcome.LoginRequired ->
                Log.w(TAG, "Autosync upload of '${current.name}' (slot $slot): Garmin login required")
            is UploadOutcome.Retryable ->
                Log.w(TAG, "Autosync upload of '${current.name}' (slot $slot) failed: ${outcome.reason}")
            else ->
                Log.i(TAG, "Autosync upload of '${current.name}' (slot $slot): nothing new")
        }
    }

    companion object {
        private const val TAG = "BleBpBackgroundSync"

        /**
         * Production wiring (manual, no DI framework). Exactly what is
         * SHARED with the Measurements tab and the rest of the process
         * (task tefal2garmin-szf, the epic tefal2garmin-rgu review - the
         * old claim that this built "the same instances" was only true of
         * the database):
         *  - the Room database, via [BloodPressureDatabase.get] - one
         *    SQLite connection per process;
         *  - the [ConnectedSourceStore], via
         *    [HealthSyncWiring.connectedSourceStore] - one instance, so the
         *    anchor/fallback writes of this pass serialize with UI writes;
         *  - the [GarminRepository], via [HealthSyncWiring.garminRepository]
         *    - one instance, so this pass's uploads share the single-flight
         *    BP mutex and journal cache with the tab's "Read now" uploads,
         *    and a sign-out on the MainViewModel's instance gates this
         *    pass's token saves too.
         *
         * What is NOT shared (built per pass, deliberately): the
         * [OmronBpRepository] (a stateless never-throws wrapper over the
         * shared DAO), the [SourceReadUseCase] (stateless besides its
         * PROCESS-WIDE per-source lock map, so a per-pass instance still
         * serializes reads of one monitor against the tab's use case) and
         * the [BpSyncCoordinator] (stateless). No UI imports: the health
         * wiring reaches omron/data and devices/ directly.
         */
        fun create(context: Context): BleBpBackgroundSync {
            val repository = OmronBpRepository(
                dao = BloodPressureDatabase.get(context).dao(),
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
            val garminRepository = HealthSyncWiring.garminRepository(context)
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
