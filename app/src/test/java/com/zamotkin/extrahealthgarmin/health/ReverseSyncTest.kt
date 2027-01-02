package com.zamotkin.extrahealthgarmin.health

import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import com.zamotkin.extrahealthgarmin.garmin.wellness.GarminWellnessPaths
import com.zamotkin.extrahealthgarmin.garmin.wellness.WellnessReply
import com.zamotkin.extrahealthgarmin.garmin.wellness.WellnessRemote
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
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
import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * [ReverseSync] — the reverse export pass (task tefal2garmin-reverse-export-l9k.3),
 * bug-named per the TDD list: the anchor and journal rules (a failed date or
 * chunk never advances them), the shared sleep request, the pass-ending
 * replies, the pause, the budget, the stats and the serialization; a record
 * the clock is still ahead of waits for a later pass, and an exception for
 * one metric ends that metric alone.
 *
 * A scripted fake [WellnessRemote], a recording fake [HealthRecordSink], an
 * in-memory store and a fixed clock (09:00 of [today] unless a test sets
 * its own); `pause = {}` except in the pause test. Every value below is
 * synthetic.
 */
class ReverseSyncTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val utc: ZoneId = ZoneOffset.UTC
    private var today: LocalDate = LocalDate.of(2026, 3, 10)
    private var zone: ZoneId = utc

    /** Reads [today] and [zone] at every call, so a test can move the day under a running engine. */
    private fun clock(): Clock = object : Clock() {
        override fun getZone(): ZoneId = this@ReverseSyncTest.zone
        override fun instant(): Instant = this@ReverseSyncTest.today.atTime(9, 0).atZone(this@ReverseSyncTest.zone).toInstant()
        override fun withZone(zone: ZoneId): Clock = throw UnsupportedOperationException()
    }

    private class ScriptedRemote : WellnessRemote {
        val paths = mutableListOf<String>()
        /** `enter <path>` / `exit <path>` per request, for the interleaving test. */
        val log = mutableListOf<String>()
        var script: suspend (String) -> WellnessReply = { WellnessReply.Ok("") }
        var yieldInside = false

        override suspend fun get(path: String): WellnessReply {
            paths += path
            log += "enter $path"
            if (yieldInside) yield()
            val reply = script(path)
            if (yieldInside) yield()
            log += "exit $path"
            return reply
        }
    }

    private class RecordingSink : HealthRecordSink {
        var granted: Set<String> = ReverseMetric.ALL_WRITE_PERMISSIONS
        var unavailable: Set<ReverseMetric> = emptySet()
        var gateException: Exception? = null
        var refuseAll = false
        /** When set, only records with one of these ids are refused. */
        var refuseIds: Set<String> = emptySet()
        /** When set, every record whose id starts with it is refused. */
        var refusePrefix: String? = null
        /** Records with one of these ids make the sink throw [insertException] instead of answering. */
        var throwOnIds: Set<String> = emptySet()
        var throwOnPrefix: String? = null
        var insertException: Exception = SecurityException("denied")
        val inserts = mutableListOf<List<Record>>()

        override suspend fun grantedWritePermissions(): Set<String> {
            gateException?.let { throw it }
            return granted
        }

        override suspend fun isMetricAvailable(metric: ReverseMetric): Boolean = metric !in unavailable

        override suspend fun insert(records: List<Record>): Boolean {
            inserts += records
            val ids = records.mapNotNull { it.metadata.clientRecordId }
            if (ids.any { it in throwOnIds || throwOnPrefix?.let { p -> it.startsWith(p) } == true }) throw insertException
            if (refuseAll) return false
            return ids.none { it in refuseIds || refusePrefix?.let { p -> it.startsWith(p) } == true }
        }
    }

    private class MemoryStore : ReverseSyncStateStore {
        var state = ReverseSyncState()
        var saves = 0
        /** How many upcoming loads throw [loadException] instead of answering. */
        var loadFailures = 0
        var loadException: Exception = IllegalStateException("store down")
        /** From this save number on, every save throws [saveException] instead of answering - a disk that filled up mid-pass. */
        var failSavesFrom: Int = Int.MAX_VALUE
        var saveException: Exception = IOException("disk full")
        override fun load(): ReverseSyncState {
            if (loadFailures > 0) {
                loadFailures--
                throw loadException
            }
            return state
        }
        override fun save(state: ReverseSyncState) {
            if (saves >= failSavesFrom) throw saveException
            saves++
            this.state = state
        }
    }

    private class Rig {
        val remote = ScriptedRemote()
        val sink = RecordingSink()
        val store = MemoryStore()
        var pauses = 0
        val anchorsSeenAtRequest = mutableListOf<LocalDate?>()
        var pause: suspend () -> Unit = {}
    }

    private fun engine(rig: Rig, selected: Set<ReverseMetric>, enabled: Boolean = true): ReverseSync {
        rig.store.state = ReverseSyncState(enabled = enabled, metrics = selected)
        return ReverseSync(remote = rig.remote, sink = rig.sink, store = rig.store, clock = clock(), pause = {
            rig.pauses++
            rig.pause()
        })
    }

    private fun engine(rig: Rig): ReverseSync =
        ReverseSync(rig.remote, rig.sink, rig.store, clock(), pause = {})

    // ------------------------------------------------------------------ //
    //  Response bodies (synthetic)                                        //
    // ------------------------------------------------------------------ //

    private fun hrvBody(vararg nights: Pair<LocalDate, Double>): String = JSONObject()
        .put("hrvSummaries", JSONArray(nights.map { (date, avg) ->
            JSONObject().put("calendarDate", date.toString()).put("lastNightAvg", avg)
        }))
        .toString()

    private fun vo2Element(date: LocalDate, running: Double?, cycling: Double?): JSONObject = JSONObject()
        .put("generic", running?.let { JSONObject().put("calendarDate", date.toString()).put("vo2MaxValue", it) })
        .put("cycling", cycling?.let { JSONObject().put("calendarDate", date.toString()).put("vo2MaxValue", it) })

    private fun vo2Body(vararg elements: JSONObject): String =
        JSONArray(elements.toList()).toString()

    /** One recorded night; without [window] it carries no `*TimestampGMT` pair (an unusable sleep window). */
    private fun nightBody(
        date: LocalDate,
        spo2: Double? = 95.0,
        respiration: Double? = 14.5,
        skin: Double? = -0.3,
        window: Boolean = true
    ): String {
        val start = date.minusDays(1).atTime(23, 30).atZone(utc).toInstant().toEpochMilli()
        val end = date.atTime(6, 15).atZone(utc).toInstant().toEpochMilli()
        val dto = JSONObject()
            .put("id", start)
            .put("calendarDate", date.toString())
            .put("averageSpO2Value", spo2 ?: JSONObject.NULL)
            .put("averageRespirationValue", respiration ?: JSONObject.NULL)
        if (window) dto.put("sleepStartTimestampGMT", start).put("sleepEndTimestampGMT", end)
        return JSONObject()
            .put("dailySleepDTO", dto)
            .put("skinTempDataExists", skin != null)
            .put("avgSkinTempDeviationC", skin ?: JSONObject.NULL)
            .toString()
    }

    private fun rangeOf(path: String): Pair<LocalDate, LocalDate> {
        val parts = path.split('/')
        return LocalDate.parse(parts[parts.size - 2]) to LocalDate.parse(parts.last())
    }

    private fun dateOf(path: String): LocalDate = LocalDate.parse(path.substringAfter("date="))

    private fun dates(from: LocalDate, to: LocalDate): List<LocalDate> =
        from.datesUntil(to.plusDays(1)).toList()

    private fun Rig.answersHrv(value: Double = 40.0) {
        remote.script = { path ->
            val (from, to) = rangeOf(path)
            WellnessReply.Ok(hrvBody(*dates(from, to).map { it to value }.toTypedArray()))
        }
    }

    private fun Rig.answersVo2() {
        remote.script = { path ->
            val (from, to) = rangeOf(path)
            WellnessReply.Ok(vo2Body(*dates(from, to).map { vo2Element(it, 40.0, 38.0) }.toTypedArray()))
        }
    }

    private fun Rig.answersNights() {
        remote.script = { path -> WellnessReply.Ok(nightBody(dateOf(path))) }
    }

    /** Client ids of every record handed to the sink, optionally of one metric only. */
    private fun Rig.ids(metric: ReverseMetric? = null): List<String> = sink.inserts.flatten()
        .map { it.metadata.clientRecordId!! }
        .filter { metric == null || it.startsWith(metric.idPrefix) }

    private fun Rig.versions(): List<Long> = sink.inserts.flatten().map { it.metadata.clientRecordVersion }

    /** The client id the mappers derive from the metric and the date alone: `"<idPrefix>-yyyyMMdd"`. */
    private fun id(metric: ReverseMetric, date: LocalDate): String = "${metric.idPrefix}-${date.format(ID_DATE)}"

    private fun cyclingId(date: LocalDate): String = "garmin-vo2max-cycling-${date.format(ID_DATE)}"

    private fun runningId(date: LocalDate): String = "garmin-vo2max-running-${date.format(ID_DATE)}"

    private val ID_DATE: DateTimeFormatter = DateTimeFormatter.BASIC_ISO_DATE

    // ------------------------------------------------------------------ //
    //  Switches and gates                                                 //
    // ------------------------------------------------------------------ //

    /** Catches a pass that touches Garmin while the user never turned the export on. */
    @Test
    fun `sync_off_by_default_makes_no_request`() = runTest {
        val rig = Rig()
        val result = engine(rig, setOf(ReverseMetric.HRV), enabled = false).sync()

        // A selected metric behind the master switch is reported as not enabled; nothing is saved.
        assertEquals(mapOf(ReverseMetric.HRV to ReverseMetricOutcome(ReverseMetricStatus.NOT_ENABLED)), result.outcomes)
        assertFalse(result.isActive)
        assertNull(result.passEpochMs)
        assertTrue(rig.remote.paths.isEmpty())
        assertEquals(0, rig.store.saves)
    }

    /** Catches the master switch alone selecting every metric. */
    @Test
    fun `no_selected_metric_makes_no_request`() = runTest {
        val rig = Rig()
        val result = engine(rig, emptySet()).sync()

        assertEquals(emptyMap<ReverseMetric, ReverseMetricOutcome>(), result.outcomes)
        assertFalse(result.isActive)
        assertNull(result.passEpochMs)
        assertTrue(rig.remote.paths.isEmpty())
        assertEquals(0, rig.store.saves)
    }

    /** Catches a metric without its write permission being requested, or written and caught. */
    @Test
    fun `metric_without_permission_is_reported_and_costs_no_request`() = runTest {
        val rig = Rig().apply { answersNights() }
        rig.sink.granted = ReverseMetric.ALL_WRITE_PERMISSIONS - ReverseMetric.HRV.writePermission
        val result = engine(rig, setOf(ReverseMetric.HRV, ReverseMetric.SPO2)).sync()

        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.PERMISSION_MISSING), result.outcomes[ReverseMetric.HRV])
        assertEquals(ReverseMetricStatus.OK, result.outcomes.getValue(ReverseMetric.SPO2).status)
        assertTrue(rig.remote.paths.none { it.startsWith("/hrv-service") })
        assertTrue(rig.ids(ReverseMetric.HRV).isEmpty())
        assertEquals(30, rig.ids(ReverseMetric.SPO2).size)
        assertTrue(result.isActive)
        assertEquals("PERMISSION_MISSING", rig.store.state.stats.getValue(ReverseMetric.HRV).lastError)
    }

    /** Catches a record type the device cannot store being written (and refused) anyway. */
    @Test
    fun `metric_without_record_support_is_reported_and_costs_no_request`() = runTest {
        val rig = Rig().apply { answersNights() }
        rig.sink.unavailable = setOf(ReverseMetric.SKIN_TEMPERATURE)
        val result = engine(rig, setOf(ReverseMetric.SKIN_TEMPERATURE)).sync()

        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.UNAVAILABLE), result.outcomes.getValue(ReverseMetric.SKIN_TEMPERATURE))
        assertTrue(rig.remote.paths.isEmpty())
        assertTrue(rig.sink.inserts.isEmpty())
        assertFalse(result.isActive)
        assertEquals("UNAVAILABLE", rig.store.state.stats.getValue(ReverseMetric.SKIN_TEMPERATURE).lastError)
    }

    // ------------------------------------------------------------------ //
    //  Windows                                                            //
    // ------------------------------------------------------------------ //

    /** Catches a first enable exporting nothing, or the default window being the wrong length. */
    @Test
    fun `first_run_backfills_thirty_days`() = runTest {
        val rig = Rig().apply { answersHrv() }
        val result = engine(rig, setOf(ReverseMetric.HRV)).sync()

        assertEquals(
            listOf(
                GarminWellnessPaths.hrvRange(today.minusDays(29), today.minusDays(2)),
                GarminWellnessPaths.hrvRange(today.minusDays(1), today)
            ),
            rig.remote.paths
        )
        assertEquals(30, rig.ids(ReverseMetric.HRV).size)
        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.OK, written = 30), result.outcomes.getValue(ReverseMetric.HRV))
        assertEquals(today, rig.store.state.anchors[ReverseMetric.HRV])
        assertEquals(dates(today.minusDays(29), today.minusDays(2)).toSet(), rig.store.state.journal[ReverseMetric.HRV])
        assertEquals(clock().millis(), result.passEpochMs)
        assertEquals(clock().millis(), rig.store.state.lastPassEpochMs)
        assertEquals(30L, rig.store.state.stats.getValue(ReverseMetric.HRV).writtenTotal)
    }

    /** Catches a later pass re-reading the whole backfill instead of the overlap window. */
    @Test
    fun `later_pass_requests_only_the_overlap_window`() = runTest {
        val rig = Rig().apply { answersHrv() }
        val sync = engine(rig, setOf(ReverseMetric.HRV))
        sync.sync()
        rig.remote.paths.clear()
        rig.sink.inserts.clear()
        val yesterday = today
        today = today.plusDays(1)

        sync.sync()

        // The window is the anchor minus the overlap: two days before yesterday's anchor.
        assertEquals(listOf(GarminWellnessPaths.hrvRange(yesterday.minusDays(2), today)), rig.remote.paths)
        // Only the days the overlap re-reads are mapped again - never a journaled one.
        assertEquals(
            listOf(id(ReverseMetric.HRV, yesterday.minusDays(1)), id(ReverseMetric.HRV, yesterday), id(ReverseMetric.HRV, today)),
            rig.ids(ReverseMetric.HRV)
        )
        assertEquals(today, rig.store.state.anchors[ReverseMetric.HRV])
    }

    /** Catches a journaled night being requested, or written, a second time. */
    @Test
    fun `journaled_dates_are_not_requested_again`() = runTest {
        val rig = Rig().apply { answersNights() }
        val sync = engine(rig, setOf(ReverseMetric.SPO2))
        sync.sync()
        assertEquals(30, rig.ids(ReverseMetric.SPO2).size)
        rig.remote.paths.clear()
        rig.sink.inserts.clear()

        val result = sync.sync()

        assertEquals(
            listOf(GarminWellnessPaths.sleepNight(today.minusDays(1)), GarminWellnessPaths.sleepNight(today)),
            rig.remote.paths
        )
        assertEquals(listOf(id(ReverseMetric.SPO2, today.minusDays(1)), id(ReverseMetric.SPO2, today)), rig.ids(ReverseMetric.SPO2))
        assertEquals(ReverseMetricStatus.OK, result.outcomes.getValue(ReverseMetric.SPO2).status)
    }

    /** Catches three metrics meaning three requests per night, or one shared insert. */
    @Test
    fun `three_sleep_metrics_share_one_request_per_date`() = runTest {
        val rig = Rig().apply { answersNights() }
        val selected = setOf(ReverseMetric.SPO2, ReverseMetric.RESPIRATION, ReverseMetric.SKIN_TEMPERATURE)
        val result = engine(rig, selected).sync()

        assertEquals(30, rig.remote.paths.size)
        assertTrue(rig.remote.paths.all { it.startsWith("/sleep-service") })
        assertEquals(90, rig.sink.inserts.size)
        assertTrue("each metric inserts its own record alone", rig.sink.inserts.all { it.size == 1 })
        selected.forEach { metric ->
            assertEquals(30, rig.ids(metric).size)
            assertEquals(ReverseMetricStatus.OK, result.outcomes.getValue(metric).status)
            assertEquals(30, result.outcomes.getValue(metric).written)
            assertEquals(today, rig.store.state.anchors[metric])
        }
    }

    /** Catches due dates of two sleep metrics being merged into one shared window. */
    @Test
    fun `sleep_metrics_with_different_anchors_request_only_their_own_due_dates`() = runTest {
        val rig = Rig().apply { answersNights() }
        rig.store.state = ReverseSyncState(
            enabled = true,
            metrics = setOf(ReverseMetric.SPO2, ReverseMetric.RESPIRATION),
            anchors = mapOf(ReverseMetric.SPO2 to today),
            journal = mapOf(ReverseMetric.SPO2 to dates(today.minusDays(29), today.minusDays(2)).toSet())
        )
        val result = engine(rig).sync()

        // Respiration has no anchor: its thirty days need a request each; SpO2
        // is due on the two trailing days only, and the others do not disturb it.
        assertEquals(30, rig.remote.paths.size)
        assertEquals(listOf(id(ReverseMetric.SPO2, today.minusDays(1)), id(ReverseMetric.SPO2, today)), rig.ids(ReverseMetric.SPO2))
        assertEquals(30, rig.ids(ReverseMetric.RESPIRATION).size)
        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.OK, written = 2), result.outcomes.getValue(ReverseMetric.SPO2))
        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.OK, written = 30), result.outcomes.getValue(ReverseMetric.RESPIRATION))
    }

    /** Catches a response with a repeated night mapping a date twice, or a re-read landing on a new id. */
    @Test
    fun `hrv_writes_one_stable_record_per_night`() = runTest {
        val rig = Rig()
        // Every range answers its first two nights, the second one twice, plus the newest night.
        rig.remote.script = { path ->
            val (from, to) = rangeOf(path)
            WellnessReply.Ok(hrvBody(from to 40.0, from.plusDays(1) to 41.0, from.plusDays(1) to 41.0, to to 42.0))
        }
        val sync = engine(rig, setOf(ReverseMetric.HRV))
        sync.sync()
        val first = rig.ids(ReverseMetric.HRV).toSet()
        assertEquals(first.size, rig.ids(ReverseMetric.HRV).size)
        assertEquals(
            setOf(
                id(ReverseMetric.HRV, today.minusDays(29)), id(ReverseMetric.HRV, today.minusDays(28)),
                id(ReverseMetric.HRV, today.minusDays(2)), id(ReverseMetric.HRV, today.minusDays(1)), id(ReverseMetric.HRV, today)
            ),
            first
        )

        // A manual backfill re-reads the same nights and lands on the same ids - an update, never a duplicate.
        rig.sink.inserts.clear()
        sync.backfill(Duration.ofDays(30))

        assertEquals(first, rig.ids(ReverseMetric.HRV).toSet())
        assertEquals(first.size, rig.ids(ReverseMetric.HRV).size)
    }

    /** Catches the two sports of one day collapsed into one record, or sharing one id. */
    @Test
    fun `running_and_cycling_vo2_are_written_as_two_records`() = runTest {
        val rig = Rig()
        rig.remote.script = { path ->
            val (_, to) = rangeOf(path)
            WellnessReply.Ok(vo2Body(vo2Element(to, 40.0, 38.0)))
        }
        val result = engine(rig, setOf(ReverseMetric.VO2_MAX)).sync()

        // One element per chunk, dated by the chunk's last day: two days, two sports each.
        assertEquals(
            setOf(
                runningId(today.minusDays(2)), cyclingId(today.minusDays(2)),
                runningId(today), cyclingId(today)
            ),
            rig.ids(ReverseMetric.VO2_MAX).toSet()
        )
        assertEquals(4, rig.ids(ReverseMetric.VO2_MAX).size)
        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.OK, written = 4), result.outcomes.getValue(ReverseMetric.VO2_MAX))
    }

    // ------------------------------------------------------------------ //
    //  Replies                                                            //
    // ------------------------------------------------------------------ //

    /** Catches a 204, a `null` body or a 404 being reported as a failure and freezing the anchor. */
    @Test
    fun `no_data_forms_are_not_errors`() = runTest {
        listOf(WellnessReply.Ok(""), WellnessReply.Ok("null"), WellnessReply.NoData).forEach { reply ->
            val rig = Rig().apply { remote.script = { reply } }
            val result = engine(rig, setOf(ReverseMetric.HRV)).sync()

            assertEquals("$reply", ReverseMetricOutcome(ReverseMetricStatus.NO_DATA), result.outcomes.getValue(ReverseMetric.HRV))
            assertEquals("$reply", today, rig.store.state.anchors[ReverseMetric.HRV])
            assertEquals("$reply", dates(today.minusDays(29), today.minusDays(2)).toSet(), rig.store.state.journal[ReverseMetric.HRV])
            assertTrue("$reply", rig.sink.inserts.isEmpty())
            val stats = rig.store.state.stats.getValue(ReverseMetric.HRV)
            assertNull("$reply", stats.lastError)
            assertEquals("$reply", clock().millis(), stats.lastSuccessEpochMs)
        }
    }

    /** Catches a 404 (nothing recorded yet) leaving the anchor behind so the same days are asked forever. */
    @Test
    fun `not_found_advances_the_anchor`() = runTest {
        val rig = Rig().apply { remote.script = { WellnessReply.NoData } }
        val sync = engine(rig, setOf(ReverseMetric.SPO2))
        val first = sync.sync()
        rig.remote.paths.clear()

        val second = sync.sync()

        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.NO_DATA), first.outcomes.getValue(ReverseMetric.SPO2))
        assertEquals(today, rig.store.state.anchors[ReverseMetric.SPO2])
        assertEquals(dates(today.minusDays(29), today.minusDays(2)).toSet(), rig.store.state.journal[ReverseMetric.SPO2])
        // The same day again: only the two trailing days are still due.
        assertEquals(
            listOf(GarminWellnessPaths.sleepNight(today.minusDays(1)), GarminWellnessPaths.sleepNight(today)),
            rig.remote.paths
        )
        assertEquals(ReverseMetricStatus.NO_DATA, second.outcomes.getValue(ReverseMetric.SPO2).status)
    }

    /** Catches a failed night advancing the anchor past it: the night would never be requested again. */
    @Test
    fun `failed_date_keeps_the_anchor_before_it`() = runTest {
        val rig = Rig()
        val failed = today.minusDays(10)
        rig.remote.script = { path ->
            if (dateOf(path) == failed) WellnessReply.Unavailable("boom") else WellnessReply.Ok(nightBody(dateOf(path)))
        }
        val result = engine(rig, setOf(ReverseMetric.SPO2)).sync()

        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.RETRYABLE, written = 19, detail = "boom"), result.outcomes.getValue(ReverseMetric.SPO2))
        assertEquals(today.minusDays(11), rig.store.state.anchors[ReverseMetric.SPO2])
        assertEquals(dates(today.minusDays(29), today.minusDays(11)).toSet(), rig.store.state.journal[ReverseMetric.SPO2])
        assertEquals(20, rig.remote.paths.size)
        assertEquals(19, rig.ids(ReverseMetric.SPO2).size)
        assertEquals("RETRYABLE: boom", rig.store.state.stats.getValue(ReverseMetric.SPO2).lastError)
    }

    /** Catches the next pass skipping the night that failed, or re-reading everything before it. */
    @Test
    fun `next_pass_resumes_at_the_failed_date`() = runTest {
        val rig = Rig()
        val failed = today.minusDays(10)
        rig.remote.script = { path ->
            if (dateOf(path) == failed) WellnessReply.Unavailable("boom") else WellnessReply.Ok(nightBody(dateOf(path)))
        }
        val sync = engine(rig, setOf(ReverseMetric.SPO2))
        sync.sync()
        rig.answersNights()
        rig.remote.paths.clear()
        val before = rig.ids(ReverseMetric.SPO2).size

        val result = sync.sync()

        assertEquals(dates(failed, today).map { GarminWellnessPaths.sleepNight(it) }, rig.remote.paths)
        assertEquals(today, rig.store.state.anchors[ReverseMetric.SPO2])
        assertEquals(before + 11, rig.ids(ReverseMetric.SPO2).size)
        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.OK, written = 11), result.outcomes.getValue(ReverseMetric.SPO2))
        assertNull(rig.store.state.stats.getValue(ReverseMetric.SPO2).lastError)
    }

    /** Catches a refused write being journaled: the data would be lost with no second chance. */
    @Test
    fun `write_failure_keeps_anchor_and_journal`() = runTest {
        // A refused night in the middle of a sleep backfill.
        val refusedDate = today.minusDays(5)
        val sleepRig = Rig().apply { answersNights() }
        sleepRig.sink.refuseIds = setOf(id(ReverseMetric.SPO2, refusedDate))
        val sleep = engine(sleepRig, setOf(ReverseMetric.SPO2)).sync()

        assertEquals(ReverseMetricStatus.WRITE_FAILED, sleep.outcomes.getValue(ReverseMetric.SPO2).status)
        assertEquals(24, sleep.outcomes.getValue(ReverseMetric.SPO2).written)
        assertEquals(today.minusDays(6), sleepRig.store.state.anchors[ReverseMetric.SPO2])
        assertEquals(dates(today.minusDays(29), today.minusDays(6)).toSet(), sleepRig.store.state.journal[ReverseMetric.SPO2])
        assertEquals(25, sleepRig.remote.paths.size)

        // A refused range chunk leaves the metric exactly where it was.
        val rangeRig = Rig().apply { answersVo2() }
        rangeRig.sink.refuseAll = true
        val range = engine(rangeRig, setOf(ReverseMetric.VO2_MAX)).sync()

        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.WRITE_FAILED), range.outcomes.getValue(ReverseMetric.VO2_MAX))
        assertNull(rangeRig.store.state.anchors[ReverseMetric.VO2_MAX])
        assertTrue(rangeRig.store.state.journal[ReverseMetric.VO2_MAX].orEmpty().isEmpty())
        assertEquals(1, rangeRig.remote.paths.size)
    }

    /** Catches a changed response being exported as nothing, silently, or its values leaking into the detail. */
    @Test
    fun `schema_mismatch_reports_a_digest_without_values`() = runTest {
        val rig = Rig().apply { remote.script = { WellnessReply.Ok("""{"unexpectedKey":"SENTINEL_zq7NeverPrintMe"}""") } }
        val result = engine(rig, setOf(ReverseMetric.HRV)).sync()

        val outcome = result.outcomes.getValue(ReverseMetric.HRV)
        assertEquals(ReverseMetricStatus.SCHEMA_MISMATCH, outcome.status)
        assertEquals("object{unexpectedKey:string}", outcome.detail)
        assertTrue(outcome.detail!!.contains("unexpectedKey"))
        assertFalse(outcome.detail.contains("SENTINEL"))
        assertTrue(rig.sink.inserts.isEmpty())
        assertNull(rig.store.state.anchors[ReverseMetric.HRV])
        assertEquals("SCHEMA_MISMATCH: object{unexpectedKey:string}", rig.store.state.stats.getValue(ReverseMetric.HRV).lastError)
        assertEquals("object{unexpectedKey:string}", rig.store.state.stats.getValue(ReverseMetric.HRV).lastDigest)

        // An empty object is a mismatch too; a sleep night mismatch hits every metric due on it.
        val nightRig = Rig().apply { remote.script = { WellnessReply.Ok("{}") } }
        val night = engine(nightRig, setOf(ReverseMetric.SPO2, ReverseMetric.RESPIRATION)).sync()

        assertEquals("object{}", night.outcomes.getValue(ReverseMetric.SPO2).detail)
        assertEquals(ReverseMetricStatus.SCHEMA_MISMATCH, night.outcomes.getValue(ReverseMetric.RESPIRATION).status)
        assertEquals(1, nightRig.remote.paths.size)
        assertTrue(nightRig.store.state.anchors.isEmpty())
        assertTrue(nightRig.sink.inserts.isEmpty())
    }

    /** Catches one metric's transport failure ending, or skipping, the other metrics. */
    @Test
    fun `a_failed_metric_does_not_stop_the_others`() = runTest {
        val rig = Rig()
        rig.remote.script = { path ->
            when {
                path.startsWith("/hrv-service") -> WellnessReply.Unavailable("net down")
                path.startsWith("/metrics-service") -> WellnessReply.Ok(vo2Body(vo2Element(today, 40.0, 38.0)))
                else -> WellnessReply.Ok(nightBody(dateOf(path)))
            }
        }
        val result = engine(rig, setOf(ReverseMetric.HRV, ReverseMetric.VO2_MAX, ReverseMetric.SPO2)).sync()

        assertEquals(ReverseMetricStatus.RETRYABLE, result.outcomes.getValue(ReverseMetric.HRV).status)
        assertEquals(ReverseMetricStatus.OK, result.outcomes.getValue(ReverseMetric.VO2_MAX).status)
        assertEquals(ReverseMetricStatus.OK, result.outcomes.getValue(ReverseMetric.SPO2).status)
        assertEquals(2, rig.remote.paths.count { it.startsWith("/metrics-service") })
        assertEquals(30, rig.remote.paths.count { it.startsWith("/sleep-service") })
        assertTrue(result.isActive)
    }

    /** Catches a 429 being retried, or another metric being asked against a rate-limited account. */
    @Test
    fun `a_rate_limit_ends_the_pass_with_no_further_request`() = runTest {
        val rig = Rig().apply { remote.script = { WellnessReply.RateLimited } }
        val selected = setOf(ReverseMetric.HRV, ReverseMetric.VO2_MAX, ReverseMetric.SPO2, ReverseMetric.RESPIRATION, ReverseMetric.SKIN_TEMPERATURE)

        engine(rig, selected).sync()

        // HRV's first chunk and nothing else: no second request, so no pause either.
        assertEquals(listOf(GarminWellnessPaths.hrvRange(today.minusDays(29), today.minusDays(2))), rig.remote.paths)
        assertTrue(rig.sink.inserts.isEmpty())
        assertEquals(0, rig.pauses)
    }

    /** Catches a metric the 429 never touched being reported rate limited, or stamped with its error. */
    @Test
    fun `only_the_refused_metric_is_reported_rate_limited`() = runTest {
        val rig = Rig()
        rig.remote.script = { path ->
            when {
                path.startsWith("/hrv-service") -> rangeOf(path).let { (from, to) ->
                    WellnessReply.Ok(hrvBody(*dates(from, to).map { it to 40.0 }.toTypedArray()))
                }
                path.startsWith("/metrics-service") -> rangeOf(path).let { (from, to) ->
                    WellnessReply.Ok(vo2Body(*dates(from, to).map { vo2Element(it, 40.0, 38.0) }.toTypedArray()))
                }
                else -> WellnessReply.Ok(nightBody(dateOf(path)))
            }
        }
        val selected = setOf(ReverseMetric.HRV, ReverseMetric.VO2_MAX, ReverseMetric.SPO2, ReverseMetric.RESPIRATION, ReverseMetric.SKIN_TEMPERATURE)
        val sync = engine(rig, selected)
        sync.sync()
        val statsBefore = rig.store.state.stats
        val anchorsBefore = rig.store.state.anchors
        assertTrue(
            "a good pass leaves every metric its figures and no error",
            selected.all { metric -> statsBefore.getValue(metric).let { it.writtenTotal > 0 && it.lastError == null } }
        )
        rig.remote.paths.clear()

        // The next day, HRV's first request is refused with a 429.
        today = today.plusDays(1)
        rig.remote.script = { WellnessReply.RateLimited }
        val result = sync.sync()

        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.RATE_LIMITED), result.outcomes.getValue(ReverseMetric.HRV))
        assertEquals("RATE_LIMITED", rig.store.state.stats.getValue(ReverseMetric.HRV).lastError)
        assertEquals(1, rig.remote.paths.size)
        assertTrue(result.isActive)
        // Every other metric was never asked: skipped, with its figures and anchor exactly as the good pass left them.
        for (metric in selected - ReverseMetric.HRV) {
            assertEquals("$metric", ReverseMetricOutcome(ReverseMetricStatus.SKIPPED), result.outcomes.getValue(metric))
            assertEquals("$metric", statsBefore.getValue(metric), rig.store.state.stats.getValue(metric))
            assertEquals("$metric", anchorsBefore.getValue(metric), rig.store.state.anchors[metric])
        }
    }

    /** Catches a refused shared night being charged to a range metric that finished before it, or the nights before it being lost. */
    @Test
    fun `a_rate_limit_on_a_sleep_night_leaves_the_other_sleep_metrics_untouched`() = runTest {
        val rig = Rig()
        rig.remote.script = { path ->
            when {
                path.startsWith("/hrv-service") -> rangeOf(path).let { (from, to) ->
                    WellnessReply.Ok(hrvBody(*dates(from, to).map { it to 40.0 }.toTypedArray()))
                }
                dateOf(path) == today.minusDays(27) -> WellnessReply.RateLimited
                else -> WellnessReply.Ok(nightBody(dateOf(path)))
            }
        }
        val selected = setOf(ReverseMetric.HRV, ReverseMetric.SPO2, ReverseMetric.RESPIRATION, ReverseMetric.SKIN_TEMPERATURE)
        val result = engine(rig, selected).sync()

        // HRV's two chunks, then the walk's first three nights; the refusal ends the pass right there.
        assertEquals(
            listOf(
                GarminWellnessPaths.hrvRange(today.minusDays(29), today.minusDays(2)),
                GarminWellnessPaths.hrvRange(today.minusDays(1), today),
                GarminWellnessPaths.sleepNight(today.minusDays(29)),
                GarminWellnessPaths.sleepNight(today.minusDays(28)),
                GarminWellnessPaths.sleepNight(today.minusDays(27))
            ),
            rig.remote.paths
        )
        // The range metric runs before the sleep walk and finished whole: it is reported by what it wrote, not by the refusal.
        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.OK, written = 30), result.outcomes.getValue(ReverseMetric.HRV))
        assertEquals(today, rig.store.state.anchors[ReverseMetric.HRV])
        assertNull(rig.store.state.stats.getValue(ReverseMetric.HRV).lastError)
        // The three sleep metrics share the refused request: each reports it, keeping the two nights before it.
        for (metric in listOf(ReverseMetric.SPO2, ReverseMetric.RESPIRATION, ReverseMetric.SKIN_TEMPERATURE)) {
            assertEquals("$metric", ReverseMetricOutcome(ReverseMetricStatus.RATE_LIMITED, written = 2), result.outcomes.getValue(metric))
            assertEquals("$metric", 2, rig.ids(metric).size)
            assertEquals("$metric", today.minusDays(28), rig.store.state.anchors[metric])
            assertEquals("$metric", setOf(today.minusDays(29), today.minusDays(28)), rig.store.state.journal[metric])
            assertEquals("$metric", "RATE_LIMITED", rig.store.state.stats.getValue(metric).lastError)
        }
    }

    /** Catches a sleep metric whose window starts after the refused night being reported rate limited: no request went out for it. */
    @Test
    fun `a_sleep_metric_not_yet_due_is_skipped_when_a_night_is_rate_limited`() = runTest {
        val rig = Rig()
        rig.remote.script = { path ->
            if (dateOf(path) == today.minusDays(27)) WellnessReply.RateLimited else WellnessReply.Ok(nightBody(dateOf(path)))
        }
        val upToDate = ReverseMetricStats(writtenTotal = 5, lastSuccessEpochMs = 1_000L)
        rig.store.state = ReverseSyncState(
            enabled = true,
            metrics = setOf(ReverseMetric.SPO2, ReverseMetric.RESPIRATION, ReverseMetric.SKIN_TEMPERATURE),
            // Skin temperature is nearly up to date: its window starts five days back, after the refused night.
            anchors = mapOf(ReverseMetric.SKIN_TEMPERATURE to today.minusDays(3)),
            journal = mapOf(ReverseMetric.SKIN_TEMPERATURE to dates(today.minusDays(29), today.minusDays(6)).toSet()),
            stats = mapOf(ReverseMetric.SKIN_TEMPERATURE to upToDate)
        )

        val result = engine(rig).sync()

        assertEquals(3, rig.remote.paths.size)
        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.RATE_LIMITED, written = 2), result.outcomes.getValue(ReverseMetric.SPO2))
        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.RATE_LIMITED, written = 2), result.outcomes.getValue(ReverseMetric.RESPIRATION))
        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.SKIPPED), result.outcomes.getValue(ReverseMetric.SKIN_TEMPERATURE))
        // Never asked: its anchor, journal and figures are exactly as they were.
        assertEquals(today.minusDays(3), rig.store.state.anchors[ReverseMetric.SKIN_TEMPERATURE])
        assertEquals(dates(today.minusDays(29), today.minusDays(6)).toSet(), rig.store.state.journal[ReverseMetric.SKIN_TEMPERATURE])
        assertEquals(upToDate, rig.store.state.stats.getValue(ReverseMetric.SKIN_TEMPERATURE))
        assertEquals("RATE_LIMITED", rig.store.state.stats.getValue(ReverseMetric.SPO2).lastError)
    }

    /** Catches a rejected session being tried again for the remaining metrics, or the nights before it being forgotten. */
    @Test
    fun `login_required_ends_the_pass_for_every_metric`() = runTest {
        val rig = Rig().apply { remote.script = { WellnessReply.LoginRequired } }
        val selected = setOf(ReverseMetric.HRV, ReverseMetric.VO2_MAX, ReverseMetric.SPO2)
        val result = engine(rig, selected).sync()

        assertEquals(
            selected.associateWith { ReverseMetricOutcome(ReverseMetricStatus.LOGIN_REQUIRED) },
            result.outcomes
        )
        assertEquals(1, rig.remote.paths.size)
        assertEquals("LOGIN_REQUIRED", rig.store.state.stats.getValue(ReverseMetric.HRV).lastError)

        // Mid-walk: the nights before the rejected session stay journaled and the anchor stops there.
        val walkRig = Rig()
        walkRig.remote.script = { path ->
            if (dateOf(path) == today.minusDays(27)) WellnessReply.LoginRequired else WellnessReply.Ok(nightBody(dateOf(path)))
        }
        val walk = engine(walkRig, setOf(ReverseMetric.SPO2)).sync()

        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.LOGIN_REQUIRED, written = 2), walk.outcomes.getValue(ReverseMetric.SPO2))
        assertEquals(today.minusDays(28), walkRig.store.state.anchors[ReverseMetric.SPO2])
        assertEquals(dates(today.minusDays(29), today.minusDays(28)).toSet(), walkRig.store.state.journal[ReverseMetric.SPO2])
        assertEquals(3, walkRig.remote.paths.size)
    }

    /** Catches a transport failure being fatal, or its reason being dropped from the outcome. */
    @Test
    fun `unavailable_reply_is_retryable`() = runTest {
        val rig = Rig().apply { remote.script = { WellnessReply.Unavailable("net down") } }
        val result = engine(rig, setOf(ReverseMetric.HRV)).sync()

        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.RETRYABLE, detail = "net down"), result.outcomes.getValue(ReverseMetric.HRV))
        assertEquals("RETRYABLE: net down", rig.store.state.stats.getValue(ReverseMetric.HRV).lastError)
        assertNull(rig.store.state.stats.getValue(ReverseMetric.HRV).lastDigest)
        assertTrue(result.isActive)
        assertEquals(clock().millis(), result.passEpochMs)
    }

    /** Catches a throwing remote, or a throwing gate, crashing the pass instead of being retried next time. */
    @Test
    fun `remote_exception_is_retryable_not_fatal`() = runTest {
        val rig = Rig().apply { remote.script = { throw IllegalStateException("secret detail") } }
        val result = engine(rig, setOf(ReverseMetric.HRV, ReverseMetric.VO2_MAX)).sync()

        assertEquals(
            ReverseMetricOutcome(ReverseMetricStatus.RETRYABLE, detail = "IllegalStateException"),
            result.outcomes.getValue(ReverseMetric.HRV)
        )
        assertEquals(ReverseMetricStatus.RETRYABLE, result.outcomes.getValue(ReverseMetric.VO2_MAX).status)
        assertTrue(
            "an exception message never reaches the stats",
            rig.store.state.stats.values.none { it.lastError?.contains("secret") == true }
        )

        // A gate call that throws: that metric is retryable, the pass goes on without it.
        val gateRig = Rig().apply { answersNights() }
        gateRig.sink.gateException = SecurityException("denied")
        val gate = engine(gateRig, setOf(ReverseMetric.HRV, ReverseMetric.SPO2)).sync()

        assertEquals(ReverseMetricStatus.RETRYABLE, gate.outcomes.getValue(ReverseMetric.HRV).status)
        assertEquals("SecurityException", gate.outcomes.getValue(ReverseMetric.HRV).detail)
        assertEquals(ReverseMetricStatus.RETRYABLE, gate.outcomes.getValue(ReverseMetric.SPO2).status)
        assertTrue(gateRig.remote.paths.isEmpty())
    }

    // ------------------------------------------------------------------ //
    //  Pacing, budget, backfill                                           //
    // ------------------------------------------------------------------ //

    /** Catches two Garmin requests going out back to back without the pause between them. */
    @Test
    fun `pause_runs_between_requests`() = runTest {
        val rangeRig = Rig().apply { answersHrv() }
        engine(rangeRig, setOf(ReverseMetric.HRV)).sync()
        assertEquals(2, rangeRig.remote.paths.size)
        assertEquals("pause calls = requests - 1", 1, rangeRig.pauses)

        val sleepRig = Rig().apply { answersNights() }
        engine(sleepRig, setOf(ReverseMetric.SPO2)).backfill(Duration.ofDays(3))
        assertEquals(3, sleepRig.remote.paths.size)
        assertEquals(2, sleepRig.pauses)
    }

    /** Catches a long backfill being requested as one oversized range, or a chunk being skipped or repeated. */
    @Test
    fun `sixty_day_backfill_is_three_range_requests`() = runTest {
        val rig = Rig().apply { answersHrv() }
        val sync = engine(rig, setOf(ReverseMetric.HRV))

        sync.backfill(Duration.ofDays(60))

        // 28-day chunks: 28 + 28 + 4 days, consecutive and gapless.
        assertEquals(
            listOf(
                GarminWellnessPaths.hrvRange(today.minusDays(59), today.minusDays(32)),
                GarminWellnessPaths.hrvRange(today.minusDays(31), today.minusDays(4)),
                GarminWellnessPaths.hrvRange(today.minusDays(3), today)
            ),
            rig.remote.paths
        )
        assertEquals(60, rig.ids(ReverseMetric.HRV).size)
        assertEquals(today, rig.store.state.anchors[ReverseMetric.HRV])
        // Every date older than yesterday is journaled, the last chunk's included.
        assertEquals(dates(today.minusDays(59), today.minusDays(2)).toSet(), rig.store.state.journal[ReverseMetric.HRV])
        assertEquals(2, rig.pauses)
    }

    /** Catches a long sleep backfill running unbounded in one pass, being reported failed, or losing the rest. */
    @Test
    fun `day_request_budget_is_bounded`() = runTest {
        val rig = Rig().apply { answersNights() }
        val sync = engine(rig, setOf(ReverseMetric.SPO2))

        val first = sync.backfill(Duration.ofDays(100))

        assertEquals(ReverseSync.MAX_DAY_REQUESTS_PER_PASS, rig.remote.paths.size)
        assertEquals(GarminWellnessPaths.sleepNight(today.minusDays(99)), rig.remote.paths.first())
        assertEquals(GarminWellnessPaths.sleepNight(today.minusDays(40)), rig.remote.paths.last())
        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.OK, written = 60), first.outcomes.getValue(ReverseMetric.SPO2))
        assertEquals(today.minusDays(40), rig.store.state.anchors[ReverseMetric.SPO2])
        rig.remote.paths.clear()

        sync.sync()

        // The anchor sits on the sixtieth night, which is journaled: the next pass asks for the forty after it.
        assertEquals(40, rig.remote.paths.size)
        assertEquals(GarminWellnessPaths.sleepNight(today.minusDays(39)), rig.remote.paths.first())
        assertEquals(today, rig.store.state.anchors[ReverseMetric.SPO2])
        assertEquals(100, rig.ids(ReverseMetric.SPO2).size)
    }

    /** Catches the stats losing count across passes, or keeping a stale error after a good pass. */
    @Test
    fun `stats_count_records_and_remember_the_last_error`() = runTest {
        val rig = Rig().apply { answersHrv() }
        val sync = engine(rig, setOf(ReverseMetric.HRV))
        sync.sync()

        val good = rig.store.state.stats.getValue(ReverseMetric.HRV)
        assertEquals(30L, good.writtenTotal)
        assertEquals(clock().millis(), good.lastSuccessEpochMs)
        assertNull(good.lastError)

        val firstDay = clock().millis()
        today = today.plusDays(1)
        rig.remote.script = { WellnessReply.Unavailable("net down") }
        sync.sync()
        val bad = rig.store.state.stats.getValue(ReverseMetric.HRV)
        assertEquals(30L, bad.writtenTotal)
        assertEquals("RETRYABLE: net down", bad.lastError)
        assertEquals("the last success is not forgotten by a failure", firstDay, bad.lastSuccessEpochMs)

        rig.answersHrv()
        sync.sync()
        val recovered = rig.store.state.stats.getValue(ReverseMetric.HRV)
        assertEquals(33L, recovered.writtenTotal)
        assertNull(recovered.lastError)
        assertNull(recovered.lastDigest)
        assertEquals(clock().millis(), recovered.lastSuccessEpochMs)
    }

    /** Catches a re-read landing beside the first record instead of updating it: a lower or equal version. */
    @Test
    fun `second_pass_on_a_later_day_writes_a_higher_version`() = runTest {
        val rig = Rig().apply { answersHrv() }
        val sync = engine(rig, setOf(ReverseMetric.HRV))
        sync.sync()
        val firstDay = today
        assertEquals(setOf(firstDay.toEpochDay()), rig.versions().toSet())

        today = firstDay.plusDays(1)
        rig.sink.inserts.clear()
        sync.sync()

        val secondVersions = rig.versions().toSet()
        assertEquals(setOf(firstDay.plusDays(1).toEpochDay()), secondVersions)
        assertTrue(secondVersions.single() > firstDay.toEpochDay())
    }

    /** Catches the state being saved only at the end: a crash mid-pass would re-request every night. */
    @Test
    fun `state_is_saved_after_each_date`() = runTest {
        val rig = Rig()
        rig.remote.script = { path ->
            rig.anchorsSeenAtRequest += rig.store.state.anchors[ReverseMetric.SPO2]
            WellnessReply.Ok(nightBody(dateOf(path)))
        }
        val sync = engine(rig, setOf(ReverseMetric.SPO2))
        rig.store.saves = 0

        sync.sync()

        // Thirty nights saved as they complete, plus the final save of the pass.
        assertEquals(31, rig.store.saves)
        // At the request of the second night the anchor already names the first, and so on.
        assertNull(rig.anchorsSeenAtRequest[0])
        assertEquals(today.minusDays(29), rig.anchorsSeenAtRequest[1])
        assertEquals(today.minusDays(1), rig.anchorsSeenAtRequest[29])
    }

    /** Catches a backfill resetting metrics the user turned off, or not resetting the selected ones. */
    @Test
    fun `backfill_resets_only_enabled_metrics`() = runTest {
        val rig = Rig().apply { remote.script = { WellnessReply.Unavailable("offline") } }
        rig.store.state = ReverseSyncState(
            enabled = true,
            metrics = setOf(ReverseMetric.HRV),
            anchors = mapOf(ReverseMetric.HRV to today, ReverseMetric.SPO2 to today.minusDays(3)),
            journal = mapOf(
                ReverseMetric.HRV to dates(today.minusDays(29), today.minusDays(2)).toSet(),
                ReverseMetric.SPO2 to dates(today.minusDays(20), today.minusDays(5)).toSet()
            )
        )
        val sync = engine(rig)

        val result = sync.backfill(Duration.ofDays(10))

        // The window starts exactly ten days back (today - 10 + 1); the anchor sits the overlap ahead of it.
        assertEquals(today.minusDays(7), rig.store.state.anchors[ReverseMetric.HRV])
        assertTrue(rig.store.state.journal[ReverseMetric.HRV].orEmpty().isEmpty())
        assertEquals(GarminWellnessPaths.hrvRange(today.minusDays(9), today), rig.remote.paths.first())
        assertEquals(today.minusDays(3), rig.store.state.anchors[ReverseMetric.SPO2])
        assertEquals(dates(today.minusDays(20), today.minusDays(5)).toSet(), rig.store.state.journal[ReverseMetric.SPO2])
        assertEquals(setOf(ReverseMetric.HRV), result.outcomes.keys)
        assertEquals(ReverseMetricStatus.RETRYABLE, result.outcomes.getValue(ReverseMetric.HRV).status)
    }

    /** Catches an unbounded backfill window, or an empty one meaning nothing. */
    @Test
    fun `backfill_window_is_capped`() = runTest {
        val rig = Rig().apply { remote.script = { WellnessReply.Unavailable("offline") } }
        rig.store.state = ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.SPO2), anchors = mapOf(ReverseMetric.SPO2 to today))
        val sync = engine(rig)

        sync.backfill(Duration.ofDays(1000))
        assertEquals(today.minusDays(ReverseSync.BACKFILL_MAX_DAYS - 1L - ReverseSync.OVERLAP_DAYS), rig.store.state.anchors[ReverseMetric.SPO2])
        assertEquals(GarminWellnessPaths.sleepNight(today.minusDays(ReverseSync.BACKFILL_MAX_DAYS - 1L)), rig.remote.paths.last())

        sync.backfill(Duration.ZERO)
        assertEquals(today.plusDays(ReverseSync.OVERLAP_DAYS), rig.store.state.anchors[ReverseMetric.SPO2])
        assertEquals(GarminWellnessPaths.sleepNight(today), rig.remote.paths.last())
    }

    // ------------------------------------------------------------------ //
    //  Cancellation, results, serialization                               //
    // ------------------------------------------------------------------ //

    /** Catches a cancellation being swallowed into a failure status, or a metric being marked failed by it. */
    @Test
    fun `cancellation_is_rethrown`() = runTest {
        val remoteRig = Rig().apply { remote.script = { throw CancellationException("cancelled") } }
        val remoteEngine = engine(remoteRig, setOf(ReverseMetric.HRV, ReverseMetric.SPO2))

        try {
            remoteEngine.sync()
            fail("CancellationException must propagate out of sync")
        } catch (e: CancellationException) {
            // expected: rethrown, never folded into an outcome
        }
        assertTrue(remoteRig.store.state.stats.isEmpty())
        assertNull(remoteRig.store.state.lastPassEpochMs)
        assertTrue(remoteRig.store.state.anchors.isEmpty())

        val pauseRig = Rig().apply { answersNights() }
        pauseRig.pause = { throw CancellationException("cancelled") }
        val pauseEngine = engine(pauseRig, setOf(ReverseMetric.SPO2))

        try {
            pauseEngine.sync()
            fail("CancellationException from the pause must propagate out of sync")
        } catch (e: CancellationException) {
            // expected
        }
        // The first night completed and was saved; nothing was marked as failed.
        assertEquals(1, pauseRig.remote.paths.size)
        assertEquals(today.minusDays(29), pauseRig.store.state.anchors[ReverseMetric.SPO2])
        assertNull(pauseRig.store.state.stats.getValue(ReverseMetric.SPO2).lastError)
        assertNull(pauseRig.store.state.lastPassEpochMs)
    }

    /** Catches a metric missing from the result when it ended in a gate or a pass-ending status. */
    @Test
    fun `result_reports_every_selected_metric`() = runTest {
        val rig = Rig()
        rig.sink.granted = ReverseMetric.ALL_WRITE_PERMISSIONS - ReverseMetric.SPO2.writePermission
        rig.remote.script = { WellnessReply.RateLimited }
        val selected = setOf(ReverseMetric.HRV, ReverseMetric.SPO2, ReverseMetric.SKIN_TEMPERATURE)
        val result = engine(rig, selected).sync()

        assertEquals(selected, result.outcomes.keys)
        assertEquals(ReverseMetricStatus.PERMISSION_MISSING, result.outcomes.getValue(ReverseMetric.SPO2).status)
        assertEquals(ReverseMetricStatus.RATE_LIMITED, result.outcomes.getValue(ReverseMetric.HRV).status)
        // Skin temperature was never asked: the pass ended at HRV's refusal.
        assertEquals(ReverseMetricStatus.SKIPPED, result.outcomes.getValue(ReverseMetric.SKIN_TEMPERATURE).status)
        assertTrue(result.isActive)
    }

    /** Catches a log line printing a reason, a digest or a value instead of the status names and counts the summary is allowed to carry (R11). */
    @Test
    fun `summary_prints_status_names_and_counts_only`() {
        val result = ReverseSyncResult(
            outcomes = linkedMapOf(
                ReverseMetric.SPO2 to ReverseMetricOutcome(ReverseMetricStatus.SCHEMA_MISMATCH, 0, "object{a:number}"),
                ReverseMetric.HRV to ReverseMetricOutcome(ReverseMetricStatus.OK, 3),
                ReverseMetric.VO2_MAX to ReverseMetricOutcome(ReverseMetricStatus.RETRYABLE, 2, "GarminConnectionError HTTP 500")
            ),
            passEpochMs = 1L
        )

        // ReverseMetric order (HRV, SPO2, ..., VO2_MAX, ...), a count only where something was written, never a detail.
        assertEquals("HRV=OK(3), SPO2=SCHEMA_MISMATCH, VO2_MAX=RETRYABLE(2)", result.summary())
        assertEquals("NO_DATA has no count", "HRV=NO_DATA", ReverseSyncResult(mapOf(ReverseMetric.HRV to ReverseMetricOutcome(ReverseMetricStatus.NO_DATA)), 1L).summary())
        assertEquals(
            "a skipped metric prints like any other status",
            "HRV=SKIPPED, VO2_MAX=RATE_LIMITED",
            ReverseSyncResult(
                linkedMapOf(
                    ReverseMetric.HRV to ReverseMetricOutcome(ReverseMetricStatus.SKIPPED),
                    ReverseMetric.VO2_MAX to ReverseMetricOutcome(ReverseMetricStatus.RATE_LIMITED)
                ),
                1L
            ).summary()
        )
        assertEquals("inactive", ReverseSyncResult.INACTIVE.summary())
    }

    /** Catches the inert default of the facade's members ever reading as an active pass. */
    @Test
    fun `inactive_result_is_not_active`() {
        assertTrue(ReverseSyncResult.INACTIVE.outcomes.isEmpty())
        assertNull(ReverseSyncResult.INACTIVE.passEpochMs)
        assertFalse(ReverseSyncResult.INACTIVE.isActive)
        assertFalse("a switched-off pass is inactive too", ReverseSyncResult(mapOf(ReverseMetric.HRV to ReverseMetricOutcome(ReverseMetricStatus.NOT_ENABLED)), null).isActive)
        assertTrue(
            "a metric skipped by a rate limit ran in an active pass",
            ReverseSyncResult(mapOf(ReverseMetric.HRV to ReverseMetricOutcome(ReverseMetricStatus.SKIPPED)), 1L).isActive
        )
    }

    /** Catches two passes interleaving their requests, or the second one overwriting the first one's journal. */
    @Test
    fun `concurrent_passes_do_not_interleave`() = runTest {
        val rig = Rig().apply { answersHrv() }
        rig.remote.yieldInside = true
        val sync = engine(rig, setOf(ReverseMetric.HRV))

        val first = async { sync.sync() }
        val second = async { sync.sync() }
        first.await()
        second.await()

        // The first pass reads its two chunks; the second waits and then sees the saved anchor: one overlap chunk.
        assertEquals(3, rig.remote.paths.size)
        assertEquals(1, rig.remote.paths.count { it == GarminWellnessPaths.hrvRange(today.minusDays(29), today.minusDays(2)) })
        assertEquals(1, rig.remote.paths.count { it == GarminWellnessPaths.hrvRange(today.minusDays(1), today) })
        assertEquals(1, rig.remote.paths.count { it == GarminWellnessPaths.hrvRange(today.minusDays(2), today) })
        val secondEntry = rig.remote.log.indexOfFirst { it.endsWith(GarminWellnessPaths.hrvRange(today.minusDays(2), today)) && it.startsWith("enter") }
        val firstPassExits = rig.remote.log.filter { it.startsWith("exit") }.take(2)
        assertTrue(
            "both chunks of the first pass ended before the second pass started: ${rig.remote.log}",
            firstPassExits.isNotEmpty() && firstPassExits.all { rig.remote.log.indexOf(it) < secondEntry }
        )
        assertEquals(today, rig.store.state.anchors[ReverseMetric.HRV])
    }

    /** Catches a DST zone stamping every record with one fixed offset, or the local day being off by one. */
    @Test
    fun `daylight_saving_zone_writes_the_offset_in_force`() = runTest {
        val berlin = ZoneId.of("Europe/Berlin")
        val day = LocalDate.of(2026, 3, 30)
        val rig = Rig().apply { answersNights() }
        rig.store.state = ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.SPO2))
        val sync = ReverseSync(
            remote = rig.remote,
            sink = rig.sink,
            store = rig.store,
            clock = Clock.fixed(day.atTime(9, 0).atZone(berlin).toInstant(), berlin),
            pause = {}
        )

        sync.backfill(Duration.ofDays(5))

        // Five local days across the switch of March 29th, 2026. A record is stamped at the
        // start of its day, and the clocks go forward at 02:00: the 29th still opens on +01:00.
        assertEquals(
            dates(day.minusDays(4), day).map { GarminWellnessPaths.sleepNight(it) },
            rig.remote.paths
        )
        val offsets = rig.sink.inserts.flatten().associate {
            it.metadata.clientRecordId!! to (it as OxygenSaturationRecord).zoneOffset
        }
        assertEquals(ZoneOffset.ofHours(1), offsets[id(ReverseMetric.SPO2, day.minusDays(2))])
        assertEquals(ZoneOffset.ofHours(1), offsets[id(ReverseMetric.SPO2, day.minusDays(1))])
        assertEquals(ZoneOffset.ofHours(2), offsets[id(ReverseMetric.SPO2, day)])
        assertEquals(5, offsets.size)
        assertEquals(day, rig.store.state.anchors[ReverseMetric.SPO2])
    }

    // ------------------------------------------------------------------ //
    //  Switches, mid-pass changes, parsers and later chunks              //
    // ------------------------------------------------------------------ //

    /** Catches a switch not being persisted, or the pass ignoring what the user turned on. */
    @Test
    fun `switches_persist_and_are_read_by_the_next_pass`() = runTest {
        val rig = Rig().apply { answersNights() }
        val sync = ReverseSync(rig.remote, rig.sink, rig.store, clock(), pause = {})
        assertEquals(ReverseSyncState(), sync.status())

        sync.setMetric(ReverseMetric.SPO2, true)
        assertEquals(ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.SPO2)), sync.status())
        assertEquals(ReverseMetricStatus.OK, sync.sync().outcomes.getValue(ReverseMetric.SPO2).status)
        assertEquals(30, rig.remote.paths.size)

        // The master switch off: selected, but nothing runs and nothing is saved.
        rig.remote.paths.clear()
        sync.setEnabled(false)
        val saves = rig.store.saves
        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.NOT_ENABLED), sync.sync().outcomes.getValue(ReverseMetric.SPO2))
        assertTrue(rig.remote.paths.isEmpty())
        assertEquals(saves, rig.store.saves)

        // Dropping the metric leaves the master switch as it is (and the anchor, so turning it back on resumes);
        // turning one on raises the switch.
        sync.setMetric(ReverseMetric.SPO2, false)
        assertFalse(sync.status().enabled)
        assertTrue(sync.status().metrics.isEmpty())
        assertEquals(today, sync.status().anchors[ReverseMetric.SPO2])
        sync.setMetric(ReverseMetric.HRV, true)
        assertTrue(sync.status().enabled)
        assertEquals(setOf(ReverseMetric.HRV), sync.status().metrics)
    }

    /**
     * Catches a pass saving its stale copy of the switches over a change the
     * user made while it ran, or the switches being read and written back in
     * two separate lock steps. Runs on the real file store, as production does.
     */
    @Test
    fun `a_switch_changed_during_a_pass_survives_its_saves`() = runTest {
        val rig = Rig()
        lateinit var sync: ReverseSync
        rig.remote.script = { path ->
            if (path.endsWith(today.minusDays(5).toString())) sync.setMetric(ReverseMetric.HRV, true)
            if (path.endsWith(today.toString())) sync.setEnabled(false)
            WellnessReply.Ok(nightBody(dateOf(path)))
        }
        val file = File(tmp.root, "reverse-sync-state.json")
        sync = ReverseSync(rig.remote, rig.sink, FileReverseSyncStateStore(file), clock(), pause = {})
        sync.setMetric(ReverseMetric.SPO2, true)

        val result = sync.sync()

        assertEquals(ReverseMetricStatus.OK, result.outcomes.getValue(ReverseMetric.SPO2).status)
        // The pass finished its own work; the two switches made during it are what the next pass reads.
        val saved = FileReverseSyncStateStore(file).load()
        assertEquals(today, saved.anchors[ReverseMetric.SPO2])
        assertEquals(dates(today.minusDays(29), today.minusDays(2)).toSet(), saved.journal[ReverseMetric.SPO2])
        assertFalse(saved.enabled)
        assertEquals(setOf(ReverseMetric.SPO2, ReverseMetric.HRV), saved.metrics)
    }

    /** Catches a Cloudflare page or malformed JSON being reported as a schema change, which nothing would ever fix. */
    @Test
    fun `html_body_is_retryable_not_a_mismatch`() = runTest {
        val html = Rig().apply { remote.script = { WellnessReply.Ok("<!DOCTYPE html><html>challenge</html>") } }
        val result = engine(html, setOf(ReverseMetric.HRV)).sync()

        assertEquals(
            ReverseMetricOutcome(ReverseMetricStatus.RETRYABLE, detail = "GarminConnectionError"),
            result.outcomes.getValue(ReverseMetric.HRV)
        )
        assertNull(html.store.state.anchors[ReverseMetric.HRV])
        assertNull(html.store.state.stats.getValue(ReverseMetric.HRV).lastDigest)

        val garbage = Rig().apply { remote.script = { WellnessReply.Ok("{\"hrvSummaries\": [") } }
        assertEquals(ReverseMetricStatus.RETRYABLE, engine(garbage, setOf(ReverseMetric.SPO2)).sync().outcomes.getValue(ReverseMetric.SPO2).status)
        assertTrue(garbage.store.state.anchors.isEmpty())
    }

    /** Catches the second chunk of a backfill failing and the anchor jumping to today: the chunk would never be read again. */
    @Test
    fun `failed_later_chunk_keeps_the_anchor_at_the_earlier_one`() = runTest {
        val rig = Rig()
        rig.remote.script = { path ->
            val (from, to) = rangeOf(path)
            if (to == today.minusDays(4)) WellnessReply.Unavailable("net down") else WellnessReply.Ok(hrvBody())
        }
        val sync = engine(rig, setOf(ReverseMetric.HRV))

        val result = sync.backfill(Duration.ofDays(60))

        // The first chunk (today - 59 .. today - 32) completed; the anchor names its last day.
        assertEquals(ReverseMetricStatus.RETRYABLE, result.outcomes.getValue(ReverseMetric.HRV).status)
        assertEquals(today.minusDays(32), rig.store.state.anchors[ReverseMetric.HRV])
        assertEquals(dates(today.minusDays(59), today.minusDays(32)).toSet(), rig.store.state.journal[ReverseMetric.HRV])
        assertEquals(2, rig.remote.paths.size)

        // The next pass resumes two days before that anchor and reads the rest of the window.
        rig.answersHrv()
        rig.remote.paths.clear()
        val next = sync.sync()

        assertEquals(
            listOf(GarminWellnessPaths.hrvRange(today.minusDays(34), today.minusDays(7)), GarminWellnessPaths.hrvRange(today.minusDays(6), today)),
            rig.remote.paths
        )
        // Two days before the anchor: its three journaled days are skipped, the other 32 of the window are written.
        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.OK, written = 32), next.outcomes.getValue(ReverseMetric.HRV))
        assertEquals(60, (rig.store.state.journal.getValue(ReverseMetric.HRV) + setOf(today.minusDays(1), today)).size)
        assertEquals(today, rig.store.state.anchors[ReverseMetric.HRV])
    }

    // ------------------------------------------------------------------ //
    //  One metric's refusal against the others, a throwing sink           //
    // ------------------------------------------------------------------ //

    /**
     * Catches a refused insert ending the date for every metric sharing it,
     * or journaling them all together: respiration would stop at SpO2's
     * refusal, or SpO2 would be journaled past it.
     */
    @Test
    fun `a_refused_insert_of_one_sleep_metric_leaves_the_others_of_that_date_untouched`() = runTest {
        val rig = Rig().apply { answersNights() }
        val refusedFrom = today.minusDays(10)
        // Every SpO2 record from that night on is refused; respiration's never are.
        rig.sink.refuseIds = dates(refusedFrom, today).map { id(ReverseMetric.SPO2, it) }.toSet()
        val selected = setOf(ReverseMetric.SPO2, ReverseMetric.RESPIRATION)
        val result = engine(rig, selected).sync()

        // The walk went on to today: respiration was written and journaled on every date, the refused one included.
        assertEquals(30, rig.remote.paths.size)
        assertEquals(GarminWellnessPaths.sleepNight(today), rig.remote.paths.last())
        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.OK, written = 30), result.outcomes.getValue(ReverseMetric.RESPIRATION))
        assertEquals(30, rig.ids(ReverseMetric.RESPIRATION).size)
        assertEquals(today, rig.store.state.anchors[ReverseMetric.RESPIRATION])
        assertEquals(dates(today.minusDays(29), today.minusDays(2)).toSet(), rig.store.state.journal[ReverseMetric.RESPIRATION])

        // SpO2 stopped at its first refused night: the anchor names the night before it, nothing later is journaled.
        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.WRITE_FAILED, written = 19), result.outcomes.getValue(ReverseMetric.SPO2))
        // The nineteenth night before it were written; the last record handed over is the refused one.
        assertEquals(19, rig.ids(ReverseMetric.SPO2).dropLast(1).size)
        assertEquals(id(ReverseMetric.SPO2, refusedFrom), rig.ids(ReverseMetric.SPO2).last())
        assertEquals(today.minusDays(11), rig.store.state.anchors[ReverseMetric.SPO2])
        assertEquals(dates(today.minusDays(29), today.minusDays(11)).toSet(), rig.store.state.journal[ReverseMetric.SPO2])
        assertEquals(19L, rig.store.state.stats.getValue(ReverseMetric.SPO2).writtenTotal)
        assertEquals(30L, rig.store.state.stats.getValue(ReverseMetric.RESPIRATION).writtenTotal)
    }

    /** The range-metric twin: a refused VO2 max chunk must not touch HRV's outcome, anchor or journal. */
    @Test
    fun `a_refused_vo2_chunk_leaves_hrv_untouched`() = runTest {
        val rig = Rig()
        rig.remote.script = { path ->
            val (from, to) = rangeOf(path)
            if (path.startsWith("/hrv-service")) WellnessReply.Ok(hrvBody(*(dates(from, to).map { it to 40.0 }.toTypedArray())))
            else WellnessReply.Ok(vo2Body(*dates(from, to).map { vo2Element(it, 40.0, 38.0) }.toTypedArray()))
        }
        rig.sink.refusePrefix = ReverseMetric.VO2_MAX.idPrefix
        val result = engine(rig, setOf(ReverseMetric.HRV, ReverseMetric.VO2_MAX)).sync()

        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.OK, written = 30), result.outcomes.getValue(ReverseMetric.HRV))
        assertEquals(30, rig.ids(ReverseMetric.HRV).size)
        assertEquals(today, rig.store.state.anchors[ReverseMetric.HRV])
        assertEquals(dates(today.minusDays(29), today.minusDays(2)).toSet(), rig.store.state.journal[ReverseMetric.HRV])
        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.WRITE_FAILED), result.outcomes.getValue(ReverseMetric.VO2_MAX))
        assertNull(rig.store.state.anchors[ReverseMetric.VO2_MAX])
        assertTrue(rig.store.state.journal[ReverseMetric.VO2_MAX].orEmpty().isEmpty())
        // HRV ran first and whole; VO2 max stopped at its first chunk.
        assertEquals(3, rig.remote.paths.size)
        assertEquals("WRITE_FAILED", rig.store.state.stats.getValue(ReverseMetric.VO2_MAX).lastError)
        assertNull(rig.store.state.stats.getValue(ReverseMetric.HRV).lastError)
    }

    /**
     * Catches a record Health Connect refuses (the live check: a record time
     * in the future throws `IllegalArgumentException` while it is built)
     * failing every selected metric: the exception ends its own metric as
     * retryable, its anchor and journal untouched, and the others run whole.
     */
    @Test
    fun `a_record_refused_by_health_connect_ends_only_its_metric`() = runTest {
        val rig = Rig()
        rig.remote.script = { path ->
            if (path.startsWith("/hrv-service")) rangeOf(path).let { (from, to) ->
                WellnessReply.Ok(hrvBody(*dates(from, to).map { it to 40.0 }.toTypedArray()))
            } else rangeOf(path).let { (from, to) ->
                WellnessReply.Ok(vo2Body(*dates(from, to).map { vo2Element(it, 40.0, 38.0) }.toTypedArray()))
            }
        }
        rig.sink.insertException = IllegalArgumentException("record time must not be in the future")
        rig.sink.throwOnPrefix = ReverseMetric.HRV.idPrefix
        // HRV was synced yesterday: its anchor and journal are what the pass must leave alone.
        rig.store.state = ReverseSyncState(
            enabled = true,
            metrics = setOf(ReverseMetric.HRV, ReverseMetric.VO2_MAX),
            anchors = mapOf(ReverseMetric.HRV to today.minusDays(1)),
            journal = mapOf(ReverseMetric.HRV to dates(today.minusDays(29), today.minusDays(3)).toSet())
        )

        val result = engine(rig).sync()

        // HRV: its three due nights mapped, the insert threw - retryable by the exception's name, nothing moved.
        assertEquals(
            ReverseMetricOutcome(ReverseMetricStatus.RETRYABLE, detail = "IllegalArgumentException"),
            result.outcomes.getValue(ReverseMetric.HRV)
        )
        assertEquals(today.minusDays(1), rig.store.state.anchors[ReverseMetric.HRV])
        assertEquals(dates(today.minusDays(29), today.minusDays(3)).toSet(), rig.store.state.journal[ReverseMetric.HRV])
        assertEquals(1, rig.remote.paths.count { it.startsWith("/hrv-service") })
        // The exception's message never reaches the stats - only its class name does.
        assertEquals("RETRYABLE: IllegalArgumentException", rig.store.state.stats.getValue(ReverseMetric.HRV).lastError)
        // VO2 max ran whole after it.
        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.OK, written = 60), result.outcomes.getValue(ReverseMetric.VO2_MAX))
        assertEquals(60, rig.ids(ReverseMetric.VO2_MAX).size)
        assertEquals(today, rig.store.state.anchors[ReverseMetric.VO2_MAX])
        assertEquals(3, rig.remote.paths.size)
        assertTrue(result.isActive)
    }

    /**
     * Catches a night still ahead of the clock being written (Health Connect
     * refuses it) or being asked for again within the same pass: today's
     * night without a sleep window spans the calendar day, which ends
     * tomorrow at midnight. The trailing days are re-read by every pass and
     * never journaled, so the next day's pass writes it.
     */
    @Test
    fun `todays_night_waits_for_a_later_pass`() = runTest {
        val rig = Rig().apply { remote.script = { path -> WellnessReply.Ok(nightBody(dateOf(path), window = false)) } }
        // Skin temperature is up to date: only the two trailing days are due.
        rig.store.state = ReverseSyncState(
            enabled = true,
            metrics = setOf(ReverseMetric.SKIN_TEMPERATURE),
            anchors = mapOf(ReverseMetric.SKIN_TEMPERATURE to today),
            journal = mapOf(ReverseMetric.SKIN_TEMPERATURE to dates(today.minusDays(29), today.minusDays(2)).toSet())
        )
        val sync = engine(rig)
        val waited = today
        val waitedId = id(ReverseMetric.SKIN_TEMPERATURE, waited)

        // 09:00 today: yesterday's record spans a closed day and is written; today's would end tomorrow at midnight.
        val morning = sync.sync()
        assertEquals(listOf(GarminWellnessPaths.sleepNight(today.minusDays(1)), GarminWellnessPaths.sleepNight(today)), rig.remote.paths)
        assertEquals(listOf(id(ReverseMetric.SKIN_TEMPERATURE, today.minusDays(1))), rig.ids(ReverseMetric.SKIN_TEMPERATURE))
        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.OK, written = 1), morning.outcomes.getValue(ReverseMetric.SKIN_TEMPERATURE))
        assertEquals(today, rig.store.state.anchors[ReverseMetric.SKIN_TEMPERATURE])
        assertEquals(1L, rig.store.state.stats.getValue(ReverseMetric.SKIN_TEMPERATURE).writtenTotal)

        // The next day: the trailing re-read (three days, none journaled yet) writes the night that waited.
        today = waited.plusDays(1)
        rig.remote.paths.clear()
        val nextDay = sync.sync()
        assertEquals(dates(waited.minusDays(1), today).map { GarminWellnessPaths.sleepNight(it) }, rig.remote.paths)
        assertEquals(1, rig.ids(ReverseMetric.SKIN_TEMPERATURE).count { it == waitedId })
        assertEquals(waitedId, rig.ids(ReverseMetric.SKIN_TEMPERATURE).last())
        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.OK, written = 2), nextDay.outcomes.getValue(ReverseMetric.SKIN_TEMPERATURE))
        assertEquals(3L, rig.store.state.stats.getValue(ReverseMetric.SKIN_TEMPERATURE).writtenTotal)
        // The new today is in the same position today's night was in yesterday.
        assertFalse(id(ReverseMetric.SKIN_TEMPERATURE, today) in rig.ids(ReverseMetric.SKIN_TEMPERATURE))
    }

    /**
     * Catches a sink that throws (instead of answering false) crashing the
     * pass, moving the anchor past the night, or being reported as a refusal
     * the user must act on: an exception is retryable, named by its class.
     */
    @Test
    fun `a_throwing_sink_is_retryable_and_keeps_the_anchor`() = runTest {
        val rig = Rig().apply { answersNights() }
        val thrownOn = today.minusDays(10)
        rig.sink.throwOnIds = setOf(id(ReverseMetric.SPO2, thrownOn))
        val result = engine(rig, setOf(ReverseMetric.SPO2)).sync()

        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.RETRYABLE, written = 19, detail = "SecurityException"), result.outcomes.getValue(ReverseMetric.SPO2))
        assertEquals(today.minusDays(11), rig.store.state.anchors[ReverseMetric.SPO2])
        assertEquals(dates(today.minusDays(29), today.minusDays(11)).toSet(), rig.store.state.journal[ReverseMetric.SPO2])
        assertFalse(thrownOn in rig.store.state.journal.getValue(ReverseMetric.SPO2))
        assertEquals(20, rig.remote.paths.size)
        // Nineteen nights written, then the record the sink threw on.
        assertEquals(19, rig.ids(ReverseMetric.SPO2).dropLast(1).size)
        assertEquals(id(ReverseMetric.SPO2, thrownOn), rig.ids(ReverseMetric.SPO2).last())
        assertEquals("RETRYABLE: SecurityException", rig.store.state.stats.getValue(ReverseMetric.SPO2).lastError)
    }

    /** Catches a cancellation from the sink being folded into a write failure: the caller must see it. */
    @Test
    fun `a_cancellation_from_the_sink_is_rethrown`() = runTest {
        val rig = Rig().apply { answersNights() }
        rig.sink.insertException = CancellationException("cancelled")
        rig.sink.throwOnPrefix = ReverseMetric.SPO2.idPrefix
        val sync = engine(rig, setOf(ReverseMetric.SPO2))

        try {
            sync.sync()
            fail("CancellationException must propagate out of sync")
        } catch (e: CancellationException) {
            // expected: rethrown, never folded into WRITE_FAILED
        }
        // The first night's insert was attempted and nothing was journaled or marked as failed.
        assertEquals(1, rig.remote.paths.size)
        assertTrue(rig.store.state.anchors.isEmpty())
        assertTrue(rig.store.state.stats.isEmpty())
        assertNull(rig.store.state.lastPassEpochMs)
    }

    /**
     * Catches an exception escaping the pass body past every inner guard
     * (here the state read at the start of the pass) crashing the caller or
     * leaving a metric unreported. A remote that throws is folded at the
     * request seam instead - see `remote_exception_is_retryable_not_fatal`.
     */
    @Test
    fun `an_exception_escaping_the_pass_makes_every_metric_retryable`() = runTest {
        val rig = Rig().apply { answersNights() }
        val selected = setOf(ReverseMetric.HRV, ReverseMetric.VO2_MAX, ReverseMetric.SPO2)
        rig.store.state = ReverseSyncState(enabled = true, metrics = selected)
        rig.store.loadFailures = 1
        val sync = ReverseSync(rig.remote, rig.sink, rig.store, clock(), pause = {})

        val result = sync.sync()

        assertEquals(
            selected.associateWith { ReverseMetricOutcome(ReverseMetricStatus.RETRYABLE, detail = "IllegalStateException") },
            result.outcomes
        )
        assertNull(result.passEpochMs)
        assertTrue(rig.remote.paths.isEmpty())
        assertTrue(rig.sink.inserts.isEmpty())
    }

    /**
     * Catches a pass where every metric was turned away by a gate stamping
     * the pass time as if it had run: the interface would show a fresh pass
     * over the earlier one that really made requests.
     */
    @Test
    fun `a_pass_where_every_metric_is_gated_out_leaves_the_pass_time_alone`() = runTest {
        val rig = Rig().apply { answersNights() }
        val earlier = 1_000L
        rig.sink.granted = ReverseMetric.ALL_WRITE_PERMISSIONS - ReverseMetric.HRV.writePermission
        rig.sink.unavailable = setOf(ReverseMetric.SKIN_TEMPERATURE)
        rig.store.state = ReverseSyncState(
            enabled = true,
            metrics = setOf(ReverseMetric.HRV, ReverseMetric.SKIN_TEMPERATURE),
            lastPassEpochMs = earlier
        )
        rig.store.saves = 0

        val result = engine(rig).sync()

        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.PERMISSION_MISSING), result.outcomes.getValue(ReverseMetric.HRV))
        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.UNAVAILABLE), result.outcomes.getValue(ReverseMetric.SKIN_TEMPERATURE))
        assertFalse(result.isActive)
        assertNull(result.passEpochMs)
        assertTrue(rig.remote.paths.isEmpty())
        assertTrue(rig.sink.inserts.isEmpty())
        // Nothing ran: the pass time of the earlier pass stays; only the gate outcomes reach the stats.
        assertEquals(earlier, rig.store.state.lastPassEpochMs)
        assertEquals("PERMISSION_MISSING", rig.store.state.stats.getValue(ReverseMetric.HRV).lastError)
        assertEquals("UNAVAILABLE", rig.store.state.stats.getValue(ReverseMetric.SKIN_TEMPERATURE).lastError)
        assertEquals(1, rig.store.saves)
        assertTrue(rig.store.state.anchors.isEmpty())
    }

    // ------------------------------------------------------------------ //
    //  A failing store                                                    //
    // ------------------------------------------------------------------ //

    /**
     * Catches a save failing mid-pass - a disk that filled up after the
     * first night - turning a pass that wrote every record into RETRYABLE,
     * or stopping it before the end: the state is a cache of what was read
     * (losing a save costs requests, never data - the client ids keep the
     * records single), so the pass goes on to the end and reports what it
     * wrote.
     */
    @Test
    fun `a_store_failure_mid_pass_keeps_the_written_records_ok`() = runTest {
        val rig = Rig().apply { answersNights() }
        val sync = engine(rig, setOf(ReverseMetric.SPO2))
        rig.store.failSavesFrom = 1 // the first save lands, every one after it throws

        val result = sync.sync()

        assertEquals(30, rig.remote.paths.size)
        assertEquals(30, rig.ids(ReverseMetric.SPO2).size)
        assertEquals(ReverseMetricOutcome(ReverseMetricStatus.OK, written = 30), result.outcomes.getValue(ReverseMetric.SPO2))
        assertTrue(result.isActive)
        assertEquals(clock().millis(), result.passEpochMs)
        // The store failed as arranged: one save landed, the other thirty threw,
        // so the stored anchor stops at the first night - the next pass resumes there.
        assertEquals(1, rig.store.saves)
        assertEquals(today.minusDays(29), rig.store.state.anchors[ReverseMetric.SPO2])
    }

    /** Catches a store that cannot write at all making a switch change throw into the Settings screen: the change is lost, the call returns. */
    @Test
    fun `a_switch_change_on_a_failing_store_returns_normally`() = runTest {
        val rig = Rig()
        val failing = object : ReverseSyncStateStore {
            override fun load(): ReverseSyncState = ReverseSyncState()
            override fun save(state: ReverseSyncState) = Unit
            override fun update(transform: (ReverseSyncState) -> ReverseSyncState): Unit = throw IOException("disk full")
        }
        val sync = ReverseSync(rig.remote, rig.sink, failing, clock(), pause = {})

        sync.setMetric(ReverseMetric.HRV, true)
        sync.setEnabled(false)

        assertEquals(ReverseSyncState(), sync.status())
        assertTrue("a switch change touches neither Garmin nor Health Connect", rig.remote.paths.isEmpty())
        assertTrue(rig.sink.inserts.isEmpty())
    }
}
