package com.zamotkin.extrahealthgarmin.ui.screens.measurements

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.zamotkin.extrahealthgarmin.R
import com.zamotkin.extrahealthgarmin.ui.common.BloodPressureCategory
import com.zamotkin.extrahealthgarmin.ui.common.formatDateFromEpochDay
import com.zamotkin.extrahealthgarmin.ui.common.formatDateTimeSec
import com.zamotkin.extrahealthgarmin.ui.common.formatTimeSec
import com.zamotkin.extrahealthgarmin.ui.common.sourceDisplayName
import com.zamotkin.extrahealthgarmin.ui.kit.components.EhgButton
import com.zamotkin.extrahealthgarmin.ui.kit.components.EmptyState
import com.zamotkin.extrahealthgarmin.ui.kit.components.HeroMetric
import com.zamotkin.extrahealthgarmin.ui.kit.components.SectionCard
import com.zamotkin.extrahealthgarmin.ui.kit.components.SectionHeader
import com.zamotkin.extrahealthgarmin.ui.kit.theme.LocalEhgBpCategoryColors

/**
 * The Measurements page (task tefal2garmin-app-redesign-v3-xlg.6, epic R6):
 * one blood-pressure page absorbing the old Omron dashboard - one slim
 * card per connected source (name, the source's last reading as a hero,
 * Read now; task ui-measurements-slim, epic minimalist-ui-restructure)
 * over the day-grouped readings of every source. Each reading row is one
 * line by owner request: the AHA/ACC 2017 category dot, unit-less sys/dia
 * plus pulse, the time right-aligned, MOV/IHB badges - no per-row source
 * attribution or sync state (the source cards above carry both stories;
 * the sync DATA is untouched). Large histories open on a capped window
 * with "show more".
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

                    is MeasurementsEntry.Reading -> ReadingRow(entry = entry)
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
 * One compact reading line (owner request, folded into the category-dot
 * work): the reading's AHA/ACC 2017 category as a leading [CategoryDot],
 * ONE primary line - unit-less sys/dia (the hero and the source cards
 * carry mmHg; a list of dozens of rows does not) plus the pulse when
 * present - and the time right-aligned on that same line in quiet
 * secondary styling. The per-row source attribution and Garmin sync-state
 * chip are gone by owner decision: the source cards above name the
 * sources, and sync state stays in the data (uploads are unchanged) -
 * this is a presentation change only. MOV/IHB badges keep their place at
 * the right edge: compact TEXT labels, never color alone (WCAG 1.4.1;
 * they render only when true but stay compiled-in and semantically
 * labeled).
 */
@Composable
private fun ReadingRow(entry: MeasurementsEntry.Reading) {
    val reading = entry.reading
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        CategoryDot(
            category = BloodPressureCategory.classify(reading.systolic, reading.diastolic)
        )
        Spacer(modifier = Modifier.width(8.dp))
        val values = stringResource(
            R.string.measurement_bp_value,
            reading.systolic,
            reading.diastolic
        )
        Text(
            text = if (reading.pulse > 0) {
                values + " · " +
                    stringResource(R.string.measurement_reading_pulse, reading.pulse)
            } else {
                values
            },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        if (reading.mov) {
            ReadingBadge(R.string.measurement_badge_mov)
            Spacer(modifier = Modifier.width(4.dp))
        }
        if (reading.ihb) {
            ReadingBadge(R.string.measurement_badge_ihb)
            Spacer(modifier = Modifier.width(4.dp))
        }
        Text(
            text = formatTimeSec(reading.timestampEpochSec),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * The reading's AHA/ACC 2017 category as a small quiet circle (owner
 * request): 10 dp of the theme's fixed category palette (light and dark
 * variants side by side in EhgTheme), vertically centered against the
 * reading's values. Color never carries the meaning alone (WCAG 1.4.1) -
 * the dot names the category through its content description, as the row's
 * badges do for MOV/IHB.
 */
@Composable
private fun CategoryDot(category: BloodPressureCategory, modifier: Modifier = Modifier) {
    val description = stringResource(category.labelRes)
    Box(
        modifier = modifier
            .size(CATEGORY_DOT_SIZE)
            .background(category.dotColor(), CircleShape)
            .semantics { contentDescription = description }
    )
}

/** The category's dot color - the fixed semantic palette, never wallpaper tones. */
@Composable
private fun BloodPressureCategory.dotColor(): Color {
    val colors = LocalEhgBpCategoryColors.current
    return when (this) {
        BloodPressureCategory.NORMAL -> colors.normal
        BloodPressureCategory.ELEVATED -> colors.elevated
        BloodPressureCategory.STAGE_1 -> colors.stage1
        BloodPressureCategory.STAGE_2 -> colors.stage2
        BloodPressureCategory.CRISIS -> colors.crisis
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

/** Diameter of the reading row's AHA/ACC 2017 category dot (owner request). */
private val CATEGORY_DOT_SIZE = 10.dp
