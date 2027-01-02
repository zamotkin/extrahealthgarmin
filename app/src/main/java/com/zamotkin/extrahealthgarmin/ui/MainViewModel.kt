package com.zamotkin.extrahealthgarmin.ui

import android.app.Application
import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import com.zamotkin.extrahealthgarmin.R
import com.zamotkin.extrahealthgarmin.data.GarminUploadOrchestrator
import com.zamotkin.extrahealthgarmin.data.LoginStatus
import com.zamotkin.extrahealthgarmin.data.UploadOutcome
import com.zamotkin.extrahealthgarmin.garmin.GarminWeighInRecord
import com.zamotkin.extrahealthgarmin.health.HcSdkStatus
import com.zamotkin.extrahealthgarmin.health.HealthPermissions
import com.zamotkin.extrahealthgarmin.health.HealthSyncFacade
import com.zamotkin.extrahealthgarmin.health.HealthSyncWiring
import com.zamotkin.extrahealthgarmin.health.ReverseMetricStatus
import com.zamotkin.extrahealthgarmin.health.SyncResult
import com.zamotkin.extrahealthgarmin.omron.BloodPressureReading
import com.zamotkin.extrahealthgarmin.omron.data.BloodPressureDatabase
import com.zamotkin.extrahealthgarmin.omron.data.OmronBpRepository
import com.zamotkin.extrahealthgarmin.ui.common.ReverseHomeUi
import com.zamotkin.extrahealthgarmin.ui.common.reverseHomeUi
import java.time.Duration

/**
 * Semantic upload status. MainActivity maps each value to an R.string — the
 * ViewModel never formats user-visible text itself.
 */
enum class GarminUploadStatus {
    /** An upload request is in flight. */
    UPLOADING,
    /** All new records were uploaded via the API. */
    SUCCESS,
    /** Nothing new to upload — everything is already on Garmin. */
    NOT_NEEDED,
    /** Some records were uploaded; the rest stay retriable (nothing is written anywhere). */
    PARTIAL,
    /** Nothing was uploaded; the records stay retriable for the next sync. */
    RETRYABLE,
    /** No stored token — the user must sign in before uploading. */
    LOGIN_REQUIRED
}

data class MainUiState(
    val garminConnected: Boolean = false,
    val uploadStatus: GarminUploadStatus? = null,
    /** Size of the batch the running upload was started with (for "x of y" copy). */
    val totalRecords: Int = 0,
    val uploadedCount: Int = 0,
    val uploadMessages: List<String> = emptyList(),
    val showLoginDialog: Boolean = false,
    val loginNeedsMfa: Boolean = false,
    val loginError: String? = null,

    // Health Connect home-screen state (task 2b).

    /** `null` until the first refreshHcStatus completes ("checking..." UI). */
    val hcAvailable: Boolean? = null,
    /** Foreground read permissions granted — the gate for syncing. */
    val hcPermissionsGranted: Boolean = false,
    /** Optional reads; while missing, the matching note offers "tap to allow". */
    val hcBloodPressureGranted: Boolean = false,
    val hcHydrationGranted: Boolean = false,
    /** A sync pass is in flight (manual or onResume-triggered). */
    val hcSyncRunning: Boolean = false,
    /** When sync state last advanced (engine truth); drives the 5-min throttle. */
    val hcLastSyncEpochMs: Long? = null,
    /** Measurements known to be waiting for the next pass after the last one. */
    val hcPendingCount: Int = 0,
    /** Non-localized error marker/reason of the last failed pass; null when fine. */
    val hcSyncError: String? = null,

    // Home hero (epic minimalist-ui-restructure, task ui-home-dashboard):
    // a read-only projection of Health Connect data — no sync semantics.

    /** The newest weigh-in for the hero; `null` until the first read or when none exists. */
    val lastWeighIn: WeighInHeroUi? = null,
    /**
     * `true` once a hero read completed — distinguishes "not read yet"
     * (render nothing) from "read, none exists" (render the honest
     * empty state). A failed read leaves it `false`.
     */
    val lastWeighInLoaded: Boolean = false,

    // Latest blood pressure (owner request: the latest reading under the
    // weigh-in hero when one exists) — a read-only projection of the local
    // BP Room table, no Health Connect and no sync semantics.

    /**
     * The newest stored blood-pressure reading for the Home block; `null`
     * while none exists (also after a DAO failure — the repository answers
     * empty — so Home simply renders nothing, never a false "empty"
     * story: the block has no loaded marker by design, absence is silence).
     */
    val lastBloodPressure: LatestBpUi? = null,

    // Reverse export (Garmin Connect -> Health Connect, task
    // tefal2garmin-reverse-export-l9k.4): the quiet Home line.

    /**
     * What the Home tab renders of the reverse export, recomputed from
     * [HealthSyncFacade.reverseOverview] after every status refresh and every
     * pass; `null` while nothing is known or the export is off (requirement
     * R9: no line at all). A failing overview leaves the previous value.
     */
    val reverseHome: ReverseHomeUi? = null
)

/**
 * What the Home hero renders of the last weigh-in (task
 * ui-home-dashboard): the aggregated values only, already detached from
 * the health/ DTO so the render layer never sees sync types.
 */
data class WeighInHeroUi(
    val weightKg: Float,
    val percentFat: Float?,
    val bmi: Float?,
    val timestampEpochMs: Long
)

/**
 * What the Home tab renders of the latest blood-pressure reading (owner
 * request: "add the latest pressure measurement to Home when one exists"):
 * the values only, already detached from the omron/data domain record so
 * the render layer never sees storage types — the blood-pressure
 * counterpart of [WeighInHeroUi].
 */
data class LatestBpUi(
    val systolic: Int,
    val diastolic: Int,
    val pulse: Int,
    val timestampEpochSec: Long
)

/**
 * Projects the repository's latest-overall rows onto the Home state (owner
 * request, see [LatestBpUi]): the NEWEST row wins regardless of the
 * caller's ordering, so the projection holds even if a future caller hands
 * the rows over unsorted. Pure — the pick is unit-testable. Empty input
 * maps to `null` (Home renders nothing).
 */
fun latestBpUi(rows: List<BloodPressureReading>): LatestBpUi? =
    rows.maxByOrNull { it.timestampEpochSec }?.let { row ->
        LatestBpUi(
            systolic = row.systolic,
            diastolic = row.diastolic,
            pulse = row.pulse,
            timestampEpochSec = row.timestampEpochSec,
        )
    }

/**
 * Localized template of one upload/sync outcome line — the shared rendering
 * model of the Home tab's status card and the Settings Garmin group's
 * "last upload" row (task tefal2garmin-app-redesign-v3-xlg.7). [args] are
 * the template's positional arguments; [failureMessage] is the first
 * non-blank failure detail of the pass, rendered as a second line.
 */
data class UploadSummary(
    @StringRes val messageRes: Int,
    val args: List<Any> = emptyList(),
    val failureMessage: String? = null
)

/**
 * Maps [MainUiState.uploadStatus] onto the shared outcome line: null before
 * the first pass, a progress note while in flight, one outcome template
 * after. Pure mapping — the screens resolve the R.string.
 */
fun MainUiState.uploadSummary(): UploadSummary? = when (uploadStatus) {
    null -> null
    GarminUploadStatus.UPLOADING -> UploadSummary(R.string.upload_in_progress)
    GarminUploadStatus.SUCCESS -> UploadSummary(R.string.upload_success, listOf(uploadedCount))
    GarminUploadStatus.NOT_NEEDED -> UploadSummary(R.string.upload_not_needed)
    GarminUploadStatus.PARTIAL -> UploadSummary(
        R.string.upload_partial,
        listOf(uploadedCount, totalRecords),
        uploadMessages.firstOrNull { it.isNotBlank() }
    )
    GarminUploadStatus.RETRYABLE -> UploadSummary(
        R.string.upload_retryable,
        failureMessage = uploadMessages.firstOrNull { it.isNotBlank() }
    )
    GarminUploadStatus.LOGIN_REQUIRED -> UploadSummary(R.string.login_required)
}

/**
 * Whether Home's "Sync now" button is pressable: Health Connect available,
 * no pass in flight, and a phase the button can start — the weigh-in pass
 * needs its read permissions, the reverse export only the export being on
 * ([MainUiState.reverseHome], null while its master switch is off; bug
 * tefal2garmin-9i9l: a user who installed the app for the export alone can
 * press the button). Pure mapping — the button's gate, unit-testable like
 * [uploadSummary] above.
 */
fun MainUiState.canSyncNow(): Boolean =
    hcAvailable == true && !hcSyncRunning && (hcPermissionsGranted || reverseHome != null)

class MainViewModel(
    private val garminUploader: GarminUploadOrchestrator,
    application: Application,
    private val bpRepository: OmronBpRepository,
    private val hcFacade: HealthSyncFacade = HealthSyncWiring.facade(application),
    private val clock: () -> Long = System::currentTimeMillis
) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "MainViewModel"

        /** onResume-triggered syncs run at most once per 5 minutes. */
        const val RESUME_SYNC_THROTTLE_MS: Long = 5 * 60 * 1000

        /** Rows the Home blood-pressure block asks the repository for (one). */
        const val LATEST_BP_QUERY_LIMIT = 1

        /** [MainUiState.hcSyncError] markers (never user-visible text). */
        const val HC_SYNC_ERROR_RETRYABLE = "retryable"
        const val HC_SYNC_ERROR_LOGIN_REQUIRED = "login_required"
    }

    private val _uiState = MutableLiveData<MainUiState>()
    val uiState: LiveData<MainUiState> = _uiState

    /**
     * Records of the upload that is pending (awaiting login or in flight) —
     * never credentials, only the data itself. A successful dialog login
     * retries exactly this payload; nothing is ever written to a file.
     */
    private var pendingRecords: List<GarminWeighInRecord> = emptyList()

    /**
     * The in-flight login coroutine. [onLoginCancelled] cancels it so a late
     * Success can never run the upload retry (or flip any state) after the
     * dialog was already dismissed.
     */
    private var loginJob: Job? = null

    init {
        _uiState.value = MainUiState(garminConnected = garminUploader.hasStoredToken())
    }

    /**
     * Starts an upload of [records]. LoginRequired keeps the records in
     * [pendingRecords] so a successful dialog login can retry once with
     * exactly the same payload.
     */
    fun startGarminUpload(records: List<GarminWeighInRecord>) {
        pendingRecords = records
        updateState {
            it.copy(
                uploadStatus = GarminUploadStatus.UPLOADING,
                totalRecords = records.size,
                uploadedCount = 0,
                uploadMessages = emptyList(),
                showLoginDialog = false,
                loginNeedsMfa = false,
                loginError = null
            )
        }
        viewModelScope.launch { performUpload(records) }
    }

    private suspend fun performUpload(records: List<GarminWeighInRecord>) {
        try {
            handleUploadOutcome(garminUploader.uploadNewRecords(records))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Garmin upload failed", e)
            updateState {
                it.copy(
                    uploadStatus = GarminUploadStatus.RETRYABLE,
                    uploadMessages = listOf(e.message ?: e.javaClass.simpleName)
                )
            }
        }
    }

    private fun handleUploadOutcome(outcome: UploadOutcome) {
        when (outcome) {
            is UploadOutcome.NotNeeded -> updateState {
                it.copy(uploadStatus = GarminUploadStatus.NOT_NEEDED)
            }
            is UploadOutcome.Success -> updateState {
                it.copy(
                    uploadStatus = GarminUploadStatus.SUCCESS,
                    uploadedCount = outcome.uploadedCount
                )
            }
            is UploadOutcome.Partial -> updateState {
                it.copy(
                    uploadStatus = GarminUploadStatus.PARTIAL,
                    uploadedCount = outcome.uploadedCount,
                    uploadMessages = outcome.failureMessages
                )
            }
            is UploadOutcome.BpUploaded -> updateState {
                // Unreachable from the weigh-in flow (only the blood-pressure
                // pipeline reports this variant); mapped by closest semantics.
                if (outcome.failureMessages.isEmpty()) {
                    it.copy(
                        uploadStatus = GarminUploadStatus.SUCCESS,
                        uploadedCount = outcome.confirmedRecords.size
                    )
                } else {
                    it.copy(
                        uploadStatus = GarminUploadStatus.PARTIAL,
                        uploadedCount = outcome.confirmedRecords.size,
                        uploadMessages = outcome.failureMessages
                    )
                }
            }
            is UploadOutcome.Retryable -> updateState {
                it.copy(
                    uploadStatus = GarminUploadStatus.RETRYABLE,
                    uploadMessages = listOf(outcome.reason)
                )
            }
            is UploadOutcome.LoginRequired -> updateState {
                it.copy(
                    uploadStatus = GarminUploadStatus.LOGIN_REQUIRED,
                    showLoginDialog = true
                )
            }
        }
    }

    /**
     * Signs in to Garmin. Called from the login dialog for the initial submit,
     * the MFA resume, and the "resend code" action (which re-runs login with
     * the same credentials and no code). Credentials go straight into the
     * login call and are never stored on this ViewModel.
     */
    fun loginToGarmin(email: String, password: String, mfaCode: String? = null) {
        loginJob = viewModelScope.launch {
            try {
                val status = garminUploader.login(email, password, mfaCode)
                if (!isActive) {
                    // Cancelled while the login coroutine was suspended: the
                    // dialog is already dismissed — no state flip, no upload.
                    return@launch
                }
                when (status) {
                    is LoginStatus.Success -> {
                        updateState {
                            it.copy(
                                garminConnected = true,
                                showLoginDialog = false,
                                loginNeedsMfa = false,
                                loginError = null
                            )
                        }
                        if (pendingRecords.isNotEmpty()) {
                            // Retry the upload once with the SAME records
                            performUpload(pendingRecords)
                        }
                    }
                    is LoginStatus.NeedsMfa -> updateState {
                        it.copy(loginNeedsMfa = true, showLoginDialog = true, loginError = null)
                    }
                    is LoginStatus.Failed -> updateState {
                        it.copy(loginError = status.reason, showLoginDialog = true)
                    }
                }
            } catch (e: CancellationException) {
                throw e // cancelled by onLoginCancelled — it owns the state now
            } catch (e: Exception) {
                Log.e(TAG, "Garmin login failed", e)
                updateState {
                    it.copy(loginError = e.message ?: e.javaClass.simpleName, showLoginDialog = true)
                }
            }
        }
    }

    /**
     * User asked for the sign-in dialog (the Settings Garmin group's entry,
     * task tefal2garmin-app-redesign-v3-xlg.7). Only surfaces the dialog —
     * the sign-in itself runs in [loginToGarmin] once credentials are
     * submitted.
     */
    fun requestGarminLogin() {
        updateState { it.copy(showLoginDialog = true) }
    }

    /**
     * User sign-out (the Settings Garmin group): clears ONLY the stored
     * Garmin tokens via the repository. The dedup journals, sync anchors and
     * pending records all stay, so a later sign-in resumes exactly where the
     * sync left off — the same invariant as the automatic token clear on an
     * auth failure.
     */
    fun signOut() {
        garminUploader.signOut()
        updateState { it.copy(garminConnected = false) }
    }

    /**
     * User cancelled the login dialog. The in-flight login Job is cancelled
     * first so a late Success can never run the upload retry or flip state
     * after the dialog shipped. The pending records stay un-journaled — the
     * next login (or the next sync, once a data source exists) retries them;
     * nothing is written anywhere.
     */
    fun onLoginCancelled() {
        Log.d(TAG, "Garmin login cancelled — records stay pending for the next sync")
        loginJob?.cancel()
        loginJob = null
        updateState {
            it.copy(showLoginDialog = false, loginNeedsMfa = false, loginError = null)
        }
    }

    // ------------------------------------------------------------------ //
    //  Health Connect status + sync (task 2b)                             //
    // ------------------------------------------------------------------ //

    /**
     * Re-reads Health Connect availability/permissions and the persisted
     * last-sync timestamp. Called after the permission screen returns and by
     * [onScreenResume] — a revocation while the app was backgrounded is
     * picked up here on Android 13- (on 14+ the process is restarted).
     */
    fun refreshHcStatus() {
        // The BP block is a local Room read with no Health Connect gate —
        // it refreshes alongside the HC status on every resume/permission
        // return, and on its own when Home re-enters composition.
        refreshLastBloodPressure()
        viewModelScope.launch { refreshHcStatusOnce() }
    }

    private suspend fun refreshHcStatusOnce() {
        try {
            val snapshot = hcFacade.status()
            updateState {
                it.copy(
                    hcAvailable = snapshot.sdkStatus == HcSdkStatus.Available,
                    hcPermissionsGranted = snapshot.permissionsGranted,
                    hcBloodPressureGranted = snapshot.bloodPressureGranted,
                    hcHydrationGranted = snapshot.hydrationGranted,
                    hcLastSyncEpochMs = hcFacade.lastSyncEpochMs() ?: it.hcLastSyncEpochMs
                )
            }
            refreshReverseHome()
            refreshLastWeighInOnce()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Health Connect status refresh failed", e)
            updateState { it.copy(hcSyncError = e.message ?: e.javaClass.simpleName) }
        }
    }

    /**
     * Read-only refresh of the Home line of the reverse export: the facade's
     * overview through the pure [reverseHomeUi] mapping. Runs after every
     * status refresh and after every sync pass, so "Sync now" and a switch
     * change in Settings both reach Home. Never throws — a failing overview
     * keeps the previous line (an honest "unknown", never a false "off").
     */
    private suspend fun refreshReverseHome() {
        try {
            val line = reverseHomeUi(hcFacade.reverseOverview())
            updateState { it.copy(reverseHome = line) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Reverse export overview failed", e)
        }
    }

    /**
     * Read-only hero refresh (task ui-home-dashboard): pulls the newest
     * weigh-in through the facade and projects it onto the UI state. Runs
     * after every status refresh and after every sync pass, so "Sync now"
     * also refreshes what the hero shows. Never throws — a failed read
     * keeps the previous hero and [MainUiState.lastWeighInLoaded] as they
     * were (an honest "unknown", never a false "empty").
     */
    private suspend fun refreshLastWeighInOnce() {
        val state = _uiState.value ?: return
        if (state.hcAvailable != true || !state.hcPermissionsGranted) return
        try {
            val hero = hcFacade.lastWeighIn()?.let { weighIn ->
                WeighInHeroUi(
                    weightKg = weighIn.weightKg,
                    percentFat = weighIn.percentFat,
                    bmi = weighIn.bmi,
                    timestampEpochMs = weighIn.timestamp.toEpochMilli()
                )
            }
            updateState { it.copy(lastWeighIn = hero, lastWeighInLoaded = true) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Last weigh-in read failed", e)
        }
    }

    /**
     * Read-only refresh of the Home blood-pressure block (owner request:
     * the latest reading under the weigh-in hero): the newest row of the
     * shared BP Room table across every source — one LIMIT-1 query, cheap
     * by design, so Home's re-entry and every status refresh can run it.
     * Never throws (the repository maps DAO failures onto empty, which
     * maps onto an absent block).
     */
    fun refreshLastBloodPressure() {
        viewModelScope.launch {
            val latest = latestBpUi(bpRepository.latestOverall(LATEST_BP_QUERY_LIMIT))
            updateState { it.copy(lastBloodPressure = latest) }
        }
    }

    /**
     * Permission-screen result: re-derives the granted flag from the returned
     * set (the background read is optional and may be absent), then re-reads
     * the provider truth.
     */
    fun onHcPermissionsResult(granted: Set<String>) {
        updateState {
            it.copy(
                hcPermissionsGranted = HealthPermissions.hasForegroundPermissions(granted),
                hcBloodPressureGranted = HealthPermissions.READ_BLOOD_PRESSURE in granted,
                hcHydrationGranted = HealthPermissions.READ_HYDRATION in granted
            )
        }
        refreshHcStatus()
    }

    /** Permission set for the Health Connect permission screen launch. */
    fun permissionsToRequest(): Set<String> = hcFacade.permissionsToRequest()

    /**
     * Manual "Sync now" (button). Runs the engine directly in a viewModelScope
     * coroutine — NOT via SyncWorker — so the UI gets instant state. This is
     * the documented split: the worker is background-only, the button is
     * foreground-only. A LoginRequired here opens the login dialog.
     */
    fun syncNow() {
        startSync(userInitiated = true)
    }

    /**
     * Manual backfill over the last [window] (the Backfill dialog). Same UI
     * state machine as [syncNow]; the engine keeps the regular sync position.
     */
    fun backfill(window: Duration) {
        startSync(userInitiated = true) { hcFacade.backfill(window) }
    }

    /**
     * Manual backfill of the reverse export over the last [window] (its own
     * picker in Settings, task tefal2garmin-reverse-export-l9k.5). The same
     * state machine as [backfill], but the handed pass is NOT a weigh-in
     * pass: it takes the weigh-in engine's slot and reports [SyncResult.Idle]
     * (no weigh-in ran), so the blood-pressure, hydration and reverse phases
     * after it run as usual — the second reverse pass is a cheap no-op over
     * the anchors the backfill just advanced — and it runs without the
     * weigh-in read permissions too (bug tefal2garmin-9i9l). It is not a
     * weigh-in upload, so Home shows no upload outcome for it.
     */
    fun reverseBackfill(window: Duration) {
        startSync(userInitiated = true, transientOutcome = false, weighInPass = false) {
            hcFacade.reverseBackfill(window)
            SyncResult.Idle
        }
    }

    /**
     * onResume hook: refresh the Health Connect status, then kick a sync pass
     * at most once per [RESUME_SYNC_THROTTLE_MS] (via the injectable [clock]).
     * The persisted lastSync also throttles across process restarts and
     * against passes the periodic SyncWorker already ran. Auto passes never
     * pop the login dialog — a LoginRequired outcome only surfaces the
     * Connect Garmin entry point.
     */
    fun onScreenResume() {
        viewModelScope.launch {
            refreshHcStatusOnce()
            val state = _uiState.value ?: return@launch
            // Deliberately still gated on the weigh-in permissions (bug
            // tefal2garmin-9i9l fixed only the button's gate): the app-open
            // worker pass already covers app opens without them, and the
            // throttle leans on the weigh-in engine's last-sync stamp.
            if (state.hcAvailable != true || !state.hcPermissionsGranted) return@launch
            val last = state.hcLastSyncEpochMs
            if (last == null || clock() - last >= RESUME_SYNC_THROTTLE_MS) {
                startSync(userInitiated = false)
            }
        }
    }

    private fun startSync(
        userInitiated: Boolean,
        transientOutcome: Boolean = true,
        weighInPass: Boolean = true,
        pass: suspend () -> SyncResult = { hcFacade.sync() }
    ) {
        val current = _uiState.value ?: return
        if (current.hcSyncRunning) return
        if (current.hcAvailable != true) return
        // The weigh-in read permissions gate ONLY the weigh-in pass (bug
        // tefal2garmin-9i9l): without them the blood-pressure, hydration and
        // reverse-export phases still run under their own gates, and the
        // status line's "Health Connect needs permissions" explains the
        // skipped weigh-in pass. Health Connect unavailable gates everything.
        val skipWeighIn = weighInPass && !current.hcPermissionsGranted
        updateState {
            it.copy(
                hcSyncRunning = true,
                hcSyncError = null,
                uploadStatus = if (skipWeighIn) null else GarminUploadStatus.UPLOADING,
                uploadMessages = emptyList()
            )
        }
        viewModelScope.launch {
            try {
                val weighIn = if (skipWeighIn) null else pass()
                if (weighIn != null) {
                    if (transientOutcome) {
                        handleSyncResult(weighIn, userInitiated)
                    } else {
                        // Not a weigh-in upload (an export backfill): Home shows
                        // no "nothing to upload" line for it; a missing Garmin
                        // session still surfaces as for any manual pass.
                        updateState { it.copy(uploadStatus = null) }
                        if (weighIn == SyncResult.LoginRequired) handleSyncResult(weighIn, userInitiated)
                    }
                }
                syncBloodPressure()
                syncHydration()
                syncReverse(userInitiated)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Health Connect sync failed", e)
                updateState { it.copy(hcSyncError = e.message ?: e.javaClass.simpleName) }
            } finally {
                updateState { it.copy(hcSyncRunning = false) }
            }
            // The sync-state store is the single source of truth for "when
            // did state last advance": the engine leaves it untouched on
            // Retryable and LoginRequired, so this can never advance past a
            // failed pass. (When young lone anchors were deferred the engine
            // deliberately keeps the timestamp put, so the next resume
            // re-reads that window — the cheap Idle pass is the throttle.)
            updateState { state ->
                state.copy(hcLastSyncEpochMs = hcFacade.lastSyncEpochMs() ?: state.hcLastSyncEpochMs)
            }
            // A pass may have brought a new weigh-in into Health Connect's
            // matured window — refresh what the hero shows (read-only, never
            // throws). The BP block rides along: a read pass elsewhere may
            // have stored rows since Home last looked, and so does the
            // reverse export's line: the pass may have written or failed.
            refreshLastWeighInOnce()
            refreshLastBloodPressure()
            refreshReverseHome()
        }
    }

    /**
     * Best effort after the hydration phase, like the two above: the reverse
     * export pass (task tefal2garmin-reverse-export-l9k.4). Its outcome only
     * reaches the log, with one exception — a rejected Garmin session
     * surfaces the Connect Garmin entry point and, for a MANUAL pass only,
     * opens the login dialog; an automatic pass never does (the export's
     * own Home line tells the rest). A throwing facade marks nothing: the
     * weigh-in pass's state is the pass's state.
     */
    private suspend fun syncReverse(userInitiated: Boolean) {
        try {
            val result = hcFacade.syncReverse()
            Log.d(TAG, "Reverse export pass: ${result.summary()}")
            if (result.outcomes.values.any { it.status == ReverseMetricStatus.LOGIN_REQUIRED }) {
                updateState { state ->
                    // The repository cleared the stored tokens on the
                    // rejection: the session is gone, as for SyncResult.LoginRequired.
                    val withoutDialog = state.copy(garminConnected = false)
                    if (userInitiated) withoutDialog.copy(showLoginDialog = true) else withoutDialog
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Reverse export pass failed", e)
        }
    }

    /** Best effort after the weigh-in pass; results only reach the log (the worker notifies drops). */
    private suspend fun syncBloodPressure() {
        try {
            val result = hcFacade.syncBloodPressure()
            Log.d(TAG, "Blood pressure pass: $result")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Blood pressure pass failed", e)
        }
    }

    /** Best effort after the blood pressure pass; results only reach the log. */
    private suspend fun syncHydration() {
        try {
            val result = hcFacade.syncHydration()
            // Counts only - the pass's result object is never printed (epic tefal2garmin-gar R1).
            Log.d(TAG, "Hydration pass: ${result.sent} sent, ${result.queued} queued")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Hydration pass failed", e)
        }
    }

    /**
     * Maps one [SyncResult] onto the UI state, reusing the existing
     * upload-status machine (MainActivity already renders every
     * [GarminUploadStatus]); the hc* fields carry the sync-specific bits.
     */
    private fun handleSyncResult(result: SyncResult, userInitiated: Boolean) {
        when (result) {
            SyncResult.Idle -> updateState {
                it.copy(uploadStatus = GarminUploadStatus.NOT_NEEDED, hcPendingCount = 0)
            }
            is SyncResult.Uploaded -> updateState {
                it.copy(
                    uploadStatus = GarminUploadStatus.SUCCESS,
                    uploadedCount = result.uploadedCount,
                    totalRecords = result.uploadedCount,
                    hcPendingCount = 0
                )
            }
            is SyncResult.PartialUploaded -> updateState {
                it.copy(
                    uploadStatus = GarminUploadStatus.PARTIAL,
                    uploadedCount = result.uploadedCount,
                    totalRecords = result.uploadedCount + result.failureMessages.size,
                    uploadMessages = result.failureMessages,
                    hcPendingCount = result.failureMessages.size
                )
            }
            SyncResult.Retryable -> updateState {
                it.copy(
                    uploadStatus = GarminUploadStatus.RETRYABLE,
                    uploadMessages = emptyList(),
                    hcSyncError = HC_SYNC_ERROR_RETRYABLE
                )
            }
            SyncResult.LoginRequired -> updateState {
                val withoutDialog = it.copy(
                    // A sync only hits LoginRequired when the stored token is
                    // gone — surface the Connect Garmin entry point again.
                    garminConnected = false,
                    uploadStatus = GarminUploadStatus.LOGIN_REQUIRED,
                    hcSyncError = HC_SYNC_ERROR_LOGIN_REQUIRED
                )
                if (userInitiated) withoutDialog.copy(showLoginDialog = true) else withoutDialog
            }
        }
    }

    private fun updateState(update: (MainUiState) -> MainUiState) {
        _uiState.value = _uiState.value?.let(update) ?: MainUiState()
    }
}

@Suppress("UNCHECKED_CAST")
class MainViewModelFactory(
    private val application: Application
) : ViewModelProvider.Factory {

    companion object {
        private const val TAG = "MainViewModelFactory"

        fun createInstance(application: Application): MainViewModel {
            // The process-wide GarminRepository (task tefal2garmin-szf): the
            // login dialog, this ViewModel's signOut() and the worker's BLE
            // BP uploads must sit on ONE instance so the MFA/token session
            // state, the BP single-flight mutex and the sign-out gate are
            // shared - a sign-out here must suppress the token saves of an
            // in-flight background upload.
            val garminRepository = HealthSyncWiring.garminRepository(application)
            // The never-throws BP gateway over the process-wide Room database
            // (BloodPressureDatabase owns the memoized instance — one SQLite
            // connection must serve every caller).
            val bpRepository = OmronBpRepository(
                dao = BloodPressureDatabase.get(application).dao(),
                onError = { e -> Log.w(TAG, "BP repository failure: ${e.message}") }
            )
            return MainViewModel(
                garminUploader = garminRepository,
                application = application,
                bpRepository = bpRepository,
                // One repository instance is shared by the login dialog and
                // the sync gateway so MFA/token session state stays coherent.
                hcFacade = HealthSyncWiring.facade(application, garminRepository),
                clock = System::currentTimeMillis
            )
        }
    }

    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(MainViewModel::class.java)) {
            return createInstance(application) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
