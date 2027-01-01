package com.zamotkin.extrahealthgarmin.update

/**
 * What the self-update (epic "Self-update from GitHub Releases") is doing
 * right now, as [AppUpdateController.state] publishes it to the interface.
 *
 * The resting states are [Idle] (no update known) and [Available] (a newer
 * release is known and waits for the user); the others are transient. A
 * fresh controller starts from the persisted pending release, so the
 * notice survives a process death. Every `Failed` carries a constant name,
 * a class name or an HTTP code - never a system exception's message (R7).
 */
sealed class UpdateState {

    /** Nothing to do; no update is known. */
    object Idle : UpdateState()

    /** A feed check is running. */
    object Checking : UpdateState()

    /** A newer release is known and waits for the user. */
    data class Available(val release: AppRelease) : UpdateState()

    /** The APK is being downloaded and verified. */
    object Downloading : UpdateState()

    /** The user tapped; the Android "allow from this source" screen must be opened now. */
    data class NeedsPermission(val release: AppRelease) : UpdateState()

    /** The session is committed: waiting for the system (its confirmation may be on screen). */
    object Installing : UpdateState()

    /** A check, a download or an install failed; [reason] is safe to show and to log. */
    data class Failed(val reason: String) : UpdateState()

    /** A manual check found nothing newer. Transient; the next trigger leaves it. */
    object UpToDate : UpdateState()
}
