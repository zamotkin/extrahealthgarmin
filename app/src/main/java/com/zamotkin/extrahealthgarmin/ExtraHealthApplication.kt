package com.zamotkin.extrahealthgarmin

import android.app.Application
import com.zamotkin.extrahealthgarmin.devices.presence.PresenceWatchRearm

class ExtraHealthApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        // Epic tefal2garmin-w48, RB5: re-arm the presence watch at app start.
        // Never throws, and only SCHEDULES the chain (task w48.6, fix 4):
        // the store read, the feature and permission checks and the binder
        // calls all run on the background dispatcher, so onCreate returns at
        // once whatever the watch does - a failure inside the chain costs
        // the watch until the next trigger, a throw here would cost the app.
        PresenceWatchRearm.rearm(this)
    }
}
