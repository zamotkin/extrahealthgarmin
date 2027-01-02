package com.zamotkin.extrahealthgarmin.health

import android.content.Context
import android.util.Log
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.records.Record
import com.zamotkin.extrahealthgarmin.data.GarminBloodPressureRepository
import com.zamotkin.extrahealthgarmin.data.GarminHydrationRepository
import com.zamotkin.extrahealthgarmin.data.GarminRepository
import com.zamotkin.extrahealthgarmin.data.GarminUploadOrchestrator
import com.zamotkin.extrahealthgarmin.data.GarminWellnessRemote
import com.zamotkin.extrahealthgarmin.devices.SourceRegistry
import com.zamotkin.extrahealthgarmin.devices.ble1810.Ble1810BpSourceType
import com.zamotkin.extrahealthgarmin.devices.healthconnect.HealthConnectBpSourceType
import com.zamotkin.extrahealthgarmin.devices.omron.OmronBleSourceType
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSourceStore
import com.zamotkin.extrahealthgarmin.devices.store.FileConnectedSourceStore
import com.zamotkin.extrahealthgarmin.garmin.GarminTokens
import kotlinx.coroutines.CancellationException
import java.io.File
import java.time.Duration
import java.time.Instant

/** Availability + permission snapshot the home screen renders. */
data class HcStatusSnapshot(
    val sdkStatus: HcSdkStatus,
    val permissionsGranted: Boolean,
    /** Optional reads: only steer the "tap to allow" hints on the notes. */
    val bloodPressureGranted: Boolean = false,
    val hydrationGranted: Boolean = false
)

/**
 * UI-facing seam over the health/ core (task 2b): one call per thing
 * [com.zamotkin.extrahealthgarmin.ui.MainViewModel] needs — the
 * availability/permission snapshot, one sync pass, the persisted last-sync
 * timestamp and the permission set to request. The interface keeps the
 * ViewModel JVM-testable with a fake; the production implementation is
 * [RealHealthSyncFacade].
 *
 * Note on the permission request: connect-client 1.1.0 offers no
 * Intent-based request builder — the permission screen is launched through
 * `PermissionController.createRequestPermissionResultContract()` registered
 * by MainActivity with the Activity Result API, which is why the contract
 * lives outside this seam.
 */
interface HealthSyncFacade {

    /** Current provider availability + whether the foreground reads are granted. */
    suspend fun status(): HcStatusSnapshot

    /** Runs one [SyncEngine] pass with the Garmin repository as the gateway. */
    suspend fun sync(): SyncResult

    /** Runs one [SyncEngine.backfill] pass over the last [window]. */
    suspend fun backfill(window: Duration): SyncResult

    /** Runs one [BloodPressureSync] pass (no-op until blood pressure access is granted). */
    suspend fun syncBloodPressure(): BloodPressureResult = BloodPressureResult.NOT_ENABLED

    /** Runs one [HydrationSync] pass (no-op until hydration access is granted). */
    suspend fun syncHydration(): HydrationResult = HydrationResult.NOT_ENABLED

    /** Persisted "when sync state last advanced" ([SyncState.lastSyncInstantEpochMs]). */
    fun lastSyncEpochMs(): Long?

    /**
     * The newest weigh-in Health Connect holds — a READ-ONLY query for the
     * Home hero (epic minimalist-ui-restructure, task ui-home-dashboard):
     * no token, no journal, no state is touched. `null` when no weigh-in
     * exists in the look-back window. Fakes stay untouched via the default.
     */
    suspend fun lastWeighIn(): WeighInMeasurement? = null

    // Reverse export (Garmin Connect -> Health Connect, task
    // tefal2garmin-reverse-export-l9k.4). Every member has an inert default
    // so the existing fakes stay untouched; the production bodies live in
    // [RealHealthSyncFacade] over the one process-wide engine.

    /** Runs one [ReverseSync] pass: every selected metric that passes its gates, or [ReverseSyncResult.INACTIVE]. */
    suspend fun syncReverse(): ReverseSyncResult = ReverseSyncResult.INACTIVE

    /** Re-runs the last [window] days of every selected metric ([ReverseSync.backfill]). */
    suspend fun reverseBackfill(window: Duration): ReverseSyncResult = ReverseSyncResult.INACTIVE

    /** What the interface draws the export from, or `null` when nothing is known about it. */
    suspend fun reverseOverview(): ReverseOverview? = null

    /** Turns the export's master switch; the selected metrics stay selected. */
    suspend fun setReverseEnabled(enabled: Boolean) {}

    /** Selects or drops a metric; selecting one turns the master switch on. */
    suspend fun setReverseMetric(metric: ReverseMetric, on: Boolean) {}

    /** Permissions for the Health Connect permission screen (see [HealthPermissions]). */
    fun permissionsToRequest(): Set<String>
}

/** Whether one metric of the reverse export can be written right now: its write permission is granted, and Health Connect on this device can store its record type. */
data class ReverseMetricAccess(val permissionGranted: Boolean, val recordAvailable: Boolean)

/**
 * What the interface needs to draw the reverse export (task
 * tefal2garmin-reverse-export-l9k.4): the persisted state and, per selected
 * metric, whether it can sync right now — the same two gates a pass applies
 * ([ReverseSync]: write permission, then record support), so what the
 * interface offers as active is exactly what the next pass runs.
 */
data class ReverseOverview(
    val state: ReverseSyncState,
    val access: Map<ReverseMetric, ReverseMetricAccess> = emptyMap()
) {
    /** Selected, permitted and available — what a pass runs right now, in [ReverseMetric] order. */
    val activeMetrics: Set<ReverseMetric> = ReverseMetric.entries.filterTo(LinkedHashSet()) { metric ->
        metric in state.metrics && access[metric]?.let { it.permissionGranted && it.recordAvailable } == true
    }

    /** Selected but not both: a pass gates it out and spends no request on it. */
    val blockedMetrics: Set<ReverseMetric> = ReverseMetric.entries.filterTo(LinkedHashSet()) { metric ->
        metric in state.metrics && metric !in activeMetrics
    }

    /**
     * An active metric's last pass ended with an error — the Home line's
     * loud case. A blocked or deselected metric's error does not count: that
     * is the Settings block's story, not an active export failing.
     */
    val needsAttention: Boolean
        get() = activeMetrics.any { state.stats[it]?.lastError != null }
}

/**
 * The [ReverseOverview] of [state] under [sink]: `access` for EVERY metric,
 * selected or not, from the sink's granted write permissions and record
 * support — so the interface can show an unsupported metric as unavailable
 * before the user switches it on. While the export is entirely off nothing
 * is probed. A sink call that throws counts as `false` (nothing is offered
 * as active on a doubt); [CancellationException] is rethrown. Never throws
 * otherwise.
 */
internal suspend fun reverseOverviewOf(state: ReverseSyncState, sink: HealthRecordSink): ReverseOverview {
    if (!state.enabled && state.metrics.isEmpty()) return ReverseOverview(state)
    val granted = try {
        sink.grantedWritePermissions()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Reading the reverse export permissions failed: ${e.javaClass.simpleName}")
        emptySet()
    }
    // Every metric, in ReverseMetric order, so the map iterates as deterministically as the sets below it.
    val access = ReverseMetric.entries.associateWith { metric ->
        val recordAvailable = try {
            sink.isMetricAvailable(metric)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "The reverse export record check for ${metric.name} failed: ${e.javaClass.simpleName}")
            false
        }
        ReverseMetricAccess(
            permissionGranted = metric.writePermission in granted,
            recordAvailable = recordAvailable
        )
    }
    return ReverseOverview(state, access)
}

private const val TAG = "ReverseOverview"

/**
 * Where the blood-pressure and hydration gateways save their rotated tokens
 * (security review of 3.5.0): behind the sign-out gate of the shared
 * [GarminRepository] when [uploader] is one - production, where
 * [HealthSyncWiring.garminRepository] is the process-wide memo - so a pass
 * that loaded its tokens before a sign-out cannot write them back and
 * resurrect the session, exactly like the weigh-in upload. Null for a test
 * fake, which has no gate: the gateway then saves through its own token
 * store, as before. Pinned by `HealthSyncFacadeTokenGateTest`.
 */
internal fun rotatedTokenPersister(uploader: GarminUploadOrchestrator): ((GarminTokens) -> Unit)? =
    (uploader as? GarminRepository)?.let { repository -> { repository.persistRotatedTokens(it) } }

/**
 * The write sink of a device without Health Connect: no permission, no
 * record support, nothing written — so every selected metric is gated out
 * and a pass costs no Garmin request. The answer of [ResolvingRecordSink]
 * while [HealthConnectSource.create] is null.
 */
internal object UnavailableRecordSink : HealthRecordSink {
    override suspend fun grantedWritePermissions(): Set<String> = emptySet()
    override suspend fun isMetricAvailable(metric: ReverseMetric): Boolean = false
    override suspend fun insert(records: List<Record>): Boolean = false
}

/**
 * The reverse export engine's sink ([HealthSyncWiring.reverseRecordSink]):
 * the record sink of [HealthConnectSource.create] once Health Connect
 * answers, [UnavailableRecordSink] until then. The engine is built once per
 * process and would otherwise keep the sink it saw at build time — a device
 * that gets Health Connect installed later in the same process would stay
 * "no permission" for every metric until a restart. Once a real sink is
 * found it is kept: its permission and feature reads are live.
 */
private class ResolvingRecordSink(private val context: Context) : HealthRecordSink {

    @Volatile
    private var resolved: HealthRecordSink? = null

    /** The real sink once Health Connect answers (and from then on), the unavailable one before. */
    private suspend fun sink(): HealthRecordSink =
        resolved
            ?: HealthConnectSource.create(context)?.recordSink()?.also { resolved = it }
            ?: UnavailableRecordSink

    override suspend fun grantedWritePermissions(): Set<String> = sink().grantedWritePermissions()
    override suspend fun isMetricAvailable(metric: ReverseMetric): Boolean = sink().isMetricAvailable(metric)
    override suspend fun insert(records: List<Record>): Boolean = sink().insert(records)
}

/**
 * Production [HealthSyncFacade]: wires [HealthConnectSource] + [SyncEngine]
 * over one shared sync-state file, with a lazily provided
 * [GarminUploadOrchestrator] as the upload gateway. All members are
 * main-safe: connect-client calls are suspend and the repository hops to
 * Dispatchers.IO itself.
 *
 * When Health Connect is unavailable, [status] reports the raw
 * [HcSdkStatus] with `permissionsGranted = false` and [sync] degrades to
 * [SyncResult.Idle] — callers gate on [status] before syncing anyway.
 */
class RealHealthSyncFacade(
    private val context: Context,
    private val stateStore: SyncStateStore,
    private val uploaderProvider: () -> GarminUploadOrchestrator,
    private val lockFile: java.io.File? = null,
    /**
     * The reverse export engine and its write sink, provided lazily like
     * [uploaderProvider] — the defaults are the process-wide memos of
     * [HealthSyncWiring] (one engine serves the foreground pass and the
     * worker alike); the providers let the JVM tests hand in their own.
     */
    private val reverseSyncProvider: () -> ReverseSync = { HealthSyncWiring.reverseSync(context) },
    private val reverseSinkProvider: () -> HealthRecordSink = { HealthSyncWiring.reverseRecordSink(context) }
) : HealthSyncFacade {

    override suspend fun status(): HcStatusSnapshot {
        val source = HealthConnectSource.create(context)
            ?: return HcStatusSnapshot(
                sdkStatus = HealthPermissions.sdkStatus(context),
                permissionsGranted = false
            )
        val granted = source.grantedPermissions()
        return HcStatusSnapshot(
            sdkStatus = HcSdkStatus.Available,
            permissionsGranted = granted.containsAll(HealthConnectSource.READ_PERMISSIONS),
            bloodPressureGranted = HealthPermissions.READ_BLOOD_PRESSURE in granted,
            hydrationGranted = HealthPermissions.READ_HYDRATION in granted
        )
    }

    override suspend fun sync(): SyncResult = engine()?.sync() ?: SyncResult.Idle

    override suspend fun backfill(window: Duration): SyncResult =
        engine()?.backfill(window) ?: SyncResult.Idle

    private suspend fun engine(): SyncEngine? {
        val source = HealthConnectSource.create(context) ?: return null
        val uploader = uploaderProvider()
        return SyncEngine(
            source = source,
            stateStore = stateStore,
            gateway = { records -> uploader.uploadNewRecords(records) },
            clock = Instant::now,
            ownPackage = context.packageName,
            lockFile = lockFile
        )
    }

    override suspend fun syncBloodPressure(): BloodPressureResult {
        val source = HealthConnectSource.create(context) ?: return BloodPressureResult.NOT_ENABLED
        val persistTokens = rotatedTokenPersister(uploaderProvider())
        return BloodPressureSync(
            source = source,
            store = FileBloodPressureStateStore(
                File(context.filesDir, HealthSyncWiring.BLOOD_PRESSURE_STATE_FILE_NAME)
            ),
            gateway = if (persistTokens == null) {
                GarminBloodPressureRepository(context)
            } else {
                GarminBloodPressureRepository(context, persistTokens)
            },
            clock = Instant::now
        ).sync()
    }

    override suspend fun syncHydration(): HydrationResult {
        val source = HealthConnectSource.create(context) ?: return HydrationResult.NOT_ENABLED
        val persistTokens = rotatedTokenPersister(uploaderProvider())
        return HydrationSync(
            source = source,
            store = FileHydrationStateStore(File(context.filesDir, HealthSyncWiring.HYDRATION_STATE_FILE_NAME)),
            gateway = if (persistTokens == null) {
                GarminHydrationRepository(context)
            } else {
                GarminHydrationRepository(context, persistTokens)
            },
            clock = Instant::now
        ).sync()
    }

    override fun lastSyncEpochMs(): Long? =
        stateStore.load().lastSyncInstantEpochMs

    override suspend fun lastWeighIn(): WeighInMeasurement? {
        val source = HealthConnectSource.create(context) ?: return null
        val now = Instant.now()
        val fetched = source.readRecords(now.minus(LAST_WEIGH_IN_LOOKBACK), now)
        // Same height rule as the engine: the newest height in the window,
        // falling back to the cached one (BMI survives window boundaries).
        val heightMeters = fetched
            .filter { it.type == RawMeasurementType.HEIGHT }
            .maxByOrNull { it.instant }
            ?.value
            ?: stateStore.load().cachedHeightMeters
        return BodyMeasurementAggregator.aggregate(
            records = fetched,
            now = now,
            ownPackage = context.packageName,
            heightMeters = heightMeters
        ).measurements.maxByOrNull { it.timestamp }
    }

    // ------------------------------------------------------------------ //
    //  Reverse export (Garmin Connect -> Health Connect)                 //
    // ------------------------------------------------------------------ //
    // Every member goes through the one process-wide engine (its mutex
    // serializes the foreground pass against the worker's); none throws —
    // the engine's own contract — and cancellation propagates through it.

    override suspend fun syncReverse(): ReverseSyncResult = reverseSyncProvider().sync()

    override suspend fun reverseBackfill(window: Duration): ReverseSyncResult =
        reverseSyncProvider().backfill(window)

    /**
     * The persisted state (the engine's own never-throwing read) with the
     * access of every selected metric, computed through the engine's sink so
     * the interface and a pass agree on what "active" means.
     */
    override suspend fun reverseOverview(): ReverseOverview =
        reverseOverviewOf(reverseSyncProvider().status(), reverseSinkProvider())

    override suspend fun setReverseEnabled(enabled: Boolean) =
        reverseSyncProvider().setEnabled(enabled)

    override suspend fun setReverseMetric(metric: ReverseMetric, on: Boolean) =
        reverseSyncProvider().setMetric(metric, on)

    override fun permissionsToRequest(): Set<String> {
        val backgroundReadAvailable = try {
            HealthConnectClient.getOrCreate(context).features
                .getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND) ==
                HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
        } catch (e: Exception) {
            // Provider vanished between the availability check and this tap,
            // or the feature probe failed — request the foreground set only.
            Log.w(TAG, "Background-read feature probe failed; requesting foreground reads only", e)
            false
        }
        return HealthPermissions.permissionsToRequest(backgroundReadAvailable)
    }

    private companion object {
        const val TAG = "RealHealthSyncFacade"

        /**
         * How far back [lastWeighIn] looks for the newest weigh-in — long
         * enough that the hero never reads "empty" for an infrequent user,
         * bounded so the read stays cheap. Body-composition records are a
         * handful per day at most.
         */
        val LAST_WEIGH_IN_LOOKBACK: Duration = Duration.ofDays(365)
    }
}

/**
 * One wiring point for everything that needs the real facade
 * (MainViewModelFactory, SyncWorker) so the sync-state file name can never
 * drift between them — and, since task
 * tefal2garmin-app-redesign-v3-xlg.2, for the blood-pressure source seam
 * ([sourceRegistry], [connectedSourceStore]) so the source type list and
 * the bp-sources file name live in exactly one place too. The uploader is
 * provided lazily because this is also the MainViewModel constructor
 * default — constructing [GarminRepository] eagerly would pull the
 * AndroidKeyStore-backed token store into JVM unit tests that never sync.
 * Since task tefal2garmin-szf this is also the home of the process-wide
 * shared instances whose guards are instance- or class-scoped: the
 * [connectedSourceStore] memo and the [garminRepository] memo — no caller
 * can construct its own by accident anymore.
 */
object HealthSyncWiring {

    /** Sync state file inside the app's filesDir. */
    const val STATE_FILE_NAME = "hc-sync-state.json"

    /** Cross-process guard next to the state file (task 5 lock). */
    const val LOCK_FILE_NAME = "hc-sync-state.lock"

    /** Blood pressure sync state (own changes token + readings waiting for a pulse). */
    const val BLOOD_PRESSURE_STATE_FILE_NAME = "blood-pressure-sync.json"

    /** Hydration sync state (own changes token + what was sent, for take-backs). */
    const val HYDRATION_STATE_FILE_NAME = "hydration-sync.json"

    /** Connected blood-pressure sources (devices/, task ...xlg.2). */
    const val BP_SOURCES_FILE_NAME = "bp-sources.json"

    /** Reverse export state: the switches, and per metric its anchor, journal and stats (task ...l9k.4). */
    const val REVERSE_SYNC_STATE_FILE_NAME = "reverse-sync-state.json"

    /**
     * The app's blood-pressure source registry (task
     * tefal2garmin-app-redesign-v3-xlg.2): one entry per source type is the
     * whole registration — the standard BLE 0x1810 driver (task xlg.9)
     * plugged in exactly one line here and nowhere else. The types are
     * plain-JVM objects (the [Context] is a create-time parameter), so the
     * registry itself carries no Android state.
     */
    fun sourceRegistry(): SourceRegistry = SourceRegistry(
        listOf(OmronBleSourceType, Ble1810BpSourceType, HealthConnectBpSourceType)
    )

    /**
     * Persistence for connected blood-pressure sources (atomic JSON).
     * MEMOIZED process-wide (task tefal2garmin-szf, the epic
     * tefal2garmin-rgu review): every caller - the Settings, Measurements
     * and devices ViewModels on the UI side, the background BLE phase's
     * anchor writer on the worker side - must hold ONE store, because
     * [FileConnectedSourceStore]'s row-atomic update/remove/add serialize
     * on their lock and a second instance over the same file could lose a
     * row-level write against a UI write (the store's lock is class-level
     * too, so this memo is the wiring guarantee, the class lock the
     * safety net). Same pattern as
     * [com.zamotkin.extrahealthgarmin.omron.data.BloodPressureDatabase.get]:
     * @Volatile + double-checked, and the memo holds the APPLICATION
     * context, never an Activity.
     */
    fun connectedSourceStore(context: Context): ConnectedSourceStore =
        connectedSourceStore ?: synchronized(this) {
            connectedSourceStore ?: FileConnectedSourceStore(
                File(context.applicationContext.filesDir, BP_SOURCES_FILE_NAME)
            ).also { connectedSourceStore = it }
        }

    /**
     * The process-wide [GarminRepository] (task tefal2garmin-szf, the epic
     * tefal2garmin-rgu review). The repository's single-flight BP-upload
     * mutex, its in-memory [BpUploadJournal] cache and its sign-out gate
     * (`signedOut`) are all INSTANCE state, and its own KDoc contract says
     * same-process callers must share one instance - before this memo the
     * production wiring did not: the Measurements tab, the background BLE
     * phase and the worker's facade each built their own, so the tab's
     * stale journal could re-upload a reading the worker had just uploaded,
     * and a sign-out on the MainViewModel's instance could not stop the
     * worker's instance from persisting rotated tokens (session
     * resurrection). Lazy on FIRST CALL, not on object init: JVM unit tests
     * that never sync must not pull the AndroidKeyStore-backed token store
     * into construction (the same reason [facade] takes its uploader
     * lazily). Holds the APPLICATION context, never an Activity.
     */
    fun garminRepository(context: Context): GarminRepository =
        garminRepository ?: synchronized(this) {
            garminRepository ?: GarminRepository(context.applicationContext)
                .also { garminRepository = it }
        }

    /**
     * The write sink of the reverse export (task
     * tefal2garmin-reverse-export-l9k.4), MEMOIZED like the engine it serves:
     * the engine's gates and the facade's [ReverseOverview] must ask the same
     * sink, or the interface could offer as active a metric the next pass
     * gates out. A [ResolvingRecordSink]: the record sink of Health Connect
     * once it answers, [UnavailableRecordSink] before. Lazy on first call for
     * the same reason as [garminRepository]; holds the APPLICATION context.
     */
    fun reverseRecordSink(context: Context): HealthRecordSink =
        reverseRecordSink ?: synchronized(this) {
            reverseRecordSink ?: ResolvingRecordSink(context.applicationContext)
                .also { reverseRecordSink = it }
        }

    /**
     * The process-wide reverse export engine (task
     * tefal2garmin-reverse-export-l9k.4), MEMOIZED like [connectedSourceStore]:
     * [ReverseSync] serializes its passes on an INSTANCE mutex, and the
     * foreground pass ("Sync now", the resume pass) and the worker both call
     * the facade on every pass — two engines over the one state file would
     * interleave their Garmin requests and overwrite each other's journal.
     * Garmin is read through [GarminWellnessRemote] over the shared
     * [garminRepository], so the export inherits its sign-out gate and its
     * token rules (requirement R6: the stored session, no second login); the
     * state lives in [REVERSE_SYNC_STATE_FILE_NAME]. Lazy on first call;
     * holds the APPLICATION context.
     */
    fun reverseSync(context: Context): ReverseSync =
        reverseSync ?: synchronized(this) {
            reverseSync ?: ReverseSync(
                remote = GarminWellnessRemote(garminRepository(context)),
                sink = reverseRecordSink(context),
                store = FileReverseSyncStateStore(
                    File(context.applicationContext.filesDir, REVERSE_SYNC_STATE_FILE_NAME)
                )
            ).also { reverseSync = it }
        }

    fun facade(context: Context, uploader: GarminUploadOrchestrator? = null): HealthSyncFacade =
        RealHealthSyncFacade(
            // The caller's Context is stored as-is (no applicationContext
            // hop): the ViewModel default passes the Application, and the
            // worker passes the application context explicitly.
            context = context,
            stateStore = FileSyncStateStore(File(context.filesDir, STATE_FILE_NAME)),
            uploaderProvider = { uploader ?: garminRepository(context) },
            lockFile = File(context.filesDir, LOCK_FILE_NAME)
        )

    @Volatile
    private var connectedSourceStore: ConnectedSourceStore? = null

    @Volatile
    private var garminRepository: GarminRepository? = null

    @Volatile
    private var reverseRecordSink: HealthRecordSink? = null

    @Volatile
    private var reverseSync: ReverseSync? = null
}
