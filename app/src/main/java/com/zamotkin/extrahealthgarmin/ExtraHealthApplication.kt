package com.zamotkin.extrahealthgarmin

import android.app.Application
import com.zamotkin.extrahealthgarmin.devices.presence.PresenceWatchRearm

class ExtraHealthApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        // Epic tefal2garmin-w48, RB5: re-arm the presence watch at app start.
        // Never throws - PresenceWatchRearm.rearm wraps the whole chain in a
        // try/catch (a failure costs the watch until the next trigger, a
        // throw here would cost the app).
        PresenceWatchRearm.rearm(this)
    }
}
