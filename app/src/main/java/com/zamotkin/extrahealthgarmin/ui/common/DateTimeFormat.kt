package com.zamotkin.extrahealthgarmin.ui.common

import com.zamotkin.extrahealthgarmin.R
import java.text.DateFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date
import java.util.Locale

/**
 * The app's one date/time rendering (task
 * tefal2garmin-ui-shared-rendering-layer-ucq, epic
 * minimalist-ui-restructure), previously per-screen copies with the
 * sec-vs-millis unit split baked in differently each time. Styles are the
 * contract - SHORT date-time, MEDIUM dates, SHORT times; the locale is a
 * parameter so tests pin it. Nullable instants format to null: callers own
 * their placeholders. Not composables - call sites render the result.
 */

/** Epoch millis -> short localized date-time (SHORT/SHORT), or null. */
fun formatDateTime(epochMs: Long?, locale: Locale = Locale.getDefault()): String? =
    epochMs?.let {
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale).format(Date(it))
    }

/** Epoch seconds -> short localized date-time (SHORT/SHORT), or null. */
fun formatDateTimeSec(timestampEpochSec: Long?, locale: Locale = Locale.getDefault()): String? =
    formatDateTime(timestampEpochSec?.let { it * 1000L }, locale)

/** Epoch millis -> medium localized date. */
fun formatDate(epochMs: Long, locale: Locale = Locale.getDefault()): String =
    DateFormat.getDateInstance(DateFormat.MEDIUM, locale).format(Date(epochMs))

/** Epoch day -> medium localized date (the readings list's day headers). */
fun formatDateFromEpochDay(epochDay: Long, locale: Locale = Locale.getDefault()): String =
    LocalDate.ofEpochDay(epochDay)
        .format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))

/** Epoch seconds -> short localized time (the readings list's row times). */
fun formatTimeSec(timestampEpochSec: Long, locale: Locale = Locale.getDefault()): String =
    DateFormat.getTimeInstance(DateFormat.SHORT, locale).format(Date(timestampEpochSec * 1000L))

/**
 * Epoch millis -> "how long ago": a string resource and the count to format
 * it with - "just now" under a minute, then minutes under an hour, hours
 * under a day and days (task tefal2garmin-reverse-export-l9k.5; the
 * reverse export's hints and Home line). Pure elapsed time on purpose: no
 * calendar and no zone, so midnight and the DST jump never change the
 * answer. `null` for a stamp in the future (a clock that drifted): the
 * callers show "just now", never a negative count. Not a composable - the
 * call sites resolve the resource.
 */
fun timeAgoRes(epochMs: Long, nowEpochMs: Long): Pair<Int, Long>? {
    val elapsed = nowEpochMs - epochMs
    return when {
        elapsed < 0L -> null
        elapsed < AGO_MINUTE_MS -> R.string.reverse_time_just_now to 0L
        elapsed < AGO_HOUR_MS -> R.string.reverse_time_minutes to (elapsed / AGO_MINUTE_MS)
        elapsed < AGO_DAY_MS -> R.string.reverse_time_hours to (elapsed / AGO_HOUR_MS)
        else -> R.string.reverse_time_days to (elapsed / AGO_DAY_MS)
    }
}

private const val AGO_MINUTE_MS = 60_000L
private const val AGO_HOUR_MS = 3_600_000L
private const val AGO_DAY_MS = 86_400_000L
