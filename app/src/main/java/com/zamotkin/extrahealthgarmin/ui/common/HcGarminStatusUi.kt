package com.zamotkin.extrahealthgarmin.ui.common

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.ui.graphics.vector.ImageVector
import com.zamotkin.extrahealthgarmin.R

/**
 * A service status line's presentation (task
 * tefal2garmin-ui-shared-rendering-layer-ucq, epic
 * minimalist-ui-restructure): the label resource plus its leading icon.
 * Pure data - composables resolve [labelRes] through stringResource where
 * they render it.
 */
data class StatusLineUi(val labelRes: Int, val icon: ImageVector)

/**
 * Health Connect status mapping - the one presentation Home's status card
 * and Settings' Health Connect group render (previously two copy-pasted
 * four-state blocks): checking / not-installed-or-outdated /
 * needs-permission / ready. The state order is the contract - checking
 * wins, so no stale state flickers while a re-check runs.
 */
fun hcStatusLineUi(checking: Boolean, available: Boolean, granted: Boolean): StatusLineUi = when {
    checking -> StatusLineUi(R.string.hc_status_checking, Icons.Filled.Refresh)
    !available -> StatusLineUi(R.string.hc_status_unavailable, Icons.Filled.Warning)
    !granted -> StatusLineUi(R.string.hc_status_needs_permission, Icons.Filled.Warning)
    else -> StatusLineUi(R.string.hc_status_ready, Icons.Filled.CheckCircle)
}

/**
 * Garmin account status mapping - connected / not signed in, the one
 * presentation Home and Settings' Garmin group render.
 */
fun garminStatusLineUi(signedIn: Boolean): StatusLineUi =
    if (signedIn) {
        StatusLineUi(R.string.garmin_connected, Icons.Filled.CheckCircle)
    } else {
        StatusLineUi(R.string.garmin_not_connected, Icons.Filled.Warning)
    }
