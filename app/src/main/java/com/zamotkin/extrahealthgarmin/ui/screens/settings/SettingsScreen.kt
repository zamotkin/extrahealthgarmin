package com.zamotkin.extrahealthgarmin.ui.screens.settings

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.viewmodel.compose.viewModel
import com.zamotkin.extrahealthgarmin.BuildConfig
import com.zamotkin.extrahealthgarmin.R
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSource
import com.zamotkin.extrahealthgarmin.health.ReverseMetric
import com.zamotkin.extrahealthgarmin.ui.MainViewModel
import com.zamotkin.extrahealthgarmin.ui.common.ReverseBlockUi
import com.zamotkin.extrahealthgarmin.ui.common.ReverseMetricRowUi
import com.zamotkin.extrahealthgarmin.ui.common.anyCanSync
import com.zamotkin.extrahealthgarmin.ui.common.formatDateTime
import com.zamotkin.extrahealthgarmin.ui.common.formatDateTimeSec
import com.zamotkin.extrahealthgarmin.ui.common.garminStatusLineUi
import com.zamotkin.extrahealthgarmin.ui.common.hcStatusLineUi
import com.zamotkin.extrahealthgarmin.ui.common.reverseMetricLabel
import com.zamotkin.extrahealthgarmin.ui.common.sourceNameUi
import com.zamotkin.extrahealthgarmin.ui.common.timeAgoRes
import com.zamotkin.extrahealthgarmin.ui.kit.components.EhgButton
import com.zamotkin.extrahealthgarmin.ui.kit.components.InfoNote
import com.zamotkin.extrahealthgarmin.ui.kit.components.LabeledValue
import com.zamotkin.extrahealthgarmin.ui.kit.components.SectionCard
import com.zamotkin.extrahealthgarmin.ui.kit.components.SectionHeader
import com.zamotkin.extrahealthgarmin.ui.kit.components.StatusRow
import com.zamotkin.extrahealthgarmin.ui.updates.AppUpdateBlock
import com.zamotkin.extrahealthgarmin.update.AppUpdates
import java.time.Duration

/** The app's public source repository — the About group's link target. */
private const val SOURCE_URL = "https://github.com/zamotkin/extrahealthgarmin"

/**
 * Health Connect provider package — the Play Store link target (the
 * <queries> entry in AndroidManifest.xml mirrors it).
 */
private const val HC_PROVIDER_PACKAGE = "com.google.android.apps.healthdata"
private const val HC_PROVIDER_PLAY_URL =
    "https://play.google.com/store/apps/details?id=$HC_PROVIDER_PACKAGE"

/**
 * Settings tab (redesign v3, task tefal2garmin-app-redesign-v3-xlg.7, epic
 * R7; restructured by task ui-settings-restructure, epic
 * minimalist-ui-restructure): every service function lives here in four
 * groups —
 *
 *  - **Connections**: the connected sources (each row opens its detail,
 *    where the destructive readings management now lives) and
 *    "Add source" — one entry per source, no separate sources-list screen;
 *  - **Garmin Connect**: account status, sign-in (the shared login dialog,
 *    rendered app-level), sign-out (only the tokens go), last upload;
 *  - **Health Connect**: the permission status line (the same presentation
 *    as Home), the "Sync with Health Connect" toggle, the "Manage access"
 *    deep link, the relocated backfill picker and permission notes — after
 *    two permission-screen cancellations the grant stops re-prompting and
 *    directs to the Health Connect settings (official HC UX guideline).
 *    The optional-read notes are collapsed [InfoNote]s whose tap-to-allow
 *    line stays visible while the permission is ungranted. Under them the
 *    reverse export's [ReverseExportBlock] (Garmin Connect -> Health
 *    Connect, task tefal2garmin-reverse-export-l9k.5): a master switch,
 *    one switch per metric with its one-line reason, its own backfill
 *    picker and the last-export lines - only while Health Connect is
 *    available, and only the master switch while the export is off;
 *  - **About**: version, the "App updates" block of the GitHub self-update
 *    (epic "Self-update from GitHub Releases", R6 - only in a build that
 *    carries the updater, R8), source link, the always-visible
 *    not-a-medical-device disclaimer (Google Play health-content policy)
 *    and the read-only diagnostics (dedup journal sizes, last sync
 *    anchors, the updater's last check and error, the reverse export's
 *    per-metric rows) behind a collapsed [InfoNote].
 *
 * All logic stays in [SettingsViewModel] (and, behind it, the shared
 * [MainViewModel]); this file renders the group states and forwards taps.
 * The updater block only forwards to `AppUpdates` (`ui/updates`).
 */
@Composable
fun SettingsScreen(
    mainViewModel: MainViewModel,
    updates: AppUpdates?,
    onOpenSourceDetail: (String) -> Unit,
    onAddSource: () -> Unit,
    onTriggerAuthSpike: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val application = LocalContext.current.applicationContext as Application
    val viewModel: SettingsViewModel =
        viewModel(factory = SettingsViewModelFactory(application, mainViewModel))
    // Re-entering the destination re-reads the store-backed groups: sources
    // added or removed elsewhere, journal sizes after syncs.
    LaunchedEffect(Unit) { viewModel.refresh() }

    val context = LocalContext.current
    val hcPermissionLauncher = rememberLauncherForActivityResult(
        PermissionController.createRequestPermissionResultContract()
    ) { granted -> viewModel.onHcPermissionsResult(granted) }
    // The reverse export's own request: exactly the write permissions of
    // the metrics being switched on, never the foreground set.
    val reversePermissionLauncher = rememberLauncherForActivityResult(
        PermissionController.createRequestPermissionResultContract()
    ) { granted -> viewModel.onReversePermissionsResult(granted) }

    val garmin by viewModel.garmin.observeAsState()
    val healthConnect by viewModel.healthConnect.observeAsState()
    val connections by viewModel.connections.observeAsState()
    val about by viewModel.about.observeAsState()
    val reverse by viewModel.reverse.observeAsState()
    val hc = healthConnect ?: HcGroupState(
        checking = true, available = false, granted = false,
        bloodPressureGranted = false, hydrationGranted = false,
        syncRunning = false, directToHcSettings = false,
    )
    // The block's LiveData carries a value from construction; this only
    // covers the frame before its observer attaches.
    val reverseUi = reverse ?: ReverseBlockUi.OFF

    fun launchHcPermissions() {
        try {
            hcPermissionLauncher.launch(viewModel.hcPermissionsToRequest())
        } catch (e: ActivityNotFoundException) {
            // The provider apk vanished between the availability check and
            // this tap - the store is the honest answer.
            openHealthConnectInPlayStore(context)
        }
    }

    /** The grant action: after two cancellations, Health Connect settings instead. */
    fun requestPermissionsOrManage() {
        if (hc.directToHcSettings) openHcSettings(context) else launchHcPermissions()
    }

    /**
     * Launches the export's permission request; a non-empty set is the
     * view model's answer to a tap, an empty one means it applied the
     * change itself. If the provider vanished, the request is closed as
     * unanswered (nothing switched on) and the store is the honest answer.
     */
    fun launchReversePermissions(missing: Set<String>) {
        if (missing.isEmpty()) return
        try {
            reversePermissionLauncher.launch(missing)
        } catch (e: ActivityNotFoundException) {
            viewModel.onReversePermissionsResult(emptySet())
            openHealthConnectInPlayStore(context)
        }
    }

    /** Which backfill picker is open: the weigh-ins' or the reverse export's - never mixed up. */
    var backfillTarget by rememberSaveable { mutableStateOf<BackfillTarget?>(null) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        SectionHeader(text = stringResource(R.string.nav_settings))
        Spacer(modifier = Modifier.height(16.dp))

        ConnectionsGroup(
            viewModel = viewModel,
            connections = connections,
            onOpenSourceDetail = onOpenSourceDetail,
            onAddSource = onAddSource,
        )
        Spacer(modifier = Modifier.height(24.dp))

        GarminGroup(
            garmin = garmin,
            onSignIn = viewModel::requestGarminSignIn,
            onSignOut = viewModel::signOutGarmin,
            onTriggerAuthSpike = onTriggerAuthSpike,
        )
        Spacer(modifier = Modifier.height(24.dp))

        HealthConnectGroup(
            hc = hc,
            reverse = reverseUi,
            onToggleSync = {
                if (hc.granted) {
                    // The app never revokes Health Connect permissions - the
                    // provider's own settings own that.
                    openHcSettings(context)
                } else {
                    requestPermissionsOrManage()
                }
            },
            onManageAccess = { openHcSettings(context) },
            onInstallOrUpdate = { openHealthConnectInPlayStore(context) },
            onBackfill = { backfillTarget = BackfillTarget.WEIGH_INS },
            onOptionalPermission = { requestPermissionsOrManage() },
            onReverseMaster = {
                // Off is applied at once; on asks the view model what is
                // still missing and launches only that.
                if (reverseUi.enabled) viewModel.onReverseMasterOff()
                else launchReversePermissions(viewModel.prepareReverseMasterToggle())
            },
            onReverseMetric = { metric -> launchReversePermissions(viewModel.prepareReverseMetricToggle(metric)) },
            onReverseBackfill = { backfillTarget = BackfillTarget.REVERSE_EXPORT },
        )
        Spacer(modifier = Modifier.height(24.dp))

        AboutGroup(viewModel = viewModel, about = about, updates = updates)
    }

    when (backfillTarget) {
        BackfillTarget.WEIGH_INS -> BackfillDialog(
            titleRes = R.string.backfill_title,
            onDismiss = { backfillTarget = null },
            onWindowSelected = { window ->
                backfillTarget = null
                viewModel.backfill(window)
            },
        )
        BackfillTarget.REVERSE_EXPORT -> BackfillDialog(
            titleRes = R.string.reverse_backfill_title,
            onDismiss = { backfillTarget = null },
            onWindowSelected = { window ->
                backfillTarget = null
                viewModel.reverseBackfill(window)
            },
        )
        null -> Unit
    }
}

/** The backfill pickers' target: the two backfills share one dialog and must not get mixed up. */
private enum class BackfillTarget { WEIGH_INS, REVERSE_EXPORT }

// --------------------------------------------------------------------- //
//  Connections                                                          //
// --------------------------------------------------------------------- //

@Composable
private fun ConnectionsGroup(
    viewModel: SettingsViewModel,
    connections: ConnectionsGroupState?,
    onOpenSourceDetail: (String) -> Unit,
    onAddSource: () -> Unit,
) {
    val state = connections ?: ConnectionsGroupState(emptyList())
    SectionHeader(text = stringResource(R.string.settings_connections_title), subtle = true)
    Spacer(modifier = Modifier.height(8.dp))
    SectionCard(modifier = Modifier.fillMaxWidth()) {
        if (state.sources.isEmpty()) {
            Text(
                text = stringResource(R.string.sources_empty_title),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            // One entry per source - its detail holds remove, sync mode,
            // user attribution and the stored-readings management (task
            // ui-settings-restructure collapsed the separate sources-list
            // screen into these rows).
            state.sources.forEach { source ->
                SourceRow(
                    viewModel = viewModel,
                    source = source,
                    onClick = { onOpenSourceDetail(source.id) },
                )
            }
        }
    }
    Spacer(modifier = Modifier.height(16.dp))
    EhgButton(
        text = stringResource(R.string.add_source),
        onClick = onAddSource,
        modifier = Modifier.fillMaxWidth(),
    )
}

/**
 * One connected source, named by the inverted shared naming rule (owner
 * request: the type's human name is the row's title, the raw BLE identity
 * the quiet service line under it — [sourceNameUi]).
 */
@Composable
private fun SourceRow(
    viewModel: SettingsViewModel,
    source: ConnectedSource,
    onClick: () -> Unit,
) {
    val type = viewModel.typeOf(source.sourceTypeId)
    val name = sourceNameUi(source.address, source.name, type?.displayNameRes)
    StatusRow(
        label = name.primary,
        value = name.secondary,
        onClick = onClick,
    )
}

// --------------------------------------------------------------------- //
//  Garmin Connect                                                       //
// --------------------------------------------------------------------- //

@Composable
private fun GarminGroup(
    garmin: GarminGroupState?,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onTriggerAuthSpike: () -> Unit,
) {
    val state = garmin ?: GarminGroupState(signedIn = false, lastUpload = null)
    SectionHeader(text = stringResource(R.string.settings_garmin_title), subtle = true)
    Spacer(modifier = Modifier.height(8.dp))
    SectionCard(modifier = Modifier.fillMaxWidth()) {
        val status = garminStatusLineUi(state.signedIn)
        StatusRow(
            label = stringResource(status.labelRes),
            leadingIcon = status.icon,
            // Debug builds keep the live Garmin auth spike reachable - the
            // long-press of the old Home status line, relocated with the
            // service entries (R7).
            onLongClick = if (BuildConfig.DEBUG) onTriggerAuthSpike else null,
        )
        state.lastUpload?.let { lastUpload ->
            Spacer(modifier = Modifier.height(4.dp))
            LabeledValue(
                label = stringResource(R.string.settings_garmin_last_upload),
                value = stringResource(lastUpload.messageRes, *lastUpload.args.toTypedArray()),
            )
            lastUpload.failureMessage?.let { failure ->
                Text(
                    text = failure,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
        if (state.signedIn) {
            EhgButton(
                text = stringResource(R.string.settings_garmin_sign_out),
                onClick = onSignOut,
                tonal = true,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            EhgButton(
                text = stringResource(R.string.connect_garmin),
                onClick = onSignIn,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

// --------------------------------------------------------------------- //
//  Health Connect                                                       //
// --------------------------------------------------------------------- //

@Composable
private fun HealthConnectGroup(
    hc: HcGroupState,
    reverse: ReverseBlockUi,
    onToggleSync: () -> Unit,
    onManageAccess: () -> Unit,
    onInstallOrUpdate: () -> Unit,
    onBackfill: () -> Unit,
    onOptionalPermission: () -> Unit,
    onReverseMaster: () -> Unit,
    onReverseMetric: (ReverseMetric) -> Unit,
    onReverseBackfill: () -> Unit,
) {
    SectionHeader(text = stringResource(R.string.settings_hc_title), subtle = true)
    Spacer(modifier = Modifier.height(8.dp))
    SectionCard(modifier = Modifier.fillMaxWidth()) {
        HcStatusRow(hc = hc)
        if (!hc.available && !hc.checking) {
            Spacer(modifier = Modifier.height(4.dp))
            EhgButton(
                text = stringResource(R.string.settings_hc_install_update),
                onClick = onInstallOrUpdate,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (hc.available) {
            Spacer(modifier = Modifier.height(4.dp))
            SyncToggleRow(hc = hc, onToggle = onToggleSync)
            if (hc.directToHcSettings) {
                Text(
                    text = stringResource(R.string.settings_hc_manual_grant_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            StatusRow(
                label = stringResource(R.string.settings_hc_manage_access),
                onClick = onManageAccess,
            )
            Spacer(modifier = Modifier.height(12.dp))
            EhgButton(
                text = stringResource(R.string.backfill),
                onClick = onBackfill,
                enabled = hc.granted && !hc.syncRunning,
                tonal = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        OptionalPermissionNote(
            titleRes = R.string.settings_hc_bp_note_title,
            noteRes = R.string.bp_note,
            tapRes = R.string.bp_note_tap,
            granted = hc.bloodPressureGranted,
            onRequest = onOptionalPermission,
        )
        Spacer(modifier = Modifier.height(8.dp))
        OptionalPermissionNote(
            titleRes = R.string.settings_hc_hydration_note_title,
            noteRes = R.string.hydration_note,
            tapRes = R.string.hydration_note_tap,
            granted = hc.hydrationGranted,
            onRequest = onOptionalPermission,
        )
        // The export writes into Health Connect: nothing to offer while the
        // provider is missing. Only the master switch shows while the
        // export is off; the rows, the backfill and the lines come with it.
        if (hc.available) {
            ReverseExportBlock(
                ui = reverse,
                foregroundGranted = hc.granted,
                onMaster = onReverseMaster,
                onMetric = onReverseMetric,
                onBackfill = onReverseBackfill,
            )
        }
    }
}

/**
 * The "From Garmin to Health Connect" block (task
 * tefal2garmin-reverse-export-l9k.5): the master switch in the style of
 * [SyncToggleRow] with a one-sentence summary under it; while the export
 * is on, one switch row per metric with its one-line reason (the switch
 * disabled when the record type is unsupported here), the tonal backfill
 * button - enabled while a selected metric can sync, the foreground reads
 * are granted (the shared pass needs them) and no pass runs - and the
 * last-export lines. Every tap asks the view model first; it either
 * applied the change or returned the permissions to request.
 */
@Composable
private fun ReverseExportBlock(
    ui: ReverseBlockUi,
    foregroundGranted: Boolean,
    onMaster: () -> Unit,
    onMetric: (ReverseMetric) -> Unit,
    onBackfill: () -> Unit,
) {
    Spacer(modifier = Modifier.height(12.dp))
    ToggleRow(
        label = stringResource(R.string.reverse_block_title),
        checked = ui.enabled,
        onToggle = onMaster,
    )
    Text(
        text = stringResource(R.string.reverse_block_summary),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (!ui.enabled) return

    ui.rows.forEach { row ->
        Spacer(modifier = Modifier.height(4.dp))
        ReverseMetricRow(row = row, onMetric = onMetric)
    }
    Spacer(modifier = Modifier.height(8.dp))
    EhgButton(
        text = stringResource(R.string.reverse_backfill),
        onClick = onBackfill,
        enabled = ui.anyCanSync && foregroundGranted && !ui.syncing,
        tonal = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(modifier = Modifier.height(8.dp))
    QuietLine(stringResource(R.string.reverse_records_written, ui.recordsWritten))
    QuietLine(
        ui.lastPassEpochMs?.let { epoch -> stringResource(R.string.reverse_last_export, timeAgoText(epoch)) }
            ?: stringResource(R.string.reverse_not_yet)
    )
}

/** One metric's switch: the label as the row, its reason under it, the switch off-limits when unsupported. */
@Composable
private fun ReverseMetricRow(row: ReverseMetricRowUi, onMetric: (ReverseMetric) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        ToggleRow(
            label = stringResource(reverseMetricLabel(row.metric)),
            checked = row.selected,
            enabled = row.supported,
            onToggle = { onMetric(row.metric) },
        )
        row.hintRes?.let { hintRes ->
            Text(
                text = row.hintArg?.let { arg -> stringResource(hintRes, arg) } ?: stringResource(hintRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * A switch row: the row and the switch both toggle; a disabled switch
 * takes the row's click with it. The shape of the "Sync with Health
 * Connect" toggle, shared with the reverse export's switches.
 */
@Composable
private fun ToggleRow(
    label: String,
    checked: Boolean,
    onToggle: () -> Unit,
    enabled: Boolean = true,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (enabled) Modifier.clickable(onClick = onToggle) else Modifier)
            .padding(vertical = 8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = checked, onCheckedChange = { onToggle() }, enabled = enabled)
    }
}

/** A small secondary line inside a card (the block's last-export lines). */
@Composable
private fun QuietLine(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** A stamp relative to now; one within the minute or ahead of the clock reads as "just now". */
@Composable
private fun timeAgoText(epochMs: Long): String {
    val (res, count) = timeAgoRes(epochMs, System.currentTimeMillis())
        ?: return stringResource(R.string.reverse_time_just_now)
    return stringResource(res, count)
}

/**
 * Health Connect status line — the same presentation as Home's (consistent
 * insufficient-access across entry points). Pure status; the install/update
 * action and the grant live on their own controls below.
 */
@Composable
private fun HcStatusRow(hc: HcGroupState) {
    val status = hcStatusLineUi(checking = hc.checking, available = hc.available, granted = hc.granted)
    StatusRow(
        label = stringResource(status.labelRes),
        leadingIcon = status.icon,
    )
}

/**
 * The "Sync with Health Connect" toggle (Health Connect onboarding UX
 * guideline): checked when the foreground read set is granted. Tapping it
 * while granted never revokes anything in-app - Health Connect owns
 * revocation - and while ungranted it requests the permission screen (or,
 * after two cancellations, the provider's settings).
 */
@Composable
private fun SyncToggleRow(hc: HcGroupState, onToggle: () -> Unit) {
    ToggleRow(
        label = stringResource(R.string.settings_hc_sync_toggle),
        checked = hc.granted,
        onToggle = onToggle,
    )
}

/**
 * Blood pressure / hydration note (relocated from Home, task
 * ui-settings-restructure): a collapsed [InfoNote] over the long
 * explanation. The "tap to allow" line rides in the InfoNote's
 * always-visible action slot - an ungranted permission's grant action
 * must never hide behind the disclosure (epic anti-pattern). Once granted
 * the permission screen returns at once, so a tap would look dead: the
 * action disappears and the note collapses to its quiet title.
 */
@Composable
private fun OptionalPermissionNote(
    titleRes: Int,
    noteRes: Int,
    tapRes: Int,
    granted: Boolean,
    onRequest: () -> Unit,
) {
    InfoNote(
        title = stringResource(titleRes),
        action = if (granted) null else {
            {
                Text(
                    text = stringResource(tapRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onRequest)
                        .padding(vertical = 2.dp),
                )
            }
        },
    ) {
        Text(
            text = stringResource(noteRes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// --------------------------------------------------------------------- //
//  About                                                                //
// --------------------------------------------------------------------- //

/**
 * The About card. The updater's block and its two diagnostics rows render
 * only when [updates] is non-null - a build with the distribution switch
 * off (R8) shows no updater UI at all.
 */
@Composable
private fun AboutGroup(viewModel: SettingsViewModel, about: AboutGroupState?, updates: AppUpdates?) {
    val context = LocalContext.current
    val state = about ?: AboutGroupState("", 0, 0, null, emptyList())
    SectionHeader(text = stringResource(R.string.settings_about_title), subtle = true)
    Spacer(modifier = Modifier.height(8.dp))
    SectionCard(modifier = Modifier.fillMaxWidth()) {
        LabeledValue(
            label = stringResource(R.string.settings_about_version),
            value = state.appVersion,
        )
        // The self-update block (R6), right under the version it updates.
        updates?.let {
            Spacer(modifier = Modifier.height(12.dp))
            AppUpdateBlock(updates = it)
        }
        Spacer(modifier = Modifier.height(12.dp))
        StatusRow(
            label = stringResource(R.string.settings_about_source),
            value = SOURCE_URL,
            onClick = {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, SOURCE_URL.toUri()))
                } catch (e: ActivityNotFoundException) {
                    // No browser - the URL stays readable as the row's value.
                }
            },
        )
        Spacer(modifier = Modifier.height(12.dp))
        // The not-a-medical-device disclaimer (Google Play health-content
        // policy, task tefal2garmin-play-disclaimer-kp6): always visible in
        // the About group's first paint - never behind a disclosure.
        Text(
            text = stringResource(R.string.settings_about_disclaimer),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(12.dp))
        // Read-only diagnostics (dedup journal sizes, sync anchors) behind
        // a collapsed disclosure: service detail, not first-read content.
        InfoNote(title = stringResource(R.string.settings_diag_title)) {
            LabeledValue(
                label = stringResource(R.string.settings_diag_weighin_journal),
                value = state.weighInJournalCount.toString(),
            )
            Spacer(modifier = Modifier.height(12.dp))
            LabeledValue(
                label = stringResource(R.string.settings_diag_bp_journal),
                value = state.bpJournalCount.toString(),
            )
            Spacer(modifier = Modifier.height(12.dp))
            LabeledValue(
                label = stringResource(R.string.settings_diag_last_weighin_sync),
                value = formatDateTime(state.lastWeighInSyncEpochMs)
                    ?: stringResource(R.string.hc_never_synced),
            )
            // The updater's rows ride with the diagnostics, in the same
            // build that carries the updater (R8): never checked / no
            // error read as "never" / "none".
            if (updates != null) {
                Spacer(modifier = Modifier.height(12.dp))
                LabeledValue(
                    label = stringResource(R.string.settings_diag_last_update_check),
                    value = formatDateTime(state.lastUpdateCheckEpochMs)
                        ?: stringResource(R.string.update_diag_never),
                )
                Spacer(modifier = Modifier.height(12.dp))
                LabeledValue(
                    label = stringResource(R.string.settings_diag_update_error),
                    value = state.lastUpdateError ?: stringResource(R.string.update_diag_none),
                )
            }
            // The reverse export's per-metric rows (task ...l9k.5): what was
            // written, when it last succeeded and how it last failed; a
            // schema change adds its keys-only digest as a small line.
            state.reverseDiagnostics.forEach { row ->
                Spacer(modifier = Modifier.height(12.dp))
                LabeledValue(
                    label = stringResource(row.labelRes),
                    value = row.statusText,
                )
                row.digest?.let { digest ->
                    Text(
                        text = digest,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            state.readAnchors.forEach { anchor ->
                Spacer(modifier = Modifier.height(12.dp))
                val name = anchorName(viewModel, anchor)
                LabeledValue(
                    label = stringResource(
                        R.string.settings_diag_last_read,
                        name.primary,
                    ),
                    value = formatDateTimeSec(anchor.anchorEpochSec)
                        ?: stringResource(R.string.hc_never_synced),
                )
                name.secondary?.let { secondary ->
                    Text(
                        text = secondary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * The anchor row's source name — the same inverted shared naming rule as
 * the Connections rows ([sourceNameUi]): the type's human name in the
 * label, the raw BLE identity as the quiet line under it.
 */
@Composable
private fun anchorName(viewModel: SettingsViewModel, anchor: SourceReadAnchor) =
    sourceNameUi(
        anchor.address,
        anchor.name,
        viewModel.typeOf(anchor.sourceTypeId)?.displayNameRes,
    )

// --------------------------------------------------------------------- //
//  Shared bits                                                          //
// --------------------------------------------------------------------- //

/**
 * Backfill window picker (relocated from Home - it belongs with the
 * weigh-in/Health Connect sync context). Health Connect only serves about
 * 30 days of history to an app without the history-read permission, hence
 * the cap. The durations stay index-aligned with R.array.backfill_windows.
 * Picking a window IS the confirm action, so the dialog's only button is
 * Cancel (task ui-settings-restructure dropped the empty confirm slot the
 * old copy carried). One picker for both backfills; [titleRes] names whose
 * window is picked (the weigh-ins' or the reverse export's).
 */
@Composable
private fun BackfillDialog(
    titleRes: Int,
    onDismiss: () -> Unit,
    onWindowSelected: (Duration) -> Unit,
) {
    val backfillWindows = listOf(
        Duration.ofDays(1),
        Duration.ofDays(7),
        Duration.ofDays(30),
    )
    val labels = stringArrayResource(R.array.backfill_windows)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(titleRes)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                labels.forEachIndexed { index, label ->
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable { onWindowSelected(backfillWindows[index]) }
                            .padding(vertical = 8.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}

/** The Health Connect "Manage access" deep link: the provider's settings screen. */
private fun openHcSettings(context: Context) {
    try {
        context.startActivity(Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS))
    } catch (e: ActivityNotFoundException) {
        // No Health Connect to manage - the store is the honest answer.
        openHealthConnectInPlayStore(context)
    }
}

/**
 * Opens the Health Connect provider page in Play Store — the action for
 * NotInstalled and NeedsUpdate (the market:// scheme first, the https URL
 * as the fallback for devices without the Play app).
 */
private fun openHealthConnectInPlayStore(context: Context) {
    val marketIntent = Intent(
        Intent.ACTION_VIEW,
        "market://details?id=$HC_PROVIDER_PACKAGE".toUri()
    )
    try {
        context.startActivity(marketIntent)
    } catch (e: ActivityNotFoundException) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, HC_PROVIDER_PLAY_URL.toUri()))
        } catch (e2: ActivityNotFoundException) {
            // Neither market nor browser - nothing sensible left to open.
        }
    }
}

