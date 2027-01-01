package com.zamotkin.extrahealthgarmin.ui.common

import com.zamotkin.extrahealthgarmin.R
import com.zamotkin.extrahealthgarmin.health.ReverseMetric
import com.zamotkin.extrahealthgarmin.health.ReverseMetricAccess
import com.zamotkin.extrahealthgarmin.health.ReverseMetricStats
import com.zamotkin.extrahealthgarmin.health.ReverseOverview
import com.zamotkin.extrahealthgarmin.health.ReverseSyncState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [reverseHomeUi] tests (task tefal2garmin-reverse-export-l9k.4), bug-named
 * per the TDD list: the Home line of the reverse export is absent unless the
 * export is on (requirement R9), lists the metrics that can sync in
 * [ReverseMetric] order, and is loud when nothing can sync or an active
 * metric's last pass failed. Pure data — the ids are string resources the
 * screens resolve.
 */
class ReverseStatusUiTest {

    /** An overview of an enabled export where every metric passes both gates. */
    private fun overview(
        state: ReverseSyncState,
        active: Set<ReverseMetric> = ReverseMetric.entries.toSet()
    ) = ReverseOverview(
        state = state,
        access = ReverseMetric.entries.associateWith {
            ReverseMetricAccess(permissionGranted = true, recordAvailable = it in active)
        }
    )

    private fun state(
        vararg metrics: ReverseMetric,
        enabled: Boolean = true,
        lastPassEpochMs: Long? = 1_700_000_000_000L,
        stats: Map<ReverseMetric, ReverseMetricStats> = emptyMap()
    ) = ReverseSyncState(enabled = enabled, metrics = metrics.toSet(), stats = stats, lastPassEpochMs = lastPassEpochMs)

    private fun label(metric: ReverseMetric) = reverseMetricLabel(metric)

    /** Catches a line on Home before anything is known about the export. */
    @Test
    fun `no_overview_means_no_line`() {
        assertNull(reverseHomeUi(null))
    }

    /** Catches a line on Home for an export the user turned off while metrics stay selected. */
    @Test
    fun `export_off_means_no_line`() {
        assertNull(
            reverseHomeUi(overview(state(ReverseMetric.HRV, enabled = false)))
        )
    }

    /** Catches the line listing a blocked metric, or listing the active ones out of order. */
    @Test
    fun `active_metrics_are_listed_in_order`() {
        val ui = reverseHomeUi(
            overview(
                state(ReverseMetric.SKIN_TEMPERATURE, ReverseMetric.SPO2, ReverseMetric.HRV, ReverseMetric.VO2_MAX),
                active = setOf(ReverseMetric.SKIN_TEMPERATURE, ReverseMetric.HRV)
            )
        )!!

        assertEquals(
            listOf(label(ReverseMetric.HRV), label(ReverseMetric.SKIN_TEMPERATURE)),
            ui.metricLabels
        )
        assertEquals(1_700_000_000_000L, ui.lastPassEpochMs)
        assertNull(ui.problem)
    }

    /** Catches a quiet, empty line while the user selected metrics none of which can sync. */
    @Test
    fun `no_active_metric_is_a_problem`() {
        val ui = reverseHomeUi(overview(state(ReverseMetric.HRV), active = emptySet()))!!

        assertTrue("no metric can sync, so none is listed", ui.metricLabels.isEmpty())
        assertEquals(ReverseHomeProblem.NONE_CAN_SYNC, ui.problem)
    }

    /** Catches a quiet line over a metric whose last pass failed — and a loud one over a blocked metric's error. */
    @Test
    fun `an_errored_metric_needs_attention`() {
        val errored = state(
            ReverseMetric.HRV,
            stats = mapOf(ReverseMetric.HRV to ReverseMetricStats(lastError = "RETRYABLE: GarminConnectionError"))
        )
        assertEquals(ReverseHomeProblem.NEEDS_ATTENTION, reverseHomeUi(overview(errored))!!.problem)

        // The error of a metric that cannot sync is not attention-worthy: it is not even listed.
        assertEquals(
            ReverseHomeProblem.NONE_CAN_SYNC,
            reverseHomeUi(overview(errored, active = emptySet()))!!.problem
        )
    }

    /** Catches two metrics sharing one label, which would make the Home line unreadable. */
    @Test
    fun `every_metric_has_its_own_label`() {
        val labels = ReverseMetric.entries.map { reverseMetricLabel(it) }
        assertEquals(labels.size, labels.toSet().size)
    }
}
