package com.zamotkin.extrahealthgarmin.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log

/**
 * Maps the status the `PackageInstaller` reports through the status
 * PendingIntent onto the one [InstallOutcome] it means. Pure: the constants
 * are compile-time inlined, so the mapping is tested on the plain JVM.
 */
object UpdateStatusMapper {

    const val UNKNOWN_STATUS = "unknown status"

    /** `PackageInstaller.EXTRA_STATUS` as an [InstallOutcome]; every `STATUS_FAILURE*` keeps its constant name as the reason. */
    fun outcomeOf(status: Int): InstallOutcome = when (status) {
        PackageInstaller.STATUS_SUCCESS -> InstallOutcome.Installed
        PackageInstaller.STATUS_PENDING_USER_ACTION -> InstallOutcome.AwaitingUserConfirmation
        PackageInstaller.STATUS_FAILURE -> InstallOutcome.Failed("STATUS_FAILURE")
        PackageInstaller.STATUS_FAILURE_ABORTED -> InstallOutcome.Failed("STATUS_FAILURE_ABORTED")
        PackageInstaller.STATUS_FAILURE_BLOCKED -> InstallOutcome.Failed("STATUS_FAILURE_BLOCKED")
        PackageInstaller.STATUS_FAILURE_INVALID -> InstallOutcome.Failed("STATUS_FAILURE_INVALID")
        PackageInstaller.STATUS_FAILURE_CONFLICT -> InstallOutcome.Failed("STATUS_FAILURE_CONFLICT")
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> InstallOutcome.Failed("STATUS_FAILURE_INCOMPATIBLE")
        PackageInstaller.STATUS_FAILURE_STORAGE -> InstallOutcome.Failed("STATUS_FAILURE_STORAGE")
        PackageInstaller.STATUS_FAILURE_TIMEOUT -> InstallOutcome.Failed("STATUS_FAILURE_TIMEOUT")
        else -> InstallOutcome.Failed(UNKNOWN_STATUS)
    }
}

/**
 * Receives the verdict of the install session [PackageInstallerUpdateInstaller]
 * committed: the status PendingIntent aims explicitly at this class with
 * [ACTION_UPDATE_STATUS]. The verdict travels to the controller together
 * with the session the system named (`EXTRA_SESSION_ID`), so a status of a
 * session that was given up is ignored instead of abandoning the live one.
 * The controller owns the session from there: it gives it up on every
 * terminal verdict it applies and leaves it alone while the system is
 * still asking the user. Never throws: a status that cannot be handled is
 * logged by class name and dropped.
 */
class UpdateStatusReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        // An off build (R8) has no updater: the manifest strip already
        // removes this receiver there, and this guard makes it dead on its
        // own as well - before it touches the controller.
        if (!shouldHandle(intent.action, UpdateWiring.isEnabled())) return
        try {
            handle(context, intent)
        } catch (e: Exception) {
            Log.w(TAG, "Install status could not be handled: ${e.javaClass.simpleName}")
        }
    }

    private fun handle(context: Context, intent: Intent) {
        val outcome = UpdateStatusMapper.outcomeOf(intent.getIntExtra(PackageInstaller.EXTRA_STATUS, STATUS_UNREADABLE))
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, SESSION_ID_UNREADABLE)
            .takeIf { it != SESSION_ID_UNREADABLE }
        Log.i(TAG, "Install status: ${outcome.javaClass.simpleName}")
        if (outcome is InstallOutcome.AwaitingUserConfirmation) startConfirmation(context, intent)

        UpdateWiring.controller(context).onInstallResult(outcome, sessionId)
    }

    /**
     * Android 8-11 (and Android 12+ without the update permission) report
     * `STATUS_PENDING_USER_ACTION` with the confirmation screen in
     * `Intent.EXTRA_INTENT`: the system's dialog always appears there and is
     * expected (R4).
     */
    private fun startConfirmation(context: Context, intent: Intent) {
        val confirmation = confirmationIntent(intent) ?: return
        try {
            context.startActivity(confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Log.w(TAG, "Install confirmation could not be opened: ${e.javaClass.simpleName}")
        }
    }

    private fun confirmationIntent(intent: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION") // the typed overload exists from API 33 only
            intent.getParcelableExtra(Intent.EXTRA_INTENT)
        }

    companion object {
        const val ACTION_UPDATE_STATUS = "com.zamotkin.extrahealthgarmin.update.STATUS"

        /**
         * Whether a broadcast is the install status of a build that carries
         * the updater: the right action AND the distribution switch on.
         * Pure, so the switch guard is pinned on the plain JVM.
         */
        fun shouldHandle(action: String?, selfUpdateEnabled: Boolean): Boolean =
            selfUpdateEnabled && action == ACTION_UPDATE_STATUS

        private const val TAG = "UpdateStatusReceiver"

        /** `getIntExtra`'s answer when the system sent no status at all. */
        private const val STATUS_UNREADABLE = Int.MIN_VALUE

        /** The same for a status that named no session. */
        private const val SESSION_ID_UNREADABLE = Int.MIN_VALUE
    }
}
