package com.zamotkin.extrahealthgarmin.garmin.wellness

import com.zamotkin.extrahealthgarmin.garmin.GarminConnectionError
import com.zamotkin.extrahealthgarmin.garmin.wellness.GarminVo2Sport.CYCLING
import com.zamotkin.extrahealthgarmin.garmin.wellness.GarminVo2Sport.RUNNING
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
 * `maxmet/daily` response parser. The recorded element shape is
 * `{"userId", "generic":{calendarDate, vo2MaxPreciseValue, vo2MaxValue,
 * fitnessAge, fitnessAgeDescription, maxMetCategory}, "cycling":{...}|null,
 * "heatAltitudeAcclimation":{calendarDate, ...}}`; all values below are
 * synthetic.
 */
class GarminVo2MaxDailyTest {

    @Test
    fun `array_root_yields_running_and_cycling`() {
        assertEquals(
            Parsed(
                listOf(
                    GarminVo2MaxValue(JAN_8TH, RUNNING, 47.3),
                    GarminVo2MaxValue(JAN_8TH, CYCLING, 36.8),
                    GarminVo2MaxValue(JAN_9TH, RUNNING, 48.1)
                )
            ),
            GarminVo2MaxDaily.parse(ARRAY_BODY)
        )
    }

    /** Catches the rounded `vo2MaxValue` being exported instead of the precise one. */
    @Test
    fun `precise_value_wins_over_rounded_value`() {
        assertEquals(
            Parsed(listOf(GarminVo2MaxValue(JAN_8TH, RUNNING, 47.3))),
            GarminVo2MaxDaily.parse(ELEMENT_WITH_RUNNING)
        )
    }

    @Test
    fun `null_sport_is_skipped`() {
        assertEquals(
            "a null cycling object yields the running value only",
            Parsed(listOf(GarminVo2MaxValue(JAN_8TH, RUNNING, 47.3), GarminVo2MaxValue(JAN_9TH, RUNNING, 48.1))),
            GarminVo2MaxDaily.parse("[$ELEMENT_WITH_RUNNING,$ELEMENT_WITH_RUNNING_ONLY]")
        )
        assertEquals(
            "a null running object yields the cycling value only",
            Parsed(listOf(GarminVo2MaxValue(JAN_8TH, CYCLING, 36.8))),
            GarminVo2MaxDaily.parse("""[{"userId":1,"generic":null,"cycling":{"calendarDate":"2026-01-08","vo2MaxPreciseValue":36.8,"vo2MaxValue":37.0}}]""")
        )
    }

    @Test
    fun `metrics_object_root_is_accepted`() {
        assertEquals(
            Parsed(listOf(GarminVo2MaxValue(JAN_8TH, RUNNING, 47.3), GarminVo2MaxValue(JAN_8TH, CYCLING, 36.8))),
            GarminVo2MaxDaily.parse("""{"metrics":[$ELEMENT_WITH_BOTH_SPORTS],"userProfilePK":7}""")
        )
    }

    @Test
    fun `single_object_root_is_accepted`() {
        assertEquals(
            Parsed(listOf(GarminVo2MaxValue(JAN_8TH, RUNNING, 47.3), GarminVo2MaxValue(JAN_8TH, CYCLING, 36.8))),
            GarminVo2MaxDaily.parse(ELEMENT_WITH_BOTH_SPORTS)
        )
    }

    @Test
    fun `empty_array_parses_to_no_items`() {
        assertEquals(Parsed(emptyList<GarminVo2MaxValue>()), GarminVo2MaxDaily.parse("[]"))
        assertEquals(Parsed(emptyList<GarminVo2MaxValue>()), GarminVo2MaxDaily.parse("""{"metrics":[]}"""))
    }

    @Test
    fun `null_metrics_mean_no_data`() {
        assertEquals(NoData, GarminVo2MaxDaily.parse("""{"metrics":null}"""))
    }

    /** Catches an unknown object being read as "no data" or its values leaking into the digest. */
    @Test
    fun `unknown_root_is_unexpected_shape`() {
        val result = GarminVo2MaxDaily.parse("""{"foo":"$SENTINEL","n":987654}""")

        assertTrue("expected UnexpectedShape, got $result", result is UnexpectedShape)
        val digest = (result as UnexpectedShape).digest
        assertEquals("object{foo:string, n:number}", digest)
        assertFalse("a string value must never appear: $digest", digest.contains(SENTINEL))
        assertFalse("a number value must never appear: $digest", digest.contains("987654"))
    }

    /** Catches a precise value of 0 (no precise estimate that day) shadowing the usable rounded one. */
    @Test
    fun `zero_vo2_falls_back_to_the_rounded_value`() {
        fun running(precise: String) =
            """[{"generic":{"calendarDate":"2026-01-08","vo2MaxPreciseValue":$precise,"vo2MaxValue":48.0}}]"""

        assertEquals(Parsed(listOf(GarminVo2MaxValue(JAN_8TH, RUNNING, 48.0))), GarminVo2MaxDaily.parse(running("0")))
        assertEquals(Parsed(listOf(GarminVo2MaxValue(JAN_8TH, RUNNING, 48.0))), GarminVo2MaxDaily.parse(running("0.0")))
        assertEquals(Parsed(listOf(GarminVo2MaxValue(JAN_8TH, RUNNING, 48.0))), GarminVo2MaxDaily.parse(running("null")))
        assertEquals(Parsed(listOf(GarminVo2MaxValue(JAN_8TH, RUNNING, 48.0))), GarminVo2MaxDaily.parse(running("-2")))
        assertEquals(Parsed(listOf(GarminVo2MaxValue(JAN_8TH, RUNNING, 48.0))), GarminVo2MaxDaily.parse(running(""""abc"""")))
    }

    @Test
    fun `empty_body_is_no_data`() {
        listOf("", "   ", "null", "\n\t").forEach { body ->
            assertEquals("'$body' is no data, not an error", NoData, GarminVo2MaxDaily.parse(body))
        }
    }

    /** Catches a Cloudflare page or a cut-off body being reported as a schema change. */
    @Test
    fun `html_and_truncated_bodies_are_connection_errors`() {
        val challenge = "<!DOCTYPE html><html><head><title>Just a moment...</title></head>" +
            "<body>cf-challenge-window cloudflare</body></html>"
        listOf(challenge to "HTML response", """[{"generic":{"calendarDate":"2026-01-08""" to "malformed JSON response")
            .forEach { (body, expected) ->
                try {
                    GarminVo2MaxDaily.parse(body)
                    fail("expected GarminConnectionError")
                } catch (e: GarminConnectionError) {
                    assertTrue("message must say '$expected': ${e.message}", e.message!!.contains(expected))
                }
            }
    }

    /** Catches the sports of one element being emitted in JSON key order instead of running first. */
    @Test
    fun `running_precedes_cycling_within_an_element`() {
        val result = GarminVo2MaxDaily.parse(
            """[{"cycling":{"calendarDate":"2026-01-08","vo2MaxPreciseValue":36.8},"generic":{"calendarDate":"2026-01-08","vo2MaxPreciseValue":47.3}}]"""
        )

        assertEquals(
            Parsed(listOf(GarminVo2MaxValue(JAN_8TH, RUNNING, 47.3), GarminVo2MaxValue(JAN_8TH, CYCLING, 36.8))),
            result
        )
    }

    @Test
    fun `non_object_elements_are_skipped`() {
        val result = GarminVo2MaxDaily.parse("""[null,5,"x",[],{"userId":1},$ELEMENT_WITH_RUNNING]""")

        assertEquals(Parsed(listOf(GarminVo2MaxValue(JAN_8TH, RUNNING, 47.3))), result)
    }

    @Test
    fun `bad_calendar_date_skips_the_sport`() {
        val result = GarminVo2MaxDaily.parse(
            """[{"generic":{"calendarDate":"2025-02-30","vo2MaxPreciseValue":47.3},
                "cycling":{"calendarDate":"2026-01-08","vo2MaxPreciseValue":36.8}},
               {"generic":{"vo2MaxPreciseValue":48.1},"cycling":null}]"""
        )

        assertEquals(Parsed(listOf(GarminVo2MaxValue(JAN_8TH, CYCLING, 36.8))), result)
    }

    @Test
    fun `numeric_string_values_are_read`() {
        assertEquals(
            Parsed(listOf(GarminVo2MaxValue(JAN_8TH, RUNNING, 47.3))),
            GarminVo2MaxDaily.parse(
                """[{"generic":{"calendarDate":"2026-01-08","vo2MaxPreciseValue":"47.3","vo2MaxValue":"48.0"},"cycling":null}]"""
            )
        )
        assertEquals(
            "a non-numeric precise value falls back to the rounded one",
            Parsed(listOf(GarminVo2MaxValue(JAN_8TH, RUNNING, 48.0))),
            GarminVo2MaxDaily.parse(
                """[{"generic":{"calendarDate":"2026-01-08","vo2MaxPreciseValue":"--","vo2MaxValue":48.0},"cycling":null}]"""
            )
        )
    }

    @Test
    fun `object_root_with_null_sports_parses_to_no_items`() {
        assertEquals(Parsed(emptyList<GarminVo2MaxValue>()), GarminVo2MaxDaily.parse("""{"generic":null,"cycling":null}"""))
        assertEquals(Parsed(emptyList<GarminVo2MaxValue>()), GarminVo2MaxDaily.parse("""{"userId":1,"cycling":null}"""))
    }

    @Test
    fun `metrics_of_an_unknown_type_is_unexpected_shape`() {
        listOf("""{"metrics":"x"}""", """{"metrics":7}""", """{"metrics":{"generic":{}}}""").forEach { body ->
            val result = GarminVo2MaxDaily.parse(body)
            assertTrue("expected UnexpectedShape for $body, got $result", result is UnexpectedShape)
        }
    }

    private companion object {
        val JAN_8TH: LocalDate = LocalDate.parse("2026-01-08")
        val JAN_9TH: LocalDate = LocalDate.parse("2026-01-09")

        /** A value that must never reach a digest. */
        const val SENTINEL = "SENTINEL_zq7vNeverPrintMe"

        const val ELEMENT_WITH_RUNNING =
            """{"userId":1,"generic":{"calendarDate":"2026-01-08","vo2MaxPreciseValue":47.3,"vo2MaxValue":48.0,""" +
                """"fitnessAge":null,"fitnessAgeDescription":null,"maxMetCategory":0},"cycling":null}"""

        const val ELEMENT_WITH_BOTH_SPORTS =
            """{"userId":1,"generic":{"calendarDate":"2026-01-08","vo2MaxPreciseValue":47.3,"vo2MaxValue":48.0,""" +
                """"fitnessAge":null,"fitnessAgeDescription":null,"maxMetCategory":0},""" +
                """"cycling":{"calendarDate":"2026-01-08","vo2MaxPreciseValue":36.8,"vo2MaxValue":37.0,""" +
                """"fitnessAge":null,"fitnessAgeDescription":null,"maxMetCategory":0},""" +
                """"heatAltitudeAcclimation":{"calendarDate":"2025-05-20","altitudeAcclimation":2250,"heatTrend":null,""" +
                """"altitudeTrend":"ACCLIMATIZING","acclimationPercentage":100}}"""

        /** A second day with a running estimate only. */
        const val ELEMENT_WITH_RUNNING_ONLY =
            """{"userId":1,"generic":{"calendarDate":"2026-01-09","vo2MaxPreciseValue":48.1,"vo2MaxValue":49.0},""" +
                """"cycling":null,"heatAltitudeAcclimation":null}"""

        /** Trimmed shape of a maxmet/daily response, synthetic values. */
        val ARRAY_BODY: String = "[$ELEMENT_WITH_BOTH_SPORTS,$ELEMENT_WITH_RUNNING_ONLY]"
    }
}
