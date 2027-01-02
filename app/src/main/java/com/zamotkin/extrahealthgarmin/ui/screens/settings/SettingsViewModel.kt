package com.zamotkin.extrahealthgarmin.ui.screens.settings

import android.app.Application
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.zamotkin.extrahealthgarmin.BuildConfig
import com.zamotkin.extrahealthgarmin.R
import com.zamotkin.extrahealthgarmin.devices.SourceRegistry
import com.zamotkin.extrahealthgarmin.devices.api.BpSourceType
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSource
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSourceStore
import com.zamotkin.extrahealthgarmin.garmin.BpUploadJournal
import com.zamotkin.extrahealthgarmin.garmin.UploadJournal
import com.zamotkin.extrahealthgarmin.health.HealthPermissions
import com.zamotkin.extrahealthgarmin.health.HealthSyncWiring
import com.zamotkin.extrahealthgarmin.health.ReverseMetric
import com.zamotkin.extrahealthgarmin.health.ReverseOverview
import com.zamotkin.extrahealthgarmin.update.UpdateWiring
import com.zamotkin.extrahealthgarmin.ui.MainUiState
import com.zamotkin.extrahealthgarmin.ui.MainViewModel
import com.zamotkin.extrahealthgarmin.ui.UploadSummary
import com.zamotkin.extrahealthgarmin.ui.common.ReverseBlockUi
import com.zamotkin.extrahealthgarmin.ui.common.ReverseDiagnosticRow
import com.zamotkin.extrahealthgarmin.ui.common.ReverseTexts
import com.zamotkin.extrahealthgarmin.ui.common.formatDateTime
import com.zamotkin.extrahealthgarmin.ui.common.reverseBlockUi
import com.zamotkin.extrahealthgarmin.ui.common.reverseDiagnosticRows
import com.zamotkin.extrahealthgarmin.ui.common.timeAgoRes
import com.zamotkin.extrahealthgarmin.ui.uploadSummary
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Garmin Connect group state (task tefal2garmin-app-redesign-v3-xlg.7, epic
 * R7). [signedIn] decides which action the group renders — sign-in (opens
 * the shared login dialog) versus sign-out; [lastUpload] is the same
 * outcome line Home renders (null before the first pass).
 */
data class GarminGroupState(
    val signedIn: Boolean,
    val lastUpload: UploadSummary?,
)

/**
 * Health Connect group state: the permission/integration status plus the
 * permission-screen cancellation streak. [granted] is the foreground read
 * set (the sync gate); [directToHcSettings] is the Health Connect UX
 * guideline's twice-cancelled state — stop re-prompting with the permission
 * screen and direct the user to the Health Connect settings instead.
 */
data class HcGroupState(
    /** `true` while the first availability check is still in flight. */
    val checking: Boolean,
    /** Provider present and new enough to talk to. */
    val available: Boolean,
    /** Foreground read permissions granted — the "Sync with Health Connect" toggle's checked state. */
    val granted: Boolean,
    val bloodPressureGranted: Boolean,
    val hydrationGranted: Boolean,
    /** A sync pass is in flight (disables the backfill entry). */
    val syncRunning: Boolean,
    val directToHcSettings: Boolean,
)

/** Connections group state: the connected sources (each row opens its detail). */
data class ConnectionsGroupState(
    val sources: List<ConnectedSource>,
)

/**
 * One source's read anchor for the About diagnostics — enough to name the
 * source on screen through the shared two-level naming rule (the type's
 * human display name as the title, the raw BLE identity as the quiet
 * service line, the same inverted rule as the sources list).
 */
data class SourceReadAnchor(
    val sourceTypeId: String,
    val name: String,
    val address: String?,
    val anchorEpochSec: Long?,
)

/** About group state: version, source link inputs and the read-only diagnostics rows. */
data class AboutGroupState(
    val appVersion: String,
    val weighInJournalCount: Int,
    val bpJournalCount: Int,
    val lastWeighInSyncEpochMs: Long?,
    val readAnchors: List<SourceReadAnchor>,
    /** When the last automatic app-update check ran; null = never, or no updater in this build (the row shows "never"). */
    val lastUpdateCheckEpochMs: Long? = null,
    /** Why the last update pass failed - a constant name or an HTTP code; null = none, or no updater in this build (the row shows "none"). */
    val lastUpdateError: String? = null,
    /** One row per selected metric of the reverse export (task ...l9k.5); empty until the overview arrives, or with nothing selected. */
    val reverseDiagnostics: List<ReverseDiagnosticRow> = emptyList(),
)

/** Which switch of the reverse export opened the permission screen: the answer settles the master switch accordingly. */
private enum class ReverseRequestKind { MASTER, METRIC }

/** The reverse export's open permission request: the metrics it asks for, and the switch that asked. */
private class PendingReverseRequest(val metrics: Set<ReverseMetric>, val kind: ReverseRequestKind)

/**
 * Backs the grouped Settings screen (task
 * tefal2garmin-app-redesign-v3-xlg.7, epic R7): one state class per group —
 * Connections, Garmin Connect, Health Connect, About — over the existing
 * seams. No new business logic anywhere:
 *
 *  - the Garmin and Health Connect groups are views over the shared
 *    [MainViewModel] state machine (the one Home renders, so the two tabs
 *    can never disagree about the account or permissions); the sign-in
 *    entry opens the shared login dialog, sign-out and backfill delegate to
 *    the same passes Home runs;
 *  - Connections read [ConnectedSourceStore] (each row opens its source
 *    detail, where the destructive readings management now lives — task
 *    ui-settings-restructure moved it there);
 *  - About's diagnostics read the dedup journals, the stored anchors and
 *    the updater's last automatic check and last failure (epic
 *    "Self-update from GitHub Releases", R6).
 *
 * The Health Connect cancellation streak is the only state owned here: a
 * permission-screen result that does not grant the foreground set advances
 * it, a granted result resets it, and at [MAX_PERMISSION_CANCELLATIONS] the
 * grant action stops re-prompting and directs to Health Connect settings
 * (official Health Connect UX guideline — consistency, transparency,
 * clarity).
 *
 * Open solely so the unit test can subclass it and simulate [onCleared].
 *
 * The reverse export's block (task tefal2garmin-reverse-export-l9k.5) rides
 * on three seams over the shared machine's facade - [reverseOverview],
 * [setReverseEnabled], [setReverseMetric] - plus the string resolvers the
 * block's and the diagnostics' composed text needs ([reverseTexts]); every
 * one has an inert default so the existing tests compile unchanged. Its
 * only state is what the permission screen was opened for: the master
 * switch asks for nothing while no metric is selected (it only turns the
 * export on), a request is never wider than the metrics being switched on,
 * and a metric whose permission was not granted is never switched on.
 */
open class SettingsViewModel(
    private val mainViewModel: MainViewModel,
    private val store: ConnectedSourceStore,
    private val registry: SourceRegistry,
    private val weighInJournalCount: () -> Int,
    private val bpJournalCount: () -> Int,
    private val appVersion: String,
    /** The updater's last automatic check and last failure for the About diagnostics; null when never / none, or no updater in this build. */
    private val lastUpdateCheckEpochMs: () -> Long?,
    private val lastUpdateError: () -> String?,
    /** The reverse export's overview (facade `reverseOverview`); `null` = nothing known, the block draws off. */
    private val reverseOverview: suspend () -> ReverseOverview? = { null },
    /** Turns the export's master switch (facade `setReverseEnabled`). */
    private val setReverseEnabled: suspend (Boolean) -> Unit = { },
    /** Selects or drops a metric (facade `setReverseMetric`); selecting one turns the master switch on. */
    private val setReverseMetric: suspend (ReverseMetric, Boolean) -> Unit = { _, _ -> },
    /** The resolvers of the block's and the diagnostics' composed text; the default emits numbers only. */
    private val reverseTexts: ReverseTexts = ReverseTexts(),
) : ViewModel() {

    private val _garmin = MutableLiveData<GarminGroupState>()
    val garmin: LiveData<GarminGroupState> = _garmin

    private val _healthConnect = MutableLiveData<HcGroupState>()
    val healthConnect: LiveData<HcGroupState> = _healthConnect

    private val _connections = MutableLiveData(ConnectionsGroupState(emptyList()))
    val connections: LiveData<ConnectionsGroupState> = _connections

    private val _about = MutableLiveData(
        AboutGroupState(appVersion, 0, 0, null, emptyList())
    )
    val about: LiveData<AboutGroupState> = _about

    /** The reverse export's block; off with no rows until the first overview lands. */
    private val _reverse = MutableLiveData(
        reverseBlockUi(overview = null, denied = emptySet(), syncing = false, timeAgo = reverseTexts.timeAgo)
    )
    val reverse: LiveData<ReverseBlockUi> = _reverse

    /** Consecutive permission-screen cancellations; reset by a granted result. */
    private var permissionCancellations = 0

    /** The open permission screen's request - which metrics it asks for and which switch tapped; `null` while none is pending. */
    private var pendingReverse: PendingReverseRequest? = null

    /** Metrics whose permission the user denied this session - their rows say so until a later tap is granted. */
    private var deniedReverse: Set<ReverseMetric> = emptySet()

    /** The newest overview read; what the block and the diagnostics draw from between reads. */
    private var lastOverview: ReverseOverview? = null

    /** The diagnostics rows of [lastOverview], kept so a `refresh` does not blank them before the next read lands. */
    private var lastReverseDiagnostics: List<ReverseDiagnosticRow> = emptyList()

    /** Counts overview reads: a read delivers only while it is the newest, so a slow one cannot land over a fresher result. */
    private var overviewGeneration = 0L

    /** The shared running flag as the last emission saw it; a true → false edge means a pass just finished behind this screen. */
    private var reverseSyncWasRunning = false

    /**
     * Re-derives the Garmin and Health Connect groups on every shared-state
     * emission (a sync finishing, a status refresh) — observeForever so the
     * groups stay live without an on-screen observer, detached in
     * [onCleared] (the shared MainViewModel outlives this screen's entry).
     * The reverse block follows the shared sync state both ways: while a
     * pass runs its running flag changes, and when the pass ends the block
     * reads the overview again — otherwise it keeps the counts and the
     * "not exported yet" hints it loaded at screen entry although the pass
     * wrote records (seen on a real phone: Settings opened seconds after
     * the first export started and never refreshed).
     */
    private val sharedStateObserver = Observer<MainUiState> { state ->
        emitGarmin()
        emitHealthConnect()
        val running = state?.hcSyncRunning == true
        val passEnded = reverseSyncWasRunning && !running
        reverseSyncWasRunning = running
        if (passEnded) refreshReverse() else emitReverse()
    }

    init {
        mainViewModel.uiState.observeForever(sharedStateObserver)
        refresh()
    }

    /**
     * Re-reads the store-backed groups — first entry and every return to
     * the tab. Cheap by design: one small JSON file and two journal reads.
     * The reverse export's overview is read alongside (asynchronously: the
     * diagnostics keep their last rows until it lands).
     */
    fun refresh() {
        val sources = store.load()
        _connections.value = ConnectionsGroupState(sources = sources)
        _about.value = AboutGroupState(
            appVersion = appVersion,
            weighInJournalCount = weighInJournalCount(),
            bpJournalCount = bpJournalCount(),
            lastWeighInSyncEpochMs = mainViewModel.uiState.value?.hcLastSyncEpochMs,
            readAnchors = sources.map {
                SourceReadAnchor(it.sourceTypeId, it.name, it.address, it.lastReadAnchor)
            },
            lastUpdateCheckEpochMs = lastUpdateCheckEpochMs(),
            lastUpdateError = lastUpdateError(),
            reverseDiagnostics = lastReverseDiagnostics,
        )
        refreshReverse()
    }

    /** The registry type behind a stored source, or null for an unknown id. */
    fun typeOf(sourceTypeId: String): BpSourceType? = registry.type(sourceTypeId)

    // ------------------------------------------------------------------ //
    //  Garmin Connect group                                               //
    // ------------------------------------------------------------------ //

    /**
     * The sign-in entry: opens the shared login dialog (rendered at the app
     * level, over whichever tab is active) through the shared state machine.
     */
    fun requestGarminSignIn() = mainViewModel.requestGarminLogin()

    /**
     * Sign-out — delegates to the shared machine so Home's status flips with
     * it. Only the Garmin tokens go; every local sync state stays.
     */
    fun signOutGarmin() = mainViewModel.signOut()

    // ------------------------------------------------------------------ //
    //  Health Connect group                                               //
    // ------------------------------------------------------------------ //

    /** The permission set for the Health Connect permission screen. */
    fun hcPermissionsToRequest(): Set<String> = mainViewModel.permissionsToRequest()

    /**
     * Permission-screen result: a result without the foreground set advances
     * the cancellation streak (after two, the grant action directs to the
     * Health Connect settings instead of re-prompting), a granted result
     * resets it. The result then feeds the shared machine — Home's status
     * and the sync gate update with it.
     */
    fun onHcPermissionsResult(granted: Set<String>) {
        permissionCancellations =
            if (HealthPermissions.hasForegroundPermissions(granted)) 0
            else permissionCancellations + 1
        emitHealthConnect()
        mainViewModel.onHcPermissionsResult(granted)
        // The same screen can hand over a write permission of the export.
        refreshReverse()
    }

    /**
     * The relocated backfill entry (Home's picker moved here — it belongs
     * with the weigh-in/Health Connect sync context). Runs the identical
     * pass "Sync now" runs, over the last [window].
     */
    fun backfill(window: Duration) = mainViewModel.backfill(window)

    // ------------------------------------------------------------------ //
    //  Reverse export (Garmin Connect -> Health Connect)                 //
    // ------------------------------------------------------------------ //

    /**
     * A tap on the master switch while it is off. Targets: the selected
     * metrics, and only those. With none selected it asks for nothing - it
     * returns an empty set and turns the export on itself, so the five
     * metric rows appear, all off, and each metric's own switch then asks
     * for exactly its own write permission
     * ([prepareReverseMetricToggle]; Health Connect cannot be asked more
     * narrowly than by the set handed to its screen, so one permission per
     * request is the only exact request). With a selection it returns the
     * write permissions of the selected metrics that are still missing,
     * filtered by known support - an empty set then means the screen
     * launches nothing and this call applied the change itself (every
     * target is permitted, so the switch goes on at once), or that nothing
     * is known about the export yet.
     *
     * Support is only what the overview probed, and while the export is
     * entirely off (a fresh install, or after the last metric was dropped)
     * the facade probes nothing - there is nothing to draw, and the
     * overview is read on every status refresh - so no metric is filtered
     * out then. That is exactly why an empty selection asks for nothing:
     * with every metric unprobed there is no telling which the device can
     * store, and a request for all of them would ask for permissions the
     * user never chose. A tap while a request is pending opens nothing:
     * one request.
     */
    fun prepareReverseMasterToggle(): Set<String> {
        if (pendingReverse != null) return emptySet()
        val overview = lastOverview ?: return emptySet()
        val targets = overview.state.metrics.filter { overview.access[it]?.recordAvailable != false }
        return prepareReverse(overview, targets, ReverseRequestKind.MASTER) { setReverseEnabled(true) }
    }

    /**
     * A tap on one metric's switch. A selected metric is switched off at
     * once; otherwise the metric is switched on: an unsupported one is
     * refused without any request or change, a permitted one is applied at
     * once, and the rest request exactly their own permission (an empty set
     * means the screen launches nothing - see [prepareReverseMasterToggle]).
     */
    fun prepareReverseMetricToggle(metric: ReverseMetric): Set<String> {
        if (pendingReverse != null) return emptySet()
        val overview = lastOverview ?: return emptySet()
        if (metric in overview.state.metrics) {
            applyReverse { setReverseMetric(metric, false) }
            return emptySet()
        }
        if (overview.access[metric]?.recordAvailable == false) return emptySet()
        return prepareReverse(overview, listOf(metric), ReverseRequestKind.METRIC) { setReverseMetric(metric, true) }
    }

    /**
     * The permission screen's answer. The metrics of the pending request
     * whose permission is in [granted] are switched on, the others are
     * remembered as denied; then the switches are settled over a fresh
     * read ([applyReverseResult]). An answer without a pending request
     * changes nothing. The block is re-read after the answer - a read that
     * started earlier cannot land over it - and the shared status too, so
     * Home's export line follows.
     */
    fun onReversePermissionsResult(granted: Set<String>) {
        val request = pendingReverse ?: return
        pendingReverse = null
        val grantedMetrics = request.metrics.filter { it.writePermission in granted }
        deniedReverse = (deniedReverse + request.metrics.filter { it.writePermission !in granted }) - grantedMetrics.toSet()
        viewModelScope.launch {
            try {
                if (grantedMetrics.isNotEmpty()) {
                    applyReverseResult(grantedMetrics, request.kind)
                    mainViewModel.refreshHcStatus()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A throwing seam leaves whatever landed as it is; the read below shows it.
            }
            refreshReverse()
        }
    }

    /**
     * Switches the granted metrics on and settles the switches around them.
     * A grant can land for a record the device cannot store: every granted
     * metric the re-read shows as unavailable is switched back off, so it
     * never sits selected under a "not supported" reason. The master switch
     * comes on only when a selected metric can sync after that - otherwise
     * the export stays off. And a METRIC request never turns it on: the
     * switches were visible when the user tapped, so a master that is off
     * by the time the answer arrives was turned off by the user since, and
     * is put back off (selecting a metric turns it on in the engine).
     */
    private suspend fun applyReverseResult(grantedMetrics: List<ReverseMetric>, kind: ReverseRequestKind) {
        val before = readReverseOverview()
        grantedMetrics.forEach { setReverseMetric(it, true) }
        val after = readReverseOverview() ?: return
        grantedMetrics.filter { after.access[it]?.recordAvailable != true }.forEach { setReverseMetric(it, false) }
        val masterWasOff = before?.state?.enabled == false
        if (after.activeMetrics.isEmpty() || (kind == ReverseRequestKind.METRIC && masterWasOff)) {
            setReverseEnabled(false)
        }
    }

    /** The master switch turned off; the metric selection is kept and comes back on the next enable. */
    fun onReverseMasterOff() = applyReverse { setReverseEnabled(false) }

    /** The export's backfill over the last [window]: the shared pass, with the export's backfill in the weigh-in slot. */
    fun reverseBackfill(window: Duration) = mainViewModel.reverseBackfill(window)

    /**
     * The shared half of the two prepares, over the [overview] the tap was
     * answered from: [targets] whose permission is not known to be granted
     * become the pending request of [kind] and their permissions are
     * returned; when every target is permitted [apply] runs instead and
     * nothing is requested. Never wider than the targets.
     */
    private fun prepareReverse(
        overview: ReverseOverview,
        targets: List<ReverseMetric>,
        kind: ReverseRequestKind,
        apply: suspend () -> Unit,
    ): Set<String> {
        val missing = targets.filter { overview.access[it]?.permissionGranted != true }
        if (missing.isEmpty()) {
            applyReverse(apply)
            return emptySet()
        }
        pendingReverse = PendingReverseRequest(missing.toSet(), kind)
        return missing.mapTo(LinkedHashSet()) { it.writePermission }
    }

    /**
     * Runs one switch change on the main dispatcher, then re-reads the
     * block so the row follows and refreshes the shared status so Home's
     * export line follows too (it is re-derived only by that refresh).
     */
    private fun applyReverse(change: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                change()
                mainViewModel.refreshHcStatus()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A throwing seam leaves the state as it was.
            }
            refreshReverse()
        }
    }

    /**
     * Reads the overview into [lastOverview] unless a newer read started
     * meanwhile, and returns what was read (null when nothing is known).
     * A throwing read leaves the state as it was.
     */
    private suspend fun readReverseOverview(): ReverseOverview? {
        val generation = ++overviewGeneration
        val fresh = try {
            reverseOverview()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        if (generation == overviewGeneration) lastOverview = fresh
        return fresh
    }

    /** Re-reads the overview and emits the block and the diagnostics rows from it. */
    private fun refreshReverse() {
        viewModelScope.launch {
            readReverseOverview()
            emitReverse()
            emitReverseDiagnostics()
        }
    }

    /** The block from the overview already held; the running flag is the shared sync state. */
    private fun emitReverse() {
        val syncing = mainViewModel.uiState.value?.hcSyncRunning == true
        _reverse.value = reverseBlockUi(lastOverview, deniedReverse, syncing, reverseTexts.timeAgo)
    }

    /** The diagnostics rows of the overview already held, merged into the About group. */
    private fun emitReverseDiagnostics() {
        lastReverseDiagnostics = reverseDiagnosticRows(lastOverview, reverseTexts)
        _about.value = _about.value?.copy(reverseDiagnostics = lastReverseDiagnostics)
    }

    // ------------------------------------------------------------------ //
    //  State plumbing                                                     //
    // ------------------------------------------------------------------ //

    private fun emitGarmin() {
        val state = mainViewModel.uiState.value ?: return
        _garmin.value = GarminGroupState(
            signedIn = state.garminConnected,
            lastUpload = state.uploadSummary(),
        )
    }

    private fun emitHealthConnect() {
        val state = mainViewModel.uiState.value ?: return
        _healthConnect.value = HcGroupState(
            checking = state.hcAvailable == null,
            available = state.hcAvailable == true,
            granted = state.hcPermissionsGranted,
            bloodPressureGranted = state.hcBloodPressureGranted,
            hydrationGranted = state.hcHydrationGranted,
            syncRunning = state.hcSyncRunning,
            directToHcSettings = !state.hcPermissionsGranted &&
                permissionCancellations >= MAX_PERMISSION_CANCELLATIONS,
        )
    }

    override fun onCleared() {
        mainViewModel.uiState.removeObserver(sharedStateObserver)
        super.onCleared()
    }

    companion object {
        /**
         * Health Connect UX guideline: after two consecutive permission-screen
         * cancellations stop re-prompting and direct the user to the Health
         * Connect settings instead.
         */
        const val MAX_PERMISSION_CANCELLATIONS = 2
    }
}

/**
 * Manual wiring for [SettingsViewModel] (no DI framework - same style as
 * ui.MainViewModelFactory / SourcesViewModelFactory): the shared
 * activity-scoped [MainViewModel], the app's connected-source store and
 * registry, and fresh journal readers per refresh (the journals cache their
 * key set at construction, so a per-read construction reflects what other
 * instances persisted meanwhile).
 */
@Suppress("UNCHECKED_CAST")
class SettingsViewModelFactory(
    private val application: Application,
    private val mainViewModel: MainViewModel,
) : ViewModelProvider.Factory {

    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(SettingsViewModel::class.java)) {
            return createInstance(application, mainViewModel) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }

    companion object {
        fun createInstance(
            application: Application,
            mainViewModel: MainViewModel,
        ): SettingsViewModel {
            val filesDir = application.filesDir
            // Null in a build with the distribution switch off (R8): the
            // diagnostics rows are hidden with it, their values read as
            // "never" / "none" in between.
            val updates = UpdateWiring.updates(application)
            // The reverse export's seams go through the real facade, built
            // the way MainViewModel builds its own (its field is private):
            // every reverse member lands on the one process-wide engine
            // and write sink (HealthSyncWiring.reverseSync /
            // reverseRecordSink), so this is the same export.
            val reverseFacade = HealthSyncWiring.facade(application)
            // The block resolves its composed text here: the ViewModel holds
            // no Context. A stamp within the minute or ahead of the clock
            // (timeAgoRes answers null) reads as "just now", never negative.
            val reverseTexts = ReverseTexts(
                timeAgo = { epochMs ->
                    when {
                        epochMs == null -> null
                        else -> timeAgoRes(epochMs, System.currentTimeMillis())
                            ?.let { (res, count) -> application.getString(res, count) }
                            ?: application.getString(R.string.reverse_time_just_now)
                    }
                },
                written = { application.getString(R.string.reverse_diag_written, it) },
                lastSuccess = { formatDateTime(it) },
            )
            return SettingsViewModel(
                mainViewModel = mainViewModel,
                store = HealthSyncWiring.connectedSourceStore(application),
                registry = HealthSyncWiring.sourceRegistry(),
                weighInJournalCount = { UploadJournal.inFilesDir(filesDir).sentCount() },
                bpJournalCount = { BpUploadJournal.inFilesDir(filesDir).uploadedCount() },
                appVersion = BuildConfig.VERSION_NAME,
                lastUpdateCheckEpochMs = { updates?.lastCheckEpochMs },
                lastUpdateError = { updates?.lastError },
                reverseOverview = { reverseFacade.reverseOverview() },
                setReverseEnabled = { reverseFacade.setReverseEnabled(it) },
                setReverseMetric = { metric, on -> reverseFacade.setReverseMetric(metric, on) },
                reverseTexts = reverseTexts,
            )
        }
    }
}
