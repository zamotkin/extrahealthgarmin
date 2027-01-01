package com.zamotkin.extrahealthgarmin.ui.updates

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.zamotkin.extrahealthgarmin.R
import com.zamotkin.extrahealthgarmin.update.AppUpdates
import com.zamotkin.extrahealthgarmin.update.UpdateState
import com.zamotkin.extrahealthgarmin.update.UpdateWiring
import com.zamotkin.extrahealthgarmin.ui.common.UpdateAction
import com.zamotkin.extrahealthgarmin.ui.common.UpdateStatusUi
import com.zamotkin.extrahealthgarmin.ui.common.updateStatusUi
import com.zamotkin.extrahealthgarmin.ui.kit.components.EhgButton
import com.zamotkin.extrahealthgarmin.ui.kit.components.SectionHeader
import com.zamotkin.extrahealthgarmin.ui.kit.components.StatusRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The Settings → About "App updates" block (task
 * tefal2garmin-self-update-1zq.3, epic "Self-update from GitHub Releases",
 * R6): the automatic-updates switch with its hint, the status line and one
 * button for the action the state offers - disabled while the updater is
 * busy. Everything renders [AppUpdates.state] through the shared
 * [updateStatusUi] mapping; the taps go to the [AppUpdates] triggers, the
 * controller decides what they do (R5). The switch is a plain store getter
 * rather than a flow, so the row keeps its own checked state from the value
 * it was composed with.
 */
@Composable
fun AppUpdateBlock(updates: AppUpdates, modifier: Modifier = Modifier) {
    val state by updates.state.collectAsState()
    var autoUpdates by remember(updates) { mutableStateOf(updates.autoUpdates) }
    val status = updateStatusUi(state, autoUpdates)

    Column(modifier = modifier.fillMaxWidth()) {
        SectionHeader(text = stringResource(R.string.update_block_title), subtle = true)
        Spacer(modifier = Modifier.height(8.dp))
        AutoUpdatesRow(
            checked = autoUpdates,
            onCheckedChange = { enabled ->
                autoUpdates = enabled
                updates.setAutoUpdates(enabled)
            },
        )
        Text(
            text = stringResource(R.string.update_auto_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(8.dp))
        StatusRow(label = statusLine(status))
        Spacer(modifier = Modifier.height(12.dp))
        EhgButton(
            text = stringResource(actionLabelRes(state, status.action)),
            onClick = { status.action?.let { UpdateWiring.manualTriggerScope.runUpdateAction(it, updates) } },
            enabled = !status.busy,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Home's one line about the updater (R6): rendered only while a release
 * waits for the user - [UpdateState.Available] or
 * [UpdateState.NeedsPermission] - and nothing at all in every other state,
 * so Home stays quiet about the updater. The row opens the Settings tab,
 * where the full block lives; its "Update" text action is the notice's
 * tap, the same action the Settings block offers.
 */
@Composable
fun AppUpdateLine(updates: AppUpdates, onOpenSettings: () -> Unit, modifier: Modifier = Modifier) {
    val state by updates.state.collectAsState()
    val release = when (val current = state) {
        is UpdateState.Available -> current.release
        is UpdateState.NeedsPermission -> current.release
        else -> return
    }
    val status = updateStatusUi(state, updates.autoUpdates)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.fillMaxWidth(),
    ) {
        Text(
            text = stringResource(R.string.update_home_line, release.tag),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .weight(1f)
                .clickable(onClick = onOpenSettings)
                .padding(vertical = 8.dp),
        )
        TextButton(onClick = { status.action?.let { UpdateWiring.manualTriggerScope.runUpdateAction(it, updates) } }) {
            Text(stringResource(R.string.update_action_update))
        }
    }
}

/**
 * The one-time permission dialog (R5): shown while the state is
 * [UpdateState.NeedsPermission] - driven by the state, so it survives a
 * rotation and closes the moment the controller moves on. "Not now" and a
 * dismiss return to the notice, which stays tappable; "Open settings"
 * launches Android's "allow from this source" screen after the one-sentence
 * explanation, and the launcher's return continues straight into the
 * install ([AppUpdates.onPermissionScreenClosed]). The launcher is
 * registered for as long as the app root is composed, not only while the
 * dialog shows, so the answer arrives even when the process was rebuilt
 * while that screen was open; the continuation runs in
 * [UpdateWiring.manualTriggerScope], so the install it starts survives
 * leaving the tab as well.
 */
@Composable
fun AppUpdatePermissionDialog(updates: AppUpdates) {
    val context = LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        UpdateWiring.manualTriggerScope.launch { updates.onPermissionScreenClosed() }
    }
    val state by updates.state.collectAsState()
    if (state !is UpdateState.NeedsPermission) return

    AlertDialog(
        onDismissRequest = updates::permissionDeclined,
        title = { Text(stringResource(R.string.update_permission_title)) },
        text = {
            Text(
                text = stringResource(R.string.update_permission_text),
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            TextButton(
                onClick = { openInstallPermissionScreen(context, permissionLauncher, updates::permissionDeclined) }
            ) {
                Text(stringResource(R.string.update_permission_open_settings))
            }
        },
        dismissButton = {
            TextButton(onClick = updates::permissionDeclined) {
                Text(stringResource(R.string.update_permission_not_now))
            }
        },
    )
}

// --------------------------------------------------------------------- //
//  Shared bits                                                           //
// --------------------------------------------------------------------- //

/**
 * Runs [action] on [updates] - the single place the interface calls the
 * updater's triggers. Called on [UpdateWiring.manualTriggerScope], the
 * process-wide scope: a tap-started download must not die with the
 * composable when the user switches tab or rotates. "Try again" goes the
 * notice's way too: it retries a pending release, and with none pending the
 * controller runs a check (its own rule for a tap with nothing pending).
 * "Allow" is the state whose permission dialog is already open over the
 * button; should the tap ever arrive, the controller answers with the same
 * dialog.
 */
private fun CoroutineScope.runUpdateAction(action: UpdateAction, updates: AppUpdates) = launch {
    when (action) {
        UpdateAction.CHECK -> updates.checkNow()
        UpdateAction.UPDATE, UpdateAction.ALLOW, UpdateAction.TRY_AGAIN -> updates.userTappedUpdate()
    }
}

/**
 * The automatic-updates row in the `Switch` row style of the Settings
 * groups (the Health Connect sync toggle): the row and the switch both
 * toggle, the switch shows the state.
 */
@Composable
private fun AutoUpdatesRow(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 8.dp),
    ) {
        Text(
            text = stringResource(R.string.update_auto_title),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/** The status line resolved, with its format argument only when the mapping carries one. */
@Composable
private fun statusLine(status: UpdateStatusUi): String =
    status.formatArg?.let { stringResource(status.lineRes, it) } ?: stringResource(status.lineRes)

/**
 * The button's label: the action's own, or - while the updater is busy and
 * offers none - what the user last asked for, so a disabled "Update" sits
 * under "Downloading the update…" rather than a "Check" that is not running.
 */
private fun actionLabelRes(state: UpdateState, action: UpdateAction?): Int = when (action) {
    UpdateAction.CHECK -> R.string.update_action_check
    UpdateAction.UPDATE -> R.string.update_action_update
    UpdateAction.ALLOW -> R.string.update_action_allow
    UpdateAction.TRY_AGAIN -> R.string.update_action_try_again
    null -> if (state == UpdateState.Checking) R.string.update_action_check else R.string.update_action_update
}

/**
 * Android's "allow from this source" screen; a device without it gets the
 * honest answer - the dialog closes back to the notice, which stays tappable.
 */
private fun openInstallPermissionScreen(
    context: Context,
    launcher: ActivityResultLauncher<Intent>,
    onUnavailable: () -> Unit,
) {
    try {
        launcher.launch(UpdateWiring.installPermissionIntent(context))
    } catch (e: ActivityNotFoundException) {
        onUnavailable()
    }
}
