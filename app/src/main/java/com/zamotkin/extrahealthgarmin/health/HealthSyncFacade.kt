package com.zamotkin.extrahealthgarmin.health

import android.content.Context
import android.util.Log
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import com.zamotkin.extrahealthgarmin.data.GarminBloodPressureRepository
import com.zamotkin.extrahealthgarmin.data.GarminHydrationRepository
import com.zamotkin.extrahealthgarmin.data.GarminRepository
import com.zamotkin.extrahealthgarmin.data.GarminUploadOrchestrator
import com.zamotkin.extrahealthgarmin.devices.SourceRegistry
import com.zamotkin.extrahealthgarmin.devices.ble1810.Ble1810BpSourceType
import com.zamotkin.extrahealthgarmin.devices.healthconnect.HealthConnectBpSourceType
import com.zamotkin.extrahealthgarmin.devices.omron.OmronBleSourceType
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSourceStore
import com.zamotkin.extrahealthgarmin.devices.store.FileConnectedSourceStore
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

    /** Permissions for the Health Connect permission screen (see [HealthPermissions]). */
    fun permissionsToRequest(): Set<String>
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
    private val lockFile: java.io.File? = null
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
        return BloodPressureSync(
            source = source,
            store = FileBloodPressureStateStore(
                File(context.filesDir, HealthSyncWiring.BLOOD_PRESSURE_STATE_FILE_NAME)
            ),
            gateway = GarminBloodPressureRepository(context),
            clock = Instant::now
        ).sync()
    }

    override suspend fun syncHydration(): HydrationResult {
        val source = HealthConnectSource.create(context) ?: return HydrationResult.NOT_ENABLED
        return HydrationSync(
            source = source,
            store = FileHydrationStateStore(File(context.filesDir, HealthSyncWiring.HYDRATION_STATE_FILE_NAME)),
            gateway = GarminHydrationRepository(context),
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
}
