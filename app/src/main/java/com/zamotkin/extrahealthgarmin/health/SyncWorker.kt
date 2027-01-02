package com.zamotkin.extrahealthgarmin.health

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.zamotkin.extrahealthgarmin.update.UpdateWiring
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Background Health Connect -> Garmin sync (task 2b). Runs the exact same
 * [SyncEngine] pass as the manual "Sync now" button, but enqueued by
 * WorkManager every ~3 hours while a network connection exists, plus one
 * one-time pass per app open ([enqueueAppOpenSync], epic tefal2garmin-rgu).
 *
 * Two entry points by design (documented split):
 *  - FOREGROUND/manual: MainViewModel calls the engine directly through
 *    [HealthSyncFacade] so the UI gets instant state (running/success/error).
 *  - BACKGROUND: only this worker — WorkManager owns retries, network
 *    constraints and process death. The worker never touches UI state.
 *
 * One doWork run is sequential phases: the weigh-in engine pass, the Health
 * Connect blood-pressure pass, the hydration pass, the unattended BLE source
 * reads ([BleBpBackgroundSync], epic tefal2garmin-rgu), the reverse export
 * pass ([syncReverseExport]) and the automatic app-update check (epic
 * "Self-update from GitHub Releases", [checkForUpdate]) — each guarded so
 * one phase's failure never fails the worker. The BLE phase runs before the
 * reverse export on purpose: a monitor self-advertises for a short window
 * right after a measurement and must not wait behind a first backfill
 * (about 34 Garmin reads with one-second pauses).
 *
 * Outcome mapping ([mapSyncResult]): every terminal outcome is a success for
 * WorkManager — Idle/Uploaded/PartialUploaded are done deals, and
 * LoginRequired simply leaves the Connect Garmin entry point visible the next
 * time the UI opens. Only Retryable asks WorkManager to back off and retry.
 *
 * Background reads: on providers where READ_HEALTH_DATA_IN_BACKGROUND cannot
 * be granted (Android 14 or an old Health Connect apk) the read calls throw
 * SecurityException mid-pass. That is a degradation, not a failure — the
 * refused weigh-in read is dropped ([runWeighInPhase]), the pass's other
 * phases still run and the pass ends with success (bug tefal2garmin-9i9l).
 *
 * Problems the user has to fix (sign-in gone, permissions revoked, records
 * rejected, a day of failures, app pausing) become notifications via
 * [SyncAlertNotifier]; the manual path shows them on screen instead.
 */
class SyncWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): ListenableWorker.Result {
        val facade = HealthSyncWiring.facade(applicationContext)
        val alerts = SyncAlertNotifier(applicationContext)
        return try {
            // Null = Health Connect refused the weigh-in read (see
            // [runWeighInPhase]): the rest of the pass still runs and the
            // worker still succeeds (bug tefal2garmin-9i9l).
            val result = runWeighInPhase(facade, alerts) { facade.sync() }
            if (result != null) {
                alerts.onPass(
                    SyncAlerts.outcomeOf(result),
                    (result as? SyncResult.PartialUploaded)?.failureMessages?.size ?: 0
                )
            }
            syncBloodPressure(facade, alerts)
            syncHydration(facade)
            syncBleBloodPressure()
            syncReverseExport(facade)
            checkForUpdate()
            result?.let { mapSyncResult(it) } ?: ListenableWorker.Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Health Connect sync pass failed; retrying via backoff", e)
            alerts.onPass(PassOutcome.FAILED)
            ListenableWorker.Result.retry()
        }
    }

    /** Best effort: a blood pressure problem never fails the weigh-in pass. */
    private suspend fun syncBloodPressure(facade: HealthSyncFacade, alerts: SyncAlertNotifier) {
        try {
            val result = facade.syncBloodPressure()
            if (result.dropped > 0) alerts.onBloodPressureDropped(result.dropped)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Blood pressure pass failed", e)
        }
    }

    /** Best effort, like blood pressure; unsent entries stay queued for the next pass. */
    private suspend fun syncHydration(facade: HealthSyncFacade) {
        try {
            val result = facade.syncHydration()
            // Counts only - the pass's result object is never printed (epic tefal2garmin-gar R1).
            Log.d(TAG, "Hydration pass: ${result.sent} sent, ${result.queued} queued")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Hydration pass failed", e)
        }
    }

    /**
     * Best effort, like the phases above: the unattended BLE source reads
     * (epic tefal2garmin-rgu, [BleBpBackgroundSync]) never make the worker
     * fail or retry - a monitor that is asleep, gone or key-rejected simply
     * waits for the next pass.
     */
    private suspend fun syncBleBloodPressure() {
        try {
            BleBpBackgroundSync.create(applicationContext).runPass()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "BLE blood pressure pass failed", e)
        }
    }

    /**
     * Best effort, like the phases above: the automatic app-update check
     * (epic "Self-update from GitHub Releases", R5) - throttled and silent
     * inside the controller, which installs by itself only from the
     * background and announces otherwise. Skipped entirely when the
     * distribution switch is off (R8): a Play build never reaches the
     * updater. Goes to the controller directly, not through
     * [com.zamotkin.extrahealthgarmin.update.AppUpdates]: the automatic
     * check is the background pass's trigger, not the interface's.
     */
    private suspend fun checkForUpdate() {
        if (!UpdateWiring.isEnabled()) return
        runUpdatePhase { UpdateWiring.controller(applicationContext).checkAutomatically() }
    }

    companion object {
        private const val TAG = "SyncWorker"

        /** Unique periodic work name ("hc-sync"). */
        const val UNIQUE_WORK_NAME = "hc-sync"

        /** Unique one-time app-open work name ("hc-sync-app-open"). */
        const val UNIQUE_APP_OPEN_WORK_NAME = "hc-sync-app-open"

        /**
         * One best-effort update phase over [check]: a failure is a warning
         * and never influences the worker's result (R7), a cancellation
         * propagates (ADR-09). Separate from [doWork] so the ladder is
         * JVM-unit-testable, like [mapSyncResult].
         */
        suspend fun runUpdatePhase(check: suspend () -> Unit) {
            try {
                check()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "App update check phase failed", e)
            }
        }

        /**
         * Enqueues the ~3h periodic sync (network-constrained, exponential
         * backoff). KEEP: an already-scheduled request is never re-created,
         * so calling this from every MainActivity.onCreate is idempotent.
         */
        fun enqueuePeriodicSync(context: Context) {
            val request = PeriodicWorkRequestBuilder<SyncWorker>(3, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        /**
         * Enqueues a one-time sync pass on app open (epic tefal2garmin-rgu).
         * WHY: the Omron monitor self-advertises for a short window right
         * after each measurement, so a pass that runs WHEN THE USER OPENS
         * THE APP catches that window without any button — outside it the
         * built-in discovery scan quietly no-ops. The pass is fully
         * idempotent (changes tokens, upload journals, insert-ignore Room
         * rows), so an extra run is always free. Same constraints and
         * backoff as the periodic pass; not expedited. KEEP: while a pass
         * with this name is pending or running, rapid re-opens enqueue
         * nothing — they never stack passes.
         */
        fun enqueueAppOpenSync(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_APP_OPEN_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request
            )
        }

        /**
         * Pure [SyncResult] to WorkManager-outcome mapping, kept separate from
         * [doWork] so it is JVM-unit-testable without the work-testing
         * artifact.
         */
        fun mapSyncResult(result: SyncResult): ListenableWorker.Result = when (result) {
            SyncResult.Retryable -> ListenableWorker.Result.retry()
            SyncResult.Idle -> ListenableWorker.Result.success()
            is SyncResult.Uploaded -> ListenableWorker.Result.success()
            is SyncResult.PartialUploaded -> ListenableWorker.Result.success()
            SyncResult.LoginRequired -> ListenableWorker.Result.success()
        }

        /**
         * One best-effort guard around the weigh-in pass, like
         * [runUpdatePhase] around the update check: a SecurityException (the
         * weigh-in read permissions refused — never granted, revoked
         * mid-run, or background reads unsupported on this provider) is a
         * degradation, not a failure — the same log line and ACCESS_LOST
         * rule as always, `null` answered so the pass's later phases still
         * run and the worker still ends with success (bug tefal2garmin-9i9l:
         * the export and the update check no longer wait behind the weigh-in
         * permissions). Any other exception propagates to [doWork]'s retry
         * ladder. In the companion, like [mapSyncResult], so the guard is
         * JVM-unit-testable without the work-testing artifact.
         */
        internal suspend fun runWeighInPhase(
            facade: HealthSyncFacade,
            alerts: SyncAlertNotifier,
            sync: suspend () -> SyncResult
        ): SyncResult? = try {
            sync()
        } catch (e: SecurityException) {
            // The read permission was refused (never granted, revoked
            // mid-run, or background reads unsupported): degrade quietly,
            // never crash the process.
            Log.w(TAG, "Health Connect refused the weigh-in read; running the rest of the pass", e)
            // Foreground reads still granted = background reads unsupported, not a revocation.
            val revoked = runCatching { !facade.status().permissionsGranted }.getOrDefault(false)
            if (revoked) alerts.onPass(PassOutcome.ACCESS_LOST)
            null
        }

        /**
         * Best effort, like the phases of [doWork]: the reverse export pass
         * (Garmin Connect -> Health Connect, task
         * tefal2garmin-reverse-export-l9k.4) never makes the worker fail or
         * retry — the weigh-in result alone decides that — and its outcome
         * reaches only the log, as a summary of status names and counts
         * (requirement R11). A missing Garmin session is reported by the
         * export's own Home line, never by a dialog from here. In the
         * companion, like [mapSyncResult], so the guard is JVM-unit-testable
         * without the work-testing artifact.
         */
        internal suspend fun syncReverseExport(facade: HealthSyncFacade) {
            try {
                Log.d(TAG, "Reverse export pass: ${facade.syncReverse().summary()}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Reverse export pass failed", e)
            }
        }
    }
}
