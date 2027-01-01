package com.zamotkin.extrahealthgarmin.health

import android.content.Context
import android.content.ContextWrapper
import androidx.health.connect.client.records.Record
import com.zamotkin.extrahealthgarmin.garmin.wellness.GarminWellnessPaths
import com.zamotkin.extrahealthgarmin.garmin.wellness.WellnessReply
import com.zamotkin.extrahealthgarmin.garmin.wellness.WellnessRemote
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * The reverse-export members of [HealthSyncFacade] (task
 * tefal2garmin-reverse-export-l9k.4), bug-named per the TDD list: the
 * default bodies that keep every fake untouched, the [ReverseOverview] the
 * interface draws from, the device without Health Connect, the two callers
 * sharing one engine, and the real facade's switches reaching that engine.
 *
 * Plain JVM: the [ReverseSync] under test is the real engine over a scripted
 * fake [WellnessRemote], a recording fake [HealthRecordSink] and an in-memory
 * store, injected into [RealHealthSyncFacade] through its providers (the
 * production defaults go through the process-wide memos that
 * HealthSyncWiringTest pins). Every value below is synthetic.
 */
class HealthSyncFacadeReverseTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val today: LocalDate = LocalDate.of(2026, 3, 10)

    // ------------------------------------------------------------------ //
    //  Fakes                                                              //
    // ------------------------------------------------------------------ //

    /** One script for every path; [gate] holds a request in flight when set. */
    private class ScriptedRemote : WellnessRemote {
        val paths = mutableListOf<String>()
        /** `enter <path>` / `exit <path>` per request, for the serialization test. */
        val log = mutableListOf<String>()
        var script: suspend (String) -> WellnessReply = { WellnessReply.Ok("") }

        /** When set, the first request signals it and waits for it before answering. */
        var gate: Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>? = null

        override suspend fun get(path: String): WellnessReply {
            paths += path
            log += "enter $path"
            gate?.let { (entered, release) ->
                gate = null
                entered.complete(Unit)
                release.await()
            }
            val reply = script(path)
            log += "exit $path"
            return reply
        }
    }

    private class RecordingSink : HealthRecordSink {
        var granted: Set<String> = ReverseMetric.ALL_WRITE_PERMISSIONS
        var unavailable: Set<ReverseMetric> = emptySet()
        var permissionException: Exception? = null
        var availabilityException: Exception? = null
        val inserts = mutableListOf<List<Record>>()

        override suspend fun grantedWritePermissions(): Set<String> {
            permissionException?.let { throw it }
            return granted
        }

        override suspend fun isMetricAvailable(metric: ReverseMetric): Boolean {
            availabilityException?.let { throw it }
            return metric !in unavailable
        }

        override suspend fun insert(records: List<Record>): Boolean {
            inserts += records
            return true
        }
    }

    private class MemoryStore : ReverseSyncStateStore {
        var state = ReverseSyncState()
        var saves = 0

        override fun load(): ReverseSyncState = state

        override fun save(state: ReverseSyncState) {
            saves++
            this.state = state
        }
    }

    /** The engine under every test, built over the three fakes and the fixed [clock]. */
    private inner class Rig {
        val remote = ScriptedRemote()
        val sink = RecordingSink()
        val store = MemoryStore()
        val engine = ReverseSync(remote, sink, store, clock, pause = {})
    }

    /** Answers every HRV range with one synthetic night per date of the range. */
    private fun Rig.answersHrv() {
        remote.script = { path ->
            val parts = path.split('/')
            val from = LocalDate.parse(parts[parts.size - 2])
            val to = LocalDate.parse(parts.last())
            WellnessReply.Ok(hrvBody(from.datesUntil(to.plusDays(1)).toList()))
        }
    }

    private fun hrvBody(dates: List<LocalDate>): String = JSONObject()
        .put(
            "hrvSummaries",
            JSONArray(dates.map { JSONObject().put("calendarDate", it.toString()).put("lastNightAvg", 41.5) })
        )
        .toString()

    /** The production facade over injected collaborators — the defaults (the process-wide memos) are not touched here. */
    private fun realFacade(rig: Rig): RealHealthSyncFacade = RealHealthSyncFacade(
        context = ContextWrapper(null),
        stateStore = FileSyncStateStore(File(tmp.root, "hc-sync-state.json")),
        uploaderProvider = { throw AssertionError("the forward upload is not under test here") },
        reverseSyncProvider = { rig.engine },
        reverseSinkProvider = { rig.sink }
    )

    // ------------------------------------------------------------------ //
    //  The default bodies                                                 //
    // ------------------------------------------------------------------ //

    /** Catches a new facade member losing its default body: every existing fake would stop compiling, and an untouched fake would ever answer "active". */
    @Test
    fun `default_members_are_inert`() = runTest {
        val minimal = object : HealthSyncFacade {
            override suspend fun status() = HcStatusSnapshot(HcSdkStatus.Available, true)
            override suspend fun sync(): SyncResult = SyncResult.Idle
            override suspend fun backfill(window: Duration): SyncResult = SyncResult.Idle
            override fun lastSyncEpochMs(): Long? = null
            override fun permissionsToRequest(): Set<String> = emptySet()
        }

        assertEquals(ReverseSyncResult.INACTIVE, minimal.syncReverse())
        assertEquals(ReverseSyncResult.INACTIVE, minimal.reverseBackfill(Duration.ofDays(7)))
        assertFalse("an untouched fake never reports an active export", minimal.syncReverse().isActive)
        assertNull("an untouched fake knows nothing about the export", minimal.reverseOverview())
        minimal.setReverseEnabled(true) // must not throw
        minimal.setReverseMetric(ReverseMetric.HRV, true) // must not throw
    }

    // ------------------------------------------------------------------ //
    //  The overview                                                       //
    // ------------------------------------------------------------------ //

    /** Catches the interface offering a metric as active that a pass would gate out for its write permission. */
    @Test
    fun `overview_marks_a_metric_blocked_without_permission`() = runTest {
        val rig = Rig()
        rig.store.state = ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.HRV, ReverseMetric.SPO2))
        rig.sink.granted = setOf(ReverseMetric.SPO2.writePermission)

        val overview = reverseOverviewOf(rig.store.state, rig.sink)

        assertEquals(setOf(ReverseMetric.SPO2), overview.activeMetrics)
        assertEquals(setOf(ReverseMetric.HRV), overview.blockedMetrics)
        assertEquals(ReverseMetricAccess(permissionGranted = false, recordAvailable = true), overview.access[ReverseMetric.HRV])
        assertEquals(ReverseMetricAccess(permissionGranted = true, recordAvailable = true), overview.access[ReverseMetric.SPO2])
        assertEquals("the persisted state rides along untouched", rig.store.state, overview.state)
    }

    /** Catches the interface offering a metric this device cannot store (skin temperature without the Health Connect feature). */
    @Test
    fun `overview_marks_a_metric_blocked_without_record_support`() = runTest {
        val rig = Rig()
        rig.store.state = ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.SKIN_TEMPERATURE, ReverseMetric.HRV))
        rig.sink.unavailable = setOf(ReverseMetric.SKIN_TEMPERATURE)

        val overview = reverseOverviewOf(rig.store.state, rig.sink)

        assertEquals(setOf(ReverseMetric.HRV), overview.activeMetrics)
        assertEquals(setOf(ReverseMetric.SKIN_TEMPERATURE), overview.blockedMetrics)
        assertEquals(ReverseMetricAccess(permissionGranted = true, recordAvailable = false), overview.access[ReverseMetric.SKIN_TEMPERATURE])
    }

    /**
     * Catches an unsupported metric waiting to be switched on before it says
     * so: while the export is on, every metric is probed, selected or not.
     */
    @Test
    fun `overview_probes_every_metric_while_the_export_is_on`() = runTest {
        val rig = Rig()
        rig.store.state = ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.HRV))
        rig.sink.unavailable = setOf(ReverseMetric.SKIN_TEMPERATURE)

        val overview = reverseOverviewOf(rig.store.state, rig.sink)

        assertEquals("all five metrics are described", ReverseMetric.entries.toSet(), overview.access.keys)
        assertEquals(
            ReverseMetricAccess(permissionGranted = true, recordAvailable = false),
            overview.access[ReverseMetric.SKIN_TEMPERATURE]
        )
        assertEquals("only the selected ones are active or blocked", setOf(ReverseMetric.HRV), overview.activeMetrics + overview.blockedMetrics)
    }

    /** Catches a device with the export off paying Health Connect calls for nothing. */
    @Test
    fun `overview_probes_nothing_while_the_export_is_off`() = runTest {
        var calls = 0
        val sink = object : HealthRecordSink {
            override suspend fun grantedWritePermissions(): Set<String> { calls++; return emptySet() }
            override suspend fun isMetricAvailable(metric: ReverseMetric): Boolean { calls++; return false }
            override suspend fun insert(records: List<Record>): Boolean = true
        }

        val overview = reverseOverviewOf(ReverseSyncState(), sink)

        assertEquals(ReverseOverview(ReverseSyncState()), overview)
        assertEquals("nothing is probed while the export is off", 0, calls)
    }

    /** Catches a quiet Home line over a metric whose last pass failed — and a loud one over a metric that is blocked or not even selected. */
    @Test
    fun `overview_flags_an_error_on_an_active_metric`() = runTest {
        val rig = Rig()
        rig.store.state = ReverseSyncState(
            enabled = true,
            metrics = setOf(ReverseMetric.HRV, ReverseMetric.SPO2),
            stats = mapOf(ReverseMetric.HRV to ReverseMetricStats(lastError = "RETRYABLE"))
        )
        assertTrue("an active metric's error needs attention", reverseOverviewOf(rig.store.state, rig.sink).needsAttention)

        // A stamped success is `lastError = null` with the time set (the engine's endStats).
        rig.store.state = rig.store.state.copy(stats = mapOf(ReverseMetric.HRV to ReverseMetricStats(lastError = null, lastSuccessEpochMs = 1L)))
        assertFalse("a stamped success clears the error", reverseOverviewOf(rig.store.state, rig.sink).needsAttention)

        // The error of a BLOCKED metric is not attention-worthy: the block is the interface's own story.
        rig.store.state = rig.store.state.copy(stats = mapOf(ReverseMetric.HRV to ReverseMetricStats(lastError = "PERMISSION_MISSING")))
        rig.sink.granted = setOf(ReverseMetric.SPO2.writePermission)
        assertFalse("a blocked metric's error is quiet", reverseOverviewOf(rig.store.state, rig.sink).needsAttention)

        // The error of a metric the user turned off is not attention-worthy either.
        rig.sink.granted = ReverseMetric.ALL_WRITE_PERMISSIONS
        rig.store.state = rig.store.state.copy(metrics = setOf(ReverseMetric.SPO2))
        assertFalse("a deselected metric's error is quiet", reverseOverviewOf(rig.store.state, rig.sink).needsAttention)
    }

    /** Catches the export requesting Garmin on a device without Health Connect: nothing can be written, so every metric is blocked and no request runs. */
    @Test
    fun `overview_is_empty_when_health_connect_is_unavailable`() = runTest {
        val rig = Rig()
        rig.store.state = ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.HRV, ReverseMetric.SPO2))
        val unavailableEngine = ReverseSync(rig.remote, UnavailableRecordSink, rig.store, clock, pause = {})

        val overview = reverseOverviewOf(rig.store.state, UnavailableRecordSink)

        assertTrue("no metric can sync", overview.activeMetrics.isEmpty())
        assertEquals("every selected metric is blocked", setOf(ReverseMetric.HRV, ReverseMetric.SPO2), overview.blockedMetrics)
        assertEquals(
            "every metric is described as blocked, selected or not",
            ReverseMetric.entries.associateWith { ReverseMetricAccess(false, false) },
            overview.access
        )
        assertFalse("nothing is active, so nothing needs attention", overview.needsAttention)

        val result = unavailableEngine.sync()
        assertEquals("the pass makes no Garmin request", emptyList<String>(), rig.remote.paths)
        assertEquals(
            mapOf(
                ReverseMetric.HRV to ReverseMetricOutcome(ReverseMetricStatus.PERMISSION_MISSING),
                ReverseMetric.SPO2 to ReverseMetricOutcome(ReverseMetricStatus.PERMISSION_MISSING)
            ),
            result.outcomes
        )
        assertFalse(result.isActive)
    }

    /** Catches a provider failure during the access read surfacing as "can sync" or crashing the interface. */
    @Test
    fun `a_throwing_sink_call_counts_as_blocked_and_a_cancellation_is_rethrown`() = runTest {
        val rig = Rig()
        rig.store.state = ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.HRV))

        rig.sink.permissionException = IllegalStateException("provider down")
        val noPermission = reverseOverviewOf(rig.store.state, rig.sink)
        assertFalse(noPermission.access.getValue(ReverseMetric.HRV).permissionGranted)
        assertTrue(noPermission.activeMetrics.isEmpty())

        rig.sink.permissionException = null
        rig.sink.availabilityException = IllegalStateException("feature probe failed")
        val noRecord = reverseOverviewOf(rig.store.state, rig.sink)
        assertFalse(noRecord.access.getValue(ReverseMetric.HRV).recordAvailable)
        assertTrue(noRecord.activeMetrics.isEmpty())

        rig.sink.availabilityException = null
        rig.sink.permissionException = CancellationException("left the screen")
        try {
            reverseOverviewOf(rig.store.state, rig.sink)
            fail("a cancellation must be rethrown, never folded into a blocked access")
        } catch (e: CancellationException) {
            // expected
        }
    }

    /** Catches two facades (the foreground pass and the worker) interleaving their requests over one engine. */
    @Test
    fun `two_facades_over_one_engine_never_interleave`() = runTest {
        val rig = Rig().apply { answersHrv() }
        rig.store.state = ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.HRV))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        rig.remote.gate = entered to release
        val foreground = realFacade(rig)
        val worker = realFacade(rig)

        val firstPass = async { foreground.syncReverse() }
        entered.await() // the first pass holds a request
        val secondPass = async { worker.syncReverse() }
        repeat(5) { testScheduler.runCurrent() }
        assertEquals("the second pass waits for the first", 1, rig.remote.paths.size)

        release.complete(Unit)
        val first = firstPass.await()
        val second = secondPass.await()

        // First pass: two chunks; the second pass sees the saved anchor and reads one overlap chunk.
        assertEquals(3, rig.remote.paths.size)
        assertEquals(
            "every request ends before the next one starts: ${rig.remote.log}",
            listOf("enter", "exit", "enter", "exit", "enter", "exit"),
            rig.remote.log.map { it.substringBefore(' ') }
        )
        assertTrue(first.isActive)
        assertTrue(second.isActive)
    }

    /** Catches the real facade's switches never reaching the engine it runs, or the next pass ignoring them. */
    @Test
    fun `real_facade_switches_reach_the_engine_and_the_next_pass_runs`() = runTest {
        val rig = Rig().apply { answersHrv() }
        val facade = realFacade(rig)

        facade.setReverseMetric(ReverseMetric.HRV, true)
        assertEquals("selecting a metric turns the master switch on", ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.HRV)), rig.engine.status())
        assertEquals("the overview follows the switch", setOf(ReverseMetric.HRV), facade.reverseOverview()!!.activeMetrics)

        val first = facade.syncReverse()
        assertEquals(ReverseMetricStatus.OK, first.outcomes.getValue(ReverseMetric.HRV).status)
        assertTrue("records reached the sink through the facade", rig.sink.inserts.isNotEmpty())
        assertTrue(first.isActive)
        val requestsAfterFirst = rig.remote.paths.size

        facade.setReverseEnabled(false)
        val off = facade.syncReverse()
        assertEquals(ReverseMetricStatus.NOT_ENABLED, off.outcomes.getValue(ReverseMetric.HRV).status)
        assertFalse(off.isActive)
        assertEquals("an inactive pass makes no request", requestsAfterFirst, rig.remote.paths.size)

        facade.setReverseEnabled(true)
        val backfill = facade.reverseBackfill(Duration.ofDays(7))
        assertTrue(backfill.isActive)
        assertTrue(backfill.outcomes.getValue(ReverseMetric.HRV).status in setOf(ReverseMetricStatus.OK, ReverseMetricStatus.NO_DATA))
        assertTrue("a backfill re-reads its window", rig.remote.paths.size > requestsAfterFirst)
    }

    // ------------------------------------------------------------------ //
    //  Fixtures                                                           //
    // ------------------------------------------------------------------ //

    /** A fixed clock: every pass runs on [today] at 09:00 UTC. */
    private val clock: Clock = object : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun instant(): Instant = today.atTime(9, 0).atOffset(ZoneOffset.UTC).toInstant()
        override fun withZone(zone: ZoneId): Clock = throw UnsupportedOperationException()
    }

    /** The HRV range path of a first pass — pins that the engine under the facade asks for the expected window. */
    private val firstHrvChunk: String = GarminWellnessPaths.hrvRange(today.minusDays(29), today.minusDays(2))

    @Test
    fun `first_pass_through_the_facade_asks_for_the_default_window`() = runTest {
        val rig = Rig().apply { answersHrv() }
        rig.store.state = ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.HRV))

        realFacade(rig).syncReverse()

        assertEquals(listOf(firstHrvChunk, GarminWellnessPaths.hrvRange(today.minusDays(1), today)), rig.remote.paths)
        assertEquals(30, rig.sink.inserts.flatten().size)
    }
}
