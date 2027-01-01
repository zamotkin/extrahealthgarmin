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
 * The re-arm runs off the main thread (task w48.6, fix 4), so onReceive
 * takes the receiver's [goAsync] window - the process stays alive for the
 * seconds the chain needs - and finishes that pending result exactly once
 * when the work reports completion, on success and on failure alike
 * ([PresenceWatchRearm.rearm] fires its onFinished from a finally; even a
 * chain that cannot start at all reports completion, so the pending result
 * is never left dangling).
 *
 * Manifest-declared with RECEIVE_BOOT_COMPLETED (a normal, install-time
 * permission) - the one manifest addition the reboot evidence demanded.
 */
class PresenceWatchRearmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        dispatch(context, intent.action)
    }

    /**
     * The re-arm dispatch, split out of onReceive for the JVM tests: the
     * stubbed Intent forgets the action it was constructed with
     * (returnDefaultValues), so the tests drive this with the action
     * string directly.
     */
    internal fun dispatch(context: Context, action: String?) {
        if (!handlesAction(action)) return
        // goAsync() must be called before onReceive returns - it is, right
        // here; the finisher it yields closes the window when rearm is done.
        val finish = acquirePendingFinisher(this) ?: return
        PresenceWatchRearm.rearm(context, onFinished = finish)
    }

    companion object {

        /**
         * The pending-result seam: production asks the receiver for its
         * goAsync() window and finishes it on completion; the JVM tests
         * swap this for a plain counter (the stubbed goAsync() answers
         * null, and PendingResult cannot be stood up on the plain JVM).
         */
        internal var acquirePendingFinisher: (BroadcastReceiver) -> (() -> Unit)? = { receiver ->
            val pending = receiver.goAsync()
            val finisher: () -> Unit = { pending.finish() }
            finisher
        }

        /** Exactly the two re-arm intents; nothing else wakes the app. */
        internal fun handlesAction(action: String?): Boolean =
            action == Intent.ACTION_BOOT_COMPLETED ||
                action == Intent.ACTION_MY_PACKAGE_REPLACED
    }
}
