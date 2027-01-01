package com.zamotkin.extrahealthgarmin.devices.presence

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * The boot/update leg of the presence watch re-arm (epic tefal2garmin-w48,
 * task w48.2, RB5): runs [PresenceWatchRearm.rearm] for
 * [Intent.ACTION_BOOT_COMPLETED] (Android 12 loses profile-less presence
 * observations across a reboot - see PresenceWatchRearm's KDoc for the AOSP
 * evidence) and [Intent.ACTION_MY_PACKAGE_REPLACED] (the app does not start
 * by itself after an update). Deliberately manifest-declared and NOT
 * exported: both actions are protected system broadcasts only the system
 * may send, and the system delivers them to unexported receivers.
 *
 * Manifest-declared with RECEIVE_BOOT_COMPLETED (a normal, install-time
 * permission) - the one manifest addition the reboot evidence demanded.
 */
class PresenceWatchRearmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (!handlesAction(intent.action)) return
        PresenceWatchRearm.rearm(context)
    }

    companion object {

        /** Exactly the two re-arm intents; nothing else wakes the app. */
        internal fun handlesAction(action: String?): Boolean =
            action == Intent.ACTION_BOOT_COMPLETED ||
                action == Intent.ACTION_MY_PACKAGE_REPLACED
    }
}
