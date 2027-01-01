package com.zamotkin.extrahealthgarmin.health

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException

/**
 * The presence-triggered BLE blood-pressure pass (epic tefal2garmin-w48,
 * task w48.1): the body is EXACTLY the periodic [SyncWorker]'s BLE phase
 * ([SyncWorker.syncBleBloodPressure]) - one [BleBpBackgroundSync.create]
 * pass - with no weigh-in, Health Connect or hydration phases and no
 * notifications. Scheduled by [BleBpSyncScheduler] when
 * [com.zamotkin.extrahealthgarmin.devices.presence.MonitorPresenceService]
 * is told that a watched monitor became present.
 *
 * Outcome policy: every terminal outcome is a SUCCESS for WorkManager.
 * The pass itself already maps each source's read onto its own policy (a
 * not-advertising monitor is a quiet skip, a rejected pairing key is
 * terminal and never retried inside a pass, a failed read advances no
 * anchor), so the worker never asks WorkManager to retry - a retry would
 * only hammer a monitor that is asleep or key-rejected. An exception
 * escaping the pass is logged and swallowed exactly like the periodic
 * worker's phase wrapper; only cancellation propagates (the WorkManager
 * contract). Process death mid-pass keeps today's semantics: the stored
 * fullReadFallbackPending flag recovers the window on the next pass.
 */
class BleBpSyncWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): ListenableWorker.Result = runPass {
        BleBpBackgroundSync.create(applicationContext).runPass()
    }

    companion object {
        private const val TAG = "BleBpSyncWorker"

        /**
         * Runs [pass] once and always reports success (task w48.1). The
         * [pass] seam exists so the plain-JVM test can run the REAL
         * [BleBpBackgroundSync] harness through the worker's outcome
         * mapping without constructing a worker against WorkManager
         * (work-testing + Robolectric are broken on the current JDK, see
         * app/build.gradle) - the same split as
         * [SyncWorker.mapSyncResult].
         */
        internal suspend fun runPass(pass: suspend () -> Unit): ListenableWorker.Result {
            try {
                pass()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Presence-triggered BLE blood pressure pass failed", e)
            }
            return ListenableWorker.Result.success()
        }
    }
}
