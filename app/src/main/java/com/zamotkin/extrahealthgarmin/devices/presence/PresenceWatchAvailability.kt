package com.zamotkin.extrahealthgarmin.devices.presence

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Whether THIS device can observe companion-device presence at all (epic
 * tefal2garmin-w48, task w48.1). Three gates, all required:
 *  - Android 12 (API 31) or newer - below it the companion presence APIs
 *    do not exist and the app keeps today's behaviour untouched;
 *  - the system feature [PackageManager.FEATURE_COMPANION_DEVICE_SETUP] -
 *    the watch ships on phones only, not on tablets or form factors
 *    without the companion-device stack;
 *  - [Manifest.permission.REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE]
 *    granted at runtime - a normal (install-time) permission while the
 *    manifest declares it, so the check is what makes the feature
 *    self-limiting on system versions that do not hand it out.
 *
 * Kept behind this small seam (an object with one function, callable as a
 * `() -> Boolean`) so [PresenceWatchPolicy] stays Context-free and the
 * ViewModels and the companion adapter can take a plain lambda instead of
 * a Context.
 */
object PresenceWatchAvailability {

    /** True when the system can be asked to watch a companion device. */
    fun isSupported(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            context.packageManager.hasSystemFeature(
                PackageManager.FEATURE_COMPANION_DEVICE_SETUP
            ) &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE
            ) == PackageManager.PERMISSION_GRANTED
}
