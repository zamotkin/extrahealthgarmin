package com.zamotkin.extrahealthgarmin.health

import android.util.Log
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.LocalDate

/** How one metric ended a reverse export pass (Garmin Connect -> Health Connect). */
enum class ReverseMetricStatus {
    /** Records were handed to Health Connect this pass. */
    OK,
    /** The pass completed for the metric and found nothing new. */
    NO_DATA,
    /** The master switch or the metric's switch is off. */
    NOT_ENABLED,
    /** The write permission is not granted. */
    PERMISSION_MISSING,
    /** Health Connect on this device cannot store the record type. */
    UNAVAILABLE,
    LOGIN_REQUIRED,
    RATE_LIMITED,
    /**
     * The pass ended before this metric was requested, because another
     * metric's request was rate limited; nothing was requested for it and
     * its anchor, journal and statistics are untouched — the next pass runs
     * it as if nothing had happened.
     */
    SKIPPED,
    RETRYABLE,
    SCHEMA_MISMATCH,
    WRITE_FAILED
}

/**
 * End of one metric in one pass. [written] counts the records handed to
 * Health Connect before that end; [detail] is a failure's reason — a
 * remote's reason, an exception's simple class name or a value-free digest —
 * never a value from a response.
 */
data class ReverseMetricOutcome(val status: ReverseMetricStatus, val written: Int = 0, val detail: String? = null)

/** Cumulative figures of one metric, kept in the state file for the interface. */
data class ReverseMetricStats(
    val writtenTotal: Long = 0,
    val lastSuccessEpochMs: Long? = null,
    /** `"STATUS"` or `"STATUS: detail"` of the last failed pass; null after a successful one. */
    val lastError: String? = null,
    /** Keys-only digest of the last schema mismatch; null otherwise. */
    val lastDigest: String? = null
)

/**
 * Persisted state of the reverse export: the switches, and per metric its
 * own anchor and journal — a failure of one metric never moves another's.
 * Kept in one JSON file by [FileReverseSyncStateStore], like the forward
 * sync's state.
 */
data class ReverseSyncState(
    /** The master switch; off until the user turns a metric on. */
    val enabled: Boolean = false,
    val metrics: Set<ReverseMetric> = emptySet(),
    /** Per metric: the newest calendar date whose request completed. */
    val anchors: Map<ReverseMetric, LocalDate> = emptyMap(),
    /** Per metric: dates fully handled and older than the two trailing days. */
    val journal: Map<ReverseMetric, Set<LocalDate>> = emptyMap(),
    val stats: Map<ReverseMetric, ReverseMetricStats> = emptyMap(),
    val lastPassEpochMs: Long? = null
) {

    /** Turning a metric on also turns the master switch on — the user clearly wants the export. Turning it off leaves the switch as it is. */
    fun withMetric(metric: ReverseMetric, on: Boolean): ReverseSyncState = when {
        on -> copy(enabled = true, metrics = metrics + metric)
        else -> copy(metrics = metrics - metric)
    }

    fun withEnabled(enabled: Boolean): ReverseSyncState = copy(enabled = enabled)

    /** [dates] join [metric]'s journal, which keeps at most its [JOURNAL_LIMIT] newest dates, each once. */
    fun withJournaled(metric: ReverseMetric, dates: Iterable<LocalDate>): ReverseSyncState {
        val merged = (journal[metric].orEmpty() + dates).sortedDescending().take(JOURNAL_LIMIT).toSet()
        return copy(journal = journal + (metric to merged))
    }

    /** [metric]'s anchor becomes [date], the newest calendar date whose request completed. */
    fun withAnchor(metric: ReverseMetric, date: LocalDate): ReverseSyncState =
        copy(anchors = anchors + (metric to date))

    /** [count] more records of [metric] handed over. */
    fun withWritten(metric: ReverseMetric, count: Int): ReverseSyncState {
        val before = stats[metric] ?: ReverseMetricStats()
        return copy(stats = stats + (metric to before.copy(writtenTotal = before.writtenTotal + count)))
    }

    companion object {
        /** Newest journal dates kept per metric: a full backfill and a year of daily passes. */
        const val JOURNAL_LIMIT = 400
    }
}

/**
 * Load/save seam for [ReverseSync] — faked in unit tests. [update] is the
 * way of the engine's saves and of the settings: a read-modify-write of the
 * whole state, so a writer touches only the fields it owns and leaves the
 * others as it found them.
 */
interface ReverseSyncStateStore {
    fun load(): ReverseSyncState
    fun save(state: ReverseSyncState)

    /** [transform] applied to the stored state and saved back. */
    fun update(transform: (ReverseSyncState) -> ReverseSyncState) {
        save(transform(load()))
    }
}

/**
 * [ReverseSyncStateStore] in `reverse-sync-state.json`. Writes are atomic
 * (temp file + rename) and serialized on an internal lock, like
 * [FileSyncStateStore]; dates serialise as ISO text. A missing or corrupted
 * file — including one written by an older layout — loads the default
 * state: the worst case is a fresh backfill, and the records' client ids
 * keep it from duplicating anything. Never throws.
 */
class FileReverseSyncStateStore(private val file: File) : ReverseSyncStateStore {

    private val lock = Any()

    override fun load(): ReverseSyncState = synchronized(lock) {
        val text = try {
            if (!file.isFile) return ReverseSyncState()
            file.readText()
        } catch (e: IOException) {
            Log.w(TAG, "Failed to read ${file.name}; starting from the default state")
            return ReverseSyncState()
        }
        try {
            fromJson(JSONObject(text))
        } catch (e: JSONException) {
            // The parser's message is left out: on Android it quotes the input.
            Log.w(TAG, "Corrupted state in ${file.name}; starting from the default state")
            ReverseSyncState()
        } catch (e: RuntimeException) {
            // An unparseable date or an unknown metric name: another layout.
            Log.w(TAG, "Unreadable layout in ${file.name}; starting from the default state")
            ReverseSyncState()
        }
    }

    override fun save(state: ReverseSyncState) {
        synchronized(lock) {
            val temp = File(file.parentFile, file.name + ".tmp")
            try {
                temp.writeText(toJson(state).toString())
                if (!temp.renameTo(file)) {
                    // Cross-filesystem rename failed (or the target was locked);
                    // fall back to copy-then-delete so the final file is still
                    // written whole, never appended to.
                    temp.copyTo(file, overwrite = true)
                    if (!temp.delete()) {
                        throw IOException("Could not clean up ${temp.path}")
                    }
                }
            } catch (e: IOException) {
                Log.e(TAG, "Failed to persist the reverse sync state to ${file.name}")
            }
        }
    }

    /**
     * Under the store's lock across the read and the write: the engine's
     * per-date saves and the settings both come through here, and a switch
     * change made between a pass's load and its save must land, not be
     * overwritten with the switches the pass loaded.
     */
    override fun update(transform: (ReverseSyncState) -> ReverseSyncState) {
        synchronized(lock) {
            save(transform(load()))
        }
    }

    // Strict getters on purpose: a value of another type than this layout
    // writes is an older layout, and the whole file reads as the default state.
    private fun fromJson(json: JSONObject): ReverseSyncState {
        val metrics = json.getJSONArray(KEY_METRICS).let { names ->
            (0 until names.length()).mapTo(mutableSetOf()) { ReverseMetric.valueOf(names.getString(it)) }
        }
        return ReverseSyncState(
            enabled = json.getBoolean(KEY_ENABLED),
            metrics = metrics,
            anchors = perMetric(json.getJSONObject(KEY_ANCHORS)) { LocalDate.parse(it as String) },
            journal = perMetric(json.getJSONObject(KEY_JOURNAL)) { value ->
                val dates = value as JSONArray
                (0 until dates.length()).map { LocalDate.parse(dates.getString(it)) }
                    .sortedDescending()
                    .take(ReverseSyncState.JOURNAL_LIMIT)
                    .toSet()
            },
            stats = perMetric(json.getJSONObject(KEY_STATS)) { stats(it as JSONObject) },
            lastPassEpochMs = if (json.isNull(KEY_LAST_PASS)) null else json.getLong(KEY_LAST_PASS)
        )
    }

    private fun stats(json: JSONObject) = ReverseMetricStats(
        writtenTotal = json.getLong(KEY_WRITTEN_TOTAL),
        lastSuccessEpochMs = if (json.isNull(KEY_LAST_SUCCESS)) null else json.getLong(KEY_LAST_SUCCESS),
        lastError = if (json.isNull(KEY_LAST_ERROR)) null else json.getString(KEY_LAST_ERROR),
        lastDigest = if (json.isNull(KEY_LAST_DIGEST)) null else json.getString(KEY_LAST_DIGEST)
    )

    private fun toJson(state: ReverseSyncState): JSONObject = JSONObject().apply {
        put(KEY_ENABLED, state.enabled)
        put(KEY_METRICS, JSONArray(state.metrics.map { it.name }))
        put(KEY_ANCHORS, JSONObject().also { obj -> state.anchors.forEach { (metric, date) -> obj.put(metric.name, date.toString()) } })
        put(
            KEY_JOURNAL,
            JSONObject().also { obj ->
                state.journal.forEach { (metric, dates) -> obj.put(metric.name, JSONArray(dates.map { it.toString() })) }
            }
        )
        put(
            KEY_STATS,
            JSONObject().also { obj ->
                state.stats.forEach { (metric, stats) ->
                    obj.put(
                        metric.name,
                        JSONObject()
                            .put(KEY_WRITTEN_TOTAL, stats.writtenTotal)
                            .put(KEY_LAST_SUCCESS, stats.lastSuccessEpochMs ?: JSONObject.NULL)
                            .put(KEY_LAST_ERROR, stats.lastError ?: JSONObject.NULL)
                            .put(KEY_LAST_DIGEST, stats.lastDigest ?: JSONObject.NULL)
                    )
                }
            }
        )
        put(KEY_LAST_PASS, state.lastPassEpochMs ?: JSONObject.NULL)
    }

    /** The per-metric object [json] holds, each value read through [read]; a metric with a null entry is skipped. */
    private fun <T> perMetric(json: JSONObject, read: (Any?) -> T): Map<ReverseMetric, T> =
        ReverseMetric.entries.filter { json.has(it.name) && !json.isNull(it.name) }
            .associateWith { read(json.get(it.name)) }

    private companion object {
        const val TAG = "FileReverseSyncStateStore"
        const val KEY_ENABLED = "enabled"
        const val KEY_METRICS = "metrics"
        const val KEY_ANCHORS = "anchors"
        const val KEY_JOURNAL = "journal"
        const val KEY_STATS = "stats"
        const val KEY_LAST_PASS = "lastPassEpochMs"
        const val KEY_WRITTEN_TOTAL = "writtenTotal"
        const val KEY_LAST_SUCCESS = "lastSuccessEpochMs"
        const val KEY_LAST_ERROR = "lastError"
        const val KEY_LAST_DIGEST = "lastDigest"
    }
}
