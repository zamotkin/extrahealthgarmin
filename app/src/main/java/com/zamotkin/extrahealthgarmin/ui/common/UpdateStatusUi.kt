package com.zamotkin.extrahealthgarmin.ui.common

import com.zamotkin.extrahealthgarmin.R
import com.zamotkin.extrahealthgarmin.update.UpdateState

/**
 * The one action the updater's status line offers right now (task
 * tefal2garmin-self-update-1zq.3, epic "Self-update from GitHub Releases",
 * R6): [CHECK] runs a check, [UPDATE] is the notice's tap, [ALLOW] is the
 * state that opens the permission dialog, [TRY_AGAIN] follows a failure.
 */
enum class UpdateAction { CHECK, UPDATE, ALLOW, TRY_AGAIN }

/**
 * A status line of the updater: the line's resource, its one format
 * argument when the line carries a version tag, the action offered next to
 * it (null while the updater is busy) and whether it is busy. Pure data -
 * composables resolve [lineRes] through stringResource where they render it.
 */
data class UpdateStatusUi(
    val lineRes: Int,            // status text
    val formatArg: String? = null,
    val action: UpdateAction?,
    val busy: Boolean
)

/**
 * Update status mapping - the one presentation the Settings "App updates"
 * block renders (and Home's line shares the states of): every [UpdateState]
 * maps to a line and at most one action; the transient states are busy and
 * offer none. [autoUpdates] decides the idle line: with automatic updates on
 * it says they run by themselves, with them off it says so - the switch row
 * above and the line then agree.
 *
 * Never null for a non-null state: the UI decides visibility with the
 * updater being absent (`UpdateWiring.updates`), not with the state.
 */
fun updateStatusUi(state: UpdateState, autoUpdates: Boolean): UpdateStatusUi = when (state) {
    UpdateState.Idle -> if (autoUpdates) {
        UpdateStatusUi(R.string.update_status_idle_automatic, action = UpdateAction.CHECK, busy = false)
    } else {
        UpdateStatusUi(R.string.update_status_idle_manual, action = UpdateAction.CHECK, busy = false)
    }
    UpdateState.Checking -> UpdateStatusUi(R.string.update_status_checking, action = null, busy = true)
    is UpdateState.Available ->
        UpdateStatusUi(R.string.update_status_available, formatArg = state.release.tag, action = UpdateAction.UPDATE, busy = false)
    UpdateState.Downloading -> UpdateStatusUi(R.string.update_status_downloading, action = null, busy = true)
    is UpdateState.NeedsPermission ->
        UpdateStatusUi(R.string.update_status_needs_permission, action = UpdateAction.ALLOW, busy = false)
    UpdateState.Installing -> UpdateStatusUi(R.string.update_status_installing, action = null, busy = true)
    // The reason stays in the About diagnostics; the line carries none.
    is UpdateState.Failed -> UpdateStatusUi(R.string.update_status_failed, action = UpdateAction.TRY_AGAIN, busy = false)
    UpdateState.UpToDate -> UpdateStatusUi(R.string.update_status_up_to_date, action = UpdateAction.CHECK, busy = false)
}
