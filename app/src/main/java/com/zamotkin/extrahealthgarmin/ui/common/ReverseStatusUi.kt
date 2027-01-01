package com.zamotkin.extrahealthgarmin.ui.common

import com.zamotkin.extrahealthgarmin.R
import com.zamotkin.extrahealthgarmin.health.ReverseMetric
import com.zamotkin.extrahealthgarmin.health.ReverseOverview

/**
 * What is wrong with the reverse export on Home (task
 * tefal2garmin-reverse-export-l9k.4): nothing can sync, or an active metric's
 * last pass failed. The Home line renders both loud; `null` is the quiet line.
 */
enum class ReverseHomeProblem { NONE_CAN_SYNC, NEEDS_ATTENTION }

/**
 * The Home tab's reverse export line, already detached from the health/
 * model so the render layer never sees sync types — the counterpart of
 * [com.zamotkin.extrahealthgarmin.ui.WeighInHeroUi]. [metricLabels] are the
 * string resources of the metrics that can sync right now, in [ReverseMetric]
 * order; [lastPassEpochMs] is `null` while the export has never run.
 */
data class ReverseHomeUi(
    val metricLabels: List<Int>,
    val lastPassEpochMs: Long?,
    val problem: ReverseHomeProblem?
)

/**
 * Maps the facade's [overview] onto the Home line. `null` when nothing is
 * known about the export or its master switch is off — Home then shows no
 * line at all (requirement R9). Otherwise the labels of the active metrics;
 * [ReverseHomeProblem.NONE_CAN_SYNC] when a metric is selected but none is
 * active, [ReverseHomeProblem.NEEDS_ATTENTION] when an active metric's last
 * pass failed, otherwise no problem. Pure — the screens resolve the resources.
 */
fun reverseHomeUi(overview: ReverseOverview?): ReverseHomeUi? {
    if (overview == null || !overview.state.enabled) return null
    val problem = when {
        overview.state.metrics.isNotEmpty() && overview.activeMetrics.isEmpty() ->
            ReverseHomeProblem.NONE_CAN_SYNC
        overview.needsAttention -> ReverseHomeProblem.NEEDS_ATTENTION
        else -> null
    }
    return ReverseHomeUi(
        metricLabels = overview.activeMetrics.map { reverseMetricLabel(it) },
        lastPassEpochMs = overview.state.lastPassEpochMs,
        problem = problem
    )
}

/** The metric's name as a string resource — the one label of the export's Home line and Settings rows. */
fun reverseMetricLabel(metric: ReverseMetric): Int = when (metric) {
    ReverseMetric.HRV -> R.string.reverse_metric_hrv
    ReverseMetric.SPO2 -> R.string.reverse_metric_spo2
    ReverseMetric.RESPIRATION -> R.string.reverse_metric_respiration
    ReverseMetric.VO2_MAX -> R.string.reverse_metric_vo2_max
    ReverseMetric.SKIN_TEMPERATURE -> R.string.reverse_metric_skin_temperature
}
