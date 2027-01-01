package com.zamotkin.extrahealthgarmin.devices.presence

import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSource

/**
 * Which stored sources a device-presence watch applies to (epic
 * tefal2garmin-w48, task w48.1). Pure decision logic, no Android types:
 * the companion adapter (the next task of the epic) feeds it the stored
 * rows plus the availability verdict and registers one system-side
 * observation per returned row.
 *
 * A row is watched exactly when it is a BLE source (the row carries a BLE
 * address - the Health Connect singleton never does, whatever its flags
 * say), its [ConnectedSource.autoSync] is on (a watched source rides the
 * existing background read-and-upload pass; a source the user opted out
 * of uploading is never woken for), and its
 * [ConnectedSource.watchPresence] is on (the per-source opt-in from the
 * source-detail screen, arriving with task w48.3 - until then every row
 * keeps the stored default, false). An unavailable system watches
 * nothing: [PresenceWatchAvailability.isSupported] false short-circuits
 * the whole feature, so a row flagged before the feature became
 * unavailable simply sleeps.
 */
object PresenceWatchPolicy {

    /**
     * The rows a presence watch applies to, in input order. Empty when
     * [available] is false, whatever the rows carry.
     */
    fun watched(
        sources: List<ConnectedSource>,
        available: Boolean,
    ): List<ConnectedSource> {
        if (!available) return emptyList()
        return sources.filter { source ->
            source.address != null && source.autoSync && source.watchPresence
        }
    }
}
