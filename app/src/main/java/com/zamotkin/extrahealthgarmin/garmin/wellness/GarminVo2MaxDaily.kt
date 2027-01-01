package com.zamotkin.extrahealthgarmin.garmin.wellness

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/** The sport a VO2 max estimate belongs to; [id] is Garmin's own name of the sport. */
enum class GarminVo2Sport(val id: String) { RUNNING("running"), CYCLING("cycling") }

/** One VO2 max estimate for a day and a sport, in ml/kg/min. */
data class GarminVo2MaxValue(val calendarDate: LocalDate, val sport: GarminVo2Sport, val vo2Max: Double)

/**
 * Parser for the metrics-service's `maxmet/daily` response. Three known
 * roots: a top-level array, an object holding a `metrics` array, and a
 * single element object (itself carrying `generic` or `cycling`). Per
 * element, `generic` is the running estimate and `cycling` the cycling one
 * (each an object or null); the precise estimate wins over the rounded one.
 * `heatAltitudeAcclimation` and every unknown key are ignored; a sport
 * without a usable estimate or date is skipped, never an error.
 */
object GarminVo2MaxDaily {

    fun parse(body: String): WellnessParseResult<GarminVo2MaxValue> {
        if (WellnessJson.isEmptyBody(body)) return WellnessParseResult.NoData
        val root = WellnessJson.parseJson(STAGE, body)
        val elements: List<Any?> = when (root) {
            is JSONArray -> (0 until root.length()).map(root::opt)
            is JSONObject -> when {
                root.has(KEY_METRICS) -> {
                    if (root.isNull(KEY_METRICS)) return WellnessParseResult.NoData
                    val metrics = root.optJSONArray(KEY_METRICS) ?: return WellnessJson.unexpectedShape(root)
                    (0 until metrics.length()).map(metrics::opt)
                }
                root.has(KEY_RUNNING) || root.has(KEY_CYCLING) -> listOf(root)
                else -> return WellnessJson.unexpectedShape(root)
            }
            else -> return WellnessJson.unexpectedShape(root)
        }
        return WellnessParseResult.Parsed(elements.flatMap { values(it) })
    }

    /** The estimates one element holds, running before cycling. */
    private fun values(element: Any?): List<GarminVo2MaxValue> {
        val item = element as? JSONObject ?: return emptyList()
        return listOfNotNull(
            value(item.optJSONObject(KEY_RUNNING), GarminVo2Sport.RUNNING),
            value(item.optJSONObject(KEY_CYCLING), GarminVo2Sport.CYCLING)
        )
    }

    /**
     * The estimate in a sport's object: `vo2MaxPreciseValue` when it is a
     * finite positive number, else `vo2MaxValue` under the same rule. Null
     * when neither qualifies or the `calendarDate` does not parse.
     */
    private fun value(sport: JSONObject?, type: GarminVo2Sport): GarminVo2MaxValue? {
        if (sport == null) return null
        val date = WellnessJson.parseCalendarDate(sport.optString(KEY_CALENDAR_DATE)) ?: return null
        val precise = sport.optDouble(KEY_PRECISE, Double.NaN)
        val rounded = sport.optDouble(KEY_ROUNDED, Double.NaN)
        val vo2 = when {
            precise.isFinite() && precise > 0.0 -> precise
            rounded.isFinite() && rounded > 0.0 -> rounded
            else -> return null
        }
        return GarminVo2MaxValue(date, type, vo2)
    }

    private const val STAGE = "VO2 max"
    private const val KEY_METRICS = "metrics"
    private const val KEY_RUNNING = "generic"
    private const val KEY_CYCLING = "cycling"
    private const val KEY_CALENDAR_DATE = "calendarDate"
    private const val KEY_PRECISE = "vo2MaxPreciseValue"
    private const val KEY_ROUNDED = "vo2MaxValue"
}
