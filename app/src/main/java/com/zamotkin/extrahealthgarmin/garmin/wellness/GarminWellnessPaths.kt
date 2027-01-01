package com.zamotkin.extrahealthgarmin.garmin.wellness

import java.time.LocalDate

/**
 * Request paths of the Garmin Connect wellness sources the reverse export
 * reads (HRV, VO2 max, nightly sleep), and the range splitting their range
 * requests come in. Every path is relative to the connectapi base URL that
 * `GarminAuthClient.apiGet` prepends; dates print as ISO `yyyy-MM-dd`.
 */
object GarminWellnessPaths {

    /** Longest span, in days, one range request covers. */
    const val RANGE_CHUNK_DAYS = 28

    /** HRV summaries for the inclusive [from]..[to] range. */
    fun hrvRange(from: LocalDate, to: LocalDate): String = "/hrv-service/hrv/daily/$from/$to"

    /** VO2 max estimates (running and cycling) for the inclusive [from]..[to] range. */
    fun vo2MaxRange(from: LocalDate, to: LocalDate): String = "/metrics-service/metrics/maxmet/daily/$from/$to"

    /** One night's sleep data for the given [date]. */
    fun sleepNight(date: LocalDate): String = "/sleep-service/sleep/dailySleepData?date=$date"

    /**
     * Splits the inclusive range [from]..[to] into consecutive inclusive
     * pieces of at most [RANGE_CHUNK_DAYS] days: the first piece starts at
     * [from], the last ends at [to], no day is requested twice or skipped.
     * An empty range ([from] after [to]) has no pieces.
     */
    fun chunks(from: LocalDate, to: LocalDate): List<Pair<LocalDate, LocalDate>> {
        if (from > to) return emptyList()
        val pieces = mutableListOf<Pair<LocalDate, LocalDate>>()
        var start = from
        while (start <= to) {
            val end = minOf(start.plusDays(RANGE_CHUNK_DAYS - 1L), to)
            pieces.add(start to end)
            start = end.plusDays(1)
        }
        return pieces
    }
}
