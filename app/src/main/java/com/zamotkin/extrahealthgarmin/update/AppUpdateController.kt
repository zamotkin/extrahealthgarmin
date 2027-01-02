package com.zamotkin.extrahealthgarmin.update

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * The state machine of the self-update (epic "Self-update from GitHub
 * Releases", R5): it decides what every trigger does - an automatic check,
 * "Check now", the user's tap, the return from the permission screen, the
 * install session's status - and publishes the decision as [state]. The
 * `PackageInstaller` code is thin and Android-only ([UpdateInstaller]);
 * the decisions live here and are tested without Android.
 *
 * The owner's rule in one paragraph: once the user allowed the app to
 * install packages, a found update is downloaded and installed by the app
 * without further input - from the background only, never while the app is
 * in the foreground. Before that permission exists the app only announces
 * the update; the user's single tap leads to the permission screen and
 * then straight on to the install. A manual check never installs without
 * a tap.
 *
 * An install the system refuses for good is remembered by its tag
 * ([AppUpdateStore.failedTag]): the automatic check neither announces nor
 * downloads that release again until a newer one appears - "Check for
 * updates" and the tap on a stale notice still offer it, so a user may
 * retry on purpose, and a successful install clears the memory. A request
 * the installer refuses at once (no session could be created) is remembered
 * the same way, and the memory names the release the session was installing
 * - never whatever release is pending when the system reports.
 *
 * A committed session owns the state until the system reports on it: while
 * one is open nothing but `Installing` is published and no second session
 * is started, and a status is matched to the session it belongs to before
 * it is applied. It owns the pending release too: an automatic check during
 * it keeps its bookkeeping only, so a terminal failure is remembered by the
 * right tag and the notice after a declined confirmation shows the release
 * the session was installing.
 *
 * Never throws to the caller; a [CancellationException] propagates (R7),
 * with the state put back to rest first. Logs carry version tags, HTTP
 * codes, byte counts and constant or class names only.
 *
 * The interface reaches the controller through [AppUpdates] (R6), which
 * lists everything but [checkAutomatically] - the background pass's own
 * trigger - and [onInstallResult] - the status receiver's.
 */
class AppUpdateController(
    private val checker: AppUpdateChecker,
    private val downloader: ApkDownloader,
    private val installer: UpdateInstaller,
    private val environment: UpdateEnvironment,
    private val store: AppUpdateStore,
    private val updatesDir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Every downloader and installer call runs on this dispatcher — `ApkDownloader` hashes the finished file on its caller's thread. */
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Called after an automatic check leaves a release the app cannot install by itself (no permission, or app in the foreground). */
    private val onAnnounced: suspend (AppRelease) -> Unit = {},
    /** The running version name (`BuildConfig.VERSION_NAME` in production); blank when unknown, which never drops a pending release. */
    private val currentVersionName: () -> String = { "" },
    /** Runs once a commit is settled - the request published, the parked statuses drained. A seam for tests that deliver a status exactly then. */
    private val afterCommit: () -> Unit = {}
) : AppUpdates {

    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(initialState())

    /** The current state; starts from the persisted pending release. */
    override val state: StateFlow<UpdateState> = mutableState.asStateFlow()

    /** The automatic-updates switch (R6); on when never set. */
    override val autoUpdates: Boolean get() = store.autoUpdates

    /** When the last automatic check ran; null when never. Only the automatic check writes it - the button ignores the throttle and leaves its bookkeeping alone. */
    override val lastCheckEpochMs: Long? get() = store.lastCheckEpochMs

    /** Why the last pass failed - a constant name or an HTTP code (R7); null when none. */
    override val lastError: String? get() = store.lastError

    /** The tag of the release whose install the system refused for good; the automatic path skips it (see [AppUpdateStore.failedTag]). Null when none. */
    val failedTag: String? get() = store.failedTag

    /**
     * True from the moment a session is committed until a terminal outcome
     * for it is applied. Read from the receiver's thread as well, hence
     * volatile; [publish] turns everything but `Installing` into
     * `Installing` while it is set.
     */
    @Volatile
    private var sessionCommitted = false

    /**
     * The tag of the release the live session is installing, set when its
     * download is handed to the installer and cleared with the session: a
     * terminal failure is remembered by it, not by whatever is pending
     * when the system reports. Null once this process gave up its session
     * or committed none - a status of a session another process committed
     * then falls back to the pending release, which is that session's own.
     * Volatile for the same reason as [sessionCommitted].
     */
    @Volatile
    private var installingTag: String? = null

    /** True while `installer.install` runs on the IO dispatcher; the system may already be reporting then. */
    @Volatile
    private var committing = false

    /** Statuses recorded while a commit was in flight; drained by whichever side ends the commit. */
    private val parkedStatuses = ConcurrentLinkedQueue<InstallStatus>()

    // ------------------------------------------------------------------ //
    //  Triggers                                                           //
    // ------------------------------------------------------------------ //

    /**
     * App open and background pass: throttled, and silent unless it installs
     * by itself. While a session is committed it only stamps the check time:
     * the feed is not asked and the pending release is not touched.
     */
    suspend fun checkAutomatically() = underLock {
        if (!store.autoUpdates) return@underLock
        val now = clock()
        if (!UpdateThrottle.isDue(store.lastCheckEpochMs, now, store.notBeforeEpochMs)) return@underLock
        // A committed session owns the pending slot: its release is what a
        // terminal failure is remembered by, and what the notice shows once
        // the user declines. A newer release the feed carries meanwhile
        // waits for the next check after the session settles.
        if (sessionCommitted) {
            store.lastCheckEpochMs = now
            return@underLock
        }

        publish(UpdateState.Checking)
        val result = checker.check()
        store.lastCheckEpochMs = now
        when (result) {
            CheckResult.UpToDate -> {
                store.pending = null
                deleteDownloads(keep = null)
                publish(UpdateState.Idle)
            }
            // Silent rows: nothing shows, but a release found earlier keeps its
            // notice instead of vanishing behind a transient feed problem.
            is CheckResult.RateLimited -> {
                store.notBeforeEpochMs = result.retryAtEpochMs
                Log.i(TAG, "Update feed rate-limited")
                publish(restingState())
            }
            is CheckResult.Failed -> {
                val reason = shownReason(result.reason)
                store.lastError = reason
                Log.w(TAG, "Automatic update check failed: $reason")
                publish(restingState())
            }
            is CheckResult.Available -> {
                if (result.release.tag == store.failedTag) {
                    // The system refused this install for good: by itself the
                    // app neither announces nor downloads it again - only a
                    // newer release, or the user's own retry, moves on.
                    Log.i(TAG, "Update ${result.release.tag} not retried: its install failed before")
                    store.pending = null
                    deleteDownloads(keep = null)
                    publish(UpdateState.Idle)
                    return@underLock
                }
                store.failedTag = null
                store.pending = result.release
                store.lastError = null
                deleteDownloads(keep = result.release)
                automaticInstallRule(result.release)
            }
        }
    }

    /** The "Check now" button: ignores the throttle, shows every outcome, never installs without a tap. Skipped while a session is committed. */
    override suspend fun checkNow() = underLock {
        if (sessionCommitted) return@underLock
        checkNowLocked()
    }

    /** The notice was tapped: asks for the permission once, then installs. Nothing happens while a session is committed. */
    override suspend fun userTappedUpdate() = underLock {
        if (sessionCommitted) return@underLock
        // No release known yet: the tap is a manual check that goes straight on
        // when it finds one (a check that finds nothing leaves no pending release).
        if (store.pending == null) checkNowLocked()
        val release = store.pending ?: return@underLock
        if (!environment.canInstallPackages()) {
            publish(UpdateState.NeedsPermission(release))
            return@underLock
        }
        downloadAndInstall(release)
    }

    /** The Android "allow from this source" screen closed: straight on to the install when the permission arrived. */
    override suspend fun onPermissionScreenClosed() = underLock {
        if (sessionCommitted) return@underLock
        val release = store.pending ?: return@underLock
        if (!environment.canInstallPackages()) {
            // Back to the notice: it stays tappable for the next attempt.
            publish(UpdateState.Available(release))
            return@underLock
        }
        downloadAndInstall(release)
    }

    /**
     * "Not now" on the permission dialog: back to the notice. Acts only in
     * `NeedsPermission` - in any other state a pending release is not
     * waiting for this answer. Not under the lock: the dialog's answer must
     * never wait on a download.
     */
    override fun permissionDeclined() {
        if (mutableState.value !is UpdateState.NeedsPermission) return
        val release = store.pending ?: return
        publish(UpdateState.Available(release))
    }

    /**
     * The status receiver reports a committed session's verdict, tagged
     * with the session the system named ([sessionId], null when unknown).
     * Not under the lock: the receiver runs on the main thread and must
     * never wait on a download.
     *
     * The system may report while [UpdateInstaller.install] is still
     * returning (a validation failure inside `commit()`). Such a status is
     * recorded first and drained by the committing coroutine right after
     * the call, so it is never overwritten by `Installing`.
     */
    fun onInstallResult(outcome: InstallOutcome, sessionId: Int? = null) {
        parkedStatuses.add(InstallStatus(outcome, sessionId))
        if (committing) return
        drainParkedStatuses()
    }

    /** Turns the automatic checks on or off; nothing else changes, the next check is due whenever the throttle allows. */
    override fun setAutoUpdates(enabled: Boolean) {
        store.autoUpdates = enabled
    }

    // ------------------------------------------------------------------ //
    //  The decision table                                                 //
    // ------------------------------------------------------------------ //

    /**
     * The manual check rows. Besides [AppUpdateStore.pending] only
     * [AppUpdateStore.lastError] is written: the button ignores the
     * throttle, so it leaves its bookkeeping alone too - except that a
     * release other than the one the system refused to install clears that
     * memory ([AppUpdateStore.failedTag]); the refused one is offered again,
     * a user may retry on purpose.
     */
    private suspend fun checkNowLocked() {
        publish(UpdateState.Checking)
        when (val result = checker.check()) {
            CheckResult.UpToDate -> {
                store.pending = null
                deleteDownloads(keep = null)
                publish(UpdateState.UpToDate)
            }
            is CheckResult.RateLimited -> manualFailure(RATE_LIMITED)
            is CheckResult.Failed -> manualFailure(shownReason(result.reason))
            is CheckResult.Available -> {
                if (result.release.tag != store.failedTag) store.failedTag = null
                store.pending = result.release
                deleteDownloads(keep = result.release)
                publish(UpdateState.Available(result.release))
            }
        }
    }

    /**
     * A failed manual check shows the failure - unless a release is
     * pending, whose notice must stay reachable; the reason is remembered
     * either way.
     */
    private fun manualFailure(reason: String) {
        store.lastError = reason
        val pending = store.pending
        publish(if (pending != null) UpdateState.Available(pending) else UpdateState.Failed(reason))
    }

    /**
     * What happens to a release an automatic check found: by itself only
     * when the user allowed installs and the app is in the background;
     * otherwise the notice, announced once. Nothing at all while a session
     * is committed - the state stays `Installing` and the release is not
     * announced twice.
     */
    private suspend fun automaticInstallRule(release: AppRelease) {
        if (sessionCommitted) return
        if (!environment.canInstallPackages() || environment.isAppInForeground()) {
            Log.i(TAG, "Update ${release.tag} waits for the user")
            publish(UpdateState.Available(release))
            announce(release)
            return
        }
        downloadAndInstall(release)
    }

    /**
     * Downloads into the release's target file and hands the verified file
     * to the installer. The installer is only ever called with a file the
     * downloader verified; every failure deletes the file.
     */
    private suspend fun downloadAndInstall(release: AppRelease) {
        // A session is already committed: a second one would only conflict
        // with it, and the status receiver finishes the first.
        if (sessionCommitted) return
        publish(UpdateState.Downloading)
        val target = targetFileFor(release)
        val download = withContext(ioDispatcher) { downloader.download(release, target) }
        when (download) {
            // The tag goes on record before the hand-over: a status the
            // system reports during the commit is remembered by it.
            is ApkDownloader.DownloadResult.Verified -> {
                installingTag = release.tag
                install(download)
            }
            is ApkDownloader.DownloadResult.Failed -> {
                withContext(ioDispatcher) { target.delete() }
                Log.w(TAG, "APK download failed: ${download.reason}")
                publish(UpdateState.Failed(downloadReason(download)))
            }
        }
    }

    /**
     * Hands the verified file to the installer. A status that arrived
     * during the call is drained right after it and wins over
     * `Installing`, which is published while the commit still counts as in
     * flight for that reason; a session that fails right away deletes the
     * file.
     */
    private suspend fun install(download: ApkDownloader.DownloadResult.Verified) {
        Log.i(TAG, "APK verified: ${download.bytes} bytes")
        committing = true
        val request = try {
            withContext(ioDispatcher) { installer.install(download.file) }
        } catch (e: Throwable) {
            // Cancelled mid-commit: whatever the system already reported still counts.
            committing = false
            drainParkedStatuses()
            throw e
        }
        if (request is InstallRequest.Submitted) sessionCommitted = true
        when (request) {
            InstallRequest.Submitted -> {
                // Published while the commit still counts as in flight: the receiver
                // applies a status on its own only once it sees `committing` cleared,
                // which is after this - so no verdict of the system is overwritten.
                publish(UpdateState.Installing)
                committing = false
                drainParkedStatuses()
            }
            is InstallRequest.Failed -> {
                committing = false
                val refused = installingTag // read first: the drain below may settle an earlier session
                drainParkedStatuses() // a late report of an earlier session goes first
                withContext(ioDispatcher) { download.file.delete() }
                Log.w(TAG, "Install session failed: ${request.reason}")
                // Refused for good, like a terminal status: remembered by the
                // release this request was for, so no permitted device
                // downloads the same APK every twelve hours; the manual
                // paths still offer it.
                store.failedTag = refused
                store.pending = null
                store.lastError = request.reason
                installingTag = null
                publish(UpdateState.Failed(request.reason))
            }
        }
        afterCommit()
    }

    /**
     * Applies every parked status in arrival order. `poll` hands each
     * status to exactly one caller, so the receiver and the committing
     * coroutine can race here without applying anything twice or losing
     * anything.
     */
    private fun drainParkedStatuses() {
        while (true) {
            val status = parkedStatuses.poll() ?: return
            applyInstallStatus(status)
        }
    }

    /**
     * Applies one status and returns false when it was ignored. A status
     * whose session is known and is not the committed one belongs to a
     * session this controller gave up - applying it would abandon the live
     * session and show a failure that is not its own.
     */
    private fun applyInstallStatus(status: InstallStatus): Boolean {
        val committedId = installer.committedSessionId()
        if (status.sessionId != null && committedId != null && status.sessionId != committedId) {
            Log.i(TAG, "Install status of a given-up session ignored")
            return false
        }
        when (val outcome = status.outcome) {
            InstallOutcome.Installed -> {
                Log.i(TAG, "Update installed")
                deleteDownloadsBlocking(keep = null)
                store.pending = null
                store.lastError = null
                store.failedTag = null
                sessionCommitted = false
                installingTag = null
                installer.abandon()
                publish(UpdateState.Idle)
            }
            InstallOutcome.AwaitingUserConfirmation -> {
                // Not terminal: the session stays live and is not given up - also when
                // this process did not commit it and the installer knows no id (the
                // committing process died before the status arrived). The user's answer,
                // a terminal status, or a restart clears the flag.
                sessionCommitted = true
                publish(UpdateState.Installing)
            }
            is InstallOutcome.Failed -> {
                Log.w(TAG, "Update install failed: ${outcome.reason}")
                deleteDownloadsBlocking(keep = null)
                // Remembered by tag - the release the session was installing,
                // the pending one only when this process committed none - so
                // the automatic path skips it from now on while the manual
                // paths still offer it.
                store.failedTag = installingTag ?: store.pending?.tag
                store.pending = null
                store.lastError = outcome.reason
                sessionCommitted = false
                installingTag = null
                installer.abandon()
                publish(UpdateState.Failed(outcome.reason))
            }
        }
        return true
    }

    /** [onAnnounced], with a failure that must not break the pass. */
    private suspend fun announce(release: AppRelease) {
        try {
            onAnnounced(release)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Update announcement failed: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Runs one trigger under the single lock, so two triggers never
     * download twice; a cancellation repairs a transient state - neither
     * `Checking` nor `Downloading` is left on screen - but never overwrites
     * a verdict the system delivered during the cancelled pass (the commit
     * drains it before the cancellation propagates). A commit that completed
     * just before the cancellation still counts.
     */
    private suspend fun underLock(trigger: suspend () -> Unit) = mutex.withLock {
        try {
            trigger()
        } catch (e: CancellationException) {
            sessionCommitted = installer.committedSessionId() != null
            val current = mutableState.value
            val transient = current is UpdateState.Checking || current is UpdateState.Downloading
            if (transient) publish(restingState())
            throw e
        }
    }

    // ------------------------------------------------------------------ //
    //  State, reasons, files                                             //
    // ------------------------------------------------------------------ //

    /** Publishes [state]; while a session is committed nothing but `Installing` is published. */
    private fun publish(state: UpdateState) {
        mutableState.value = if (sessionCommitted && state != UpdateState.Installing) UpdateState.Installing else state
    }

    /**
     * The state at construction. A self-update kills the process, so the
     * `Installed` status may never be processed and the new version would
     * start with a pending release equal to itself: such a release is
     * dropped, with its file, so the new version starts idle.
     */
    private fun initialState(): UpdateState {
        val pending = store.pending ?: return UpdateState.Idle
        val running = AppVersion.parse(currentVersionName()) ?: return UpdateState.Available(pending)
        if (pending.version > running) return UpdateState.Available(pending)
        Log.i(TAG, "Pending update ${pending.tag} dropped: not newer than the running version")
        store.pending = null
        targetFileFor(pending).delete()
        return UpdateState.Idle
    }

    /** The state of a controller with nothing running: the committed session's `Installing`, else the pending release, else [UpdateState.Idle]. */
    private fun restingState(): UpdateState = when {
        sessionCommitted -> UpdateState.Installing
        else -> store.pending?.let { UpdateState.Available(it) } ?: UpdateState.Idle
    }

    /**
     * What a [CheckResult.Failed] reason may show as: the failure's constant
     * name, or the server's code for an HTTP failure. The detail of a
     * transport failure is the exception's message, which must never reach a
     * state, a log or the store (R7).
     */
    private fun shownReason(reason: String): String {
        val name = reason.substringBefore(REASON_SEPARATOR)
        val detail = reason.substringAfter(REASON_SEPARATOR, "")
        return if (name == FeedFailure.HTTP.name && HTTP_CODE.matches(detail)) detail else name
    }

    /** The download failure's constant name; an HTTP failure shows the server's code. */
    private fun downloadReason(result: ApkDownloader.DownloadResult.Failed): String =
        if (result.reason == ApkDownloader.DownloadFailure.HTTP) result.detail else result.reason.name

    /** The download target of [release]: inside [updatesDir], whatever its tag looks like. */
    private fun targetFileFor(release: AppRelease): File = File(updatesDir, fileNameFor(release.tag))

    /**
     * `<sanitised tag>.apk`: every character outside letters, digits, dot,
     * underscore and hyphen becomes `_`, so a tag can never address a file
     * outside [updatesDir].
     */
    private fun fileNameFor(tag: String): String = UNSAFE_CHARACTERS.replace(tag, "_") + APK_SUFFIX

    private suspend fun deleteDownloads(keep: AppRelease?) =
        withContext(ioDispatcher) { deleteDownloadsBlocking(keep) }

    /**
     * Deletes every `*.apk` and `*.tmp` in [updatesDir] except the file
     * that belongs to [keep] - when a release becomes pending, every other
     * download goes; when nothing is pending, all of them go.
     */
    private fun deleteDownloadsBlocking(keep: AppRelease?) {
        val kept = keep?.let(::targetFileFor)
        updatesDir.listFiles()?.forEach { file ->
            val isDownload = file.name.endsWith(APK_SUFFIX) || file.name.endsWith(TEMP_SUFFIX)
            if (file.isFile && isDownload && file != kept) file.delete()
        }
    }

    /** One status as the receiver read it: the outcome and the session the system named. */
    private class InstallStatus(val outcome: InstallOutcome, val sessionId: Int?)

    private companion object {
        private const val TAG = "AppUpdateController"
        private const val RATE_LIMITED = "RATE_LIMITED"
        private const val APK_SUFFIX = ".apk"
        private const val TEMP_SUFFIX = ".tmp"
        private const val REASON_SEPARATOR = ": "
        private val HTTP_CODE = Regex("HTTP [0-9]{3}")
        private val UNSAFE_CHARACTERS = Regex("[^A-Za-z0-9._-]")
    }
}
