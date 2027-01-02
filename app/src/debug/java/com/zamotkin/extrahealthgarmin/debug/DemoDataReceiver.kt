package com.zamotkin.extrahealthgarmin.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.BodyFatRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.health.connect.client.units.Mass
import androidx.health.connect.client.units.Percentage
import com.zamotkin.extrahealthgarmin.devices.api.BpReading
import com.zamotkin.extrahealthgarmin.devices.api.SyncMode
import com.zamotkin.extrahealthgarmin.devices.ble1810.Ble1810Source
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSource
import com.zamotkin.extrahealthgarmin.garmin.GarminTokenStore
import com.zamotkin.extrahealthgarmin.garmin.GarminTokens
import com.zamotkin.extrahealthgarmin.garmin.KeystoreAesCrypto
import com.zamotkin.extrahealthgarmin.garmin.SharedPreferencesTokenPersistence
import com.zamotkin.extrahealthgarmin.health.FileReverseSyncStateStore
import com.zamotkin.extrahealthgarmin.health.FileSyncStateStore
import com.zamotkin.extrahealthgarmin.health.HealthSyncWiring
import com.zamotkin.extrahealthgarmin.health.ReverseMetric
import com.zamotkin.extrahealthgarmin.health.ReverseMetricStats
import com.zamotkin.extrahealthgarmin.health.ReverseSyncState
import com.zamotkin.extrahealthgarmin.omron.BloodPressureReading
import com.zamotkin.extrahealthgarmin.omron.data.BloodPressureDatabase
import com.zamotkin.extrahealthgarmin.omron.data.OmronBpRepository
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * DEBUG-ONLY seed of synthetic demo data for the landing page's
 * screenshots (release 3.5.0). Never compiled into release, and guarded
 * like [OmronDevReceiver]: exported because it is driven with
 * `adb shell am broadcast`, protected by the signature-level DUMP
 * permission that only the adb shell (and the system) hold.
 *
 * Every value below is a synthetic constant - no real reading, weight,
 * account or device - and the log lines carry counts only.
 *
 * Seed (idempotent - a second run leaves the same one source row and the
 * same twelve readings):
 *   adb shell am broadcast \
 *     -a com.zamotkin.extrahealthgarmin.debug.SEED_DEMO_DATA \
 *     -n <app id>/<pkg>.debug.DemoDataReceiver [--ez withSession true]
 *
 *  1. one source row, "Demo monitor" of the standard BLE type with an
 *     obviously fake identity, in the connected-source store - added
 *     only when the row is absent. Autosync is off on purpose: the
 *     background pass must not try to read a device that does not exist;
 *  2. twelve blood-pressure readings over the last three days, the newest
 *     five minutes ago, spread over the normal / elevated / stage 1
 *     categories, stored under that source through the production
 *     insert-ignore path;
 *  3. the reverse export's state: master switch on, HRV, SpO2 and
 *     respiration selected, anchors at yesterday, non-zero written counts,
 *     a successful pass fifteen minutes ago, no errors;
 *  4. three weigh-ins (weight and body fat at one instant) in Health
 *     Connect over the last week - ONLY when the debug app already holds
 *     both write permissions; otherwise skipped with one log line. They
 *     never reach Home: the forward sync ignores its own Health Connect
 *     writes (the loop guard in BodyMeasurementAggregator), so a demo
 *     weigh-in on Home has to come from another package - a throwaway
 *     writer app kept outside the repository;
 *  5. with `--ez withSession true`: a synthetic Garmin session, so the
 *     status lines read "connected" without any account, and the forward
 *     sync state stamped as just run, so the resume pass (throttled to
 *     one per five minutes by that stamp) does not run over the export
 *     state before the capture. The stamp expires by itself; the session
 *     is rejected by Garmin on the first pass that reaches it.
 *
 * Clear (everything the seed created; the export state is reset, not
 * restored - run the seed on a disposable install only):
 *   adb shell am broadcast -a com.zamotkin.extrahealthgarmin.debug.CLEAR_DEMO_DATA -n ...
 */
class DemoDataReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        when (intent.action) {
            ACTION_SEED -> runAsync {
                seed(app, withSession = intent.getBooleanExtra(EXTRA_WITH_SESSION, false))
            }
            ACTION_CLEAR -> runAsync { clear(app) }
        }
    }

    /** Same shape as OmronDevReceiver: the work runs off the main thread under goAsync(). */
    private fun runAsync(block: suspend () -> Unit) {
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                block()
            } catch (e: Exception) {
                // The class name only: a platform exception's message may
                // quote a record's value.
                Log.e(TAG, "demo action failed: ${e.javaClass.simpleName}")
            } finally {
                pendingResult.finish()
            }
        }
    }

    private suspend fun seed(app: Context, withSession: Boolean) {
        val now = Instant.now()
        val sources = HealthSyncWiring.connectedSourceStore(app)

        // 1. The demo source row - added only when absent, so a second
        // seed never duplicates it.
        val sourceAdded = if (sources.load().any { it.id == DEMO_SOURCE_ID }) {
            0
        } else {
            if (sources.add(demoSource(now.toEpochMilli()))) 1 else 0
        }

        // 2. Twelve readings, the newest five minutes ago. The previous
        // seed's rows go first: the newest one is stamped relative to
        // "now", so a plain re-insert would add a thirteenth row.
        val readings = demoReadings(now)
        deleteDemoReadings(app)
        val stored = OmronBpRepository(BloodPressureDatabase.get(app).dao())
            .storeReadings(readings, sourceId = DEMO_SOURCE_ID)
        if (stored.success) {
            // The high-water mark a real pass leaves behind.
            sources.update(DEMO_SOURCE_ID) { it.copy(lastReadAnchor = readings.first().timestampEpochSec) }
        }

        // 3. The export state.
        val passAtMs = now.minus(Duration.ofMinutes(15)).toEpochMilli()
        FileReverseSyncStateStore(File(app.filesDir, HealthSyncWiring.REVERSE_SYNC_STATE_FILE_NAME))
            .save(demoReverseState(LocalDate.now().minusDays(1), passAtMs))

        // 4. The weigh-ins, only under both write permissions.
        val client = HealthConnectClient.getOrCreate(app)
        val granted = try {
            client.permissionController.getGrantedPermissions()
        } catch (e: SecurityException) {
            emptySet()
        }
        val hcInserted = if (granted.containsAll(WEIGH_IN_WRITE_PERMISSIONS)) {
            client.insertRecords(demoWeighIns())
            DEMO_WEIGH_INS.size
        } else {
            Log.i(
                TAG,
                "Demo seed: weigh-ins skipped - ${granted.intersect(WEIGH_IN_WRITE_PERMISSIONS).size} " +
                    "of ${WEIGH_IN_WRITE_PERMISSIONS.size} write permissions granted"
            )
            0
        }

        // 5. The optional session and resume stamp.
        var sessionPlanted = false
        if (withSession) {
            val tokens = tokenStore(app)
            tokens.save(GarminTokens(diToken = DEMO_TOKEN, diRefreshToken = DEMO_TOKEN, diClientId = DEMO_TOKEN))
            sessionPlanted = tokens.load() != null
            FileSyncStateStore(File(app.filesDir, HealthSyncWiring.STATE_FILE_NAME)).let { store ->
                store.save(store.load().copy(lastSyncInstantEpochMs = now.toEpochMilli()))
            }
        }

        Log.i(
            TAG,
            "Demo seed: source rows added=$sourceAdded, readings inserted=${stored.insertedCount} " +
                "duplicates=${stored.duplicatesCount}, store ok=${stored.success}, " +
                "export metrics=${DEMO_METRICS.size}, weigh-ins inserted=$hcInserted, " +
                "session=$sessionPlanted"
        )
    }

    private suspend fun clear(app: Context) {
        val sourceRemoved = if (HealthSyncWiring.connectedSourceStore(app).remove(DEMO_SOURCE_ID)) 1 else 0
        val rowsDeleted = deleteDemoReadings(app)

        FileReverseSyncStateStore(File(app.filesDir, HealthSyncWiring.REVERSE_SYNC_STATE_FILE_NAME))
            .save(ReverseSyncState())
        tokenStore(app).clear()
        FileSyncStateStore(File(app.filesDir, HealthSyncWiring.STATE_FILE_NAME)).let { store ->
            val state = store.load()
            if (state.lastSyncInstantEpochMs != null) store.save(state.copy(lastSyncInstantEpochMs = null))
        }

        // The app's own weigh-ins (Health Connect lets an app delete only
        // what it wrote) over a window that covers the seed's.
        val hcCleared = try {
            val client = HealthConnectClient.getOrCreate(app)
            val now = Instant.now()
            val window = TimeRangeFilter.between(now.minus(Duration.ofDays(30)), now)
            client.deleteRecords(WeightRecord::class, window)
            client.deleteRecords(BodyFatRecord::class, window)
            1
        } catch (e: Exception) {
            0
        }
        Log.i(
            TAG,
            "Demo clear: source rows removed=$sourceRemoved, readings deleted=$rowsDeleted, " +
                "export state reset, session cleared, weigh-ins cleared=$hcCleared"
        )
    }

    /**
     * Deletes the demo source's readings, returning how many went. Only
     * those: the DAO has no per-source delete, and deleteForUser(slot 0)
     * would take every owner-attributed reading of a real standard-BLE
     * source with it.
     */
    private fun deleteDemoReadings(app: Context): Int = try {
        BloodPressureDatabase.get(app).openHelper.writableDatabase
            .delete(BP_TABLE, "sourceId = ?", arrayOf(DEMO_SOURCE_ID))
    } catch (e: Exception) {
        Log.w(TAG, "Demo readings not deleted: ${e.javaClass.simpleName}")
        0
    }

    /** The demo monitor: the standard 0x1810 type (no user attribution, History mode only). */
    private fun demoSource(createdAtMs: Long): ConnectedSource = ConnectedSource(
        id = DEMO_SOURCE_ID,
        sourceTypeId = Ble1810Source.TYPE_ID,
        name = DEMO_SOURCE_NAME,
        address = DEMO_BLE_IDENTITY,
        pairingKeyRef = null,
        userSlot = null,
        syncMode = SyncMode.HISTORY,
        autoSync = false,
        createdAt = createdAtMs
    )

    /**
     * The twelve rows: the newest five minutes before [now], the others
     * at their fixed wall-clock times of the previous days.
     */
    private fun demoReadings(now: Instant): List<BloodPressureReading> {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now()
        return DEMO_READINGS.mapIndexed { index, (systolic, diastolic, pulse) ->
            val time = if (index == 0) {
                now.minusSeconds(NEWEST_READING_AGO_SEC)
            } else {
                val (daysAgo, hour, minute) = DEMO_READING_TIMES[index - 1]
                today.minusDays(daysAgo).atTime(hour, minute).atZone(zone).toInstant()
            }
            BloodPressureReading(
                timestampEpochSec = time.epochSecond,
                systolic = systolic,
                diastolic = diastolic,
                pulse = pulse,
                mov = index == MOV_INDEX,
                ihb = index == IHB_INDEX,
                userSlot = BpReading.APP_OWNER_SLOT
            )
        }
    }

    /** Three weigh-ins, weight and body fat at one instant so the app aggregates them. */
    private fun demoWeighIns(): List<Record> {
        val zone = ZoneId.systemDefault()
        return DEMO_WEIGH_INS.flatMapIndexed { index, (daysAgo, kilos, fatPercent) ->
            val time = LocalDate.now().minusDays(daysAgo).atTime(7, 30).atZone(zone).toInstant()
            val offset = zone.rules.getOffset(time)
            listOf(
                WeightRecord(
                    time = time,
                    zoneOffset = offset,
                    weight = Mass.kilograms(kilos),
                    metadata = Metadata.manualEntry("demo-weigh-in-$index")
                ),
                BodyFatRecord(
                    time = time,
                    zoneOffset = offset,
                    percentage = Percentage(fatPercent),
                    metadata = Metadata.manualEntry("demo-body-fat-$index")
                )
            )
        }
    }

    /** The export state of a healthy, recently-run export. */
    private fun demoReverseState(anchor: LocalDate, passAtMs: Long): ReverseSyncState = ReverseSyncState(
        enabled = true,
        metrics = DEMO_METRICS,
        anchors = DEMO_METRICS.associateWith { anchor },
        journal = emptyMap(),
        stats = DEMO_WRITTEN.mapValues { (_, count) ->
            ReverseMetricStats(writtenTotal = count.toLong(), lastSuccessEpochMs = passAtMs)
        },
        lastPassEpochMs = passAtMs
    )

    private fun tokenStore(app: Context): GarminTokenStore =
        GarminTokenStore(SharedPreferencesTokenPersistence(app), KeystoreAesCrypto())

    companion object {
        private const val TAG = "DemoDataReceiver"

        const val ACTION_SEED = "com.zamotkin.extrahealthgarmin.debug.SEED_DEMO_DATA"
        const val ACTION_CLEAR = "com.zamotkin.extrahealthgarmin.debug.CLEAR_DEMO_DATA"

        /** Boolean extra of the seed: also plant the synthetic session and the resume stamp (step 5). */
        const val EXTRA_WITH_SESSION = "withSession"

        /** A fixed id - what makes a second seed idempotent. */
        private const val DEMO_SOURCE_ID = "00000000-0000-4000-8000-00000000c0de"

        private const val DEMO_SOURCE_NAME = "Demo monitor"

        /** A locally administered placeholder address: "c0de" spells it out, no device carries it. */
        private const val DEMO_BLE_IDENTITY = "02:00:00:00:c0:de:00"

        /** The token text of the synthetic session - rejected by Garmin on first use. */
        private const val DEMO_TOKEN = "demo-session-token"

        /** Room table of [com.zamotkin.extrahealthgarmin.omron.data.BloodPressureRecordEntity]. */
        private const val BP_TABLE = "blood_pressure_records"

        private val WEIGH_IN_WRITE_PERMISSIONS = setOf(
            HealthPermission.getWritePermission(WeightRecord::class),
            HealthPermission.getWritePermission(BodyFatRecord::class)
        )

        /** Days back, kilograms, body fat percent: three weigh-ins over the last week. */
        private val DEMO_WEIGH_INS = listOf(
            Triple(6L, 78.6, 21.9),
            Triple(3L, 78.2, 21.6),
            Triple(1L, 77.9, 21.4)
        )

        /** The selected export metrics, and how many records each has written so far. */
        private val DEMO_METRICS = setOf(ReverseMetric.HRV, ReverseMetric.SPO2, ReverseMetric.RESPIRATION)
        private val DEMO_WRITTEN = mapOf(ReverseMetric.HRV to 14, ReverseMetric.SPO2 to 9, ReverseMetric.RESPIRATION to 11)

        /** Systolic, diastolic, pulse - newest first; normal, elevated and stage 1 in turn. */
        private val DEMO_READINGS = listOf(
            Triple(112, 74, 64),
            Triple(121, 79, 66),
            Triple(134, 87, 71),
            Triple(116, 74, 63),
            Triple(126, 82, 68),
            Triple(129, 78, 70),
            Triple(138, 88, 72),
            Triple(119, 76, 65),
            Triple(128, 81, 69),
            Triple(122, 78, 71),
            Triple(132, 84, 74),
            Triple(115, 73, 62)
        )

        /** Days back, hour, minute of every reading after the newest: mornings and evenings of the last three days. */
        private val DEMO_READING_TIMES = listOf(
            Triple(1L, 22, 40), Triple(1L, 13, 15), Triple(1L, 10, 30), Triple(1L, 8, 35), Triple(1L, 7, 55),
            Triple(2L, 22, 10), Triple(2L, 9, 10), Triple(2L, 8, 40),
            Triple(3L, 22, 25), Triple(3L, 8, 45), Triple(3L, 8, 15)
        )

        /** How far behind "now" the newest reading sits: five minutes. */
        private const val NEWEST_READING_AGO_SEC = 5 * 60L

        /** The rows carrying a movement / an irregular-pulse flag: two of the twelve. */
        private const val MOV_INDEX = 3
        private const val IHB_INDEX = 9
    }
}
