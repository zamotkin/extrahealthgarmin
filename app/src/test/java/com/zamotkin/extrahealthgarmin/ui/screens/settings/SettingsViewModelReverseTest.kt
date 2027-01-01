package com.zamotkin.extrahealthgarmin.ui.screens.settings

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.zamotkin.extrahealthgarmin.R
import com.zamotkin.extrahealthgarmin.data.GarminUploadOrchestrator
import com.zamotkin.extrahealthgarmin.devices.SourceRegistry
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSource
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSourceStore
import com.zamotkin.extrahealthgarmin.health.HcSdkStatus
import com.zamotkin.extrahealthgarmin.health.HcStatusSnapshot
import com.zamotkin.extrahealthgarmin.health.HealthPermissions
import com.zamotkin.extrahealthgarmin.health.HealthSyncFacade
import com.zamotkin.extrahealthgarmin.health.ReverseMetric
import com.zamotkin.extrahealthgarmin.health.ReverseMetricAccess
import com.zamotkin.extrahealthgarmin.health.ReverseMetricStats
import com.zamotkin.extrahealthgarmin.health.ReverseOverview
import com.zamotkin.extrahealthgarmin.health.ReverseSyncResult
import com.zamotkin.extrahealthgarmin.health.ReverseSyncState
import com.zamotkin.extrahealthgarmin.health.SyncResult
import com.zamotkin.extrahealthgarmin.ui.MainUiState
import com.zamotkin.extrahealthgarmin.ui.MainViewModel
import com.zamotkin.extrahealthgarmin.ui.common.ReverseDiagnosticRow
import com.zamotkin.extrahealthgarmin.ui.common.ReverseTexts
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito

/**
 * Pins the reverse export's controls in [SettingsViewModel] (task
 * tefal2garmin-reverse-export-l9k.5), bug-named per the TDD list: a request
 * never wider than the metrics being switched on, a denied metric never
 * left on, the master switch off while nothing can sync, the selection kept
 * across an off, the backfill delegation and the diagnostics rows.
 *
 * The fake export keeps the engine's own rules (`withMetric` turns the
 * master on) and the facade's RS-4 shape: its overview probes the SELECTED
 * metrics only, answering "granted and available" unless a test overrides a
 * metric's access. Same harness as SettingsViewModelTest: no Robolectric,
 * Dispatchers.Main swapped for a StandardTestDispatcher, LiveData read under
 * InstantTaskExecutorRule, a hand fake [HealthSyncFacade].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelReverseTest {

    @get:Rule
    val instantExecutorRule = InstantTaskExecutorRule()

    private val testDispatcher = StandardTestDispatcher()

    // ------------------------------------------------------------------ //
    //  Fakes                                                             //
    // ------------------------------------------------------------------ //

    private class FakeStore : ConnectedSourceStore {
        override fun load(): List<ConnectedSource> = emptyList()
        override fun save(sources: List<ConnectedSource>): Boolean = true
    }

    /** The export's persisted state, changed only through the engine's own rules. */
    private var state = ReverseSyncState()

    /** Per metric, the probe result the overview answers; a missing entry means granted and available. */
    private var access: Map<ReverseMetric, ReverseMetricAccess> = emptyMap()

    /** When set, the overview is read first and delivered that many millis later - a slow, stale read. */
    private var overviewDelayMs: Long? = null

    private var overviewException: Exception? = null

    /** The settings' calls in order: `enabled=true`, `HRV=false`, ... */
    private val calls = mutableListOf<String>()

    /** The shared machine's backfill calls. */
    private val backfills = mutableListOf<Long>()

    private val fakeFacade = object : HealthSyncFacade {
        override suspend fun status() = HcStatusSnapshot(HcSdkStatus.Available, true)

        override suspend fun sync(): SyncResult = SyncResult.Idle

        override suspend fun backfill(window: Duration): SyncResult = SyncResult.Idle

        override suspend fun reverseBackfill(window: Duration): ReverseSyncResult {
            backfills += window.toDays()
            return ReverseSyncResult.INACTIVE
        }

        override fun lastSyncEpochMs(): Long? = null

        override fun permissionsToRequest() = HealthPermissions.REQUIRED_PERMISSIONS
    }

    /**
     * The facade's RS-4 shape: an entry per selected metric (granted and
     * available unless a test overrides it) - plus whatever a test pinned
     * for an unselected metric, which is how the "already permitted" and
     * "unsupported before selection" branches are reached.
     */
    private fun overview(): ReverseOverview = ReverseOverview(
        state,
        access + ReverseMetric.entries.filter { it in state.metrics }.associateWith {
            access[it] ?: ReverseMetricAccess(permissionGranted = true, recordAvailable = true)
        },
    )

    private lateinit var mainViewModel: MainViewModel

    private fun newViewModel(reverseTexts: ReverseTexts = ReverseTexts()): SettingsViewModel = SettingsViewModel(
        mainViewModel = mainViewModel,
        store = FakeStore(),
        registry = SourceRegistry(emptyList()),
        weighInJournalCount = { 0 },
        bpJournalCount = { 0 },
        appVersion = "test",
        lastUpdateCheckEpochMs = { null },
        lastUpdateError = { null },
        reverseOverview = {
            val read = overview()
            overviewDelayMs?.let { delay(it) }
            overviewException?.let { throw it }
            read
        },
        setReverseEnabled = { on ->
            calls += "enabled=$on"
            state = state.withEnabled(on)
        },
        setReverseMetric = { metric, on ->
            calls += "$metric=$on"
            state = state.withMetric(metric, on)
        },
        reverseTexts = reverseTexts,
    )

    private fun othersOf(vararg metrics: ReverseMetric) = ReverseMetric.entries.filter { it !in metrics }.toSet()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        mainViewModel = MainViewModel(
            Mockito.mock(GarminUploadOrchestrator::class.java).also {
                Mockito.`when`(it.hasStoredToken()).thenReturn(true)
            },
            Application(),
            bpRepository,
            fakeFacade,
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /** The Home BP block's repository seam - never touched here, so its DAO is an answering-empty stub. */
    private val bpRepository = com.zamotkin.extrahealthgarmin.omron.data.OmronBpRepository(
        object : com.zamotkin.extrahealthgarmin.omron.data.BloodPressureDao {
            override suspend fun insertIgnoreAll(records: List<com.zamotkin.extrahealthgarmin.omron.data.BloodPressureRecordEntity>) =
                emptyList<Long>()
            override suspend fun unsyncedForUser(userSlot: Int) = emptyList<com.zamotkin.extrahealthgarmin.omron.data.BloodPressureRecordEntity>()
            override suspend fun unsyncedAll() = emptyList<com.zamotkin.extrahealthgarmin.omron.data.BloodPressureRecordEntity>()
            override suspend fun markSynced(timestampEpochSec: Long, userSlot: Int) = Unit
            override suspend fun latest(userSlot: Int, limit: Int) = emptyList<com.zamotkin.extrahealthgarmin.omron.data.BloodPressureRecordEntity>()
            override suspend fun allForUser(userSlot: Int) = emptyList<com.zamotkin.extrahealthgarmin.omron.data.BloodPressureRecordEntity>()
            override suspend fun allForSource(sourceId: String, userSlot: Int?) = emptyList<com.zamotkin.extrahealthgarmin.omron.data.BloodPressureRecordEntity>()
            override suspend fun unsyncedForSource(sourceId: String, userSlot: Int?) = emptyList<com.zamotkin.extrahealthgarmin.omron.data.BloodPressureRecordEntity>()
            override suspend fun allForSources(sourceIds: List<String>) = emptyList<com.zamotkin.extrahealthgarmin.omron.data.BloodPressureRecordEntity>()
            override suspend fun latestOverall(limit: Int) = emptyList<com.zamotkin.extrahealthgarmin.omron.data.BloodPressureRecordEntity>()
            override suspend fun deleteAll() = Unit
            override suspend fun deleteForUser(userSlot: Int) = Unit
        }
    )

    private fun pump() = testDispatcher.scheduler.advanceUntilIdle()

    private fun pumpUntil(timeoutMs: Long = 10_000, predicate: (MainUiState) -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            testDispatcher.scheduler.advanceUntilIdle()
            val state = mainViewModel.uiState.value
            if (state != null && predicate(state)) return
            Thread.sleep(20)
        }
        fail("Timed out; last shared state: ${mainViewModel.uiState.value}")
    }

    private fun reverse(vm: SettingsViewModel) = vm.reverse.value!!

    // ------------------------------------------------------------------ //
    //  The master switch                                                 //
    // ------------------------------------------------------------------ //

    /**
     * Catches a master switch that requests nothing when nothing is
     * selected - the facade probes selected metrics only, so every metric
     * counts as supported until it says otherwise (a literal "probed true"
     * would leave the export unturnable).
     */
    @Test
    fun `master_toggle_with_no_selection_requests_all_supported_metrics`() {
        val vm = newViewModel()
        pump()

        val missing = vm.prepareReverseMasterToggle()
        pump()

        assertEquals(ReverseMetric.ALL_WRITE_PERMISSIONS, missing)
        assertFalse("a pending request applies nothing yet", calls.contains("enabled=true"))
    }

    /** Catches the master switch asking for a metric the user has not selected (requirement R2: never wider). */
    @Test
    fun `master_toggle_with_a_selection_requests_only_selected_metrics`() {
        state = ReverseSyncState(metrics = setOf(ReverseMetric.HRV, ReverseMetric.SPO2))
        access = mapOf(
            ReverseMetric.HRV to ReverseMetricAccess(permissionGranted = false, recordAvailable = true),
            ReverseMetric.SPO2 to ReverseMetricAccess(permissionGranted = false, recordAvailable = true),
        )
        val vm = newViewModel()
        pump()

        assertEquals(
            setOf(ReverseMetric.HRV.writePermission, ReverseMetric.SPO2.writePermission),
            vm.prepareReverseMasterToggle(),
        )
    }

    /** Catches a permission screen for a selection Health Connect already permits - the tap must apply at once. */
    @Test
    fun `all_permitted_master_toggle_applies_without_a_request`() {
        state = ReverseSyncState(enabled = false, metrics = setOf(ReverseMetric.HRV))
        val vm = newViewModel()
        pump()

        assertTrue(vm.prepareReverseMasterToggle().isEmpty())
        pump()

        assertEquals(listOf("enabled=true"), calls)
        assertTrue(reverse(vm).enabled)
        assertTrue(row(vm, ReverseMetric.HRV).selected)
    }

    /** Catches a granted result leaving the metrics it allowed off, or the master switch off after them. */
    @Test
    fun `granted_result_switches_on_granted_metrics_and_the_master`() {
        val vm = newViewModel()
        pump()
        vm.prepareReverseMasterToggle()

        vm.onReversePermissionsResult(setOf(ReverseMetric.HRV.writePermission))
        pump()

        assertTrue(calls.contains("HRV=true"))
        assertTrue("selecting a metric turns the master switch on", state.enabled)
        assertTrue(reverse(vm).enabled)
        assertTrue(row(vm, ReverseMetric.HRV).selected)
        assertEquals("the rest is remembered as denied", othersOf(ReverseMetric.HRV), reverse(vm).denied)
    }

    /** Catches a dismissed permission screen switching anything on, or the export on, with nothing granted. */
    @Test
    fun `dismissed_result_leaves_the_export_off`() {
        val vm = newViewModel()
        pump()
        vm.prepareReverseMasterToggle()

        vm.onReversePermissionsResult(emptySet())
        pump()

        assertTrue("nothing switched on: $calls", calls.none { it.endsWith("=true") })
        assertFalse(state.enabled)
        assertFalse(reverse(vm).enabled)
        assertTrue(reverse(vm).rows.none { it.selected })
        assertEquals(ReverseMetric.entries.toSet(), reverse(vm).denied)
    }

    /** Catches a denied metric riding along with the granted ones (requirement R2: no switch left on without its permission). */
    @Test
    fun `partly_granted_result_switches_on_only_the_granted_ones`() {
        val vm = newViewModel()
        pump()
        vm.prepareReverseMasterToggle()

        vm.onReversePermissionsResult(setOf(ReverseMetric.HRV.writePermission, ReverseMetric.SPO2.writePermission))
        pump()

        assertEquals(setOf("HRV=true", "SPO2=true"), calls.filter { it.endsWith("=true") }.toSet())
        assertEquals(setOf(ReverseMetric.HRV, ReverseMetric.SPO2), state.metrics)
        assertEquals(othersOf(ReverseMetric.HRV, ReverseMetric.SPO2), reverse(vm).denied)
        assertEquals(R.string.reverse_hint_denied, row(vm, ReverseMetric.RESPIRATION).hintRes)
        // Selected and permitted, but no pass has run yet: "not yet".
        assertEquals(R.string.reverse_not_yet, row(vm, ReverseMetric.HRV).hintRes)
    }

    /** Catches two quick taps on the master switch opening two permission screens. */
    @Test
    fun `master_tapped_twice_quickly_opens_one_request`() {
        val vm = newViewModel()
        pump()

        val first = vm.prepareReverseMasterToggle()
        val second = vm.prepareReverseMasterToggle()

        assertEquals(ReverseMetric.ALL_WRITE_PERMISSIONS, first)
        assertTrue("a tap while a request is pending launches nothing", second.isEmpty())
        // The one screen that opened still finishes the request.
        vm.onReversePermissionsResult(setOf(ReverseMetric.VO2_MAX.writePermission))
        pump()
        assertTrue(calls.contains("VO2_MAX=true"))
    }

    /**
     * Catches the export left on - or a metric left selected - when the
     * permission was granted but the re-read shows no selected metric can
     * sync (here: the record type turns out unavailable once probed - an
     * unsupported metric is never requested, so the probe must flip after
     * the answer): the export stays off and the granted ones stay off too.
     */
    @Test
    fun `granted_result_where_nothing_can_sync_leaves_the_export_off`() {
        access = mapOf(ReverseMetric.HRV to ReverseMetricAccess(permissionGranted = false, recordAvailable = true))
        val vm = newViewModel()
        pump()
        vm.prepareReverseMasterToggle()
        // The grant landed, but the device cannot store the record after all.
        access = mapOf(ReverseMetric.HRV to ReverseMetricAccess(permissionGranted = true, recordAvailable = false))

        vm.onReversePermissionsResult(setOf(ReverseMetric.HRV.writePermission))
        pump()

        assertEquals(listOf("HRV=true", "enabled=false", "HRV=false"), calls)
        assertFalse(state.enabled)
        assertTrue(state.metrics.isEmpty())
        assertFalse(reverse(vm).enabled)
    }

    /** Catches the master switch dropping the selection when turned off - it must come back on the next enable. */
    @Test
    fun `master_off_keeps_the_selection`() {
        state = ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.HRV))
        val vm = newViewModel()
        pump()

        vm.onReverseMasterOff()
        pump()

        assertEquals(listOf("enabled=false"), calls)
        assertEquals(setOf(ReverseMetric.HRV), state.metrics)
        assertFalse(reverse(vm).enabled)
        assertTrue(row(vm, ReverseMetric.HRV).selected)
    }

    // ------------------------------------------------------------------ //
    //  One metric                                                        //
    // ------------------------------------------------------------------ //

    /** Catches a permission screen for a metric Health Connect already permits. */
    @Test
    fun `metric_toggle_with_permission_applies_without_a_request`() {
        access = mapOf(ReverseMetric.HRV to ReverseMetricAccess(permissionGranted = true, recordAvailable = true))
        val vm = newViewModel()
        pump()

        assertTrue(vm.prepareReverseMetricToggle(ReverseMetric.HRV).isEmpty())
        pump()

        assertEquals(listOf("HRV=true"), calls)
        assertTrue(state.enabled)
    }

    /** Catches one metric's tap asking for another metric's permission, or the whole set (requirement R2: exactly its own). */
    @Test
    fun `metric_toggle_without_permission_requests_only_its_own`() {
        val vm = newViewModel()
        pump()

        assertEquals(setOf(ReverseMetric.SPO2.writePermission), vm.prepareReverseMetricToggle(ReverseMetric.SPO2))
        pump()
        assertTrue("nothing applied before the answer: $calls", calls.isEmpty())
    }

    /** Catches a metric switched on although its permission was denied, or left without a reason. */
    @Test
    fun `denied_metric_toggle_keeps_it_off_and_shows_the_hint`() {
        val vm = newViewModel()
        pump()
        vm.prepareReverseMetricToggle(ReverseMetric.SPO2)

        vm.onReversePermissionsResult(emptySet())
        pump()

        assertTrue(calls.isEmpty())
        val row = row(vm, ReverseMetric.SPO2)
        assertFalse(row.selected)
        assertEquals(R.string.reverse_hint_denied, row.hintRes)
        assertFalse(state.enabled)
    }

    /** Catches an unsupported metric's tap opening a permission screen or changing the selection. */
    @Test
    fun `unsupported_metric_toggle_changes_nothing`() {
        access = mapOf(ReverseMetric.SKIN_TEMPERATURE to ReverseMetricAccess(permissionGranted = true, recordAvailable = false))
        val vm = newViewModel()
        pump()

        assertTrue(vm.prepareReverseMetricToggle(ReverseMetric.SKIN_TEMPERATURE).isEmpty())
        pump()

        assertTrue(calls.isEmpty())
        assertFalse(state.enabled)
    }

    /** Catches turning a selected metric off needing - or opening - a permission screen. */
    @Test
    fun `selected_metric_toggle_switches_it_off_without_a_request`() {
        state = ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.HRV, ReverseMetric.SPO2))
        val vm = newViewModel()
        pump()

        assertTrue(vm.prepareReverseMetricToggle(ReverseMetric.HRV).isEmpty())
        pump()

        assertEquals(listOf("HRV=false"), calls)
        assertEquals(setOf(ReverseMetric.SPO2), state.metrics)
        assertTrue("turning a metric off leaves the master switch as it is", reverse(vm).enabled)
    }

    // ------------------------------------------------------------------ //
    //  Backfill and diagnostics                                          //
    // ------------------------------------------------------------------ //

    /** Catches the export's backfill running the weigh-in pass instead of the export's own. */
    @Test
    fun `backfill_delegates_to_the_main_view_model`() {
        mainViewModel.refreshHcStatus()
        pumpUntil { it.hcAvailable == true && it.hcPermissionsGranted }
        val vm = newViewModel()

        vm.reverseBackfill(Duration.ofDays(7))
        pump()

        assertEquals(listOf(7L), backfills)
    }

    /** Catches diagnostics rows that do not follow the overview, or lose a metric the user dropped. */
    @Test
    fun `diagnostics_follow_the_overview`() {
        val texts = ReverseTexts(written = { "$it written" }, lastSuccess = { "ok@$it" })
        state = ReverseSyncState(
            enabled = true,
            metrics = setOf(ReverseMetric.HRV),
            stats = mapOf(ReverseMetric.HRV to ReverseMetricStats(writtenTotal = 3, lastSuccessEpochMs = 1_000L)),
        )
        val vm = newViewModel(texts)
        pump()
        assertEquals(listOf(ReverseDiagnosticRow(R.string.reverse_metric_hrv, "3 written · ok@1000", null)), vm.about.value!!.reverseDiagnostics)

        state = state.withMetric(ReverseMetric.HRV, false).withMetric(ReverseMetric.SPO2, true)
        vm.refresh()
        pump()

        assertEquals(listOf(ReverseDiagnosticRow(R.string.reverse_metric_spo2, "0 written", null)), vm.about.value!!.reverseDiagnostics)
    }

    // ------------------------------------------------------------------ //
    //  Reads                                                             //
    // ------------------------------------------------------------------ //

    /**
     * Catches a slow overview read landing over a newer one and bringing
     * back a selection the user already changed (the re-read after a
     * permission result must win over a read that started earlier).
     */
    @Test
    fun `a_stale_overview_read_cannot_overwrite_a_newer_one`() {
        overviewDelayMs = 1_000
        val vm = newViewModel()
        testDispatcher.scheduler.runCurrent() // the first read starts and stalls
        overviewDelayMs = null
        state = ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.HRV))
        vm.refresh()
        testDispatcher.scheduler.runCurrent() // the second read lands the new state
        assertTrue(reverse(vm).enabled)

        pump() // the stalled read delivers the old overview last

        assertTrue("the newer state stays", reverse(vm).enabled)
        assertTrue(row(vm, ReverseMetric.HRV).selected)
    }

    /** Catches a throwing read blanking a block that was right a moment ago. */
    @Test
    fun `a_failing_overview_read_keeps_the_block_as_it_was`() {
        state = ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.HRV))
        val vm = newViewModel()
        pump()
        assertTrue(reverse(vm).enabled)

        overviewException = IllegalStateException("provider vanished")
        vm.refresh()
        pump()

        assertTrue(reverse(vm).enabled)
        assertEquals(listOf(ReverseDiagnosticRow(R.string.reverse_metric_hrv, "0", null)), vm.about.value!!.reverseDiagnostics)
    }

    /** Catches the backfill button ignoring a shared sync pass: the block's running flag follows the shared state both ways. */
    @Test
    fun `the_block_follows_the_shared_sync_state`() {
        mainViewModel.refreshHcStatus()
        pumpUntil { it.hcAvailable == true && it.hcPermissionsGranted }
        state = ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.HRV))
        val vm = newViewModel()
        pump()
        assertFalse(reverse(vm).syncing)

        mainViewModel.syncNow()
        assertTrue("a running pass reaches the block at once", reverse(vm).syncing)
        pump()
        assertFalse("the end of the pass does too", reverse(vm).syncing)
    }

    private fun row(vm: SettingsViewModel, metric: ReverseMetric) = reverse(vm).rows.single { it.metric == metric }
}
