package com.zamotkin.extrahealthgarmin.health

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.util.Collections

/**
 * [ReverseSyncState] switches and [FileReverseSyncStateStore] persistence —
 * bug-named per the RS-3 TDD list. The file store runs on the plain JVM
 * with a temporary folder; android.util.Log is a no-op stub here.
 */
class ReverseSyncStateTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val day = LocalDate.of(2026, 1, 15)

    private fun newStore(name: String = "reverse-sync-state.json"): FileReverseSyncStateStore =
        FileReverseSyncStateStore(File(tmp.root, name))

    @Test
    fun `turning_a_metric_on_turns_the_master_switch_on`() {
        val state = ReverseSyncState().withMetric(ReverseMetric.HRV, true)

        assertTrue(state.enabled)
        assertEquals(setOf(ReverseMetric.HRV), state.metrics)
        // Turning the master switch on alone selects nothing.
        assertTrue(ReverseSyncState().withEnabled(true).metrics.isEmpty())
    }

    @Test
    fun `turning_the_last_metric_off_keeps_the_master_switch`() {
        val state = ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.HRV, ReverseMetric.SPO2))

        val one = state.withMetric(ReverseMetric.HRV, false)
        assertEquals(setOf(ReverseMetric.SPO2), one.metrics)
        assertTrue(one.enabled)

        val none = one.withMetric(ReverseMetric.SPO2, false)
        assertTrue(none.metrics.isEmpty())
        assertTrue("the master switch stays as it is", none.enabled)
        assertFalse(ReverseSyncState().withMetric(ReverseMetric.HRV, false).enabled)
    }

    @Test
    fun `json_round_trip_keeps_everything`() {
        val stats = mapOf(
            ReverseMetric.HRV to ReverseMetricStats(
                writtenTotal = 12L,
                lastSuccessEpochMs = 1_768_000_000_000L,
                lastError = null,
                lastDigest = null
            ),
            ReverseMetric.SPO2 to ReverseMetricStats(
                writtenTotal = 3L,
                lastSuccessEpochMs = 1_767_000_000_000L,
                lastError = "SCHEMA_MISMATCH: object{}",
                lastDigest = "object{}"
            )
        )
        val state = ReverseSyncState(
            enabled = true,
            metrics = setOf(ReverseMetric.VO2_MAX, ReverseMetric.HRV, ReverseMetric.SPO2),
            anchors = mapOf(ReverseMetric.HRV to day, ReverseMetric.SPO2 to day.minusDays(1)),
            journal = mapOf(
                ReverseMetric.HRV to setOf(day.minusDays(3), day.minusDays(2), day.minusDays(1)),
                ReverseMetric.SPO2 to emptySet()
            ),
            stats = stats,
            lastPassEpochMs = 1_768_000_123_456L
        )
        newStore().save(state)

        assertEquals(state, newStore().load())
        assertEquals(ReverseSyncState(), newStore().also { it.save(ReverseSyncState()) }.load())
    }

    @Test
    fun `corrupted_file_loads_the_default_state`() {
        val file = File(tmp.root, "reverse-sync-state.json")

        file.writeText("{{{not json at all")
        assertEquals(ReverseSyncState(), newStore().load())

        // An older layout: the same keys holding other shapes than today's.
        file.writeText("""{"enabled":"yes","metrics":"HRV"}""")
        assertEquals(ReverseSyncState(), newStore().load())

        file.writeText("""{"enabled":true,"metrics":["HRV"],"anchors":{"HRV":"January 15"}}""")
        assertEquals(ReverseSyncState(), newStore().load())

        file.writeText("""{"enabled":true,"metrics":["NOT_A_METRIC"]}""")
        assertEquals(ReverseSyncState(), newStore().load())

        file.writeText("[1,2,3]")
        assertEquals(ReverseSyncState(), newStore().load())
    }

    @Test
    fun `missing_file_loads_the_default_state`() {
        assertEquals(ReverseSyncState(), newStore().load())
    }

    @Test
    fun `journal_is_trimmed_to_the_limit`() {
        val dates = (0 until ReverseSyncState.JOURNAL_LIMIT + 50).map { day.minusDays(it.toLong()) }

        val state = ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.SPO2))
            .withJournaled(ReverseMetric.SPO2, dates)

        val journal = state.journal.getValue(ReverseMetric.SPO2)
        assertEquals(ReverseSyncState.JOURNAL_LIMIT, journal.size)
        // The newest dates survive; the oldest fifty are dropped.
        assertEquals(dates.take(ReverseSyncState.JOURNAL_LIMIT).toSet(), journal)
        assertFalse(dates.last() in journal)

        // Adding a date that is already there does not grow the journal.
        assertEquals(ReverseSyncState.JOURNAL_LIMIT, state.withJournaled(ReverseMetric.SPO2, setOf(day)).journal.getValue(ReverseMetric.SPO2).size)
    }

    @Test
    fun `anchors_survive_a_new_store_instance`() {
        val state = ReverseSyncState(
            enabled = true,
            metrics = setOf(ReverseMetric.RESPIRATION),
            anchors = mapOf(ReverseMetric.RESPIRATION to day)
        )
        newStore().save(state)

        val loaded = newStore().load()
        assertEquals(mapOf(ReverseMetric.RESPIRATION to day), loaded.anchors)
        assertNull(loaded.lastPassEpochMs)
    }

    /**
     * Catches a read-modify-write that releases the lock between its load and
     * its save: two updates of different fields would overwrite each other
     * and one of them would be lost. Both threads share one store instance,
     * as the wiring's memoized store does.
     */
    @Test
    fun `file_store_update_holds_the_lock_across_load_and_save`() {
        val store = newStore("update-race.json")
        store.save(ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.HRV), lastPassEpochMs = 0L))
        val rounds = 50
        val failures = Collections.synchronizedList(mutableListOf<Throwable>())
        val passTime = Thread {
            try {
                repeat(rounds) { store.update { it.copy(lastPassEpochMs = (it.lastPassEpochMs ?: 0L) + 1) } }
            } catch (t: Throwable) {
                failures += t
            }
        }
        val journal = Thread {
            try {
                repeat(rounds) { n -> store.update { it.withJournaled(ReverseMetric.HRV, listOf(day.minusDays(n.toLong()))) } }
            } catch (t: Throwable) {
                failures += t
            }
        }
        passTime.start()
        journal.start()
        passTime.join()
        journal.join()

        assertTrue("a thread died: $failures", failures.isEmpty())
        val loaded = newStore("update-race.json").load()
        assertEquals(rounds.toLong(), loaded.lastPassEpochMs)
        assertEquals((0 until rounds).map { day.minusDays(it.toLong()) }.toSet(), loaded.journal[ReverseMetric.HRV])
        assertEquals(setOf(ReverseMetric.HRV), loaded.metrics)
    }
}
