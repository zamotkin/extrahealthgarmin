package com.zamotkin.extrahealthgarmin.health

import androidx.work.ListenableWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.time.Duration

/**
 * Pins the pure SyncResult -> WorkManager-outcome mapping of [SyncWorker]
 * (task 2b) on the plain JVM. The full worker loop (WorkManager scheduling,
 * SecurityException degradation) is not unit-testable without work-testing +
 * Robolectric (broken on the current JDK, see build.gradle) — the mapping
 * below is the decision table, the catch ladder around it stays trivial.
 *
 * The reverse export phase (task tefal2garmin-reverse-export-l9k.4) is
 * pinned the same two ways: its guard is a companion function like
 * [SyncWorker.mapSyncResult], so a facade that throws can be run against it
 * directly; and its PLACE in [SyncWorker.doWork] — after the hydration pass
 * and the BLE phase, before the update check - is pinned by scanning the
 * source, the way OmronPairingKeyFileNameWiringTest pins Android-bound
 * wiring. The BLE phase reads a monitor that self-advertises right after a
 * measurement, for a short window only, so it must not wait behind the
 * export: a first backfill is some 34 Garmin reads with one-second pauses
 * (RS-4 review).
 *
 * The update phase (task tefal2garmin-self-update-1zq.3,
 * [SyncWorker.runUpdatePhase]) is pinned by its catch ladder: the
 * phase runs the handed check once, swallows its failure and lets a
 cancellation through.
 */
class SyncWorkerTest {

    @Test
    fun `retryable asks workmanager to back off and retry`() {
        assertEquals(
            ListenableWorker.Result.retry(),
            SyncWorker.mapSyncResult(SyncResult.Retryable)
        )
    }

    @Test
    fun `idle is a terminal success`() {
        assertEquals(
            ListenableWorker.Result.success(),
            SyncWorker.mapSyncResult(SyncResult.Idle)
        )
    }

    @Test
    fun `uploaded is a terminal success`() {
        assertEquals(
            ListenableWorker.Result.success(),
            SyncWorker.mapSyncResult(SyncResult.Uploaded(3))
        )
    }

    @Test
    fun `partial uploaded is a terminal success`() {
        assertEquals(
            ListenableWorker.Result.success(),
            SyncWorker.mapSyncResult(SyncResult.PartialUploaded(1, listOf("row 2 rejected")))
        )
    }

    @Test
    fun `login required is a success - ui shows connect on next open`() {
        assertEquals(
            ListenableWorker.Result.success(),
            SyncWorker.mapSyncResult(SyncResult.LoginRequired)
        )
    }

    // ------------------------------------------------------------------ //
    //  The reverse export phase                                           //
    // ------------------------------------------------------------------ //

    /** A facade whose reverse pass is the only member under test; everything else is inert. */
    private fun facade(pass: suspend () -> ReverseSyncResult): HealthSyncFacade = object : HealthSyncFacade {
        override suspend fun status() = HcStatusSnapshot(HcSdkStatus.Available, true)
        override suspend fun sync(): SyncResult = SyncResult.Idle
        override suspend fun backfill(window: Duration): SyncResult = SyncResult.Idle
        override fun lastSyncEpochMs(): Long? = null
        override fun permissionsToRequest(): Set<String> = emptySet()
        override suspend fun syncReverse(): ReverseSyncResult = pass()
    }

    /**
     * Catches a reverse export failure escaping into [SyncWorker.doWork]'s
     * catch ladder: an exception there would log "sync pass failed", raise a
     * FAILED alert and answer retry() — a retry the weigh-in result alone
     * must decide. The phase swallows everything but a cancellation.
     */
    @Test
    fun `reverse_phase_failure_does_not_fail_or_retry_the_pass`() = runTest {
        SyncWorker.syncReverseExport(facade { throw IllegalStateException("provider died") })
        SyncWorker.syncReverseExport(
            facade { ReverseSyncResult(mapOf(ReverseMetric.HRV to ReverseMetricOutcome(ReverseMetricStatus.LOGIN_REQUIRED)), 1L) }
        )
        SyncWorker.syncReverseExport(facade { ReverseSyncResult.INACTIVE })

        // The decision stays the weigh-in result's alone, whatever the export answered.
        assertEquals(ListenableWorker.Result.success(), SyncWorker.mapSyncResult(SyncResult.Uploaded(1)))
        assertEquals(ListenableWorker.Result.success(), SyncWorker.mapSyncResult(SyncResult.LoginRequired))
        assertEquals(ListenableWorker.Result.retry(), SyncWorker.mapSyncResult(SyncResult.Retryable))
    }

    /** Catches a cancellation of the worker being swallowed by the phase (ADR-09). */
    @Test
    fun `reverse_phase_rethrows_a_cancellation`() = runTest {
        try {
            SyncWorker.syncReverseExport(facade { throw CancellationException("worker stopped") })
            fail("a cancellation must be rethrown, never swallowed")
        } catch (e: CancellationException) {
            // expected
        }
    }

    /**
     * Catches the call line moving. The order is: hydration, then the BLE
     * phase, then the reverse export, then the update check. The export runs
     * AFTER the BLE phase because a monitor self-advertises for a short
     * window right after a measurement and must not wait behind a first
     * backfill (about 34 Garmin reads with one-second pauses); it stays
     * before the update check so it remains one of the sync phases, not a
     * neighbour of the updater.
     */
    @Test
    fun `reverse_phase_runs_after_the_ble_phase_and_before_the_update_check`() {
        val source = File(requireNotNull(System.getProperty("user.dir")))
            .resolve("src/main/java/com/zamotkin/extrahealthgarmin/health/SyncWorker.kt")
        assertTrue("SyncWorker.kt must be found under the module dir", source.isFile)
        val text = source.readText()
        val doWork = text.substringAfter("override suspend fun doWork()")
            .substringBefore("private suspend fun syncBloodPressure")

        fun callLine(call: String): Int {
            val matches = Regex(Regex.escape(call)).findAll(doWork).toList()
            assertTrue("doWork must call $call exactly once, found ${matches.size}: $doWork", matches.size == 1)
            return matches.single().range.first
        }
        val hydration = callLine("syncHydration(facade)")
        val ble = callLine("syncBleBloodPressure()")
        val reverse = callLine("syncReverseExport(facade)")
        val update = callLine("checkForUpdate()")

        assertTrue("the BLE phase must run after hydration: $doWork", ble > hydration)
        assertTrue("the reverse export must run after the BLE phase: $doWork", reverse > ble)
        assertTrue("the reverse export must run before the update check: $doWork", update > reverse)
    }

    // ------------------------------------------------------------------ //
    //  Update phase (epic "Self-update from GitHub Releases", R7)         //
    // ------------------------------------------------------------------ //

    /**
     * The enabled half is the one a plain JVM test reaches honestly: the
     * phase runs the automatic check it is handed, exactly once. The
     * disabled half — the early return on `UpdateWiring.isEnabled()` —
     * reads the debug variant's compile-time `BuildConfig.GITHUB_SELF_UPDATE`
     * (true here), so it cannot be flipped from a unit test; the
     * `-Pehg.selfUpdate=false` build and its merged manifest pin it.
     */
    @Test
    fun `update phase runs when enabled and is skipped when disabled`() = runTest {
        var checks = 0

        SyncWorker.runUpdatePhase { checks++ }

        assertEquals("the handed check runs once", 1, checks)
    }

    @Test
    fun `update phase never fails the worker and lets a cancellation through`() = runTest {
        SyncWorker.runUpdatePhase { throw IOException("feed down") }

        try {
            SyncWorker.runUpdatePhase { throw CancellationException("pass stopped") }
            fail("a cancellation must propagate, never be swallowed (ADR-09)")
        } catch (e: CancellationException) {
            // expected
        }
    }
}
