package com.zamotkin.extrahealthgarmin.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [UpdateThrottle.isDue]: never more often than twelve hours, a clock that
 * moved backwards makes the check due at once, and the rate-limit retry
 * time holds the check back.
 */
class UpdateThrottleTest {

    private val now = UpdateTestSupport.NOW_MS

    // ------------------------------------------------------------------ //
    //  Spec scenarios (names match the task's TDD list 1:1)              //
    // ------------------------------------------------------------------ //

    @Test
    fun `never_checked_is_due`() {
        assertTrue(UpdateThrottle.isDue(lastCheckEpochMs = null, nowEpochMs = now))
    }

    @Test
    fun `checked_recently_is_not_due`() {
        assertFalse(UpdateThrottle.isDue(now - UpdateThrottle.INTERVAL_MS + 1, now))
        assertFalse(UpdateThrottle.isDue(now, now))
    }

    @Test
    fun `checked_twelve_hours_ago_is_due`() {
        assertTrue(UpdateThrottle.isDue(now - UpdateThrottle.INTERVAL_MS, now))
        assertTrue(UpdateThrottle.isDue(now - UpdateThrottle.INTERVAL_MS - 1, now))
    }

    @Test
    fun `clock_moved_backwards_is_due`() {
        assertTrue(UpdateThrottle.isDue(now + 1, now))
        assertTrue(UpdateThrottle.isDue(now + UpdateThrottle.INTERVAL_MS, now))
    }

    @Test
    fun `not_before_blocks_until_the_retry_time`() {
        val retryAt = now + 60L * 60L * 1000L

        assertFalse("never checked, but still rate limited", UpdateThrottle.isDue(null, now, notBeforeEpochMs = retryAt))
        assertFalse("interval over, but still rate limited", UpdateThrottle.isDue(now - UpdateThrottle.INTERVAL_MS, now, retryAt))
        assertTrue("exactly at the retry time the check is due", UpdateThrottle.isDue(null, now, notBeforeEpochMs = now))
        assertTrue(UpdateThrottle.isDue(null, retryAt, notBeforeEpochMs = retryAt))
    }

    // ------------------------------------------------------------------ //
    //  The interval                                                        //
    // ------------------------------------------------------------------ //

    @Test
    fun `interval_is_twelve_hours`() {
        assertEquals(12L * 60L * 60L * 1000L, UpdateThrottle.INTERVAL_MS)
    }
}
