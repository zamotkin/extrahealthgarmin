package com.zamotkin.extrahealthgarmin.ui

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.zamotkin.extrahealthgarmin.R
import com.zamotkin.extrahealthgarmin.data.GarminUploadOrchestrator
import com.zamotkin.extrahealthgarmin.health.BloodPressureResult
import com.zamotkin.extrahealthgarmin.health.HcSdkStatus
import com.zamotkin.extrahealthgarmin.health.HcStatusSnapshot
import com.zamotkin.extrahealthgarmin.health.HealthPermissions
import com.zamotkin.extrahealthgarmin.health.HealthSyncFacade
import com.zamotkin.extrahealthgarmin.health.HydrationResult
import com.zamotkin.extrahealthgarmin.health.ReverseMetric
import com.zamotkin.extrahealthgarmin.health.ReverseMetricAccess
import com.zamotkin.extrahealthgarmin.health.ReverseMetricOutcome
import com.zamotkin.extrahealthgarmin.health.ReverseMetricStatus
import com.zamotkin.extrahealthgarmin.health.ReverseOverview
import com.zamotkin.extrahealthgarmin.health.ReverseSyncResult
import com.zamotkin.extrahealthgarmin.health.ReverseSyncState
import com.zamotkin.extrahealthgarmin.health.SyncResult
import com.zamotkin.extrahealthgarmin.omron.data.OmronBpRepository
import com.zamotkin.extrahealthgarmin.ui.common.ReverseHomeProblem
import com.zamotkin.extrahealthgarmin.ui.common.ReverseHomeUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito
import java.time.Duration

/**
 * Pins the reverse export's place in the MainViewModel pass (task
 * tefal2garmin-reverse-export-l9k.4), bug-named per the TDD list: the phase
 * order, the login dialog only for a manual tap, a failing export leaving
 * the rest of the pass intact, and the Home line following the overview.
 *
 * Same harness conventions as MainViewModelSyncTest: no Robolectric,
 * Dispatchers.Main swapped for a StandardTestDispatcher, LiveData read under
 * InstantTaskExecutorRule, a hand fake [HealthSyncFacade] that records the
 * phase order, and the orchestrator mock only for hasStoredToken. Every
 * value below is synthetic.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelReverseTest {

    @get:Rule
    val instantExecutorRule = InstantTaskExecutorRule()

    private val testDispatcher = StandardTestDispatcher()

    private lateinit var viewModel: MainViewModel

    /** Facade members in call order — `sync`, `bp`, `hydration`, `reverse`, `overview`. */
    private val calls = mutableListOf<String>()

    /** Whether the provider reports the weigh-in read permissions as granted. */
    private var hcGranted: Boolean = true

    private var reverseResult: ReverseSyncResult = ReverseSyncResult.INACTIVE
    private var reverseException: Exception? = null
    private var overview: ReverseOverview? = null
    private var overviewException: Exception? = null

    private val fakeFacade = object : HealthSyncFacade {
        override suspend fun status() = HcStatusSnapshot(HcSdkStatus.Available, hcGranted)

        override suspend fun sync(): SyncResult {
            calls += "sync"
            return SyncResult.Idle
        }

        override suspend fun backfill(window: Duration): SyncResult {
            calls += "backfill"
            return SyncResult.Idle
        }

        override suspend fun reverseBackfill(window: Duration): ReverseSyncResult {
            calls += "reverse-backfill:${window.toDays()}"
            return ReverseSyncResult.INACTIVE
        }

        override suspend fun syncBloodPressure(): BloodPressureResult {
            calls += "bp"
            return BloodPressureResult.NOT_ENABLED
        }

        override suspend fun syncHydration(): HydrationResult {
            calls += "hydration"
            return HydrationResult.NOT_ENABLED
        }

        override suspend fun syncReverse(): ReverseSyncResult {
            calls += "reverse"
            reverseException?.let { throw it }
            return reverseResult
        }

        override suspend fun reverseOverview(): ReverseOverview? {
            calls += "overview"
            overviewException?.let { throw it }
            return overview
        }

        override fun lastSyncEpochMs(): Long? = null

        override fun permissionsToRequest() = HealthPermissions.REQUIRED_PERMISSIONS
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        viewModel = MainViewModel(
            garminUploader = Mockito.mock(GarminUploadOrchestrator::class.java).also {
                Mockito.`when`(it.hasStoredToken()).thenReturn(true)
            },
            application = Application(),
            bpRepository = OmronBpRepository(FakeBpDao()),
            hcFacade = fakeFacade,
            clock = { 0L }
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /** An in-memory DAO answering nothing — the Home BP block is not under test here. */
    private class FakeBpDao : com.zamotkin.extrahealthgarmin.omron.data.BloodPressureDao {
        override suspend fun latestOverall(limit: Int) = emptyList<com.zamotkin.extrahealthgarmin.omron.data.BloodPressureRecordEntity>()
        override suspend fun insertIgnoreAll(records: List<com.zamotkin.extrahealthgarmin.omron.data.BloodPressureRecordEntity>) = emptyList<Long>()
        override suspend fun unsyncedForUser(userSlot: Int) = emptyList<com.zamotkin.extrahealthgarmin.omron.data.BloodPressureRecordEntity>()
        override suspend fun unsyncedAll() = emptyList<com.zamotkin.extrahealthgarmin.omron.data.BloodPressureRecordEntity>()
        override suspend fun markSynced(timestampEpochSec: Long, userSlot: Int) = Unit
        override suspend fun latest(userSlot: Int, limit: Int) = emptyList<com.zamotkin.extrahealthgarmin.omron.data.BloodPressureRecordEntity>()
        override suspend fun allForUser(userSlot: Int) = emptyList<com.zamotkin.extrahealthgarmin.omron.data.BloodPressureRecordEntity>()
        override suspend fun allForSource(sourceId: String, userSlot: Int?) = emptyList<com.zamotkin.extrahealthgarmin.omron.data.BloodPressureRecordEntity>()
        override suspend fun unsyncedForSource(sourceId: String, userSlot: Int?) = emptyList<com.zamotkin.extrahealthgarmin.omron.data.BloodPressureRecordEntity>()
        override suspend fun allForSources(sourceIds: List<String>) = emptyList<com.zamotkin.extrahealthgarmin.omron.data.BloodPressureRecordEntity>()
        override suspend fun deleteAll() = Unit
        override suspend fun deleteForUser(userSlot: Int) = Unit
    }

    /** Advances the test scheduler until [predicate] holds on the current state. */
    private fun pumpUntil(timeoutMs: Long = 10_000, predicate: (MainUiState) -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            testDispatcher.scheduler.advanceUntilIdle()
            val state = viewModel.uiState.value
            if (state != null && predicate(state)) return
            Thread.sleep(20)
        }
        fail("Timed out waiting for the reverse export state machine; last state: ${viewModel.uiState.value}")
    }

    private fun refreshReady() {
        viewModel.refreshHcStatus()
        pumpUntil { it.hcAvailable == true && it.hcPermissionsGranted && calls.contains("overview") }
    }

    /**
     * The scale-less user's world (bug tefal2garmin-9i9l): Health Connect
     * available, the weigh-in read permissions never granted — only the
     * metrics' write permissions are.
     */
    private fun refreshWithoutWeighInPermissions() {
        hcGranted = false
        viewModel.refreshHcStatus()
        pumpUntil { it.hcAvailable == true && !it.hcPermissionsGranted && calls.contains("overview") }
    }

    /** A pass whose every metric ended with [status]. */
    private fun reverseEndedWith(status: ReverseMetricStatus, vararg metrics: ReverseMetric) = ReverseSyncResult(
        outcomes = metrics.associateWith { ReverseMetricOutcome(status) },
        passEpochMs = 1_000L
    )

    /** An overview of an enabled export whose every metric passes its gates. */
    private fun overviewOf(vararg metrics: ReverseMetric, lastPassEpochMs: Long? = 1_000L, enabled: Boolean = true) = ReverseOverview(
        state = ReverseSyncState(enabled = enabled, metrics = metrics.toSet(), lastPassEpochMs = lastPassEpochMs),
        access = metrics.associateWith { ReverseMetricAccess(permissionGranted = true, recordAvailable = true) }
    )

    // ------------------------------------------------------------------ //
    //  The pass                                                           //
    // ------------------------------------------------------------------ //

    /** Catches the export running before the forward passes, or being dropped from the pass altogether. */
    @Test
    fun `reverse_pass_runs_after_hydration`() {
        refreshReady()
        calls.clear()

        viewModel.syncNow()
        pumpUntil { !it.hcSyncRunning && calls.contains("reverse") }

        assertEquals(listOf("sync", "bp", "hydration", "reverse"), calls.filter { it != "overview" })
        assertNull("a quiet pass leaves the sync error untouched", viewModel.uiState.value!!.hcSyncError)
    }

    /** Catches a manual "Sync now" that loses the Garmin session to the export without telling the user why. */
    @Test
    fun `login_required_in_a_manual_pass_opens_the_dialog`() {
        reverseResult = reverseEndedWith(ReverseMetricStatus.LOGIN_REQUIRED, ReverseMetric.HRV, ReverseMetric.SPO2)
        refreshReady()

        viewModel.syncNow()
        pumpUntil { it.showLoginDialog }

        val state = viewModel.uiState.value!!
        assertTrue("a manual pass opens the login dialog", state.showLoginDialog)
        assertFalse("the session is gone - the connect entry point must reappear", state.garminConnected)
        assertEquals("the weigh-in pass itself was fine", GarminUploadStatus.NOT_NEEDED, state.uploadStatus)
        assertNull("the export's problem is not the weigh-in pass's error", state.hcSyncError)
        assertFalse(state.hcSyncRunning)
    }

    /** Catches an automatic pass popping a login dialog over whatever the user is doing. */
    @Test
    fun `login_required_in_an_automatic_pass_never_opens_the_dialog`() {
        reverseResult = reverseEndedWith(ReverseMetricStatus.LOGIN_REQUIRED, ReverseMetric.HRV)
        refreshReady()
        calls.clear()

        viewModel.onScreenResume()
        pumpUntil { !it.hcSyncRunning && calls.contains("reverse") }

        val state = viewModel.uiState.value!!
        assertFalse("an automatic pass must never pop the login dialog", state.showLoginDialog)
        assertFalse(state.garminConnected)
    }

    /** Catches a throwing export marking the whole pass failed, or touching any other state of the pass. */
    @Test
    fun `reverse_pass_failure_leaves_the_ui_state_intact`() {
        reverseException = IllegalStateException("provider died")
        refreshReady()
        calls.clear()

        viewModel.syncNow()
        pumpUntil { !it.hcSyncRunning && calls.contains("reverse") }
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value!!
        assertNull("the export's failure is not the pass's error", state.hcSyncError)
        assertEquals(GarminUploadStatus.NOT_NEEDED, state.uploadStatus)
        assertFalse(state.hcSyncRunning)
        assertFalse(state.showLoginDialog)
        assertTrue("the pass still connected", state.garminConnected)
        assertTrue("the pass still reached its end", calls.contains("overview"))
    }

    /** Catches the export's backfill running the weigh-in engine in its place, dropping the phases that follow it, or leaving a weigh-in outcome on Home (task ...l9k.5). */
    @Test
    fun `reverse_backfill_runs_the_reverse_backfill_in_place_of_the_weigh_in_pass`() {
        refreshReady()
        calls.clear()

        viewModel.reverseBackfill(Duration.ofDays(7))
        pumpUntil { !it.hcSyncRunning && calls.contains("overview") }

        assertEquals(listOf("reverse-backfill:7", "bp", "hydration", "reverse", "overview"), calls)
        val state = viewModel.uiState.value!!
        assertNull("an export backfill is not a weigh-in upload: Home shows no outcome line for it", state.uploadStatus)
        assertFalse(state.showLoginDialog)
    }

    /**
     * Catches bug tefal2garmin-9i9l: without the weigh-in read permissions
     * the whole pass used to return before any phase, so a user with no
     * scale never got the export by any button.
     */
    @Test
    fun `sync_without_the_weigh_in_permissions_runs_the_optional_phases_only`() {
        refreshWithoutWeighInPermissions()
        calls.clear()

        viewModel.syncNow()
        pumpUntil { !it.hcSyncRunning && calls.contains("reverse") }

        assertEquals(
            "no weigh-in pass, but every phase that needs no weigh-in read",
            listOf("bp", "hydration", "reverse", "overview"),
            calls
        )
        val state = viewModel.uiState.value!!
        assertNull("the skipped weigh-in pass leaves no uploading state and no outcome", state.uploadStatus)
        assertNull("nothing failed either", state.hcSyncError)
        assertFalse(state.hcSyncRunning)
    }

    /** Catches the export's own backfill sharing the same gate (bug tefal2garmin-9i9l). */
    @Test
    fun `reverse_backfill_without_the_weigh_in_permissions_still_runs`() {
        refreshWithoutWeighInPermissions()
        calls.clear()

        viewModel.reverseBackfill(Duration.ofDays(30))
        pumpUntil { !it.hcSyncRunning && calls.contains("overview") }

        assertEquals(
            listOf("reverse-backfill:30", "bp", "hydration", "reverse", "overview"),
            calls
        )
        assertNull(viewModel.uiState.value!!.uploadStatus)
        assertFalse(viewModel.uiState.value!!.showLoginDialog)
    }

    // ------------------------------------------------------------------ //
    //  The Home line                                                      //
    // ------------------------------------------------------------------ //

    /** Catches the line not following the overview, or carrying the metrics in the wrong order. */
    @Test
    fun `home_line_follows_the_overview`() {
        overview = overviewOf(ReverseMetric.SKIN_TEMPERATURE, ReverseMetric.HRV, ReverseMetric.SPO2, lastPassEpochMs = 1_700_000_000_000L)
        refreshReady()

        assertEquals(
            ReverseHomeUi(
                metricLabels = listOf(
                    R.string.reverse_metric_hrv,
                    R.string.reverse_metric_spo2,
                    R.string.reverse_metric_skin_temperature
                ),
                lastPassEpochMs = 1_700_000_000_000L,
                problem = null
            ),
            viewModel.uiState.value!!.reverseHome
        )

        // A pass recomputes it too: the export was switched off meanwhile.
        overview = null
        calls.clear()
        viewModel.syncNow()
        pumpUntil { !it.hcSyncRunning && calls.contains("overview") }
        assertNull("no overview, no line", viewModel.uiState.value!!.reverseHome)
    }

    /** Catches a line on Home for an export the user turned off (requirement R9: the line appears only while the export is on). */
    @Test
    fun `home_line_is_absent_when_the_export_is_off`() {
        overview = overviewOf(ReverseMetric.HRV, enabled = false)
        refreshReady()

        assertNull(viewModel.uiState.value!!.reverseHome)
    }

    /** Catches a failing overview blanking a line that was right a moment ago. */
    @Test
    fun `a_failing_overview_keeps_the_home_line`() {
        overview = overviewOf(ReverseMetric.HRV)
        refreshReady()
        val line = viewModel.uiState.value!!.reverseHome
        assertEquals(listOf(R.string.reverse_metric_hrv), line!!.metricLabels)

        overviewException = IllegalStateException("provider vanished")
        viewModel.refreshHcStatus()
        pumpUntil { calls.count { it == "overview" } >= 2 }

        assertEquals("the previous line stays", line, viewModel.uiState.value!!.reverseHome)
        assertNull("an overview failure is not the status refresh's error", viewModel.uiState.value!!.hcSyncError)
    }

    /** Catches the line's problem flag: a metric that cannot sync is loud, a healthy export is quiet. */
    @Test
    fun `home_line_is_loud_while_no_selected_metric_can_sync`() {
        overview = ReverseOverview(
            state = ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.HRV)),
            access = mapOf(ReverseMetric.HRV to ReverseMetricAccess(permissionGranted = false, recordAvailable = true))
        )
        refreshReady()

        val line = viewModel.uiState.value!!.reverseHome!!
        assertTrue(line.metricLabels.isEmpty())
        assertEquals(ReverseHomeProblem.NONE_CAN_SYNC, line.problem)
    }
}
