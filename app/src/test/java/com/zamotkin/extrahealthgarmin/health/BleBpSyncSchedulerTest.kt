package com.zamotkin.extrahealthgarmin.health

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OutOfQuotaPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import com.zamotkin.extrahealthgarmin.ExtraHealthApplication
import org.junit.Test

/**
 * Pins [BleBpSyncScheduler] (epic tefal2garmin-w48, task w48.1) on the
 * plain JVM: the shape of the enqueued request (expedited, degrading to a
 * normal non-expedited job when the expedited quota is exhausted, and
 * carrying NO constraints - the pass needs no network, its upload step
 * already fails softly), the unique-name contract ("bp-presence-read" with
 * KEEP, so a burst of presence callbacks collapses into one pass), and the
 * API floor (expedited work would need getForegroundInfo() - a notification
 * - below API 31, so nothing is ever enqueued there).
 *
 * Harness notes (returnDefaultValues, no Robolectric): the SDK level and
 * the WorkManager enqueue are the scheduler's two seams; tests swap them
 * (and restore them) instead of standing up WorkManager, which needs the
 * work-testing artifact + Robolectric (broken on the current JDK, see
 * app/build.gradle). The context handed to enqueue is the app's own
 * [ExtraHealthApplication] - the cheapest constructible Context against
 * the stubbed android.jar (class mocks cannot be instrumented on the
 * current JDK either).
 */
class BleBpSyncSchedulerTest {

    /** (name, policy, request) of the one enqueue the seam observed. */
    private var enqueued: Triple<String, ExistingWorkPolicy, OneTimeWorkRequest>? = null

    private var enqueueAttempts = 0

    private lateinit var originalApiLevel: () -> Int
    private lateinit var originalEnqueueUniqueWork:
        (Context, String, ExistingWorkPolicy, OneTimeWorkRequest) -> Unit

    @Before
    fun observeThroughTheSeams() {
        originalApiLevel = BleBpSyncScheduler.apiLevel
        originalEnqueueUniqueWork = BleBpSyncScheduler.enqueueUniqueWork
        BleBpSyncScheduler.apiLevel = { 33 }
        BleBpSyncScheduler.enqueueUniqueWork = { _, name, policy, request ->
            enqueueAttempts++
            enqueued = Triple(name, policy, request)
        }
    }

    @After
    fun restoreTheProductionSeams() {
        BleBpSyncScheduler.apiLevel = originalApiLevel
        BleBpSyncScheduler.enqueueUniqueWork = originalEnqueueUniqueWork
    }

    // ------------------------------------------------------------------ //
    //  The request                                                       //
    // ------------------------------------------------------------------ //

    @Test
    fun `the request is expedited with the run-as-non-expedited out-of-quota policy`() {
        val request = BleBpSyncScheduler.buildRequest()

        assertTrue(request.workSpec.expedited)
        assertEquals(
            OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST,
            request.workSpec.outOfQuotaPolicy
        )
    }

    @Test
    fun `the request carries no constraints`() {
        val request = BleBpSyncScheduler.buildRequest()

        assertEquals(Constraints.NONE, request.workSpec.constraints)
    }

    // ------------------------------------------------------------------ //
    //  The enqueue contract                                              //
    // ------------------------------------------------------------------ //

    @Test
    fun `enqueue uses the presence unique name with keep`() {
        BleBpSyncScheduler.enqueue(ExtraHealthApplication())

        val (name, policy, request) = requireNotNull(enqueued) { "nothing was enqueued" }
        assertEquals(BleBpSyncScheduler.UNIQUE_WORK_NAME, name)
        assertEquals("bp-presence-read", name)
        assertEquals(ExistingWorkPolicy.KEEP, policy)
        assertTrue(request.workSpec.expedited)
    }

    @Test
    fun `nothing is enqueued below api 31`() {
        BleBpSyncScheduler.apiLevel = { 30 }

        BleBpSyncScheduler.enqueue(ExtraHealthApplication())

        assertEquals(0, enqueueAttempts)
    }

    @Test
    fun `three enqueue attempts are all forwarded under the one unique work name`() {
        val context = ExtraHealthApplication()
        BleBpSyncScheduler.enqueue(context)
        BleBpSyncScheduler.enqueue(context)
        BleBpSyncScheduler.enqueue(context)

        // The scheduler forwards every call (three enqueue attempts on the
        // WorkManager seam); it is the unique name + KEEP that collapses
        // them server-side into one running pass.
        assertEquals(3, enqueueAttempts)
        assertEquals(BleBpSyncScheduler.UNIQUE_WORK_NAME, enqueued?.first)
    }
}
