package com.zamotkin.extrahealthgarmin.health

import androidx.work.ListenableWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.mockito.Mockito
import java.io.File
import java.io.IOException
import java.time.Duration

/**
 * Pins the pure SyncResult -> WorkManager-outcome mapping of [SyncWorker]
 * (task 2b) on the plain JVM. The full worker loop (WorkManager scheduling)
 * is not unit-testable without work-testing + Robolectric (broken on the
 * current JDK, see build.gradle) — the decision tables below
 * ([SyncWorker.mapSyncResult], [SyncWorker.runWeighInPhase],
 * [SyncWorker.runUpdatePhase]) and the source pins of [SyncWorker.doWork]'s
 * structure take their place.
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
 * cancellation through; its disabled half - the early return on
 * `UpdateWiring.isEnabled()` - by scanning the source, the same way.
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
     * Pins that the phase itself never throws: a facade whose pass throws, one
     * answering a LOGIN_REQUIRED outcome and one answering INACTIVE all leave
     * [SyncWorker.syncReverseExport] normally, so nothing of the export can
     * reach [SyncWorker.doWork]'s catch ladder (where it would log "sync pass
     * failed", raise a FAILED alert and answer retry()). What this test does
     * NOT pin is the worker's result: no reverse outcome ever reaches
     * [SyncWorker.mapSyncResult] - the weigh-in result alone decides it, and
     * that mapping is pinned by its own tests above.
     */
    @Test
    fun `reverse_phase_failure_does_not_fail_or_retry_the_pass`() = runTest {
        SyncWorker.syncReverseExport(facade { throw IllegalStateException("provider died") })
        SyncWorker.syncReverseExport(
            facade { ReverseSyncResult(mapOf(ReverseMetric.HRV to ReverseMetricOutcome(ReverseMetricStatus.LOGIN_REQUIRED)), 1L) }
        )
        SyncWorker.syncReverseExport(facade { ReverseSyncResult.INACTIVE })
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

    /**
     * Catches bug tefal2garmin-9i9l: a SecurityException from the weigh-in
     * pass dropping the WHOLE worker pass, so the blood-pressure, hydration,
     * BLE, reverse-export and update-check phases after it never ran. The
     * weigh-in read must sit inside its own guard
     * ([SyncWorker.runWeighInPhase]) that ends before the later phases and
     * maps the refusal onto a success, the way `runUpdatePhase` guards the
     * update check. Pinned by scanning the source, like the order pin above;
     * the guard itself is pinned by its own tests.
     */
    @Test
    fun `a_refused_weigh_in_read_keeps_the_later_phases_in_the_pass`() {
        val source = File(requireNotNull(System.getProperty("user.dir")))
            .resolve("src/main/java/com/zamotkin/extrahealthgarmin/health/SyncWorker.kt")
        assertTrue("SyncWorker.kt must be found under the module dir", source.isFile)
        val doWork = source.readText()
            .substringAfter("override suspend fun doWork()")
            .substringBefore("private suspend fun syncBloodPressure")

        fun callLine(call: String): Int {
            val matches = Regex(Regex.escape(call)).findAll(doWork).toList()
            assertTrue("doWork must call $call exactly once, found ${matches.size}: $doWork", matches.size == 1)
            return matches.single().range.first
        }
        val weighIn = callLine("runWeighInPhase(facade, alerts)")
        val bp = callLine("syncBloodPressure(facade, alerts)")
        val hydration = callLine("syncHydration(facade)")
        val ble = callLine("syncBleBloodPressure()")
        val reverse = callLine("syncReverseExport(facade)")
        val update = callLine("checkForUpdate()")

        assertTrue("the weigh-in read sits in its own guard before every later phase: $doWork", bp > weighIn)
        assertTrue(hydration > bp)
        assertTrue(ble > hydration)
        assertTrue(reverse > ble)
        assertTrue(update > reverse)
        assertTrue(
            "a refused weigh-in read must still end the pass with success: $doWork",
            Regex("""\?\:\s*ListenableWorker\.Result\.success\(\)""").containsMatchIn(doWork)
        )
    }

    // ------------------------------------------------------------------ //
    //  Weigh-in phase guard (bug tefal2garmin-9i9l)                       //
    // ------------------------------------------------------------------ //

    /** A facade whose status() answers the granted flag; the pass is handed in per test. */
    private fun facade(permissionsGranted: Boolean): HealthSyncFacade = object : HealthSyncFacade {
        override suspend fun status() = HcStatusSnapshot(HcSdkStatus.Available, permissionsGranted)
        override suspend fun sync(): SyncResult = SyncResult.Idle
        override suspend fun backfill(window: Duration): SyncResult = SyncResult.Idle
        override fun lastSyncEpochMs(): Long? = null
        override fun permissionsToRequest(): Set<String> = emptySet()
    }

    /**
     * Pins the ACCESS_LOST rule of [SyncWorker.runWeighInPhase]: a refused
     * weigh-in read answers `null` (the pass continues, the worker still
     * succeeds), and the alert fires only when the foreground permissions
     * are gone too — foreground still granted means background reads are
     * simply unsupported, not a revocation.
     */
    @Test
    fun `weigh_in_phase_maps_a_refused_read_to_null_and_raises_access_lost_only_when_revoked`() = runTest {
        val revokedAlerts = Mockito.mock(SyncAlertNotifier::class.java)
        assertNull(
            SyncWorker.runWeighInPhase(facade(permissionsGranted = false), revokedAlerts) {
                throw SecurityException("READ_WEIGHT")
            }
        )
        Mockito.verify(revokedAlerts).onPass(PassOutcome.ACCESS_LOST)

        val stillGrantedAlerts = Mockito.mock(SyncAlertNotifier::class.java)
        assertNull(
            SyncWorker.runWeighInPhase(facade(permissionsGranted = true), stillGrantedAlerts) {
                throw SecurityException("READ_HEALTH_DATA_IN_BACKGROUND")
            }
        )
        Mockito.verifyNoInteractions(stillGrantedAlerts)
    }

    /** Catches any failure of the weigh-in pass turning into a silent degradation instead of the retry ladder. */
    @Test
    fun `weigh_in_phase_rethrows_any_other_exception`() = runTest {
        val alerts = Mockito.mock(SyncAlertNotifier::class.java)
        try {
            SyncWorker.runWeighInPhase(facade(permissionsGranted = true), alerts) {
                throw IOException("network gone")
            }
            fail("a non-security failure must propagate to doWork's retry ladder")
        } catch (e: IOException) {
            // expected — retry() and the FAILED alert, later phases not run
        }
        Mockito.verifyNoInteractions(alerts)
    }

    // ------------------------------------------------------------------ //
    //  Update phase (epic "Self-update from GitHub Releases", R7)         //
    // ------------------------------------------------------------------ //

    /**
     * The enabled half is the one a plain JVM test reaches honestly: the
     * phase runs the automatic check it is handed, exactly once. The
     * disabled half reads the debug variant's compile-time
     * `BuildConfig.GITHUB_SELF_UPDATE` (true here), so it cannot be flipped
     * from a unit test: it is pinned as text below, and the
     * `-Pehg.selfUpdate=false` build and its merged manifest pin the rest.
     */
    @Test
    fun `update phase runs the handed check once`() = runTest {
        var checks = 0

        SyncWorker.runUpdatePhase { checks++ }

        assertEquals("the handed check runs once", 1, checks)
    }

    /**
     * Catches the disabled half going missing: a Play build
     * (`-Pehg.selfUpdate=false`) carries no updater - neither permission
     * nor receiver - and the phase must return on `UpdateWiring.isEnabled()`
     * before it reaches [SyncWorker.runUpdatePhase]. Pinned by scanning the
     * source, like the reverse phase's order pin above.
     */
    @Test
    fun `update_phase_returns_before_the_check_while_the_switch_is_off`() {
        val source = File(requireNotNull(System.getProperty("user.dir")))
            .resolve("src/main/java/com/zamotkin/extrahealthgarmin/health/SyncWorker.kt")
        assertTrue("SyncWorker.kt must be found under the module dir", source.isFile)
        val body = source.readText()
            .substringAfter("private suspend fun checkForUpdate()")
            .substringBefore("companion object")

        val guard = body.indexOf("if (!UpdateWiring.isEnabled()) return")
        assertTrue("checkForUpdate must return before the phase while the switch is off: $body", guard >= 0)
        assertTrue("the guard comes before the phase: $body", body.indexOf("runUpdatePhase {") > guard)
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
