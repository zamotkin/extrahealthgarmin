package com.zamotkin.extrahealthgarmin.garmin.wellness

import com.zamotkin.extrahealthgarmin.garmin.GarminConnectionError
import com.zamotkin.extrahealthgarmin.garmin.wellness.WellnessParseResult.NoData
import com.zamotkin.extrahealthgarmin.garmin.wellness.WellnessParseResult.Parsed
import com.zamotkin.extrahealthgarmin.garmin.wellness.WellnessParseResult.UnexpectedShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.LocalDate

/**
 * HRV range / single-night response parser. The recorded range shape is
 * `{"hrvSummaries":[{calendarDate, weeklyAvg, lastNightAvg, lastNight5MinHigh,
 * baseline{...}, status, feedbackPhrase, createTimeStamp}]}`; all values
 * below are synthetic.
 */
class GarminHrvDailyTest {

    @Test
    fun `range_body_yields_one_night_per_summary`() {
        assertEquals(
            Parsed(
                listOf(
                    GarminHrvNight(LocalDate.parse("2026-03-09"), 61.0),
                    GarminHrvNight(LocalDate.parse("2026-03-10"), 58.0)
                )
            ),
            GarminHrvDaily.parse(RANGE_BODY)
        )
    }

    /** Catches a null average (a day without an HRV reading) crashing the pass or becoming a 0 ms record. */
    @Test
    fun `null_average_is_skipped_not_an_error`() {
        val body = """{"hrvSummaries":[
            {"calendarDate":"2026-03-09","lastNightAvg":null},
            {"calendarDate":"2026-03-10","lastNightAvg":0},
            {"calendarDate":"2026-03-11","lastNightAvg":-3.5},
            {"calendarDate":"2026-03-12","lastNightAvg":"not a number"},
            {"calendarDate":"2026-03-13","lastNightAvg":true},
            {"calendarDate":"2026-03-14","lastNightAvg":42}
        ]}"""

        assertEquals(
            Parsed(listOf(GarminHrvNight(LocalDate.parse("2026-03-14"), 42.0))),
            GarminHrvDaily.parse(body)
        )
    }

    /** Catches a parser that reads a look-alike field (weeklyAvg, lastNight5MinHigh, a future key) as the night average. */
    @Test
    fun `unknown_keys_are_ignored`() {
        val body = """{"userProfilePK":7,"futureTopLevel":{"a":[1,2]},"hrvSummaries":[
            {"calendarDate":"2026-03-09","weeklyAvg":150.0,"lastNightAvg":61,"lastNight5MinHigh":200.0,
             "baseline":{"lowUpper":35,"balancedLow":38,"balancedUpper":52,"markerValue":0.59,"futureBaseline":1},
             "status":"BALANCED","feedbackPhrase":"HRV_BALANCED_8","createTimeStamp":"2026-03-09T12:27:14.85",
             "futureField":"x"}
        ]}"""

        assertEquals(
            Parsed(listOf(GarminHrvNight(LocalDate.parse("2026-03-09"), 61.0))),
            GarminHrvDaily.parse(body)
        )
    }

    @Test
    fun `null_summaries_mean_no_data`() {
        assertEquals(NoData, GarminHrvDaily.parse("""{"hrvSummaries":null}"""))
        assertEquals(NoData, GarminHrvDaily.parse("""{"userProfilePK":7,"hrvSummaries":null}"""))
    }

    /** Catches an unknown object being read as "no data" (a schema change would stay invisible) or its values leaking. */
    @Test
    fun `unknown_object_is_unexpected_shape`() {
        val result = GarminHrvDaily.parse("""{"unexpectedKey":"$SENTINEL","count":987654.5}""")

        assertTrue("expected UnexpectedShape, got $result", result is UnexpectedShape)
        val digest = (result as UnexpectedShape).digest
        assertEquals("object{count:number, unexpectedKey:string}", digest)
        assertFalse("a string value must never appear: $digest", digest.contains(SENTINEL))
        assertFalse("a number value must never appear: $digest", digest.contains("987654"))
    }

    @Test
    fun `array_root_is_unexpected_shape`() {
        val result = GarminHrvDaily.parse("""[{"calendarDate":"2026-03-09","lastNightAvg":987654.5}]""")

        assertTrue("expected UnexpectedShape, got $result", result is UnexpectedShape)
        val digest = (result as UnexpectedShape).digest
        assertEquals("array[1] of object{calendarDate:string, lastNightAvg:number}", digest)
        assertFalse("a number value must never appear: $digest", digest.contains("987654"))
    }

    @Test
    fun `single_day_summary_object_is_accepted`() {
        val result = GarminHrvDaily.parse(
            """{"hrvSummary":{"calendarDate":"2026-03-09","lastNightAvg":61,"status":"BALANCED"}}"""
        )

        assertEquals(Parsed(listOf(GarminHrvNight(LocalDate.parse("2026-03-09"), 61.0))), result)
    }

    @Test
    fun `numeric_string_average_is_read`() {
        fun night(value: String) =
            """{"hrvSummaries":[{"calendarDate":"2026-03-09","lastNightAvg":$value}]}"""

        assertEquals(Parsed(listOf(GarminHrvNight(MARCH_9TH, 43.0))), GarminHrvDaily.parse(night(""""43"""")))
        assertEquals(Parsed(listOf(GarminHrvNight(MARCH_9TH, 43.5))), GarminHrvDaily.parse(night(""""43.5"""")))
        assertEquals(Parsed(listOf(GarminHrvNight(MARCH_9TH, 430.0))), GarminHrvDaily.parse(night(""""4.3e2"""")))
    }

    /** Catches `2025-02-30` becoming some other day (a lenient parser would roll it to March 2nd). */
    @Test
    fun `bad_calendar_date_is_skipped`() {
        val body = """{"hrvSummaries":[
            {"calendarDate":"2025-02-30","lastNightAvg":100.0},
            {"calendarDate":"2025-2-9","lastNightAvg":101.0},
            {"calendarDate":"","lastNightAvg":102.0},
            {"calendarDate":null,"lastNightAvg":103.0},
            {"calendarDate":"2026-02-29","lastNightAvg":104.0},
            {"lastNightAvg":105.0},
            {"calendarDate":"2026-03-09","lastNightAvg":61}
        ]}"""

        assertEquals(Parsed(listOf(GarminHrvNight(MARCH_9TH, 61.0))), GarminHrvDaily.parse(body))
    }

    @Test
    fun `empty_body_is_no_data`() {
        listOf("", "   ", "null", "\n\t").forEach { body ->
            assertEquals("'$body' is no data, not an error", NoData, GarminHrvDaily.parse(body))
        }
    }

    @Test
    fun `empty_array_parses_to_no_items`() {
        assertEquals(Parsed(emptyList<GarminHrvNight>()), GarminHrvDaily.parse("""{"hrvSummaries":[]}"""))
    }

    @Test
    fun `non_object_elements_are_skipped`() {
        val body = """{"hrvSummaries":[null,5,"x",[1],{"calendarDate":"2026-03-09","lastNightAvg":61},{}]}"""

        assertEquals(Parsed(listOf(GarminHrvNight(MARCH_9TH, 61.0))), GarminHrvDaily.parse(body))
    }

    @Test
    fun `null_single_day_summary_means_no_data`() {
        assertEquals(NoData, GarminHrvDaily.parse("""{"hrvSummary":null}"""))
    }

    @Test
    fun `summaries_of_an_unknown_type_are_unexpected_shape`() {
        listOf(
            """{"hrvSummaries":"x"}""",
            """{"hrvSummaries":{"calendarDate":"2026-03-09","lastNightAvg":61}}""",
            """{"hrvSummaries":7}""",
            """{"hrvSummary":[1]}""",
            """{"hrvSummary":"x"}"""
        ).forEach { body ->
            val result = GarminHrvDaily.parse(body)
            assertTrue("expected UnexpectedShape for $body, got $result", result is UnexpectedShape)
        }
    }

    /** Catches a Cloudflare page being reported as a schema change (which would stop the export instead of retrying). */
    @Test
    fun `html_body_is_connection_error_not_unexpected_shape`() {
        val challenge = "<!DOCTYPE html><html><head><title>Just a moment...</title></head>" +
            "<body>cf-challenge-window cloudflare</body></html>"

        try {
            GarminHrvDaily.parse(challenge)
            fail("expected GarminConnectionError")
        } catch (e: GarminConnectionError) {
            assertTrue("message must indicate HTML: ${e.message}", e.message!!.contains("HTML response"))
        }
    }

    @Test
    fun `truncated_body_is_connection_error`() {
        try {
            GarminHrvDaily.parse("""{"hrvSummaries":[{"calendarDate":"2026-03-09","lastNightAv""")
            fail("expected GarminConnectionError")
        } catch (e: GarminConnectionError) {
            assertTrue("message must say malformed: ${e.message}", e.message!!.contains("malformed JSON response"))
        }
    }

    private companion object {
        val MARCH_9TH: LocalDate = LocalDate.parse("2026-03-09")

        /** A value that must never reach a digest. */
        const val SENTINEL = "SENTINEL_zq7vNeverPrintMe"

        /** Trimmed shape of an hrv-service range response, synthetic values. */
        val RANGE_BODY = """
            {"hrvSummaries":[
              {"calendarDate":"2026-03-09","weeklyAvg":59,"lastNightAvg":61,"lastNight5MinHigh":80,
               "baseline":{"lowUpper":35,"balancedLow":38,"balancedUpper":52,"markerValue":0.59},
               "status":"BALANCED","feedbackPhrase":"HRV_BALANCED_8","createTimeStamp":"2026-03-09T12:27:14.85"},
              {"calendarDate":"2026-03-10","weeklyAvg":59,"lastNightAvg":58,"lastNight5MinHigh":77,
               "baseline":{"lowUpper":35,"balancedLow":38,"balancedUpper":52,"markerValue":0.58},
               "status":"UNBALANCED","feedbackPhrase":"HRV_UNBALANCED_7","createTimeStamp":"2026-03-10T12:27:14.85"}
            ]}
        """.trimIndent()
    }
}
