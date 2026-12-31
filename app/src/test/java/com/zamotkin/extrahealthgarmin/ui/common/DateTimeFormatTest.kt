package com.zamotkin.extrahealthgarmin.ui.common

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
}
