package com.zamotkin.extrahealthgarmin.update

import kotlinx.coroutines.flow.StateFlow

/**
 * What the interface may call on the updater (task
 * tefal2garmin-self-update-1zq.3, epic "Self-update from GitHub Releases",
 * R6): the published state, the automatic-updates switch, the two values
 * the About diagnostics show, and the manual triggers - "Check now", the
 * notice's tap, the return from Android's install-permission screen and
 * the permission dialog's "Not now".
 *
 * The automatic check is deliberately not here: it is the background pass's
 * trigger (`SyncWorker`), never the interface's. [AppUpdateController] is
 * the only implementation; the interface reaches it through
 * [UpdateWiring.updates], which answers null in a build without the updater
 * (R8) - no screen shows any updater UI then.
 *
 * Every call is safe to make from the interface: none throws, and a
 * cancellation of the calling coroutine propagates (R7, ADR-09).
 */
interface AppUpdates {

    /** What the updater is doing right now; starts from the persisted pending release. */
    val state: StateFlow<UpdateState>

    /** The automatic-updates switch (R6); on when never set. */
    val autoUpdates: Boolean

    /** When the last automatic check ran; null when never. */
    val lastCheckEpochMs: Long?

    /** Why the last pass failed - a constant name or an HTTP code (R7); null when none. */
    val lastError: String?

    /** The "Check for updates" button: ignores the throttle, shows every outcome, never installs without a tap. */
    suspend fun checkNow()

    /** The notice was tapped: asks for the install permission once, then installs. */
    suspend fun userTappedUpdate()

    /** Android's "allow from this source" screen closed: straight on to the install when the permission arrived. */
    suspend fun onPermissionScreenClosed()

    /** "Not now" on the permission dialog: back to the notice, which stays tappable. */
    fun permissionDeclined()

    /** Turns the automatic checks and installs on or off. */
    fun setAutoUpdates(enabled: Boolean)
}
