package com.zamotkin.extrahealthgarmin.ui.screens.devices

import android.app.Application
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
import androidx.compose.material3.OutlinedTextField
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
import com.zamotkin.extrahealthgarmin.ui.common.sourceDisplayName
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
    val importKeyResult by viewModel.importKeyResult.observeAsState()
    val source = sources?.firstOrNull { it.id == sourceId }
    val type = source?.let { viewModel.typeOf(it.sourceTypeId) }
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    var confirmDeleteSlot by rememberSaveable { mutableStateOf(NO_SLOT) }
    var confirmDeleteAll by rememberSaveable { mutableStateOf(false) }

    val title = when {
        source == null -> stringResource(R.string.source_detail_title)
        // The shared sources-list naming rule: the device name for BLE
        // sources, the type's display name for singletons.
        else -> sourceDisplayName(source.address, source.name, type?.displayNameRes)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        BackHeader(title = title, onBack = onBack)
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
            // Pairing-key import (bug tefal2garmin-20e): rendered only for
            // types whose stored key can be replaced - the repair path when
            // the monitor (which remembers one host key) rejects this
            // install's generated key because it was paired on another
            // phone or through another app first. One import repairs every
            // source of the type: the key file is shared.
            if (type?.capabilities?.importablePairingKey == true) {
                var keyInput by rememberSaveable { mutableStateOf("") }
                Spacer(modifier = Modifier.height(24.dp))
                SectionCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.source_detail_pairing_key_title),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.source_detail_pairing_key_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = keyInput,
                        onValueChange = { keyInput = it },
                        singleLine = true,
                        placeholder = {
                            Text(stringResource(R.string.source_detail_pairing_key_field_hint))
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    EhgButton(
                        text = stringResource(R.string.source_detail_pairing_key_import),
                        onClick = { viewModel.importPairingKey(source.id, keyInput) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    when (importKeyResult) {
                        ImportKeyResult.IMPORTED -> Text(
                            text = stringResource(R.string.source_detail_pairing_key_imported),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        ImportKeyResult.INVALID_KEY -> Text(
                            text = stringResource(R.string.source_detail_pairing_key_invalid),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )

                        ImportKeyResult.NOT_IMPORTABLE,
                        ImportKeyResult.STORE_FAILED,
                        -> Text(
                            text = stringResource(R.string.source_detail_pairing_key_failed),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )

                        null -> Unit
                    }
                }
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
