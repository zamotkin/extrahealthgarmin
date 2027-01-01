package com.zamotkin.extrahealthgarmin.ui.screens.devices

import android.app.Application
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.zamotkin.extrahealthgarmin.R
import com.zamotkin.extrahealthgarmin.devices.api.BpSourceType
import com.zamotkin.extrahealthgarmin.devices.api.SyncMode
import com.zamotkin.extrahealthgarmin.devices.api.UserAttribution
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSource
import com.zamotkin.extrahealthgarmin.ui.common.formatDate
import com.zamotkin.extrahealthgarmin.ui.common.sourceNameUi
import com.zamotkin.extrahealthgarmin.ui.kit.components.DestructiveRow
import com.zamotkin.extrahealthgarmin.ui.kit.components.EhgButton
import com.zamotkin.extrahealthgarmin.ui.kit.components.EmptyState
import com.zamotkin.extrahealthgarmin.ui.kit.components.LabeledValue
import com.zamotkin.extrahealthgarmin.ui.kit.components.SectionCard

/** No slot picked yet — the pending per-user delete dialog's sentinel. */
private const val NO_SLOT = -1

/**
 * One connected source (task tefal2garmin-app-redesign-v3-xlg.3): the
 * detail card (type, address, connected since) and the destructive remove
 * action behind a confirmation dialog. Removal drops ONLY the connection -
 * stored readings stay in Room. Task xlg.4 added the user-attribution
 * block: sources with device user slots show their picked user READ-ONLY
 * (changing it is remove-and-re-add by design), sources without attribution
 * state that every reading is the app owner's. Task xlg.5 added the
 * sync-mode block ([SyncModeSection]): sources supporting both modes get
 * the segmented History/Current toggle (persisted through
 * [SourcesViewModel.setSyncMode]); single-mode sources get an info line
 * naming their one supported mode. Task ui-settings-restructure (epic
 * minimalist-ui-restructure) relocated the destructive readings management
 * from the Settings top level into the "Stored readings" card
 * ([StoredReadingsSection]). Task ui-measurements-slim relocated the
 * per-source autosync toggle from the Measurements source card into the
 * detail card area (persisted through [SourcesViewModel.setAutoSync]).
 * Epic tefal2garmin-w48 (task w48.3) added the presence-watch row right
 * under the automatic-upload row: visible only for BLE sources on systems
 * that support companion presence, enabled only while automatic upload is
 * on, turning on through the system's one association dialog whose result
 * is routed back via [SourcesViewModel.deliverWatchDialogResult] (the
 * source id rides rememberSaveable, so the verdict survives rotation and
 * process death).
 */
@Composable
fun SourceDetailScreen(
    sourceId: String,
    onBack: () -> Unit,
    onRemoved: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val application = LocalContext.current.applicationContext as Application
    val viewModel: SourcesViewModel = viewModel(factory = SourcesViewModelFactory(application))
    val sources by viewModel.sources.observeAsState()
    val deleteResult by viewModel.deleteResult.observeAsState()
    // The watch row's failure marker (unobservable or refused association)
    // is observed so the row recomposes when the ViewModel learns of it.
    val watchProblems by viewModel.watchProblems.observeAsState()
    val source = sources?.firstOrNull { it.id == sourceId }
    val type = source?.let { viewModel.typeOf(it.sourceTypeId) }
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    var confirmDeleteSlot by rememberSaveable { mutableStateOf(NO_SLOT) }
    var confirmDeleteAll by rememberSaveable { mutableStateOf(false) }

    // The system association dialog's result route (epic
    // tefal2garmin-w48, task w48.3): the id of the source whose dialog is
    // out survives rotation AND process death (rememberSaveable), so the
    // recreated composition can hand the verdict to the ViewModel - which
    // feeds it into its open flow, or maps it directly when process death
    // ate the attempt.
    var pendingWatchDialog by rememberSaveable { mutableStateOf<String?>(null) }
    val watchDialogLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val pending = pendingWatchDialog
        pendingWatchDialog = null
        if (pending != null) {
            viewModel.deliverWatchDialogResult(pending, result.resultCode)
        }
    }

    // The inverted shared naming rule (owner request): the type's human
    // name is the title, the raw BLE identity the quiet subtitle.
    val name = source?.let {
        sourceNameUi(it.address, it.name, type?.displayNameRes)
    }
    val title = name?.primary ?: stringResource(R.string.source_detail_title)

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        BackHeader(title = title, subtitle = name?.secondary, onBack = onBack)
        Spacer(modifier = Modifier.height(16.dp))
        if (source == null) {
            // Removed elsewhere or a stale navigation - honest empty state.
            SectionCard(modifier = Modifier.fillMaxWidth()) {
                EmptyState(
                    title = stringResource(R.string.source_not_found),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            SectionCard(modifier = Modifier.fillMaxWidth()) {
                if (type != null) {
                    LabeledValue(
                        label = stringResource(R.string.source_detail_type),
                        value = stringResource(type.displayNameRes),
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                }
                source.address?.let { address ->
                    LabeledValue(
                        label = stringResource(R.string.source_detail_address),
                        value = address,
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                }
                // User attribution (task xlg.4): the picked monitor user is
                // read-only here - re-picking means removing and re-adding
                // the source; sources without attribution get the info line
                // instead, never a slot row.
                when (type?.capabilities?.userAttribution) {
                    UserAttribution.SLOTS -> {
                        LabeledValue(
                            label = stringResource(R.string.source_detail_user_slot),
                            value = source.userSlot
                                ?.let { slot -> stringResource(R.string.source_user_slot_name, slot) }
                                ?: stringResource(R.string.source_detail_user_slot_unset),
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                    }

                    UserAttribution.NONE -> {
                        Text(
                            text = stringResource(R.string.source_detail_owner_attribution),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                    }

                    null -> Unit // unknown type - no attribution row
                }
                LabeledValue(
                    label = stringResource(R.string.source_detail_connected),
                    value = formatDate(source.createdAt),
                )
                Spacer(modifier = Modifier.height(12.dp))
                // Autosync (task ui-measurements-slim): the toggle the
                // Measurements source card owned before, relocated here -
                // the Settings SyncToggleRow pattern (label + Switch). Every
                // source keeps the flag today, so the row renders for every
                // source, reflecting the live store row the same source of
                // truth the card used ([SourcesViewModel.setAutoSync]).
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.source_detail_autosync),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = source.autoSync,
                        onCheckedChange = { enabled ->
                            viewModel.setAutoSync(source.id, enabled)
                        },
                    )
                }
                Text(
                    text = stringResource(R.string.source_detail_autosync_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // Presence watch (epic tefal2garmin-w48, task w48.3): the
                // per-source opt-in, rendered ONLY for BLE sources on
                // systems that can observe companion presence and enabled
                // only while automatic upload is on (RB3). Turning it on
                // with no association yet hands the system dialog's sender
                // to THIS screen's launcher - the association exists only
                // after the user approves the system's own dialog, and the
                // dialog's result is routed back through the ViewModel so
                // it survives rotation and process death.
                val watchRow = viewModel.presenceWatchRowUi(
                    source,
                    watchProblems.orEmpty(),
                )
                if (watchRow.visible) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = stringResource(R.string.source_detail_watch_title),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.weight(1f),
                        )
                        Switch(
                            checked = watchRow.checked,
                            enabled = watchRow.enabled,
                            onCheckedChange = { enabled ->
                                viewModel.setWatchPresence(source, enabled) { sender ->
                                    pendingWatchDialog = source.id
                                    watchDialogLauncher.launch(
                                        IntentSenderRequest.Builder(sender).build()
                                    )
                                }
                            },
                        )
                    }
                    Text(
                        text = stringResource(R.string.source_detail_watch_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!watchRow.enabled) {
                        Text(
                            text = stringResource(R.string.source_detail_watch_needs_autosync),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (watchRow.failed) {
                        Text(
                            text = stringResource(R.string.source_detail_watch_failed),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
            // Sync mode (task xlg.5): the segmented History/Current control
            // renders ONLY for sources whose capabilities include both
            // modes; single-mode sources get an info line naming their one
            // supported mode, unknown types nothing.
            when (val modeSection = SyncModeSection.from(type?.capabilities, source.syncMode)) {
                is SyncModeSection.Toggle -> {
                    Spacer(modifier = Modifier.height(24.dp))
                    SectionCard(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = stringResource(R.string.source_detail_sync_mode),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            modeSection.modes.forEachIndexed { index, mode ->
                                SegmentedButton(
                                    selected = mode == modeSection.selected,
                                    onClick = { viewModel.setSyncMode(source.id, mode) },
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index = index,
                                        count = modeSection.modes.size,
                                    ),
                                ) {
                                    Text(text = stringResource(mode.labelRes()))
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = stringResource(modeSection.selected.explanationRes()),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                is SyncModeSection.Fixed -> {
                    Spacer(modifier = Modifier.height(24.dp))
                    SectionCard(modifier = Modifier.fillMaxWidth()) {
                        LabeledValue(
                            label = stringResource(R.string.source_detail_sync_mode),
                            value = stringResource(modeSection.mode.labelRes()),
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = stringResource(modeSection.mode.fixedInfoRes()),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                SyncModeSection.None -> Unit
            }
            // Stored readings (task ui-settings-restructure): the destructive
            // readings management relocated from the Settings top level. Its
            // own card, visually distinct from the "Remove source" button
            // below - removal drops only the connection while these rows drop
            // the stored readings themselves, different semantics must not
            // read as one mega-destructive area.
            StoredReadingsSection(
                type = type,
                sources = sources.orEmpty(),
                deleteResult = deleteResult,
                onDeleteForUser = { confirmDeleteSlot = it },
                onDeleteAll = { confirmDeleteAll = true },
            )
            Spacer(modifier = Modifier.height(24.dp))
            EhgButton(
                text = stringResource(R.string.source_remove),
                onClick = { confirmRemove = true },
                destructive = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    if (confirmRemove && source != null) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(text = stringResource(R.string.source_remove_confirm_title)) },
            text = { Text(text = stringResource(R.string.source_remove_confirm_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    if (viewModel.remove(source.id)) onRemoved()
                }) {
                    Text(text = stringResource(R.string.source_remove_confirm_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = false }) {
                    Text(text = stringResource(R.string.source_remove_cancel))
                }
            },
        )
    }
    if (confirmDeleteSlot != NO_SLOT) {
        val slot = confirmDeleteSlot
        AlertDialog(
            onDismissRequest = { confirmDeleteSlot = NO_SLOT },
            title = { Text(stringResource(R.string.settings_delete_for_user, slot)) },
            text = {
                Text(stringResource(R.string.settings_delete_for_user_confirm, slot))
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteSlot = NO_SLOT
                    viewModel.deleteReadingsForUser(slot)
                }) {
                    Text(stringResource(R.string.settings_delete_confirm_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteSlot = NO_SLOT }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }
    if (confirmDeleteAll) {
        AlertDialog(
            onDismissRequest = { confirmDeleteAll = false },
            title = { Text(stringResource(R.string.settings_delete_all)) },
            text = { Text(stringResource(R.string.settings_delete_all_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteAll = false
                    viewModel.deleteAllReadings()
                }) {
                    Text(stringResource(R.string.settings_delete_confirm_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteAll = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }
}

/**
 * The "Stored readings" card (task ui-settings-restructure, epic
 * minimalist-ui-restructure): the destructive readings management the
 * Settings top level owned before — one row per picked device user plus
 * the wipe-everything row, each behind a confirmation dialog.
 * Garmin-uploaded readings are never removed there.
 *
 * Scope: device user slots are GLOBAL — Room rows are keyed by monitor
 * user and `deleteForUser` wipes the slot's rows of every source — so the
 * per-user rows list the same distinct picked slots the old Settings block
 * listed, and ONLY on sources whose type attributes readings by device
 * user slots ([UserAttribution.SLOTS]). The card itself (with the
 * wipe-everything row) renders on EVERY source detail: the global
 * delete-all must stay reachable for users with no slot-based source at
 * all (Health Connect / standard BLE only) — it lived top-level in
 * Settings before this epic.
 */
@Composable
private fun StoredReadingsSection(
    type: BpSourceType?,
    sources: List<ConnectedSource>,
    deleteResult: DeleteReadingsResult?,
    onDeleteForUser: (Int) -> Unit,
    onDeleteAll: () -> Unit,
) {
    Spacer(modifier = Modifier.height(24.dp))
    SectionCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.source_stored_readings_title),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (type?.capabilities?.userAttribution == UserAttribution.SLOTS) {
            userSlotsOf(sources).forEach { slot ->
                DestructiveRow(
                    text = stringResource(R.string.settings_delete_for_user, slot),
                    onClick = { onDeleteForUser(slot) },
                )
            }
        }
        DestructiveRow(
            text = stringResource(R.string.settings_delete_all),
            onClick = onDeleteAll,
        )
        when (deleteResult) {
            DeleteReadingsResult.DELETED -> Text(
                text = stringResource(R.string.settings_delete_success),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            DeleteReadingsResult.FAILED -> Text(
                text = stringResource(R.string.settings_delete_failed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )

            null -> Unit
        }
    }
}

/**
 * The distinct picked device-user slots among the connected sources,
 * ascending — the global slot list of the old Settings destructive block
 * (Room deletes by slot across every source, so the rows must not be
 * scoped to this one source).
 */
private fun userSlotsOf(sources: List<ConnectedSource>): List<Int> =
    sources.mapNotNull { it.userSlot }.distinct().sorted()

/** Mode -> its short label: the segmented row's option / the detail value. */
private fun SyncMode.labelRes(): Int = when (this) {
    SyncMode.HISTORY -> R.string.source_sync_mode_history
    SyncMode.CURRENT -> R.string.source_sync_mode_current
}

/** Mode -> the one-line explanation shown under the toggle. */
private fun SyncMode.explanationRes(): Int = when (this) {
    SyncMode.HISTORY -> R.string.source_sync_mode_history_hint
    SyncMode.CURRENT -> R.string.source_sync_mode_current_hint
}

/** Mode -> the info line of a source that cannot switch modes. */
private fun SyncMode.fixedInfoRes(): Int = when (this) {
    SyncMode.HISTORY -> R.string.source_sync_mode_history_only
    SyncMode.CURRENT -> R.string.source_sync_mode_current_only
}
