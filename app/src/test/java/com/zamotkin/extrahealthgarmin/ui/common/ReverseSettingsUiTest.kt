package com.zamotkin.extrahealthgarmin.ui.common

import com.zamotkin.extrahealthgarmin.R
import com.zamotkin.extrahealthgarmin.health.ReverseMetric
import com.zamotkin.extrahealthgarmin.health.ReverseMetricAccess
import com.zamotkin.extrahealthgarmin.health.ReverseMetricStats
import com.zamotkin.extrahealthgarmin.health.ReverseOverview
import com.zamotkin.extrahealthgarmin.health.ReverseSyncState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the pure mappers of the reverse export's Settings block and
 * Diagnostics rows (task tefal2garmin-reverse-export-l9k.5), bug-named per
 * the TDD list. The overviews take the facade's shape: `access` holds an
 * entry only for a metric the facade probed, so an unprobed one has none -
 * the tests pin that a missing entry means "not probed", never
 * "unsupported" (otherwise no metric could ever be turned on). The time
 * resolver is a test double that echoes the stamp, so the assertions stay
 * resource-free.
 */
class ReverseSettingsUiTest {

    private val timeAgo: (Long?) -> String? = { it?.let { stamp -> "T$stamp" } }

    private fun overview(
        state: ReverseSyncState,
        access: Map<ReverseMetric, ReverseMetricAccess> = emptyMap(),
    ) = ReverseOverview(state, access)

    private fun granted(available: Boolean = true) = ReverseMetricAccess(permissionGranted = true, recordAvailable = available)

    private fun block(overview: ReverseOverview?, denied: Set<ReverseMetric> = emptySet(), syncing: Boolean = false) =
        reverseBlockUi(overview, denied, syncing, timeAgo)

    private fun row(ui: ReverseBlockUi, metric: ReverseMetric) = ui.rows.single { it.metric == metric }

    private fun stateOf(vararg metrics: ReverseMetric, stats: Map<ReverseMetric, ReverseMetricStats> = emptyMap()) =
        ReverseSyncState(enabled = true, metrics = metrics.toSet(), stats = stats, lastPassEpochMs = 5_000L)

    // ------------------------------------------------------------------ //
    //  The rows' hints                                                    //
    // ------------------------------------------------------------------ //

    /** Catches an unsupported record type offering a switch the user can turn on, or hiding why it cannot. */
    @Test
    fun `unsupported_metric_shows_the_unsupported_hint`() {
        val ui = block(overview(stateOf(ReverseMetric.SKIN_TEMPERATURE), mapOf(ReverseMetric.SKIN_TEMPERATURE to granted(available = false))))

        val row = row(ui, ReverseMetric.SKIN_TEMPERATURE)
        assertFalse(row.supported)
        assertEquals(R.string.reverse_hint_unsupported, row.hintRes)
        assertNull(row.hintArg)
    }

    /** Catches a metric whose last pass failed still reading as up to date. */
    @Test
    fun `errored_metric_shows_the_failed_hint`() {
        val stats = mapOf(ReverseMetric.HRV to ReverseMetricStats(writtenTotal = 3, lastSuccessEpochMs = 1_000L, lastError = "RATE_LIMITED"))
        val ui = block(overview(stateOf(ReverseMetric.HRV, stats = stats), mapOf(ReverseMetric.HRV to granted())))

        assertEquals(R.string.reverse_hint_failed, row(ui, ReverseMetric.HRV).hintRes)
    }

    /** Catches the hint dropping the last success time, or printing it when there was none. */
    @Test
    fun `healthy_metric_shows_its_last_success_time`() {
        val stats = mapOf(ReverseMetric.HRV to ReverseMetricStats(writtenTotal = 3, lastSuccessEpochMs = 1_700_000_000_000L))
        val fresh = block(overview(stateOf(ReverseMetric.HRV, stats = stats), mapOf(ReverseMetric.HRV to granted())))
        assertEquals(R.string.reverse_hint_ok, row(fresh, ReverseMetric.HRV).hintRes)
        assertEquals("T1700000000000", row(fresh, ReverseMetric.HRV).hintArg)

        // Never run: the "not yet" resource carries no argument.
        val never = block(overview(stateOf(ReverseMetric.HRV), mapOf(ReverseMetric.HRV to granted())))
        assertEquals(R.string.reverse_not_yet, row(never, ReverseMetric.HRV).hintRes)
        assertNull(row(never, ReverseMetric.HRV).hintArg)
    }

    /** Catches a selected metric without its permission reading as fine (requirement R2: the reason is one line). */
    @Test
    fun `selected_metric_without_permission_asks_for_it`() {
        val access = mapOf(ReverseMetric.HRV to ReverseMetricAccess(permissionGranted = false, recordAvailable = true))
        val ui = block(overview(stateOf(ReverseMetric.HRV), access))

        val row = row(ui, ReverseMetric.HRV)
        assertTrue(row.selected)
        assertEquals(R.string.reverse_hint_needs_permission, row.hintRes)
    }

    /** Catches a metric the user denied this session being offered again as switchable, or losing its reason. */
    @Test
    fun `denied_metric_shows_the_denied_hint`() {
        val denied = block(overview(stateOf()), denied = setOf(ReverseMetric.SPO2))
        val row = row(denied, ReverseMetric.SPO2)
        assertFalse(row.selected)
        assertEquals(R.string.reverse_hint_denied, row.hintRes)
        assertEquals(setOf(ReverseMetric.SPO2), denied.denied)

        // Denied outranks "needs permission" for a metric that is selected too.
        val access = mapOf(ReverseMetric.SPO2 to ReverseMetricAccess(permissionGranted = false, recordAvailable = true))
        assertEquals(R.string.reverse_hint_denied, row(block(overview(stateOf(ReverseMetric.SPO2), access), setOf(ReverseMetric.SPO2)), ReverseMetric.SPO2).hintRes)
    }

    /**
     * Catches an unselected, permitted metric being hinted at: once the
     * facade probed it and its permission is there, an unselected row is
     * quiet - the switch stays enabled and says nothing until it is on.
     */
    @Test
    fun `unselected_permitted_metric_has_no_hint`() {
        val ui = block(overview(stateOf(ReverseMetric.HRV), mapOf(ReverseMetric.HRV to granted(), ReverseMetric.SPO2 to granted())))

        val row = row(ui, ReverseMetric.SPO2)
        assertFalse(row.selected)
        assertTrue("a probed, available metric is offered", row.supported)
        assertNull(row.hintRes)
        assertNull(row.hintArg)
    }

    /**
     * Catches a fresh user tapping a metric without knowing what the tap
     * will do: the master switch reveals the rows with every metric off, and
     * an unselected metric whose permission is missing says so - exactly
     * what its own switch will ask for.
     */
    @Test
    fun `unselected_metric_without_permission_shows_the_needs_permission_hint`() {
        val access = mapOf(ReverseMetric.SPO2 to ReverseMetricAccess(permissionGranted = false, recordAvailable = true))
        // The state right after the master tap on a fresh install: on, nothing selected.
        val ui = block(overview(ReverseSyncState(enabled = true), access))

        val row = row(ui, ReverseMetric.SPO2)
        assertFalse(row.selected)
        assertTrue(row.supported)
        assertEquals(R.string.reverse_hint_needs_permission, row.hintRes)
        assertNull(row.hintArg)
        assertFalse("nothing selected can sync", ui.anyCanSync)
    }

    /**
     * Catches a metric the user denied this session reading as a plain
     * "needs permission" once it is unselected: the denied reason stays
     * until a later tap is granted, and "not supported" still outranks both.
     */
    @Test
    fun `denied_unselected_metric_still_shows_the_denied_hint`() {
        val access = mapOf(ReverseMetric.SPO2 to ReverseMetricAccess(permissionGranted = false, recordAvailable = true))
        val denied = block(overview(ReverseSyncState(enabled = true), access), denied = setOf(ReverseMetric.SPO2))

        assertFalse(row(denied, ReverseMetric.SPO2).selected)
        assertEquals(R.string.reverse_hint_denied, row(denied, ReverseMetric.SPO2).hintRes)

        val unsupported = mapOf(ReverseMetric.SKIN_TEMPERATURE to ReverseMetricAccess(permissionGranted = false, recordAvailable = false))
        assertEquals(
            R.string.reverse_hint_unsupported,
            row(block(overview(ReverseSyncState(enabled = true), unsupported), denied = setOf(ReverseMetric.SKIN_TEMPERATURE)), ReverseMetric.SKIN_TEMPERATURE).hintRes,
        )
    }

    // ------------------------------------------------------------------ //
    //  The block                                                          //
    // ------------------------------------------------------------------ //

    /** Catches an unknown export (no Health Connect, nothing read yet) drawing switches or figures. */
    @Test
    fun `no_overview_means_a_disabled_block`() {
        val ui = reverseBlockUi(null, emptySet(), syncing = false, timeAgo = timeAgo)

        assertFalse(ui.enabled)
        assertTrue(ui.rows.isEmpty())
        assertNull(ui.lastPassEpochMs)
        assertEquals(0L, ui.recordsWritten)
    }

    /**
     * Pins [ReverseBlockUi.backfillEnabled] (bug tefal2garmin-9i9l): the
     * export's own backfill does not read weigh-ins, so the button must not
     * wait for the weigh-in read permissions — a metric that can sync and
     * no pass running is enough.
     */
    @Test
    fun `backfill_button_works_without_the_weigh_in_read_permissions`() {
        // A selected, permitted, supported metric: the block's own truth of
        // "there is something to backfill".
        val canSync = block(
            overview(
                stateOf(ReverseMetric.HRV),
                mapOf(ReverseMetric.HRV to granted()),
            )
        )
        // Nothing selected that can sync: nothing to backfill.
        val nothingToSync = block(
            overview(
                ReverseSyncState(enabled = true),
                mapOf(ReverseMetric.SPO2 to ReverseMetricAccess(permissionGranted = false, recordAvailable = true)),
            )
        )
        // A pass in flight: never enabled.
        val syncing = reverseBlockUi(
            overview(stateOf(ReverseMetric.HRV), mapOf(ReverseMetric.HRV to granted())),
            emptySet(), syncing = true, timeAgo = timeAgo,
        )

        assertTrue("a metric that can sync and no pass running is enough", canSync.backfillEnabled())
        assertFalse("nothing to backfill", nothingToSync.backfillEnabled())
        assertFalse("a pass in flight keeps the button off", syncing.backfillEnabled())
    }

    /** Catches the records line counting one metric, or the newest pass only. */
    @Test
    fun `records_written_are_summed`() {
        val stats = mapOf(
            ReverseMetric.HRV to ReverseMetricStats(writtenTotal = 3),
            ReverseMetric.SPO2 to ReverseMetricStats(writtenTotal = 5),
        )
        val ui = block(overview(stateOf(ReverseMetric.HRV, ReverseMetric.SPO2, stats = stats)))

        assertEquals(8L, ui.recordsWritten)
    }

    /** Catches rows out of order, or a flag of the state not reaching the screen. */
    @Test
    fun `rows_follow_the_metric_order_and_carry_the_block_flags`() {
        val ui = reverseBlockUi(
            overview(stateOf(ReverseMetric.SPO2, ReverseMetric.HRV)),
            denied = setOf(ReverseMetric.VO2_MAX),
            syncing = true,
            timeAgo = timeAgo,
        )

        assertEquals(ReverseMetric.entries, ui.rows.map { it.metric })
        assertTrue(ui.enabled)
        assertEquals(5_000L, ui.lastPassEpochMs)
        assertTrue(ui.syncing)
        assertEquals(setOf(ReverseMetric.VO2_MAX), ui.denied)
        assertEquals(setOf(ReverseMetric.SPO2, ReverseMetric.HRV), ui.rows.filter { it.selected }.map { it.metric }.toSet())
    }

    // ------------------------------------------------------------------ //
    //  Diagnostics                                                        //
    // ------------------------------------------------------------------ //

    /** Catches a diagnostics row without its count, its last outcome or the keys-only digest of a schema change. */
    @Test
    fun `diagnostic_rows_carry_count_status_and_digest`() {
        val stats = mapOf(
            ReverseMetric.HRV to ReverseMetricStats(writtenTotal = 12, lastSuccessEpochMs = 1_000L),
            ReverseMetric.SPO2 to ReverseMetricStats(writtenTotal = 0, lastSuccessEpochMs = 2_000L, lastError = "SCHEMA_MISMATCH", lastDigest = "hrvSampleList:array,hrv values in a string"),
        )
        val overview = overview(stateOf(ReverseMetric.HRV, ReverseMetric.SPO2, ReverseMetric.VO2_MAX, stats = stats))
        val rows = reverseDiagnosticRows(
            overview,
            ReverseTexts(written = { "$it written" }, lastSuccess = { "ok@$it" }),
        )

        assertEquals(
            listOf(
                ReverseDiagnosticRow(R.string.reverse_metric_hrv, "12 written · ok@1000", null),
                ReverseDiagnosticRow(R.string.reverse_metric_spo2, "0 written · ok@2000 · SCHEMA_MISMATCH", "hrvSampleList:array,hrv values in a string"),
                // Selected but never run: the count alone, no time, no error.
                ReverseDiagnosticRow(R.string.reverse_metric_vo2_max, "0 written", null),
            ),
            rows,
        )
        assertTrue("no overview, no rows", reverseDiagnosticRows(null).isEmpty())
    }
}
