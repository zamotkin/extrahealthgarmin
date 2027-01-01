package com.zamotkin.extrahealthgarmin.garmin.wellness

import org.json.JSONObject
import java.time.LocalDate

/** One night's HRV: the local day Garmin files it under, and the night's average RMSSD in milliseconds. */
data class GarminHrvNight(val calendarDate: LocalDate, val lastNightAvgMillis: Double)

/**
 * Parser for the hrv-service. Two known shapes: the range response
 * (`hrvSummaries`, one summary per night that has a reading) and the
 * single-night response (`hrvSummary`). Of every summary only
 * `calendarDate` and `lastNightAvg` are read — the weekly and baseline
 * figures, the status, the feedback phrase and timestamps are ignored.
 * A summary without a usable average (null, zero, negative, not a number)
 * is skipped, never an error.
 */
object GarminHrvDaily {

    fun parse(body: String): WellnessParseResult<GarminHrvNight> {
        if (WellnessJson.isEmptyBody(body)) return WellnessParseResult.NoData
        val root = WellnessJson.parseJson(STAGE, body)
        if (root !is JSONObject) return WellnessJson.unexpectedShape(root)
        if (root.has(KEY_SUMMARIES)) {
            if (root.isNull(KEY_SUMMARIES)) return WellnessParseResult.NoData
            val summaries = root.optJSONArray(KEY_SUMMARIES) ?: return WellnessJson.unexpectedShape(root)
            return WellnessParseResult.Parsed((0 until summaries.length()).mapNotNull { night(summaries.opt(it)) })
        }
        if (root.has(KEY_SUMMARY)) {
            if (root.isNull(KEY_SUMMARY)) return WellnessParseResult.NoData
            val summary = root.optJSONObject(KEY_SUMMARY) ?: return WellnessJson.unexpectedShape(root)
            return WellnessParseResult.Parsed(listOfNotNull(night(summary)))
        }
        return WellnessJson.unexpectedShape(root)
    }

    /**
     * The night a summary object describes, or null when the element is no
     * object, its `calendarDate` does not parse, or its `lastNightAvg` is
     * null, zero, negative or not a number.
     */
    private fun night(element: Any?): GarminHrvNight? {
        val summary = element as? JSONObject ?: return null
        val date = WellnessJson.parseCalendarDate(summary.optString(KEY_CALENDAR_DATE)) ?: return null
        val average = summary.optDouble(KEY_LAST_NIGHT_AVG, Double.NaN)
        if (!average.isFinite() || average <= 0.0) return null
        return GarminHrvNight(date, average)
    }

    private const val STAGE = "HRV daily"
    private const val KEY_SUMMARIES = "hrvSummaries"
    private const val KEY_SUMMARY = "hrvSummary"
    private const val KEY_CALENDAR_DATE = "calendarDate"
    private const val KEY_LAST_NIGHT_AVG = "lastNightAvg"
}
