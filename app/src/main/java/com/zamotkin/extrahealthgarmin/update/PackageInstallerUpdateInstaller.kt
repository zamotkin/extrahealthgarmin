package com.zamotkin.extrahealthgarmin.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import java.io.File

/**
 * The production [UpdateInstaller] over `PackageInstaller` (epic
 * "Self-update from GitHub Releases", R4): one full-install session per
 * APK, requesting no user action. On Android 12+ the system installs
 * without a dialog when the app holds `UPDATE_PACKAGES_WITHOUT_USER_ACTION`
 * and the user allowed it to install packages, and reports through the
 * status PendingIntent; on Android 8-11 the system confirmation always
 * appears and is expected.
 *
 * The status PendingIntent aims explicitly at [UpdateStatusReceiver] and
 * is mutable on Android 12+, because the system fills in the status
 * extras. Never throws to the caller; a reason is the exception's simple
 * class name only - never its message, which may carry paths or package
 * details (R7).
 */
class PackageInstallerUpdateInstaller(context: Context) : UpdateInstaller {

    private val appContext: Context = context.applicationContext
    private val lock = Any()

    /** The session being written; guarded by [lock]. */
    private var sessionId: Int? = null

    /**
     * The session that was committed and not yet given up. Written under
     * [lock] once `commit()` returned, read without it from the receiver's
     * thread, which must never wait on a session being written.
     */
    @Volatile
    private var committedSessionId: Int? = null

    override fun install(apk: File): InstallRequest = synchronized(lock) {
        abandonLocked() // a session left over from an earlier attempt never stacks under a new one
        val installer = appContext.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            .apply {
                setAppPackageName(appContext.packageName)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
            }

        val id = try {
            installer.createSession(params)
        } catch (e: Exception) {
            return failure(e)
        }
        sessionId = id
        try {
            installer.openSession(id).use { session ->
                session.openWrite(apk.name, 0, apk.length()).use { output ->
                    apk.inputStream().use { input -> input.copyTo(output) }
                    session.fsync(output)
                }
                session.commit(statusSender())
            }
        } catch (e: Exception) {
            abandonLocked()
            return failure(e)
        }
        // The system may already have reported on the session during commit();
        // the controller drains that report only after this call returned.
        sessionId = null
        committedSessionId = id
        Log.i(TAG, "Install session committed")
        InstallRequest.Submitted
    }

    override fun abandon() = synchronized(lock) { abandonLocked() }

    override fun committedSessionId(): Int? = committedSessionId

    private fun abandonLocked() {
        val open = sessionId
        val committed = committedSessionId
        sessionId = null
        committedSessionId = null
        for (id in listOfNotNull(open, committed).distinct()) {
            try {
                appContext.packageManager.packageInstaller.abandonSession(id)
            } catch (e: Exception) {
                // A finished session is gone by itself; nothing to give up.
                Log.i(TAG, "Install session already gone: ${e.javaClass.simpleName}")
            }
        }
    }

    private fun failure(e: Exception): InstallRequest {
        val reason = e.javaClass.simpleName
        Log.w(TAG, "Install session failed: $reason")
        return InstallRequest.Failed(reason)
    }

    /** Explicit, and mutable from Android 12 so the system can fill in the status extras. */
    private fun statusSender(): IntentSender {
        val intent = Intent(appContext, UpdateStatusReceiver::class.java)
            .setAction(UpdateStatusReceiver.ACTION_UPDATE_STATUS)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(appContext, STATUS_REQUEST_CODE, intent, flags).intentSender
    }

    private companion object {
        private const val TAG = "PackageInstallerUpdateInstaller"

        /** Identifies the status PendingIntent across sessions; FLAG_UPDATE_CURRENT reuses it. */
        private const val STATUS_REQUEST_CODE = 1001
    }
}
