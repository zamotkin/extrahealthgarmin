package com.zamotkin.extrahealthgarmin.health

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager

/**
 * Schedules the presence-triggered BLE blood-pressure pass (epic
 * tefal2garmin-w48, task w48.1): one expedited one-time [BleBpSyncWorker]
 * under the unique name [UNIQUE_WORK_NAME] with
 * [ExistingWorkPolicy.KEEP], in the style of
 * [SyncWorker.enqueueAppOpenSync].
 *
 * WHY expedited: the trigger is "the monitor just advertised, right after
 * a measurement" - a window of seconds, which a plain job's deferrable
 * scheduling would sleep through. WHY KEEP: a burst of presence callbacks
 * (the system may re-notify) must collapse into ONE pass; a second
 * schedule while a pass is pending or running enqueues nothing. WHY no
 * constraints: the read needs no network - the upload inside the pass
 * already fails softly and its readings ride the next periodic pass. WHY
 * the API floor: below API 31 expedited work requires
 * CoroutineWorker.getForegroundInfo() - that is, a notification - and the
 * epic's contract is "no foreground service and no notification of any
 * kind", so below 31 nothing is enqueued at all (those devices keep
 * today's behaviour).
 */
object BleBpSyncScheduler {

    private const val TAG = "BleBpSyncScheduler"

    /** Unique one-time presence work name ("bp-presence-read"). */
    const val UNIQUE_WORK_NAME = "bp-presence-read"

    /**
     * Enqueues one expedited pass; returns without enqueueing anything
     * below API 31 (see the class KDoc). Safe to call from any thread the
     * system binds the companion service on.
     */
    fun enqueue(context: Context) {
        if (apiLevel() < Build.VERSION_CODES.S) return
        Log.i(TAG, "Presence appearance: scheduling the BLE read pass")
        enqueueUniqueWork(context, UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, buildRequest())
    }

    /**
     * The request under test (task w48.1): expedited, degrading to a
     * normal non-expedited job when the expedited quota is exhausted
     * (never dropped), and carrying no constraints.
     */
    internal fun buildRequest(): OneTimeWorkRequest =
        OneTimeWorkRequestBuilder<BleBpSyncWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()

    /**
     * The SDK-level seam - the JVM unit tests swap it (Build.VERSION
     * fields are not settable on the stubbed android.jar).
     */
    internal var apiLevel: () -> Int = { Build.VERSION.SDK_INT }

    /**
     * The WorkManager seam - the JVM unit tests swap it to observe the
     * unique name, policy and request without standing up WorkManager
     * (which needs the work-testing artifact + Robolectric, broken on the
     * current JDK - see app/build.gradle).
     */
    internal var enqueueUniqueWork:
        (Context, String, ExistingWorkPolicy, OneTimeWorkRequest) -> Unit =
        { context, name, policy, request ->
            WorkManager.getInstance(context).enqueueUniqueWork(name, policy, request)
        }
}
