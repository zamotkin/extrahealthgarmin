package com.zamotkin.extrahealthgarmin.ui.common

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.ui.graphics.vector.ImageVector
import com.zamotkin.extrahealthgarmin.R

/**
 * How quiet a status line should be: OK renders nearly invisibly, PROBLEM
 * renders loud (error tone, icon), CHECKING is transient and quiet. Home's
 * compressed status consumes the tone; Settings renders label+icon.
 */
enum class StatusTone { CHECKING, OK, PROBLEM }

/**
 * A service status line's presentation (task
 * tefal2garmin-ui-shared-rendering-layer-ucq, epic
 * minimalist-ui-restructure): the label resource, its leading icon and its
 * [StatusTone]. Pure data - composables resolve [labelRes] through
 * stringResource where they render it.
 */
data class StatusLineUi(val labelRes: Int, val icon: ImageVector, val tone: StatusTone)

/**
 * Health Connect status mapping - the one presentation Home's compressed
 * status and Settings' Health Connect group render (previously two
 * copy-pasted four-state blocks): checking / not-installed-or-outdated /
 * needs-permission / ready. The state order is the contract - checking
 * wins, so no stale state flickers while a re-check runs.
 */
fun hcStatusLineUi(checking: Boolean, available: Boolean, granted: Boolean): StatusLineUi = when {
    checking -> StatusLineUi(R.string.hc_status_checking, Icons.Filled.Refresh, StatusTone.CHECKING)
    !available -> StatusLineUi(R.string.hc_status_unavailable, Icons.Filled.Warning, StatusTone.PROBLEM)
    !granted -> StatusLineUi(R.string.hc_status_needs_permission, Icons.Filled.Warning, StatusTone.PROBLEM)
    else -> StatusLineUi(R.string.hc_status_ready, Icons.Filled.CheckCircle, StatusTone.OK)
}

/**
 * Garmin account status mapping - connected / not signed in, the one
 * presentation Home and Settings' Garmin group render.
 */
fun garminStatusLineUi(signedIn: Boolean): StatusLineUi =
    if (signedIn) {
        StatusLineUi(R.string.garmin_connected, Icons.Filled.CheckCircle, StatusTone.OK)
    } else {
        StatusLineUi(R.string.garmin_not_connected, Icons.Filled.Warning, StatusTone.PROBLEM)
    }
