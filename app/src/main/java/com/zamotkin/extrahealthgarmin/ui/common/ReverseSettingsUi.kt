package com.zamotkin.extrahealthgarmin.ui.common

import com.zamotkin.extrahealthgarmin.R
import com.zamotkin.extrahealthgarmin.health.ReverseMetric
import com.zamotkin.extrahealthgarmin.health.ReverseOverview

/**
 * One metric's switch row of the reverse export's Settings block (task
 * tefal2garmin-reverse-export-l9k.5). [selected] is membership in the
 * state's metrics; [supported] says whether the switch is enabled - the
 * facade probes nothing while the export is entirely off, so an unprobed
 * metric counts as supported until the facade says otherwise ([supported]
 * below). [hintRes] is the one-line reason under the label, with its
 * pre-resolved [hintArg] when the format carries one.
 */
data class ReverseMetricRowUi(
    val metric: ReverseMetric,
    val selected: Boolean,
    val supported: Boolean,
    val hintRes: Int?,
    val hintArg: String? = null
)

/**
 * The "From Garmin to Health Connect" block as the screen draws it. A
 * block without an overview (nothing read yet, no Health Connect) is off
 * with no rows: the master switch is drawn, nothing else can crash.
 * [denied] are the metrics whose permission the user denied in this
 * session - their rows say so until a later tap is granted.
 */
data class ReverseBlockUi(
    val enabled: Boolean,
    val rows: List<ReverseMetricRowUi>,
    val lastPassEpochMs: Long?,
    val recordsWritten: Long,
    val syncing: Boolean,
    /** Metrics whose permission the user denied in this session. */
    val denied: Set<ReverseMetric>
) {
    companion object {
        /** The block before anything is known: what [reverseBlockUi] maps `null` onto. */
        val OFF = ReverseBlockUi(
            enabled = false, rows = emptyList(), lastPassEpochMs = null,
            recordsWritten = 0L, syncing = false, denied = emptySet(),
        )
    }
}

/**
 * Whether the backfill button has work: at least one row is selected,
 * supported and permitted - its hint is neither "needs permission" nor
 * "denied". Derived from the rows' hints (the rules below), so the button
 * and the hints can never disagree.
 */
val ReverseBlockUi.anyCanSync: Boolean
    get() = rows.any {
        it.selected && it.supported &&
            it.hintRes != R.string.reverse_hint_needs_permission && it.hintRes != R.string.reverse_hint_denied
    }

/**
 * Whether the block's backfill button is enabled: at least one selected
 * metric can sync ([anyCanSync]) and no pass runs. The export's backfill
 * reads nothing from Health Connect's weigh-ins, so it waits for no
 * weigh-in read permission (bug tefal2garmin-9i9l). Pure — the
 * composable's gate, unit-testable like the mapping above.
 */
fun ReverseBlockUi.backfillEnabled(): Boolean = anyCanSync && !syncing

/**
 * One metric's line in About -> Diagnostics: the label, a status made of
 * the records written and the last success time and the last error (an
 * engine code, shown verbatim like the updater's error row), and the
 * keys-only digest of a schema change when one is stored. The status text
 * is composed here because the rows are built in the ViewModel.
 */
data class ReverseDiagnosticRow(val labelRes: Int, val statusText: String, val digest: String?)

/**
 * The string resolvers the pure mappers need for text they compose: the
 * ViewModel holds no Context, so the factory wires the localized ones and
 * the defaults emit numbers only (never an English word to the screen).
 * [timeAgo] formats a stamp relative to now for the "up to date" hint;
 * [written] the count written for the Diagnostics rows; [lastSuccess] an
 * absolute date-time for the same rows, like their neighbouring anchors.
 */
data class ReverseTexts(
    val timeAgo: (Long?) -> String? = { null },
    val written: (Long) -> String = { it.toString() },
    val lastSuccess: (Long?) -> String? = { null },
)

/**
 * Maps the facade's [overview] onto the Settings block, or an off block
 * without one. The rows follow [ReverseMetric] order, five of them; the
 * label resources are [reverseMetricLabel]'s. A metric is [supported]
 * unless the facade probed its record type and found it unavailable: the
 * facade probes nothing while the export is entirely off
 * (HealthSyncFacade.reverseOverviewOf), so a missing entry means "not
 * probed", never "unsupported" - otherwise no metric could be turned on.
 *
 * The hint is the first rule that applies: unsupported; a metric without
 * its permission, selected or not (denied this session, or needing it) -
 * the master switch reveals the rows with every metric off, so an
 * unselected row says what its own switch will ask for; a selected metric
 * whose last pass failed; a selected metric that is up to date (with its
 * last success time, or "not yet"); none.
 *
 * [timeAgo] is resolved by the caller (the ViewModel's [ReverseTexts]);
 * [syncing] rides through for the backfill button. Pure.
 */
fun reverseBlockUi(
    overview: ReverseOverview?,
    denied: Set<ReverseMetric>,
    syncing: Boolean,
    timeAgo: (Long?) -> String?,
): ReverseBlockUi {
    if (overview == null) return ReverseBlockUi.OFF.copy(syncing = syncing, denied = denied)
    val state = overview.state
    return ReverseBlockUi(
        enabled = state.enabled,
        rows = ReverseMetric.entries.map { metric ->
            val selected = metric in state.metrics
            val supported = overview.access[metric]?.recordAvailable != false
            val (hintRes, hintArg) = reverseHint(metric, selected, supported, overview, denied, timeAgo)
            ReverseMetricRowUi(metric, selected, supported, hintRes, hintArg)
        },
        lastPassEpochMs = state.lastPassEpochMs,
        recordsWritten = ReverseMetric.entries.sumOf { state.stats[it]?.writtenTotal ?: 0L },
        syncing = syncing,
        denied = denied,
    )
}

/** The one-line reason under a metric's label: the first rule that applies, as a resource and its pre-resolved argument. */
private fun reverseHint(
    metric: ReverseMetric,
    selected: Boolean,
    supported: Boolean,
    overview: ReverseOverview,
    denied: Set<ReverseMetric>,
    timeAgo: (Long?) -> String?,
): Pair<Int?, String?> {
    if (!supported) return R.string.reverse_hint_unsupported to null
    val stats = overview.state.stats[metric]
    if (overview.access[metric]?.permissionGranted != true) {
        // Selected or not: the master switch reveals the rows with every
        // metric off, and each unselected row says what its own switch will
        // ask for. A denial this session outranks "needs permission".
        return (if (metric in denied) R.string.reverse_hint_denied else R.string.reverse_hint_needs_permission) to null
    }
    if (selected && stats?.lastError != null) return R.string.reverse_hint_failed to null
    if (selected) {
        // "Up to date · %1$s" needs its argument: without a resolvable time
        // (never ran, or the resolver drew a blank) the argument-free
        // "not yet" resource is the safe line.
        val ago = stats?.lastSuccessEpochMs?.let(timeAgo) ?: return R.string.reverse_not_yet to null
        return R.string.reverse_hint_ok to ago
    }
    return null to null
}

/**
 * One Diagnostics row per selected metric, in [ReverseMetric] order,
 * from the [overview]'s stats; none without an overview. The status is
 * the count written, then the last success time, then the last error -
 * each part only when it exists - joined with the app's " · ". [texts]
 * resolves the parts (the ViewModel's [ReverseTexts]); the defaults emit
 * numbers only. The error and the digest are the engine's own words and
 * ride verbatim. Pure.
 */
fun reverseDiagnosticRows(overview: ReverseOverview?, texts: ReverseTexts = ReverseTexts()): List<ReverseDiagnosticRow> {
    val state = overview?.state ?: return emptyList()
    return ReverseMetric.entries.filter { it in state.metrics }.map { metric ->
        val stats = state.stats[metric]
        val status = listOfNotNull(
            texts.written(stats?.writtenTotal ?: 0L),
            stats?.lastSuccessEpochMs?.let(texts.lastSuccess),
            stats?.lastError,
        ).joinToString(" · ")
        ReverseDiagnosticRow(reverseMetricLabel(metric), status, stats?.lastDigest)
    }
}
