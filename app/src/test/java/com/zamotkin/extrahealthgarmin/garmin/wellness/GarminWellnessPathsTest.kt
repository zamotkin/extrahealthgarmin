package com.zamotkin.extrahealthgarmin.garmin.wellness

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Request paths and range splitting of the reverse export. Catches an
 * off-by-one in the chunking (a day requested twice or skipped) and a
 * non-ISO date in a path (Garmin would 404).
 */
class GarminWellnessPathsTest {

    @Test
    fun `range_paths_are_inclusive_iso_dates`() {
        val from = LocalDate.parse("2026-01-01")
        val to = LocalDate.parse("2026-01-28")

        assertEquals("/hrv-service/hrv/daily/2026-01-01/2026-01-28", GarminWellnessPaths.hrvRange(from, to))
        assertEquals(
            "/metrics-service/metrics/maxmet/daily/2026-01-01/2026-01-28",
            GarminWellnessPaths.vo2MaxRange(from, to)
        )
    }

    @Test
    fun `thirty_days_split_into_28_and_2`() {
        assertEquals(
            listOf(
                LocalDate.parse("2026-01-01") to LocalDate.parse("2026-01-28"),
                LocalDate.parse("2026-01-29") to LocalDate.parse("2026-01-30")
            ),
            GarminWellnessPaths.chunks(LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-30"))
        )
    }

    @Test
    fun `twenty_eight_days_are_one_chunk`() {
        val from = LocalDate.parse("2026-01-01")

        assertEquals(
            listOf(from to LocalDate.parse("2026-01-28")),
            GarminWellnessPaths.chunks(from, LocalDate.parse("2026-01-28"))
        )
        assertEquals(
            "a 29th day starts a second chunk",
            listOf(from to LocalDate.parse("2026-01-28"), LocalDate.parse("2026-01-29") to LocalDate.parse("2026-01-29")),
            GarminWellnessPaths.chunks(from, LocalDate.parse("2026-01-29"))
        )
    }

    @Test
    fun `single_day_is_one_chunk`() {
        val day = LocalDate.parse("2026-02-14")

        assertEquals(listOf(day to day), GarminWellnessPaths.chunks(day, day))
    }

    @Test
    fun `empty_range_has_no_chunks`() {
        val later = LocalDate.parse("2026-02-14")

        assertTrue(GarminWellnessPaths.chunks(later, later.minusDays(1)).isEmpty())
        assertTrue(GarminWellnessPaths.chunks(later, later.minusDays(60)).isEmpty())
    }

    @Test
    fun `sleep_path_carries_the_date`() {
        assertEquals(
            "/sleep-service/sleep/dailySleepData?date=2026-02-14",
            GarminWellnessPaths.sleepNight(LocalDate.parse("2026-02-14"))
        )
    }

    /** Catches a day requested twice (duplicate records) or never requested (a gap) across chunk borders. */
    @Test
    fun `chunks_cover_the_range_without_gaps_or_overlap`() {
        listOf(
            LocalDate.parse("2026-01-01") to LocalDate.parse("2026-01-01"),
            LocalDate.parse("2026-01-01") to LocalDate.parse("2026-04-10"),
            LocalDate.parse("2025-12-01") to LocalDate.parse("2026-02-28")
        ).forEach { (from, to) ->
            val chunks = GarminWellnessPaths.chunks(from, to)
            val totalDays = ChronoUnit.DAYS.between(from, to) + 1

            assertEquals("first piece starts at from", from, chunks.first().first)
            assertEquals("last piece ends at to", to, chunks.last().second)
            assertTrue(
                "no piece is longer than ${GarminWellnessPaths.RANGE_CHUNK_DAYS} days: $chunks",
                chunks.all { ChronoUnit.DAYS.between(it.first, it.second) + 1 <= GarminWellnessPaths.RANGE_CHUNK_DAYS }
            )
            assertEquals(
                "every day requested exactly once",
                totalDays,
                chunks.sumOf { ChronoUnit.DAYS.between(it.first, it.second) + 1 }
            )
            chunks.zipWithNext().forEach { (piece, next) ->
                assertEquals("pieces are consecutive", piece.second.plusDays(1), next.first)
            }
        }
    }

    @Test
    fun `chunks_cross_month_and_year_boundaries`() {
        assertEquals(
            listOf(
                LocalDate.parse("2025-02-10") to LocalDate.parse("2025-03-09"),
                LocalDate.parse("2025-03-10") to LocalDate.parse("2025-03-15")
            ),
            GarminWellnessPaths.chunks(LocalDate.parse("2025-02-10"), LocalDate.parse("2025-03-15"))
        )
        assertEquals(
            listOf(
                LocalDate.parse("2025-12-01") to LocalDate.parse("2025-12-28"),
                LocalDate.parse("2025-12-29") to LocalDate.parse("2026-01-10")
            ),
            GarminWellnessPaths.chunks(LocalDate.parse("2025-12-01"), LocalDate.parse("2026-01-10"))
        )
    }
}
