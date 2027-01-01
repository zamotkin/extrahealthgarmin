package com.zamotkin.extrahealthgarmin.update

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.zamotkin.extrahealthgarmin.MainActivity
import com.zamotkin.extrahealthgarmin.R

/**
 * When the updater posts its one notification (epic "Self-update from
 * GitHub Releases", R6): only for a release that waits for the user
 * ([UpdateState.Available]), only while automatic updates are on, and only
 * for a tag that was not announced yet. Two automatic checks finding the
 * same release therefore mean one notification; a newer release is
 * announced again. Pure, so the rule is pinned on the plain JVM.
 *
 * [lastNotifiedTag] is the tag [UpdateNotifier] remembered last; null when
 * nothing was announced yet.
 */
object UpdateNoticePolicy {

    /** The release to announce now, or null when this state is not to be notified. */
    fun shouldNotify(state: UpdateState, autoUpdates: Boolean, lastNotifiedTag: String?): AppRelease? {
        if (!autoUpdates) return null
        val release = (state as? UpdateState.Available)?.release ?: return null
        return release.takeIf { it.tag != lastNotifiedTag }
    }
}

/**
 * Posts the "update available" notification - what the controller's
 * `onAnnounced` hook runs after an automatic check leaves a release the app
 * cannot install by itself. Never asks for `POST_NOTIFICATIONS` (the
 * updater's rule): without it, on API 33 and above, the release is
 * announced silently - the tag still counts as announced and the Home line
 * still shows it, so the next check of the same release posts nothing.
 * One notification on its own low-importance channel, under a fixed id, so
 * a newer release replaces it instead of stacking. Never throws (ADR-09);
 * logs carry the version tag and class names only (R7).
 */
class UpdateNotifier(private val context: Context) {

    /** Announces [release] when [UpdateNoticePolicy] names it; a no-op otherwise. */
    fun announce(release: AppRelease) {
        try {
            val updates = UpdateWiring.controller(context)
            // The controller publishes Available(release) right before the hook runs and
            // only with automatic updates on; the policy reads both back so the rule is
            // the one place, not a copy of the controller's.
            if (UpdateNoticePolicy.shouldNotify(updates.state.value, updates.autoUpdates, announcedTag()) != release) return
            // Remembered before anything is posted: a release that could not be
            // announced still counts as announced (R6) - the next check of the same
            // release posts nothing, the Home line shows it regardless.
            rememberAnnounced(release)
            post(release)
        } catch (e: Exception) {
            Log.w(TAG, "Update announcement failed: ${e.javaClass.simpleName}")
        }
    }

    private fun post(release: AppRelease) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            // Checked, never requested: the updater does not ask for notifications.
            Log.i(TAG, "Update ${release.tag} announced without a notification")
            return
        }
        val manager = NotificationManagerCompat.from(context)
        ensureChannel()
        val tap = PendingIntent.getActivity(
            context,
            TAP_REQUEST_CODE,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(context.getString(R.string.update_notification_title, release.tag))
            .setContentText(context.getString(R.string.update_notification_text))
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }

    private fun ensureChannel() {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.update_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
        )
    }

    /** The tag announced last, or null when none. */
    private fun announcedTag(): String? =
        preferences().getString(KEY_ANNOUNCED_TAG, null)?.takeIf { it.isNotEmpty() }

    /** Remembers [release] as announced - also when no notification could be posted. */
    private fun rememberAnnounced(release: AppRelease) {
        preferences().edit { putString(KEY_ANNOUNCED_TAG, release.tag) }
    }

    private fun preferences(): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    private companion object {
        private const val TAG = "UpdateNotifier"

        const val CHANNEL_ID = "updates"

        /** The updater's own preferences file - the one [SharedPreferencesUpdateStore] keeps the rest in. */
        const val PREFERENCES_NAME = "app-update"

        const val KEY_ANNOUNCED_TAG = "announcedTag"

        /** Fixed, so a newer release replaces the notice rather than stacking under it. */
        const val NOTIFICATION_ID = 101

        /** The tap PendingIntent's request code; FLAG_UPDATE_CURRENT reuses it across releases. */
        const val TAP_REQUEST_CODE = 101
    }
}
