package com.zamotkin.extrahealthgarmin.ui.screens.measurements

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.zamotkin.extrahealthgarmin.R
import com.zamotkin.extrahealthgarmin.ui.common.formatDateFromEpochDay
import com.zamotkin.extrahealthgarmin.ui.common.formatDateTimeSec
import com.zamotkin.extrahealthgarmin.ui.common.formatTimeSec
import com.zamotkin.extrahealthgarmin.ui.common.sourceDisplayName
import com.zamotkin.extrahealthgarmin.ui.kit.components.EhgButton
import com.zamotkin.extrahealthgarmin.ui.kit.components.EmptyState
import com.zamotkin.extrahealthgarmin.ui.kit.components.HeroMetric
import com.zamotkin.extrahealthgarmin.ui.kit.components.SectionCard
import com.zamotkin.extrahealthgarmin.ui.kit.components.SectionHeader

/**
 * The Measurements page (task tefal2garmin-app-redesign-v3-xlg.6, epic R6):
 * one blood-pressure page absorbing the old Omron dashboard - one slim
 * card per connected source (name, the source's last reading as a hero,
 * Read now; task ui-measurements-slim, epic minimalist-ui-restructure)
 * over the day-grouped readings of every source (date/time, sys/dia,
 * pulse, synced-to-Garmin state, source attribution, MOV/IHB badges).
 * Large histories open on a capped window with "show more".
 *
 * The page exists only while a source is connected (epic R8): the scaffold
 * hides the tab when [MeasurementsViewModel.tabVisible] is false, so the
 * no-source empty state below is the defensive fallback for a stale
 * navigation, while a connected-but-empty source set shows the readings
 * empty state instead. All logic stays in [MeasurementsViewModel]; this
 * file renders its LiveData and forwards taps.
 */
@Composable
fun MeasurementsScreen(
    viewModel: MeasurementsViewModel,
    modifier: Modifier = Modifier,
) {
    val cards by viewModel.sourceCards.observeAsState(emptyList())
    val records by viewModel.records.observeAsState(MeasurementsListState(emptyList(), 0))

    if (cards.isEmpty()) {
        EmptyState(
            title = stringResource(R.string.measurements_empty_title),
            text = stringResource(R.string.measurements_empty_text),
            modifier = modifier
                .fillMaxSize()
                .wrapContentSize(Alignment.Center),
        )
        return
    }

    val readingsCount = records.entries.count { it is MeasurementsEntry.Reading } +
        records.hiddenReadingsCount

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = KEY_SCREEN_HEADER, contentType = CONTENT_TYPE_HEADER) {
            SectionHeader(text = stringResource(R.string.nav_measurements))
        }
        items(
            items = cards,
            key = { "${KEY_SOURCE_CARD}-${it.source.id}" },
            contentType = { CONTENT_TYPE_SOURCE_CARD },
        ) { card ->
            SourceCard(card = card, viewModel = viewModel)
        }
        item(key = KEY_COUNT_LINE, contentType = CONTENT_TYPE_HEADER) {
            Text(
                text = stringResource(R.string.measurement_readings_count, readingsCount),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (records.entries.isEmpty()) {
            // Sources are connected but nothing was read yet - distinct from
            // the no-source state above (there the tab is hidden entirely).
            item(key = KEY_EMPTY_READINGS, contentType = CONTENT_TYPE_HEADER) {
                EmptyState(
                    title = stringResource(R.string.measurements_empty_title),
                    text = stringResource(R.string.measurement_readings_empty_text),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            items(
                items = records.entries,
                key = { entry -> entry.key() },
                contentType = { entry -> entry.contentType() },
            ) { entry ->
                when (entry) {
                    is MeasurementsEntry.DayHeader -> DayHeaderText(entry.epochDay)

                    is MeasurementsEntry.Reading -> ReadingRow(
                        entry = entry,
                        sourceLabel = sourceDisplayName(
                            entry.source.address,
                            entry.source.name,
                            viewModel.typeOf(entry.source.sourceTypeId)?.displayNameRes,
                        ),
                    )
                }
            }
            if (records.hiddenReadingsCount > 0) {
                item(key = KEY_SHOW_MORE, contentType = CONTENT_TYPE_SHOW_MORE) {
                    EhgButton(
                        text = stringResource(
                            R.string.measurement_show_more,
                            records.hiddenReadingsCount
                        ),
                        onClick = viewModel::showMore,
                        tonal = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/**
 * One connected source, slimmed to a typography-first daily-reading card
 * (task ui-measurements-slim, epic minimalist-ui-restructure): at most
 * three persistent elements - the source name, the source's LAST blood
 * pressure as a hero (headline role with tabular figures; the reading
 * time and a pulse fragment fold into the hero's secondary line), and the
 * single primary action "Read now" with its transient status line. The
 * autosync toggle moved to the source detail; a source without readings
 * shows the honest "never read" line instead of a hero.
 */
@Composable
private fun SourceCard(card: SourceCardState, viewModel: MeasurementsViewModel) {
    val source = card.source
    val type = viewModel.typeOf(source.sourceTypeId)
    SectionCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = sourceDisplayName(source.address, source.name, type?.displayNameRes),
            style = MaterialTheme.typography.titleMedium,
        )
        card.lastReading?.let { hero ->
            SourceHero(hero)
        } ?: Text(
            text = stringResource(R.string.measurement_source_never_read),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        Spacer(modifier = Modifier.height(12.dp))
        // Haptic confirm on the primary action (task xlg.8): the tap that
        // starts the read pass acknowledges itself.
        val haptics = LocalHapticFeedback.current
        EhgButton(
            text = stringResource(R.string.measurement_read_now),
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                viewModel.readNow(source.id)
            },
            enabled = card.status != ReadNowState.Reading,
            modifier = Modifier.fillMaxWidth(),
        )
        StatusLine(card.status)
    }
}

/**
 * The card's hero: the source's last blood pressure, start-aligned in the
 * headline role (Home's hero keeps the bigger display role - same
 * component, parameterized). The reading time and - only when the reading
 * has one - the pulse fold into the secondary line.
 */
@Composable
private fun SourceHero(hero: BpReadingHeroUi) {
    HeroMetric(
        value = stringResource(R.string.measurement_bp_value, hero.systolic, hero.diastolic),
        unit = stringResource(R.string.measurement_bp_unit),
        secondaryLine = heroSecondaryLine(hero),
        valueStyle = MaterialTheme.typography.headlineMedium,
        horizontalAlignment = Alignment.Start,
        modifier = Modifier.padding(top = 8.dp),
    )
}

/** "2:32 PM · 64 bpm" - only the parts the reading actually has. */
@Composable
private fun heroSecondaryLine(hero: BpReadingHeroUi): String? {
    val parts = buildList {
        formatDateTimeSec(hero.timestampEpochSec)?.let { add(it) }
        // A zero pulse is absent, never a value to render (task
        // ui-measurements-slim SRE rule).
        if (hero.pulse > 0) add(stringResource(R.string.measurement_reading_pulse, hero.pulse))
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(separator = " · ")
}

/**
 * The source card's status line - the old dashboard's state-line pattern:
 * a progress line while a pass runs, the mapped terminal message after it.
 */
@Composable
private fun StatusLine(status: ReadNowState) {
    when (status) {
        ReadNowState.Idle -> Unit

        ReadNowState.Reading -> {
            Spacer(modifier = Modifier.height(8.dp))
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.measurement_read_running),
                style = MaterialTheme.typography.bodyMedium,
            )
        }

        is ReadNowState.Finished -> {
            Spacer(modifier = Modifier.height(8.dp))
            val message = buildString {
                val counters = status.counters
                append(
                    when {
                        counters != null -> stringResource(
                            R.string.measurement_read_pipeline_summary,
                            counters.uploaded,
                            counters.waiting,
                            counters.dropped
                        )

                        status.count != null ->
                            stringResource(status.messageRes, status.count)

                        else -> stringResource(status.messageRes)
                    }
                )
                status.detail?.let { append("\n").append(it) }
            }
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = if (status.isError) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.primary
                },
            )
        }
    }
}

/**
 * One compact reading line (absorbed from the old dashboard's ReadingRow,
 * tightened by task ui-measurements-slim): the prominent sys/dia + pulse
 * headline and the small time + source-attribution line on the left,
 * MOV/IHB badges and the Garmin sync state on the right - compact badges
 * that carry TEXT labels, never color alone (WCAG 1.4.1; MOV/IHB render
 * only when true but stay compiled-in and semantically labeled).
 */
@Composable
private fun ReadingRow(entry: MeasurementsEntry.Reading, sourceLabel: String) {
    val reading = entry.reading
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.weight(1f)) {
            val headline = stringResource(
                R.string.measurement_reading_sys_dia,
                reading.systolic,
                reading.diastolic
            )
            Text(
                text = if (reading.pulse > 0) {
                    headline + " · " +
                        stringResource(R.string.measurement_reading_pulse, reading.pulse)
                } else {
                    headline
                },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = formatTimeSec(reading.timestampEpochSec) + " · " + sourceLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (reading.mov) {
            ReadingBadge(R.string.measurement_badge_mov)
            Spacer(modifier = Modifier.width(4.dp))
        }
        if (reading.ihb) {
            ReadingBadge(R.string.measurement_badge_ihb)
            Spacer(modifier = Modifier.width(4.dp))
        }
        SyncStateBadge(synced = reading.synced)
    }
}

@Composable
private fun ReadingBadge(labelRes: Int) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

/** The Garmin upload state of one reading - text-labeled, color-supported. */
@Composable
private fun SyncStateBadge(synced: Boolean) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (synced) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        }
    ) {
        Text(
            text = stringResource(
                if (synced) R.string.measurement_state_synced
                else R.string.measurement_state_unsynced
            ),
            style = MaterialTheme.typography.labelSmall,
            color = if (synced) {
                MaterialTheme.colorScheme.onSecondaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun DayHeaderText(epochDay: Long) {
    Text(
        text = formatDateFromEpochDay(epochDay),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}

/** Stable LazyColumn key of one entry: the row's unique (source, timestamp, slot). */
private fun MeasurementsEntry.key(): String = when (this) {
    is MeasurementsEntry.DayHeader -> "${KEY_DAY}-$epochDay"
    is MeasurementsEntry.Reading ->
        "${KEY_READING}-${reading.sourceId}-${reading.timestampEpochSec}-${reading.userSlot}"
}

/** LazyColumn content type of one entry (composition reuse hint). */
private fun MeasurementsEntry.contentType(): String = when (this) {
    is MeasurementsEntry.DayHeader -> CONTENT_TYPE_DAY_HEADER
    is MeasurementsEntry.Reading -> CONTENT_TYPE_READING_ROW
}

private const val KEY_SCREEN_HEADER = "screen-header"
private const val KEY_SOURCE_CARD = "source-card"
private const val KEY_COUNT_LINE = "count-line"
private const val KEY_EMPTY_READINGS = "empty-readings"
private const val KEY_SHOW_MORE = "show-more"
private const val KEY_DAY = "day"
private const val KEY_READING = "reading"
private const val CONTENT_TYPE_HEADER = "header"
private const val CONTENT_TYPE_SOURCE_CARD = "source-card"
private const val CONTENT_TYPE_DAY_HEADER = "day-header"
private const val CONTENT_TYPE_READING_ROW = "reading-row"
private const val CONTENT_TYPE_SHOW_MORE = "show-more"
