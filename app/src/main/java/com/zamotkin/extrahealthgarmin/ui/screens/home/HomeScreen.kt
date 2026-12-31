package com.zamotkin.extrahealthgarmin.ui.screens.home

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.zamotkin.extrahealthgarmin.R
import com.zamotkin.extrahealthgarmin.ui.GarminUploadStatus
import com.zamotkin.extrahealthgarmin.ui.MainUiState
import com.zamotkin.extrahealthgarmin.ui.MainViewModel
import com.zamotkin.extrahealthgarmin.ui.WeighInHeroUi
import com.zamotkin.extrahealthgarmin.ui.common.StatusTone
import com.zamotkin.extrahealthgarmin.ui.common.formatDateTime
import com.zamotkin.extrahealthgarmin.ui.common.garminStatusLineUi
import com.zamotkin.extrahealthgarmin.ui.common.hcStatusLineUi
import com.zamotkin.extrahealthgarmin.ui.kit.components.EhgButton
import com.zamotkin.extrahealthgarmin.ui.kit.components.HeroMetric
import com.zamotkin.extrahealthgarmin.ui.kit.components.SectionHeader
import com.zamotkin.extrahealthgarmin.ui.kit.components.UploadSummaryText
import com.zamotkin.extrahealthgarmin.ui.uploadSummary
import kotlinx.coroutines.delay
import java.util.Locale

/** How long a terminal upload outcome stays visible before it fades out. */
private const val OUTCOME_LINGER_MS = 9_000L

/**
 * Home tab — the data-first dashboard (epic minimalist-ui-restructure,
 * task ui-home-dashboard): the last weigh-in as a bare hero metric
 * (large tabular weight, quiet body-fat/BMI and timestamp lines, no card),
 * one quiet service-status line where "ok" is nearly invisible and problems
 * are loud, a TRANSIENT upload outcome that appears with a sync pass and
 * fades away, and the single primary action "Sync now".
 *
 * Full statuses and management stay in Settings — Home duplicates none of
 * it. The hero data is the read-only [MainUiState.lastWeighIn] projection
 * (MainViewModel/HealthSyncFacade.lastWeighIn); the transient outcome is a
 * pure UI concern — local state plus a [LaunchedEffect] timer, no
 * ViewModel semantics. All logic stays in [MainViewModel]; this file only
 * renders [MainUiState].
 */
@Composable
fun HomeScreen(
    viewModel: MainViewModel,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.observeAsState()
    val s = state ?: MainUiState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        SectionHeader(text = stringResource(R.string.app_name), centered = true)

        // Generous air before the data — the hero is the screen.
        Spacer(modifier = Modifier.height(40.dp))
        HeroArea(s)

        Spacer(modifier = Modifier.height(32.dp))
        HorizontalDivider(modifier = Modifier.fillMaxWidth())
        Spacer(modifier = Modifier.height(12.dp))

        QuietStatusArea(s)
        TransientOutcome(s)

        Spacer(modifier = Modifier.height(20.dp))
        val canSync =
            s.hcAvailable == true && s.hcPermissionsGranted && !s.hcSyncRunning
        // Haptic confirm on the primary action (task xlg.8): the tap that
        // starts the sync pass acknowledges itself.
        val haptics = LocalHapticFeedback.current
        EhgButton(
            text = stringResource(R.string.sync_now),
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                viewModel.syncNow()
            },
            enabled = canSync,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * The hero block: the last weigh-in straight on the background. While no
 * read has completed yet (first frames, or Health Connect broken) nothing
 * renders — the status line owns that explanation; once a read completed
 * with no weigh-in at all, the honest empty message shows. No skeletons.
 */
@Composable
private fun HeroArea(s: MainUiState) {
    val hero = s.lastWeighIn
    when {
        hero != null -> HeroMetric(
            value = formatDecimal(hero.weightKg),
            unit = stringResource(R.string.home_hero_weight_unit),
            secondaryLine = heroSecondaryLine(hero),
            timestampLine = formatDateTime(hero.timestampEpochMs),
        )
        s.lastWeighInLoaded -> Text(
            text = stringResource(R.string.home_hero_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** "Fat 21.9% · BMI 24.6" — only the parts the weigh-in actually has. */
@Composable
private fun heroSecondaryLine(hero: WeighInHeroUi): String? {
    val parts = buildList {
        hero.percentFat?.let { add(stringResource(R.string.home_hero_fat, formatDecimal(it))) }
        hero.bmi?.let { add(stringResource(R.string.home_hero_bmi, formatDecimal(it))) }
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(separator = " · ")
}

/**
 * The compressed service status: one nearly invisible line when
 * everything is connected, one clearly visible error-colored line per
 * problem otherwise — derived from the shared status mappers (tone drives
 * the quiet/loud split; Settings renders the same mappings with icons).
 * A text line with a leading icon at most — never a chip (chips are
 * action containers; this status offers no action).
 */
@Composable
private fun QuietStatusArea(s: MainUiState) {
    val hc = hcStatusLineUi(
        checking = s.hcAvailable == null,
        available = s.hcAvailable == true,
        granted = s.hcPermissionsGranted,
    )
    val garmin = garminStatusLineUi(s.garminConnected)
    val problems = listOf(hc, garmin).filter { it.tone == StatusTone.PROBLEM }
    when {
        problems.isNotEmpty() -> problems.forEach { status ->
            ProblemStatusLine(stringResource(status.labelRes))
        }
        // Checking is transient and quiet — no icon noise for non-problems.
        hc.tone == StatusTone.CHECKING -> QuietStatusLine(stringResource(hc.labelRes))
        else -> QuietStatusLine(stringResource(R.string.home_status_all_ok))
    }
}

/** The "ok" line: small secondary text, centered, no icon — nearly invisible. */
@Composable
private fun QuietStatusLine(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** A problem line: error color, warning icon — impossible to overlook. */
@Composable
private fun ProblemStatusLine(text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(
            imageVector = Icons.Filled.Warning,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

/**
 * The TRANSIENT upload outcome: progress plus a note while a pass runs,
 * the outcome line for [OUTCOME_LINGER_MS] after it goes terminal, then
 * gone; nothing before the first pass. Purely local UI state — a
 * [LaunchedEffect] keyed on the status re-arms the timer for every new
 * pass; MainViewModel keeps its permanent semantics untouched.
 */
@Composable
private fun TransientOutcome(s: MainUiState) {
    val uploadStatus = s.uploadStatus
    var outcomeVisible by remember { mutableStateOf(false) }
    LaunchedEffect(uploadStatus, s.uploadedCount, s.totalRecords) {
        if (uploadStatus != null && uploadStatus != GarminUploadStatus.UPLOADING) {
            outcomeVisible = true
            delay(OUTCOME_LINGER_MS)
            outcomeVisible = false
        }
    }

    val uploading = uploadStatus == GarminUploadStatus.UPLOADING
    val summary = if (uploading || outcomeVisible) s.uploadSummary() else null
    if (summary == null) return

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Spacer(modifier = Modifier.height(20.dp))
        if (uploading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Spacer(modifier = Modifier.height(8.dp))
        }
        UploadSummaryText(
            summary = summary,
            centered = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** One decimal, locale-aware separator — how scales display values. */
private fun formatDecimal(value: Float): String =
    String.format(Locale.getDefault(), "%.1f", value)
