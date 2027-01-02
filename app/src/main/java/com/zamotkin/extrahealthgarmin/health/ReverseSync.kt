package com.zamotkin.extrahealthgarmin.health

import android.util.Log
import androidx.health.connect.client.records.Record
import com.zamotkin.extrahealthgarmin.garmin.wellness.GarminHrvDaily
import com.zamotkin.extrahealthgarmin.garmin.wellness.GarminHrvNight
import com.zamotkin.extrahealthgarmin.garmin.wellness.GarminSleepNight
import com.zamotkin.extrahealthgarmin.garmin.wellness.GarminVo2MaxDaily
import com.zamotkin.extrahealthgarmin.garmin.wellness.GarminVo2MaxValue
import com.zamotkin.extrahealthgarmin.garmin.wellness.GarminWellnessPaths
import com.zamotkin.extrahealthgarmin.garmin.wellness.WellnessParseResult
import com.zamotkin.extrahealthgarmin.garmin.wellness.WellnessReply
import com.zamotkin.extrahealthgarmin.garmin.wellness.WellnessRemote
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Outcome of one reverse export pass: one entry per selected metric. */
data class ReverseSyncResult(val outcomes: Map<ReverseMetric, ReverseMetricOutcome>, val passEpochMs: Long?) {

    /**
     * True when at least one metric was active — enabled, permitted and
     * available, so the pass ran it. A metric turned away by its permission
     * or by its record support is not active; the pass time is null when
     * nothing ran.
     */
    val isActive: Boolean
        get() = outcomes.values.any { it.status !in INACTIVE_STATUSES }

    /**
     * The pass as a log line: status names and written counts only, one
     * entry per metric in [ReverseMetric] order — `HRV=OK(3), SPO2=SCHEMA_MISMATCH`.
     * A count shows only where something was written; a failure's [ReverseMetricOutcome.detail]
     * never does (requirement R11: logs carry counts only). Nothing ran: `inactive`.
     */
    fun summary(): String {
        if (outcomes.isEmpty()) return "inactive"
        return ReverseMetric.entries.mapNotNull { metric ->
            outcomes[metric]?.let { outcome ->
                val count = if (outcome.written > 0) "(${outcome.written})" else ""
                "${metric.name}=${outcome.status.name}$count"
            }
        }.joinToString(", ")
    }

    companion object {
        /**
         * The inert answer of a facade that knows nothing about the export
         * (the interface's default members): no outcomes, no pass time,
         * never active.
         */
        val INACTIVE = ReverseSyncResult(outcomes = emptyMap(), passEpochMs = null)

        private val INACTIVE_STATUSES = setOf(
            ReverseMetricStatus.NOT_ENABLED,
            ReverseMetricStatus.PERMISSION_MISSING,
            ReverseMetricStatus.UNAVAILABLE
        )
    }
}

/**
 * The reverse export pass (Garmin Connect -> Health Connect): one isolated
 * run per metric over that metric's own anchor and journal, reading through
 * [WellnessRemote] and writing through [HealthRecordSink] the records
 * [ReverseRecordMapper] builds from the RS-1 parsers' values. Off until the
 * user turns a metric on ([setMetric]).
 *
 * The no-loss rule of the app's other read protocols: a date or chunk is
 * journaled, and the anchor moves, only once its request completed — a
 * failed date or chunk leaves both exactly where the last completed one put
 * them, so the next pass resumes right there. A failure of one metric never
 * holds back another; only a rejected session or a rate limit ends the whole
 * pass. A rate limit reports the metrics of the refused request alone: every
 * metric no request went out for is [ReverseMetricStatus.SKIPPED] and keeps
 * its anchor, journal and statistics. An exception thrown while a request's
 * result is handled for a metric - parsing, mapping, inserting - ends that
 * metric alone as [ReverseMetricStatus.RETRYABLE], named by the exception's
 * class; the outer guard is the last resort. Never throws;
 * [CancellationException] is rethrown.
 *
 * [sync] and [backfill] of one instance are serialized by a mutex held for
 * the whole pass, so the foreground pass and the background worker share one
 * engine without interleaving requests or overwriting each other's journal.
 */
class ReverseSync(
    private val remote: WellnessRemote,
    private val sink: HealthRecordSink,
    private val store: ReverseSyncStateStore,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val pause: suspend () -> Unit = { delay(PAUSE_BETWEEN_DAY_REQUESTS_MS) }
) {

    private val mutex = Mutex()

    /** One pass: every selected metric that passes its gates, in order, over its own window. */
    suspend fun sync(): ReverseSyncResult = neverThrowing { mutex.withLock { Pass().run() } }

    /** Re-runs the last [window] days for every selected metric: resets their anchors and journals, then syncs. */
    suspend fun backfill(window: Duration): ReverseSyncResult = neverThrowing {
        mutex.withLock {
            resetForBackfill(window)
            Pass().run()
        }
    }

    /** Turns the master switch; the selected metrics stay selected. */
    suspend fun setEnabled(enabled: Boolean) = saveSwitches { it.withEnabled(enabled) }

    /** Selects or drops a metric; selecting one turns the master switch on. */
    suspend fun setMetric(metric: ReverseMetric, on: Boolean) = saveSwitches { it.withMetric(metric, on) }

    /** The persisted state, read-only, for the interface. */
    suspend fun status(): ReverseSyncState = try {
        store.load()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Reading the reverse export state failed: ${e.javaClass.simpleName}")
        ReverseSyncState()
    }

    /** Applies [change] to the stored state in one step and saves it; neither [setEnabled] nor [setMetric] takes the pass mutex. */
    private suspend fun saveSwitches(change: (ReverseSyncState) -> ReverseSyncState) {
        try {
            store.update(change)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Saving the reverse export switches failed: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Points every selected metric's anchor so its window starts exactly
     * `days` back, and forgets what it journaled; metrics the user turned off
     * keep their own. The next pass re-reads the whole window, and the
     * records' client ids land on the same Health Connect records.
     */
    private fun resetForBackfill(window: Duration) {
        val days = window.toDays().coerceIn(1L, BACKFILL_MAX_DAYS)
        val today = clock.instant().atZone(clock.zone).toLocalDate()
        // today - days + 1 + OVERLAP_DAYS: the window then starts exactly `days` back.
        val anchor = today.minusDays(days - 1L - OVERLAP_DAYS)
        // A failure here reaches the pass's outer guard: a backfill that could
        // not reset must be reported, not run as an ordinary pass.
        store.update { state ->
            val selected = state.metrics
            if (selected.isEmpty()) state else state.copy(
                anchors = state.anchors.filterKeys { it !in selected } + selected.associateWith { anchor },
                journal = state.journal.filterKeys { it !in selected }
            )
        }
    }

    /** Runs [block]; an exception escaping it (other than cancellation) makes every selected metric retryable. */
    private suspend fun neverThrowing(block: suspend () -> ReverseSyncResult): ReverseSyncResult = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "The reverse export pass failed: ${e.javaClass.simpleName}")
        ReverseSyncResult(degradedOutcomes(e), null)
    }

    private fun degradedOutcomes(e: Exception): Map<ReverseMetric, ReverseMetricOutcome> = try {
        store.load().metrics.associateWith { retryableOutcome(e.javaClass.simpleName) }
    } catch (e2: CancellationException) {
        throw e2
    } catch (e2: Exception) {
        emptyMap()
    }

    /** `[STATUS]` or `[STATUS]: detail`, the form the stats remember. */
    private fun label(outcome: ReverseMetricOutcome): String =
        outcome.detail?.let { "${outcome.status.name}: $it" } ?: outcome.status.name

    /** The outcome of a metric the pass could not finish now but may next time; [reason] is a remote's reason or an exception's class name. */
    private fun retryableOutcome(reason: String, written: Int = 0) =
        ReverseMetricOutcome(ReverseMetricStatus.RETRYABLE, written, reason)

    /**
     * What one reply means, shared by both groups of metrics: the table of
     * the pass algorithm with its two pass-ending rows ([Login], [Limited]).
     * Both end the pass where they happen; [Limited] reports only the metrics
     * of the refused request, and every metric not requested yet ends as
     * [ReverseMetricStatus.SKIPPED]. [Items] holds what the parser produced,
     * typed by the metric's own record function.
     */
    private sealed class Reading {
        /** The body parsed; [items] may be empty (nothing usable in it). */
        class Items(val items: List<Any?>) : Reading()
        /** A no-data form: an empty or `null` body, or HTTP 404. Handled, nothing written. */
        object Nothing : Reading()
        class Mismatch(val digest: String) : Reading()
        class Retry(val reason: String) : Reading()
        object Login : Reading()
        object Limited : Reading()
    }

    /** One pass over the state loaded when it starts; the state is saved after every completed date or chunk. */
    private inner class Pass {

        private val now: Instant = clock.instant()
        private val nowEpochMs: Long = now.toEpochMilli()
        private val zone: ZoneId = clock.zone
        private val today: LocalDate = now.atZone(zone).toLocalDate()
        private val yesterday: LocalDate = today.minusDays(1)
        private val version: Long = ReverseRecordMapper.recordVersion(today)

        private var state: ReverseSyncState = store.load()
        private val selected: List<ReverseMetric> = ReverseMetric.entries.filter { it in state.metrics }
        private val outcomes = LinkedHashMap<ReverseMetric, ReverseMetricOutcome>()
        private val active = mutableListOf<ReverseMetric>()
        private val written = HashMap<ReverseMetric, Int>()
        /** Client ids handed over in this pass: a date is never mapped twice. */
        private val handedIds = HashSet<String>()
        private var requests = 0
        private var dayRequests = 0
        /** The metrics a request went out for in this pass; a rate limit ends it before the others. */
        private val requested = HashSet<ReverseMetric>()
        /**
         * Set when a reply ends the whole pass: every metric not finished yet
         * reports it — under a rate limit only the metrics of the refused
         * request do; the ones no request went out for are skipped.
         */
        private var passEnd: ReverseMetricStatus? = null

        suspend fun run(): ReverseSyncResult {
            if (!state.enabled || selected.isEmpty()) {
                selected.forEach { outcomes[it] = ReverseMetricOutcome(ReverseMetricStatus.NOT_ENABLED) }
                return ReverseSyncResult(outcomes, null)
            }
            gate()
            // Nothing passed its gates: no request ran, so the pass time stays as it was.
            if (active.isEmpty()) return gatedOut()
            // Range metrics first, HRV before VO2 max; then the shared sleep walk.
            if (ReverseMetric.HRV in active) isolated(ReverseMetric.HRV) { range(ReverseMetric.HRV, GarminHrvDaily::parse, ::hrvRecord) }
            if (passEnd == null && ReverseMetric.VO2_MAX in active) isolated(ReverseMetric.VO2_MAX) {
                range(ReverseMetric.VO2_MAX, GarminVo2MaxDaily::parse, ::vo2MaxRecord)
            }
            if (passEnd == null) sleepNights()
            return finish()
        }

        /** The gates, per selected metric: write permission, then record support. A gated-out metric costs no request. */
        private suspend fun gate() {
            for (metric in selected) {
                try {
                    if (metric.writePermission !in sink.grantedWritePermissions()) {
                        outcomes[metric] = ReverseMetricOutcome(ReverseMetricStatus.PERMISSION_MISSING)
                        continue
                    }
                    if (!sink.isMetricAvailable(metric)) {
                        outcomes[metric] = ReverseMetricOutcome(ReverseMetricStatus.UNAVAILABLE)
                        continue
                    }
                    active += metric
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "The gate for ${metric.name} failed: ${e.javaClass.simpleName}")
                    outcomes[metric] = retryableOutcome(e.javaClass.simpleName)
                }
            }
        }

        /**
         * HRV, then VO2 max: inclusive chunks over the window, one request
         * and one journal step each. Only records of dates that are due are
         * mapped ([record] answers null otherwise); a chunk's date is never
         * mapped twice.
         */
        private suspend fun range(
            metric: ReverseMetric,
            parse: (String) -> WellnessParseResult<*>,
            record: (Any?) -> Record?
        ) {
            for ((from, to) in GarminWellnessPaths.chunks(windowStart(metric), today)) {
                requested += metric
                val reply = get(rangePath(metric, from, to))
                when (val reading = read(reply, parse)) {
                    is Reading.Items -> {
                        val records = reading.items.mapNotNull(record)
                            .filter { it.metadata.clientRecordId !in handedIds }
                            .distinctBy { it.metadata.clientRecordId }
                        if (insert(records)) {
                            handedIds += clientIds(records)
                            handled(metric, to, chunkDates(from, to), records.size)
                            persist()
                        } else {
                            outcomes[metric] = ReverseMetricOutcome(ReverseMetricStatus.WRITE_FAILED, writtenOf(metric))
                            return
                        }
                    }
                    Reading.Nothing -> {
                        handled(metric, to, chunkDates(from, to), 0)
                        persist()
                    }
                    is Reading.Mismatch -> {
                        outcomes[metric] = ReverseMetricOutcome(ReverseMetricStatus.SCHEMA_MISMATCH, writtenOf(metric), reading.digest)
                        return
                    }
                    is Reading.Retry -> {
                        outcomes[metric] = retryableOutcome(reading.reason, writtenOf(metric))
                        return
                    }
                    Reading.Login -> {
                        passEnd = ReverseMetricStatus.LOGIN_REQUIRED
                        return
                    }
                    Reading.Limited -> {
                        outcomes[metric] = ReverseMetricOutcome(ReverseMetricStatus.RATE_LIMITED, writtenOf(metric))
                        passEnd = ReverseMetricStatus.RATE_LIMITED
                        return
                    }
                }
            }
        }

        /**
         * SpO2, respiration and skin temperature share one request per date:
         * the walk runs from the earliest window start to today, within the
         * day budget, and a date needs a request when any of them is due on
         * it. The night is parsed once; each due metric writes alone and
         * moves its own journal and anchor, so one metric's refusal leaves
         * the others of that date untouched.
         */
        private suspend fun sleepNights() {
            val metrics = SLEEP_METRICS.filter { it in active }
            if (metrics.isEmpty()) return
            var date = metrics.minOf { windowStart(it) }
            while (date <= today && dayRequests < MAX_DAY_REQUESTS_PER_PASS && passEnd == null) {
                // A metric that ended on an earlier date is left alone for the rest of the pass.
                val due = metrics.filter { it !in outcomes && isDue(it, date) }
                if (due.isNotEmpty()) night(date, due)
                date = date.plusDays(1)
            }
        }

        private suspend fun night(date: LocalDate, due: List<ReverseMetric>) {
            dayRequests++
            requested += due
            val reply = get(GarminWellnessPaths.sleepNight(date))
            when (val reading = read(reply, GarminSleepNight::parse)) {
                is Reading.Items -> {
                    val night = reading.items.firstOrNull() as? GarminSleepNight
                    // Each due metric handles the parsed night under its own guard.
                    if (night == null) handledNothing(due, date) else due.forEach { metric -> isolated(metric) { nightRecord(metric, night, date) } }
                    persist()
                }
                Reading.Nothing -> {
                    handledNothing(due, date)
                    persist()
                }
                is Reading.Mismatch -> due.forEach {
                    outcomes[it] = ReverseMetricOutcome(ReverseMetricStatus.SCHEMA_MISMATCH, writtenOf(it), reading.digest)
                }
                is Reading.Retry -> due.forEach { outcomes[it] = retryableOutcome(reading.reason, writtenOf(it)) }
                Reading.Login -> passEnd = ReverseMetricStatus.LOGIN_REQUIRED
                Reading.Limited -> {
                    // The metrics of the refused request share its end; the walk stops there.
                    due.forEach { outcomes[it] = ReverseMetricOutcome(ReverseMetricStatus.RATE_LIMITED, writtenOf(it)) }
                    passEnd = ReverseMetricStatus.RATE_LIMITED
                }
            }
        }

        private suspend fun nightRecord(metric: ReverseMetric, night: GarminSleepNight, date: LocalDate) {
            val record = sleepRecord(metric, night)?.takeIf { it.metadata.clientRecordId !in handedIds }
            if (record == null) {
                handled(metric, date, listOf(date), 0)
                return
            }
            if (insert(listOf(record))) {
                handedIds += clientIds(listOf(record))
                handled(metric, date, listOf(date), 1)
            } else {
                outcomes[metric] = ReverseMetricOutcome(ReverseMetricStatus.WRITE_FAILED, writtenOf(metric))
            }
        }

        /**
         * No metric passed its gates. Like the switched-off path, nothing ran
         * and the pass time is left alone; the gate outcomes still reach the
         * stats, so the interface reads the latest reason and not a stale
         * success.
         */
        private fun gatedOut(): ReverseSyncResult {
            val stats = endStats()
            try {
                store.update { it.copy(stats = stats) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Saving the reverse export gate outcomes failed: ${e.javaClass.simpleName}")
            }
            return ReverseSyncResult(outcomes, null)
        }

        /**
         * The outcomes of the metrics the pass did not reach, then the stats
         * of every selected metric, then the final save. A rate limit is the
         * one end that reports only the metrics of the refused request: a
         * metric no request went out for is [ReverseMetricStatus.SKIPPED];
         * one whose walk completed before the refusal is reported by what it
         * wrote. A rejected session reports every remaining metric, as none
         * of them can run without it.
         */
        private fun finish(): ReverseSyncResult {
            val end = passEnd
            for (metric in active) {
                if (metric in outcomes) continue
                val count = writtenOf(metric)
                outcomes[metric] = when {
                    end == ReverseMetricStatus.RATE_LIMITED && metric !in requested -> ReverseMetricOutcome(ReverseMetricStatus.SKIPPED)
                    // The metrics of a refused request already carry its status.
                    end != null && end != ReverseMetricStatus.RATE_LIMITED -> ReverseMetricOutcome(end, count)
                    count > 0 -> ReverseMetricOutcome(ReverseMetricStatus.OK, count)
                    else -> ReverseMetricOutcome(ReverseMetricStatus.NO_DATA)
                }
            }
            state = state.copy(stats = endStats(), lastPassEpochMs = nowEpochMs)
            persist()
            return ReverseSyncResult(outcomes, nowEpochMs)
        }

        /**
         * Every selected metric's stats after this pass: a success is stamped
         * and clears the error, a failure is labelled, a skipped metric keeps
         * its own — nothing was requested for it.
         */
        private fun endStats(): Map<ReverseMetric, ReverseMetricStats> {
            val stats = state.stats.toMutableMap()
            for (metric in selected) {
                val outcome = outcomes.getValue(metric)
                val before = stats[metric] ?: ReverseMetricStats()
                stats[metric] = when (outcome.status) {
                    ReverseMetricStatus.OK, ReverseMetricStatus.NO_DATA ->
                        before.copy(lastSuccessEpochMs = nowEpochMs, lastError = null, lastDigest = null)
                    ReverseMetricStatus.SKIPPED -> before
                    ReverseMetricStatus.SCHEMA_MISMATCH -> before.copy(lastError = label(outcome), lastDigest = outcome.detail)
                    else -> before.copy(lastError = label(outcome), lastDigest = null)
                }
            }
            return stats
        }

        // ---------------------------------------------------------------- //
        //  Window, requests and writes                                      //
        // ---------------------------------------------------------------- //

        /** The first due date: two days before the anchor, or the start of the default backfill without one. */
        private fun windowStart(metric: ReverseMetric): LocalDate =
            state.anchors[metric]?.minusDays(OVERLAP_DAYS) ?: today.minusDays(DEFAULT_BACKFILL_DAYS - 1L)

        private fun isDue(metric: ReverseMetric, date: LocalDate): Boolean =
            date >= windowStart(metric) && date <= today && date !in state.journal[metric].orEmpty()

        /** Every date of an inclusive chunk, oldest first (no streams: `datesUntil` needs API 34). */
        private fun chunkDates(from: LocalDate, to: LocalDate): List<LocalDate> {
            val dates = mutableListOf<LocalDate>()
            var date = from
            while (date <= to) {
                dates += date
                date = date.plusDays(1)
            }
            return dates
        }

        /**
         * One Garmin read, with the pause between two requests: before every
         * request but the first — that is, after every request but the last,
         * whichever reply ends the pass. A remote that throws instead of
         * returning (a badly written implementation) is an [WellnessReply.Unavailable].
         */
        private suspend fun get(path: String): WellnessReply {
            if (requests > 0) pause()
            requests++
            return try {
                remote.get(path)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "A Garmin read of the reverse export failed: ${e.javaClass.simpleName}")
                WellnessReply.Unavailable(e.javaClass.simpleName)
            }
        }

        /** Maps one reply onto [Reading]. A parser that throws (an HTML page or malformed JSON, RS-1) is retryable, like a transport failure. */
        private fun read(reply: WellnessReply, parse: (String) -> WellnessParseResult<*>): Reading = when (reply) {
            is WellnessReply.Ok -> try {
                when (val parsed = parse(reply.body)) {
                    is WellnessParseResult.Parsed -> Reading.Items(parsed.items)
                    WellnessParseResult.NoData -> Reading.Nothing
                    is WellnessParseResult.UnexpectedShape -> Reading.Mismatch(parsed.digest)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "A Garmin response of the reverse export did not parse: ${e.javaClass.simpleName}")
                Reading.Retry(e.javaClass.simpleName)
            }
            WellnessReply.NoData -> Reading.Nothing
            WellnessReply.LoginRequired -> Reading.Login
            WellnessReply.RateLimited -> Reading.Limited
            is WellnessReply.Unavailable -> Reading.Retry(reply.reason)
        }

        private fun rangePath(metric: ReverseMetric, from: LocalDate, to: LocalDate): String = when (metric) {
            ReverseMetric.HRV -> GarminWellnessPaths.hrvRange(from, to)
            else -> GarminWellnessPaths.vo2MaxRange(from, to)
        }

        /** The HRV record of one parsed night, or null when its date is not due or the mapper cannot write the value. */
        private fun hrvRecord(item: Any?): Record? {
            val night = item as? GarminHrvNight ?: return null
            return if (isDue(ReverseMetric.HRV, night.calendarDate)) ReverseRecordMapper.hrv(night, zone, version, now) else null
        }

        /** The VO2 max record of one parsed estimate (one per day and sport), under the same rule. */
        private fun vo2MaxRecord(item: Any?): Record? {
            val value = item as? GarminVo2MaxValue ?: return null
            return if (isDue(ReverseMetric.VO2_MAX, value.calendarDate)) ReverseRecordMapper.vo2Max(value, zone, version, now) else null
        }

        private fun sleepRecord(metric: ReverseMetric, night: GarminSleepNight): Record? = when (metric) {
            ReverseMetric.SPO2 -> ReverseRecordMapper.spo2(night, zone, version, now)
            ReverseMetric.RESPIRATION -> ReverseRecordMapper.respiration(night, zone, version, now)
            else -> ReverseRecordMapper.skinTemperature(night, zone, version, now)
        }

        /** Through the sink; a sink that throws is caught by the metric's guard ([isolated]), never here. */
        private suspend fun insert(records: List<Record>): Boolean =
            records.isEmpty() || sink.insert(records)

        /**
         * Runs [handling] for [metric] - a range metric's whole walk, or one
         * sleep metric's share of a night. An unexpected exception (other
         * than cancellation) while a request's result is handled ends that
         * metric alone: `RETRYABLE` with the exception's simple class name
         * as detail, its anchor and journal exactly as the last completed
         * request left them (they move only after the insert returned), and
         * every other metric goes on. The outer guard stays as the last resort.
         */
        private suspend fun isolated(metric: ReverseMetric, handling: suspend () -> Unit) {
            try {
                handling()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Handling a reverse export reply for ${metric.name} failed: ${e.javaClass.simpleName}")
                outcomes[metric] = retryableOutcome(e.javaClass.simpleName, writtenOf(metric))
            }
        }

        private fun clientIds(records: List<Record>): List<String> = records.mapNotNull { it.metadata.clientRecordId }

        // ---------------------------------------------------------------- //
        //  Journal, anchor, stats and saves                                //
        // ---------------------------------------------------------------- //

        private fun writtenOf(metric: ReverseMetric): Int = written[metric] ?: 0

        /**
         * A completed request for [metric]: [dates] older than yesterday join
         * its journal (the two trailing days never do — they are re-read by
         * the overlap instead), its anchor becomes [newest], the newest date
         * whose request completed, and the records handed over are counted.
         * The caller saves once per date or chunk.
         */
        private fun handled(metric: ReverseMetric, newest: LocalDate, dates: List<LocalDate>, count: Int) {
            state = state
                .withJournaled(metric, dates.filter { it < yesterday })
                .withAnchor(metric, newest)
                .withWritten(metric, count)
            written[metric] = writtenOf(metric) + count
        }

        /** The date is done for every metric in [due] with nothing written: a no-data night, or nothing usable in it. */
        private fun handledNothing(due: List<ReverseMetric>, date: LocalDate) =
            due.forEach { handled(it, date, listOf(date), 0) }

        /**
         * Saves the fields the pass owns — anchors, journal, stats and the
         * pass time — onto the state as it is stored right now. [setEnabled]
         * and [setMetric] do not take the pass mutex and own the switches,
         * so a change made during the pass lands through the store's own
         * update and is never overwritten with the switches this pass loaded.
         */
        private fun persist() {
            val pass = state
            try {
                store.update { current ->
                    current.copy(
                        anchors = pass.anchors,
                        journal = pass.journal,
                        stats = pass.stats,
                        lastPassEpochMs = pass.lastPassEpochMs
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The state is a cache of what was read: losing a save costs
                // requests (the client ids keep the records single), never data.
                Log.w(TAG, "Saving the reverse export state failed: ${e.javaClass.simpleName}")
            }
        }
    }

    companion object {
        private const val TAG = "ReverseSync"

        /** Days a metric without an anchor is backfilled on its first pass. */
        const val DEFAULT_BACKFILL_DAYS = 30L

        /** Days re-read before the anchor: the two trailing days are never journaled. */
        const val OVERLAP_DAYS = 2L

        /** Pause between two Garmin requests, so a backfill never hits the API in a burst. */
        const val PAUSE_BETWEEN_DAY_REQUESTS_MS = 1000L

        /** Sleep-night requests one pass makes at most; a longer backfill continues in the next pass. */
        const val MAX_DAY_REQUESTS_PER_PASS = 60

        /** Longest backfill window, in days. */
        const val BACKFILL_MAX_DAYS = 365L

        /** The metrics sharing one sleep-night request per date. */
        private val SLEEP_METRICS = listOf(ReverseMetric.SPO2, ReverseMetric.RESPIRATION, ReverseMetric.SKIN_TEMPERATURE)
    }
}
