package com.zamotkin.extrahealthgarmin.garmin.wellness

import org.json.JSONObject
import java.time.LocalDate

/**
 * One night as the sleep-service reports it. The five optional values are
 * null whenever Garmin has none; the skin temperature is only the night's
 * deviation from the wearer's baseline, never an absolute temperature.
 *
 * The parser lives in the companion so that the night and its parser share
 * the one name the reverse export's contract fixes (`GarminSleepNight.parse`).
 */
data class GarminSleepNight(
    val calendarDate: LocalDate,
    /** Garmin's `sleepStartTimestampGMT`, epoch milliseconds; null together with [sleepEndEpochMs] when the window is unusable. */
    val sleepStartEpochMs: Long?,
    /** Garmin's `sleepEndTimestampGMT`, epoch milliseconds; see [sleepStartEpochMs]. */
    val sleepEndEpochMs: Long?,
    val averageSpo2Percent: Double?,
    val averageRespirationRate: Double?,
    /** Signed deviation from the baseline in degrees Celsius (negative is below it). */
    val skinTempDeviationC: Double?
) {
    companion object {

        /**
         * Parses one night of the sleep-service's `dailySleepData` response.
         * The sleep window comes from the `*TimestampGMT` fields only — their
         * `*Local` twins are never read. A night Garmin recorded without any
         * of the five values is still a parsed night with nulls; a night with
         * no `id` is "no data".
         */
        fun parse(body: String): WellnessParseResult<GarminSleepNight> {
            if (WellnessJson.isEmptyBody(body)) return WellnessParseResult.NoData
            val root = WellnessJson.parseJson(STAGE, body)
            if (root !is JSONObject) return WellnessJson.unexpectedShape(root)
            val dto = root.optJSONObject(KEY_DTO) ?: return WellnessJson.unexpectedShape(root)
            val recorded = sleepRecorded(dto) ?: return WellnessJson.unexpectedShape(root)
            if (!recorded) return WellnessParseResult.NoData
            val date = WellnessJson.parseCalendarDate(dto.optString(KEY_CALENDAR_DATE))
                ?: return WellnessJson.unexpectedShape(root)

            val start = dto.optLong(KEY_START_GMT, 0L)
            val end = dto.optLong(KEY_END_GMT, 0L)
            val hasWindow = start > 0L && end > 0L && start < end
            val spo2Summary = root.optJSONObject(KEY_SPO2_SUMMARY)
            return WellnessParseResult.Parsed(
                listOf(
                    GarminSleepNight(
                        calendarDate = date,
                        sleepStartEpochMs = if (hasWindow) start else null,
                        sleepEndEpochMs = if (hasWindow) end else null,
                        averageSpo2Percent = positiveOrNull(dto.optDouble(KEY_SPO2, Double.NaN))
                            ?: positiveOrNull(spo2Summary?.optDouble(KEY_SUMMARY_SPO2, Double.NaN)),
                        averageRespirationRate = positiveOrNull(dto.optDouble(KEY_RESPIRATION, Double.NaN)),
                        skinTempDeviationC = if (root.optBoolean(KEY_SKIN_EXISTS, false)) {
                            finiteOrNull(root.optDouble(KEY_SKIN_DEVIATION, Double.NaN))
                        } else {
                            null
                        }
                    )
                )
            )
        }

        /**
         * Whether the DTO describes a recorded night: false when its `id` is
         * absent, null, blank or 0 (Garmin's "no sleep" night); true for a
         * number or a numeric string. Null when `id` is of a type this parser
         * does not know — a schema change, reported as an unexpected shape
         * rather than silently read as "no sleep".
         */
        private fun sleepRecorded(dto: JSONObject): Boolean? {
            if (!dto.has(KEY_ID) || dto.isNull(KEY_ID)) return false
            return when (val id = dto.opt(KEY_ID)) {
                is Number -> id.toDouble() != 0.0
                is String -> if (id.isBlank()) false else id.trim().toDoubleOrNull()?.let { it != 0.0 }
                else -> null
            }
        }

        /** [value] when it is a finite positive number (a zero or a gap means "not measured"). */
        private fun positiveOrNull(value: Double?): Double? = value?.takeIf { it.isFinite() && it > 0.0 }

        /** [value] when it is a finite number; exactly zero is a valid deviation. */
        private fun finiteOrNull(value: Double?): Double? = value?.takeIf { it.isFinite() }

        private const val STAGE = "Sleep night"
        private const val KEY_DTO = "dailySleepDTO"
        private const val KEY_ID = "id"
        private const val KEY_CALENDAR_DATE = "calendarDate"
        private const val KEY_START_GMT = "sleepStartTimestampGMT"
        private const val KEY_END_GMT = "sleepEndTimestampGMT"
        private const val KEY_SPO2 = "averageSpO2Value"
        private const val KEY_RESPIRATION = "averageRespirationValue"
        private const val KEY_SPO2_SUMMARY = "wellnessSpO2SleepSummaryDTO"
        private const val KEY_SUMMARY_SPO2 = "averageSPO2"
        private const val KEY_SKIN_EXISTS = "skinTempDataExists"
        private const val KEY_SKIN_DEVIATION = "avgSkinTempDeviationC"
    }
}
