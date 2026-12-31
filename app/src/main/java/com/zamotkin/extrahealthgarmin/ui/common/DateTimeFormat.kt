package com.zamotkin.extrahealthgarmin.ui.common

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
