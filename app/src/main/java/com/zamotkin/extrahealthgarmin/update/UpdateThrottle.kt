package com.zamotkin.extrahealthgarmin.update

/**
 * Decides when the update check may run again: at most every [INTERVAL_MS],
 * so the unauthenticated GitHub feed (60 calls per hour) is never hammered.
 */
object UpdateThrottle {

    /** Twelve hours between two checks. */
    const val INTERVAL_MS = 12 * 60 * 60 * 1000L

    /**
     * True when a check is due: never checked before, or the clock moved
     * backwards since the last check (a stale timestamp must not silence the
     * check for a whole interval), or [INTERVAL_MS] has passed - and only
     * when `nowEpochMs >= notBeforeEpochMs`, the rate-limit retry time
     * carried over from an earlier [FeedResult.RateLimited].
     */
    fun isDue(lastCheckEpochMs: Long?, nowEpochMs: Long, notBeforeEpochMs: Long = 0L): Boolean {
        if (nowEpochMs < notBeforeEpochMs) return false
        if (lastCheckEpochMs == null) return true
        if (nowEpochMs < lastCheckEpochMs) return true
        return nowEpochMs - lastCheckEpochMs >= INTERVAL_MS
    }
}
