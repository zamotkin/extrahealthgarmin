package com.zamotkin.extrahealthgarmin.update

import java.io.File

/**
 * Outcome of one [UpdateInstaller.install]. Only [Submitted] means the
 * session was committed - the final result then arrives asynchronously
 * through [AppUpdateController.onInstallResult].
 */
sealed class InstallRequest {

    /** The session is committed; the outcome arrives through [AppUpdateController.onInstallResult]. */
    object Submitted : InstallRequest()

    /** The session could not be committed; [reason] is an exception's class name. */
    data class Failed(val reason: String) : InstallRequest()
}

/**
 * The final verdict of a committed session, as the status receiver reads
 * it from `PackageInstaller.EXTRA_STATUS` and hands it to
 * [AppUpdateController.onInstallResult].
 */
sealed class InstallOutcome {

    /** The system installed the update; the app is about to be replaced. */
    object Installed : InstallOutcome()

    /** Android will ask the user; the system's confirmation screen is being shown. */
    object AwaitingUserConfirmation : InstallOutcome()

    /** The system refused or could not install; [reason] is a `STATUS_FAILURE*` constant name. */
    data class Failed(val reason: String) : InstallOutcome()
}

/**
 * The installer seam of the self-update (epic "Self-update from GitHub
 * Releases", R4): one `PackageInstaller` session per verified APK.
 * [PackageInstallerUpdateInstaller] is the production implementation.
 *
 * The only caller is [AppUpdateController], and it only ever passes a file
 * that [ApkDownloader] verified (R3).
 */
interface UpdateInstaller {

    /**
     * Opens a session, writes [apk] into it and commits it. Must not throw
     * to the caller: every failure is [InstallRequest.Failed] with a reason
     * made of the exception's class name only.
     */
    fun install(apk: File): InstallRequest

    /** Gives up the open session, if any. Safe to call at any time. */
    fun abandon()

    /**
     * The id of the session that is committed and not yet given up, as
     * [UpdateStatusReceiver] reads it back from `EXTRA_SESSION_ID`; null
     * when there is none or the installer does not know it. The controller
     * ignores a status whose known id is a different one.
     */
    fun committedSessionId(): Int?
}
