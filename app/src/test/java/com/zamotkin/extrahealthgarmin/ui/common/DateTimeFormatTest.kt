package com.zamotkin.extrahealthgarmin.ui.common

import com.zamotkin.extrahealthgarmin.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.Locale
import java.util.TimeZone

/**
 * [DateTimeFormat] tests (task tefal2garmin-ui-shared-rendering-layer-ucq,
 * epic minimalist-ui-restructure): the app's one date/time rendering,
 * previously per-screen copies. The timezone is pinned to UTC so the
 * expectations hold on any host; exact time-string joins vary between JDK
 * locale providers, so the assertions pin the contract instead: null-in ->
 * null-out, the SHORT/medium STYLE, the sec-vs-millis unit, and the locale
 * argument actually being used.
 */
class DateTimeFormatTest {

    private val originalTimeZone = TimeZone.getDefault()

    @Before
    fun pinUtc() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }

    @After
    fun restoreTimeZone() {
        TimeZone.setDefault(originalTimeZone)
    }

    @Test
    fun `null instants format to null`() {
        assertNull(formatDateTime(null, Locale.US))
        assertNull(formatDateTimeSec(null, Locale.US))
    }

    @Test
    fun `millis render a short date-time in the requested locale`() {
        // 1970-01-11T00:00:01Z: the "1/11/70" prefix pins the SHORT date
        // style - a MEDIUM/LONG drift changes it.
        val formatted = formatDateTime(864_000_001L, Locale.US)
        assertNotNull(formatted)
        assertTrue(formatted!!.startsWith("1/11/70"))
    }

    @Test
    fun `the date-time format carries a time component`() {
        // Guards against a silent slide to date-only formatting.
        assertNotEquals(formatDate(864_000_001L, Locale.US), formatDateTime(864_000_001L, Locale.US))
    }

    @Test
    fun `seconds route through the millis path`() {
        // The unit mix-up is the classic bug this shared API exists to end.
        assertEquals(formatDateTime(864_000_000L, Locale.US), formatDateTimeSec(864_000L, Locale.US))
    }

    @Test
    fun `the locale argument is honored`() {
        // Catches the default-locale leak: RU short dates are dotted.
        assertNotEquals(
            formatDateTime(0L, Locale.US),
            formatDateTime(0L, Locale.forLanguageTag("ru"))
        )
    }

    @Test
    fun `millis render a medium date`() {
        assertEquals("Jan 11, 1970", formatDate(864_000_001L, Locale.US))
    }

    @Test
    fun `epoch days render the same medium date`() {
        assertEquals("Jan 11, 1970", formatDateFromEpochDay(10L, Locale.US))
    }

    @Test
    fun `seconds render a short time`() {
        // 1970-01-02T01:01:01Z -> the "1:01" time part.
        assertTrue(formatTimeSec(90_061L, Locale.US).contains("1:01"))
    }

    // ------------------------------------------------------------------ //
    //  Relative time (task tefal2garmin-reverse-export-l9k.5)             //
    // ------------------------------------------------------------------ //

    private val minute = 60_000L
    private val hour = 3_600_000L
    private val day = 86_400_000L

    /** Catches an off-by-one at every unit boundary, or a "0 min ago" for a stamp seconds old. */
    @Test
    fun `minutes_hours_days_boundaries`() {
        val now = 1_700_000_000_000L
        assertEquals(R.string.reverse_time_just_now to 0L, timeAgoRes(now, now))
        assertEquals(R.string.reverse_time_just_now to 0L, timeAgoRes(now - 59_999L, now))
        assertEquals(R.string.reverse_time_minutes to 1L, timeAgoRes(now - minute, now))
        assertEquals(R.string.reverse_time_minutes to 59L, timeAgoRes(now - (hour - 1L), now))
        assertEquals(R.string.reverse_time_hours to 1L, timeAgoRes(now - hour, now))
        assertEquals(R.string.reverse_time_hours to 23L, timeAgoRes(now - (day - 1L), now))
        assertEquals(R.string.reverse_time_days to 1L, timeAgoRes(now - day, now))
        assertEquals(R.string.reverse_time_days to 400L, timeAgoRes(now - 400L * day, now))
    }

    /** Catches a clock-skewed future stamp rendering as "-1 min ago": the caller shows "just now" instead. */
    @Test
    fun `future_timestamp_by_a_second_is_not_negative`() {
        val now = 1_700_000_000_000L
        assertNull(timeAgoRes(now + 1_000L, now))
        assertNull(timeAgoRes(now + 1L, now))
    }

    /**
     * Catches a calendar-aware "yesterday" that would make a stamp ten
     * minutes before midnight read differently after it, or a zone-aware
     * computation drifting across the DST jump: the helper is pure elapsed
     * millis, so the answer is the same in every zone.
     */
    @Test
    fun `midnight_and_dst_boundaries_do_not_change_the_elapsed_time`() {
        // 2027-03-28 00:55Z -> 01:05Z: ten minutes before midnight UTC on
        // the clock, and across Berlin's 02:00 -> 03:00 jump on that date.
        val before = java.time.Instant.parse("2027-03-28T00:55:00Z").toEpochMilli()
        val after = java.time.Instant.parse("2027-03-28T01:05:00Z").toEpochMilli()
        val expected = R.string.reverse_time_minutes to 10L

        assertEquals(expected, timeAgoRes(before, after))
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"))
        assertEquals(expected, timeAgoRes(before, after))
        TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Kiritimati"))
        assertEquals("the day line moves the calendar date, not the elapsed time", expected, timeAgoRes(before, after))
    }
}
