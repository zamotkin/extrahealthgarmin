package com.zamotkin.extrahealthgarmin.garmin.wellness

import com.zamotkin.extrahealthgarmin.garmin.GarminConnectionError
import com.zamotkin.extrahealthgarmin.garmin.wellness.WellnessParseResult.NoData
import com.zamotkin.extrahealthgarmin.garmin.wellness.WellnessParseResult.Parsed
import com.zamotkin.extrahealthgarmin.garmin.wellness.WellnessParseResult.UnexpectedShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.LocalDate

/**
 * `dailySleepData` response parser: one night's SpO2, respiration, sleep
 * window and skin-temperature deviation. The recorded shape is
 * `{"dailySleepDTO":{id, userProfilePK, calendarDate, sleepStartTimestampGMT,
 * sleepStartTimestampLocal, sleepEndTimestampGMT, sleepEndTimestampLocal,
 * averageSpO2Value, lowestSpO2Value, highestSpO2Value, averageRespirationValue,
 * lowestRespirationValue, highestRespirationValue}, "sleepMovement":[],
 * "remSleepData":null,"sleepLevels":[], "wellnessSpO2SleepSummaryDTO":{...},
 * "skinTempDataExists", "avgSkinTempDeviationC", "avgSkinTempDeviationF",
 * "skinTempCalibrationDays", "bodyBatteryChange", "restingHeartRate"}`; all
 * values below are synthetic (the night of 2026-02-10, 23:30Z to 06:15Z).
 */
class GarminSleepNightTest {

    @Test
    fun `full_night_reads_every_metric`() {
        assertEquals(
            Parsed(listOf(GarminSleepNight(FEB_10TH, START_GMT, END_GMT, 95.0, 14.5, -0.3))),
            GarminSleepNight.parse(FULL_NIGHT)
        )
    }

    /** Catches Garmin's "no sleep recorded" night (id null, every value null) being exported as a record of zeros. */
    @Test
    fun `null_id_means_no_data`() {
        assertEquals(
            NoData,
            parse(nightBody(dto = ""","id":null,"averageSpO2Value":null,"averageRespirationValue":null"""))
        )
        assertEquals(NoData, parse(nightBody(dto = ""","id":null""")))
        assertEquals("an absent id is no sleep either", NoData, parse(nightBody(dto = "")))
    }

    /** Catches a half window (start without end) becoming an instant, or a missing value reading as epoch 0. */
    @Test
    fun `missing_window_leaves_both_null`() {
        listOf(
            "",
            ""","sleepStartTimestampGMT":$START_GMT""",
            ""","sleepEndTimestampGMT":$END_GMT""",
            ""","sleepStartTimestampGMT":0,"sleepEndTimestampGMT":$END_GMT""",
            ""","sleepStartTimestampGMT":$START_GMT,"sleepEndTimestampGMT":-5""",
            ""","sleepStartTimestampGMT":null,"sleepEndTimestampGMT":$END_GMT"""
        ).forEach { fields ->
            val result = parse(nightBody(dto = ""","id":$ID$fields"""))

            assertEquals(
                "window fields '$fields'",
                Parsed(listOf(GarminSleepNight(FEB_10TH, null, null, null, null, null))),
                result
            )
        }
    }

    /** Catches a night crossing a clock change being exported as a negative sleep duration. */
    @Test
    fun `window_with_start_after_end_is_dropped`() {
        val swapped = nightBody(
            dto = ""","id":$ID,"sleepStartTimestampGMT":$END_GMT,"sleepEndTimestampGMT":$START_GMT,""" +
                """"averageSpO2Value":95.0,"averageRespirationValue":14.5"""
        )
        assertEquals(Parsed(listOf(GarminSleepNight(FEB_10TH, null, null, 95.0, 14.5, null))), parse(swapped))

        val empty = nightBody(
            dto = ""","id":$ID,"sleepStartTimestampGMT":$START_GMT,"sleepEndTimestampGMT":$START_GMT,"averageSpO2Value":95.0"""
        )
        assertEquals(Parsed(listOf(GarminSleepNight(FEB_10TH, null, null, 95.0, null, null))), parse(empty))
    }

    /** Catches a stale deviation being exported on a night whose skin temperature was not measured. */
    @Test
    fun `skin_deviation_absent_when_flag_false`() {
        val deviation = ""","avgSkinTempDeviationC":-0.3"""

        assertNull(single(parse(nightBody(ID_DATE, ""","skinTempDataExists":false$deviation"""))).skinTempDeviationC)
        assertNull(single(parse(nightBody(ID_DATE, deviation))).skinTempDeviationC)
        assertNull(single(parse(nightBody(ID_DATE, ""","skinTempDataExists":null$deviation"""))).skinTempDeviationC)
        assertNull(single(parse(nightBody(ID_DATE, ""","skinTempDataExists":true"""))).skinTempDeviationC)
    }

    /** Catches a measured deviation of exactly zero being dropped as "no value". */
    @Test
    fun `zero_skin_deviation_is_kept`() {
        assertEquals(
            0.0,
            single(parse(nightBody(ID_DATE, ""","skinTempDataExists":true,"avgSkinTempDeviationC":0.0"""))).skinTempDeviationC!!,
            0.0
        )
        assertEquals(
            0.0,
            single(parse(nightBody(ID_DATE, ""","skinTempDataExists":true,"avgSkinTempDeviationC":0"""))).skinTempDeviationC!!,
            0.0
        )
    }

    @Test
    fun `spo2_falls_back_to_the_sleep_summary`() {
        val summary = ""","wellnessSpO2SleepSummaryDTO":{"averageSPO2":94.0,"lowestSPO2":88}"""

        assertEquals(94.0, single(parse(nightBody(""","id":$ID,"averageSpO2Value":null""", summary))).averageSpo2Percent!!, 0.0)
        assertEquals(94.0, single(parse(nightBody(""","id":$ID,"averageSpO2Value":0""", summary))).averageSpo2Percent!!, 0.0)
        assertEquals(95.0, single(parse(nightBody(""","id":$ID,"averageSpO2Value":95.0""", summary))).averageSpo2Percent!!, 0.0)
        assertNull(single(parse(nightBody(""","id":$ID,"averageSpO2Value":null"""))).averageSpo2Percent)
        assertNull(
            single(parse(nightBody(""","id":$ID,"averageSpO2Value":null""", ""","wellnessSpO2SleepSummaryDTO":{"averageSPO2":0}"""))).averageSpo2Percent
        )
        assertNull(
            single(parse(nightBody(""","id":$ID,"averageSpO2Value":null""", ""","wellnessSpO2SleepSummaryDTO":null"""))).averageSpo2Percent
        )
    }

    /** Catches the Local twins (UTC-3 in this fixture) being read as the sleep instants. */
    @Test
    fun `instants_come_from_gmt_never_from_local`() {
        val night = single(parse(FULL_NIGHT))

        assertEquals(START_GMT, night.sleepStartEpochMs)
        assertEquals(END_GMT, night.sleepEndEpochMs)

        val localOnly = single(
            parse(nightBody(dto = ""","id":$ID,"sleepStartTimestampLocal":$START_LOCAL,"sleepEndTimestampLocal":$END_LOCAL"""))
        )
        assertNull("a night with only the Local twins has no window", localOnly.sleepStartEpochMs)
        assertNull(localOnly.sleepEndEpochMs)
    }

    @Test
    fun `numeric_string_id_is_accepted`() {
        assertEquals(
            Parsed(listOf(GarminSleepNight(FEB_10TH, null, null, null, null, null))),
            parse(nightBody(dto = ""","id":"$ID""""))
        )
    }

    /** Catches a decimal numeric string being reported as a schema change. */
    @Test
    fun `decimal_numeric_string_id_is_accepted`() {
        assertEquals(
            Parsed(listOf(GarminSleepNight(FEB_10TH, null, null, null, null, null))),
            parse(nightBody(dto = ""","id":"$ID.0""""))
        )
    }

    /** Catches an unknown object being read as "no sleep" or its values leaking into the digest. */
    @Test
    fun `root_without_sleep_dto_is_unexpected_shape`() {
        val result = parse("""{"foo":"$SENTINEL","n":987654}""")

        assertTrue("expected UnexpectedShape, got $result", result is UnexpectedShape)
        val digest = (result as UnexpectedShape).digest
        assertEquals("object{foo:string, n:number}", digest)
        assertFalse("a string value must never appear: $digest", digest.contains(SENTINEL))
        assertFalse("a number value must never appear: $digest", digest.contains("987654"))

        listOf(
            """{"dailySleepDTO":null}""",
            """{"dailySleepDTO":"x"}""",
            """{"dailySleepDTO":7}""",
            """[{"dailySleepDTO":{"id":$ID,"calendarDate":"2026-02-10"}}]"""
        ).forEach { body ->
            val other = parse(body)
            assertTrue("expected UnexpectedShape for $body, got $other", other is UnexpectedShape)
        }
    }

    /** Catches a recorded night without any of the five values being dropped or reported as no data. */
    @Test
    fun `night_without_values_is_parsed_with_nulls`() {
        val result = parse(
            nightBody(ID_DATE, ""","wellnessSpO2SleepSummaryDTO":null,"skinTempDataExists":false,"restingHeartRate":50""")
        )

        assertEquals(Parsed(listOf(GarminSleepNight(FEB_10TH, null, null, null, null, null))), result)
    }

    @Test
    fun `empty_body_is_no_data`() {
        listOf("", "   ", "null", "\n\t").forEach { body ->
            assertEquals("'$body' is no data, not an error", NoData, parse(body))
        }
    }

    /** Catches a Cloudflare page or a cut-off body being reported as a schema change. */
    @Test
    fun `html_and_truncated_bodies_are_connection_errors`() {
        val challenge = "<!DOCTYPE html><html><head><title>Just a moment...</title></head>" +
            "<body>cf-challenge-window cloudflare</body></html>"
        listOf(challenge to "HTML response", """{"dailySleepDTO":{"id":$ID,"calendarDate":"2026-02-1""" to "malformed JSON response")
            .forEach { (body, expected) ->
                try {
                    parse(body)
                    fail("expected GarminConnectionError")
                } catch (e: GarminConnectionError) {
                    assertTrue("message must say '$expected': ${e.message}", e.message!!.contains(expected))
                }
            }
    }

    @Test
    fun `zero_id_means_no_data`() {
        listOf("0", "0.0", """"0"""").forEach { id ->
            assertEquals("id $id is no sleep", NoData, parse(nightBody(dto = ""","id":$id,"averageSpO2Value":95.0""")))
        }
    }

    /** Catches a changed id type (a UUID, a boolean) being read as "no sleep" forever instead of being reported. */
    @Test
    fun `id_of_an_unknown_type_is_unexpected_shape`() {
        listOf("true", "{}", """"abc"""", "[1]").forEach { id ->
            val result = parse(nightBody(dto = ""","id":$id,"averageSpO2Value":95.0"""))
            assertTrue("expected UnexpectedShape for id $id, got $result", result is UnexpectedShape)
        }
    }

    @Test
    fun `skin_deviation_requires_a_finite_number`() {
        val flag = ""","skinTempDataExists":true"""

        assertEquals(-0.7, single(parse(nightBody(ID_DATE, """$flag,"avgSkinTempDeviationC":"-0.7""""))).skinTempDeviationC!!, 0.0)
        assertEquals(1.25, single(parse(nightBody(ID_DATE, """$flag,"avgSkinTempDeviationC":1.25"""))).skinTempDeviationC!!, 0.0)
        assertNull(single(parse(nightBody(ID_DATE, """$flag,"avgSkinTempDeviationC":null"""))).skinTempDeviationC)
        assertNull(single(parse(nightBody(ID_DATE, """$flag,"avgSkinTempDeviationC":"abc""""))).skinTempDeviationC)
        assertNull(single(parse(nightBody(ID_DATE, """$flag,"avgSkinTempDeviationC":true"""))).skinTempDeviationC)
    }

    @Test
    fun `non_positive_averages_are_null`() {
        val fields = ""","id":$ID,"sleepStartTimestampGMT":$START_GMT,"sleepEndTimestampGMT":$END_GMT,""" +
            """"averageSpO2Value":%s,"averageRespirationValue":%s"""

        listOf("0", "-1", """"x"""", "null").forEach { spo2 ->
            listOf("0", "-2.5", """"x"""", "null").forEach { respiration ->
                val night = single(parse(nightBody(dto = fields.format(spo2, respiration))))
                assertEquals("SpO2 $spo2", null, night.averageSpo2Percent)
                assertEquals("respiration $respiration", null, night.averageRespirationRate)
                assertEquals("the window survives missing averages", START_GMT, night.sleepStartEpochMs)
            }
        }
    }

    @Test
    fun `bad_calendar_date_is_unexpected_shape`() {
        listOf("\"2025-02-30\"", "\"2026-2-10\"", "\"\"", "null").forEach { date ->
            val result = parse(nightBody(ID_DATE, date = date))
            assertTrue("expected UnexpectedShape for calendarDate $date, got $result", result is UnexpectedShape)
        }
    }

    // ------------------------------------------------------------------ //
    //  Fixtures                                                           //
    // ------------------------------------------------------------------ //

    private fun parse(body: String): WellnessParseResult<GarminSleepNight> = GarminSleepNight.parse(body)

    private fun single(result: WellnessParseResult<GarminSleepNight>): GarminSleepNight =
        (result as Parsed).items.single()

    private companion object {
        val FEB_10TH: LocalDate = LocalDate.parse("2026-02-10")

        private const val HOUR_MS = 3_600_000L
        private const val LOCAL_OFFSET_HOURS = 3L

        /** 2026-02-10T23:30:00Z as epoch ms, and the same instant shifted to UTC-3 (the Local twin). */
        const val START_GMT = 1_770_766_200_000L
        const val START_LOCAL = START_GMT - LOCAL_OFFSET_HOURS * HOUR_MS

        /** 2026-02-11T06:15:00Z as epoch ms, and its UTC-3 twin. */
        const val END_GMT = 1_770_790_500_000L
        const val END_LOCAL = END_GMT - LOCAL_OFFSET_HOURS * HOUR_MS

        /** A recorded sleep id (epoch ms of the sleep start, as Garmin sends it). */
        const val ID = START_GMT

        /** A value that must never reach a digest. */
        const val SENTINEL = "SENTINEL_zq7vNeverPrintMe"

        /** The id and a valid date: a recorded night with nothing else. */
        val ID_DATE: String = ""","id":$ID"""

        /**
         * A sleep-night response around the given `dailySleepDTO` [dto] fields and top-level [extras].
         * [date] is the DTO's raw `calendarDate` JSON value (a quoted ISO date by default).
         */
        fun nightBody(dto: String, extras: String = "", date: String = "\"2026-02-10\""): String =
            """{"dailySleepDTO":{"userProfilePK":7,"calendarDate":$date$dto},""" +
                """"sleepMovement":[],"remSleepData":null,"sleepLevels":[]$extras}"""

        /** Trimmed shape of a full dailySleepData response, synthetic values. */
        val FULL_NIGHT: String = nightBody(
            dto = ""","id":$ID,"sleepStartTimestampGMT":$START_GMT,"sleepStartTimestampLocal":$START_LOCAL,""" +
                """"sleepEndTimestampGMT":$END_GMT,"sleepEndTimestampLocal":$END_LOCAL,""" +
                """"averageSpO2Value":95.0,"lowestSpO2Value":90,"highestSpO2Value":100,""" +
                """"averageRespirationValue":14.5,"lowestRespirationValue":11.0,"highestRespirationValue":19.0""",
            extras = ""","wellnessSpO2SleepSummaryDTO":{"sleepMeasurementStartGMT":"2026-02-10T23:30:00.0",""" +
                """"sleepMeasurementEndGMT":"2026-02-11T06:15:00.0","averageSPO2":95.0,"averageSpO2HR":52.0,"lowestSPO2":90},""" +
                """"skinTempDataExists":true,"avgSkinTempDeviationC":-0.3,"avgSkinTempDeviationF":-0.5,""" +
                """"skinTempCalibrationDays":21,"bodyBatteryChange":28,"restingHeartRate":50}"""
        )
    }
}
