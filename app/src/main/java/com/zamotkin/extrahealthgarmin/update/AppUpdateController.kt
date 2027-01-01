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
 * Never throws to the caller; a [CancellationException] propagates (R7),
 * with the state put back to rest first. Logs carry version tags, HTTP
 * codes, byte counts and constant or class names only.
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
    private val onAnnounced: suspend (AppRelease) -> Unit = {}
) {

    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(restingState())

    /** The current state; starts from the persisted pending release. */
    val state: StateFlow<UpdateState> = mutableState.asStateFlow()

    /** The automatic-updates switch (R6); on when never set. */
    val autoUpdates: Boolean get() = store.autoUpdates

    // ------------------------------------------------------------------ //
    //  Triggers                                                           //
    // ------------------------------------------------------------------ //

    /** App open and background pass: throttled, and silent unless it installs by itself. */
    suspend fun checkAutomatically() = underLock {
        if (!store.autoUpdates) return@underLock
        val now = clock()
        if (!UpdateThrottle.isDue(store.lastCheckEpochMs, now, store.notBeforeEpochMs)) return@underLock

        mutableState.value = UpdateState.Checking
        val result = checker.check()
        store.lastCheckEpochMs = now
        when (result) {
            CheckResult.UpToDate -> {
                store.pending = null
                deleteDownloads(keep = null)
                mutableState.value = UpdateState.Idle
            }
            // Silent rows: nothing shows, but a release found earlier keeps its
            // notice instead of vanishing behind a transient feed problem.
            is CheckResult.RateLimited -> {
                store.notBeforeEpochMs = result.retryAtEpochMs
                Log.i(TAG, "Update feed rate-limited")
                mutableState.value = restingState()
            }
            is CheckResult.Failed -> {
                val reason = shownReason(result.reason)
                store.lastError = reason
                Log.w(TAG, "Automatic update check failed: $reason")
                mutableState.value = restingState()
            }
            is CheckResult.Available -> {
                store.pending = result.release
                store.lastError = null
                deleteDownloads(keep = result.release)
                automaticInstallRule(result.release)
            }
        }
    }

    /** The "Check now" button: ignores the throttle, shows every outcome, never installs without a tap. */
    suspend fun checkNow() = underLock { checkNowLocked() }

    /** The notice was tapped: asks for the permission once, then installs. */
    suspend fun userTappedUpdate() = underLock {
        // No release known yet: the tap is a manual check that goes straight on
        // when it finds one (a check that finds nothing leaves no pending release).
        if (store.pending == null) checkNowLocked()
        val release = store.pending ?: return@underLock
        if (!environment.canInstallPackages()) {
            mutableState.value = UpdateState.NeedsPermission(release)
            return@underLock
        }
        downloadAndInstall(release)
    }

    /** The Android "allow from this source" screen closed: straight on to the install when the permission arrived. */
    suspend fun onPermissionScreenClosed() = underLock {
        val release = store.pending ?: return@underLock
        if (!environment.canInstallPackages()) {
            // Back to the notice: it stays tappable for the next attempt.
            mutableState.value = UpdateState.Available(release)
            return@underLock
        }
        downloadAndInstall(release)
    }

    /**
     * "Not now" on the permission dialog: back to the notice. Does nothing
     * when no release is pending. Not under the lock - the dialog's answer
     * must never wait on a download; the store and the state flow are
     * thread-safe on their own.
     */
    fun permissionDeclined() {
        val release = store.pending ?: return
        mutableState.value = UpdateState.Available(release)
    }

    /**
     * The status receiver reports a committed session's verdict. Not under
     * the lock: the receiver runs on the main thread and must never wait on
     * a pass that is downloading.
     */
    fun onInstallResult(outcome: InstallOutcome) {
        when (outcome) {
            InstallOutcome.Installed -> {
                Log.i(TAG, "Update installed")
                deleteDownloadsBlocking(keep = null)
                store.pending = null
                store.lastError = null
                installer.abandon()
                mutableState.value = UpdateState.Idle
            }
            InstallOutcome.AwaitingUserConfirmation ->
                mutableState.value = UpdateState.Installing
            is InstallOutcome.Failed -> {
                Log.w(TAG, "Update install failed: ${outcome.reason}")
                deleteDownloadsBlocking(keep = null)
                store.lastError = outcome.reason
                installer.abandon()
                mutableState.value = UpdateState.Failed(outcome.reason)
            }
        }
    }

    /** Turns the automatic checks on or off; nothing else changes, the next check is due whenever the throttle allows. */
    fun setAutoUpdates(enabled: Boolean) {
        store.autoUpdates = enabled
    }

    // ------------------------------------------------------------------ //
    //  The decision table                                                 //
    // ------------------------------------------------------------------ //

    /**
     * The manual check rows. Only [AppUpdateStore.pending] is written: the
     * button ignores the throttle, so it leaves its bookkeeping alone too,
     * and every problem shows in the state instead of the store.
     */
    private suspend fun checkNowLocked() {
        mutableState.value = UpdateState.Checking
        when (val result = checker.check()) {
            CheckResult.UpToDate -> {
                store.pending = null
                deleteDownloads(keep = null)
                mutableState.value = UpdateState.UpToDate
            }
            is CheckResult.RateLimited ->
                mutableState.value = UpdateState.Failed(RATE_LIMITED)
            is CheckResult.Failed ->
                mutableState.value = UpdateState.Failed(shownReason(result.reason))
            is CheckResult.Available -> {
                store.pending = result.release
                deleteDownloads(keep = result.release)
                mutableState.value = UpdateState.Available(result.release)
            }
        }
    }

    /**
     * What happens to a release an automatic check found: by itself only
     * when the user allowed installs and the app is in the background;
     * otherwise the notice, announced once.
     */
    private suspend fun automaticInstallRule(release: AppRelease) {
        if (!environment.canInstallPackages() || environment.isAppInForeground()) {
            Log.i(TAG, "Update ${release.tag} waits for the user")
            mutableState.value = UpdateState.Available(release)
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
        // A session is already committed: a second one would only conflict with
        // it, and the status receiver finishes the first.
        if (mutableState.value is UpdateState.Installing) return
        mutableState.value = UpdateState.Downloading
        val target = targetFileFor(release)
        val download = withContext(ioDispatcher) { downloader.download(release, target) }
        when (download) {
            is ApkDownloader.DownloadResult.Verified -> install(download)
            is ApkDownloader.DownloadResult.Failed -> {
                withContext(ioDispatcher) { target.delete() }
                Log.w(TAG, "APK download failed: ${download.reason}")
                mutableState.value = UpdateState.Failed(downloadReason(download))
            }
        }
    }

    /** Hands the verified file to the installer; a session that fails right away deletes the file. */
    private suspend fun install(download: ApkDownloader.DownloadResult.Verified) {
        Log.i(TAG, "APK verified: ${download.bytes} bytes")
        val request = withContext(ioDispatcher) { installer.install(download.file) }
        when (request) {
            InstallRequest.Submitted -> mutableState.value = UpdateState.Installing
            is InstallRequest.Failed -> {
                withContext(ioDispatcher) { download.file.delete() }
                Log.w(TAG, "Install session failed: ${request.reason}")
                mutableState.value = UpdateState.Failed(request.reason)
            }
        }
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
     * download twice; a cancellation puts the state back to rest before it
     * propagates, so neither `Checking` nor `Downloading` is left on screen.
     */
    private suspend fun underLock(trigger: suspend () -> Unit) = mutex.withLock {
        try {
            trigger()
        } catch (e: CancellationException) {
            mutableState.value = restingState()
            throw e
        }
    }

    // ------------------------------------------------------------------ //
    //  Reasons, files                                                     //
    // ------------------------------------------------------------------ //

    /** The state of a controller with nothing running: the pending release, else [UpdateState.Idle]. */
    private fun restingState(): UpdateState =
        store.pending?.let { UpdateState.Available(it) } ?: UpdateState.Idle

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
