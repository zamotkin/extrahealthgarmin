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
 * tefal2garmin-reverse-export-l9k.5), bug-named per the TDD list: the master
 * switch asking for nothing while nothing is selected, a request never
 * wider than the metrics being switched on, a denied metric never
 * left on, the master switch off while nothing can sync, the selection kept
 * across an off, the backfill delegation and the diagnostics rows.
 *
 * The fake export keeps the engine's own rules (`withMetric` turns the
 * master on) and the facade's shape: its overview probes every metric while
 * the export is on or has a selection and nothing while it is entirely
 * off, answering "granted and available" unless a test pins a metric's
 * access. Same harness as SettingsViewModelTest: no Robolectric,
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

    /** Every read of the overview the shared machine makes - each one refreshes Home's export line. */
    private val homeReads = mutableListOf<String>()

    private val fakeFacade = object : HealthSyncFacade {
        override suspend fun status() = HcStatusSnapshot(HcSdkStatus.Available, true)

        /** When positive, a weigh-in pass hands this many HRV records to the export's state - a pass that writes behind the screen. */
        var writtenByPass = 0

        override suspend fun sync(): SyncResult {
            if (writtenByPass > 0) {
                // What the engine stamps at the end of a successful pass: the count, the pass time, the metric's success.
                val written = state.withWritten(ReverseMetric.HRV, writtenByPass)
                val stampedAt = 1_700_000_000_000L + writtenByPass
                state = written.copy(
                    lastPassEpochMs = stampedAt,
                    stats = written.stats + (ReverseMetric.HRV to written.stats.getValue(ReverseMetric.HRV).copy(lastSuccessEpochMs = stampedAt))
                )
            }
            return SyncResult.Idle
        }

        override suspend fun backfill(window: Duration): SyncResult = SyncResult.Idle

        override suspend fun reverseBackfill(window: Duration): ReverseSyncResult {
            backfills += window.toDays()
            return ReverseSyncResult.INACTIVE
        }

        override suspend fun reverseOverview(): ReverseOverview {
            homeReads += "home"
            return overview()
        }

        override fun lastSyncEpochMs(): Long? = null

        override fun permissionsToRequest() = HealthPermissions.REQUIRED_PERMISSIONS
    }

    /**
     * The facade's shape: an entry for EVERY metric - granted and
     * available unless a test pins another answer - while the export is on
     * or has a selection, and nothing at all while it is entirely off (a
     * fresh install): support and permissions are unknown precisely then,
     * which is why the first master tap asks for nothing and only turns
     * the export on.
     */
    private fun overview(): ReverseOverview {
        val probed = state.enabled || state.metrics.isNotEmpty()
        val defaults = if (probed) {
            ReverseMetric.entries.associateWith { ReverseMetricAccess(permissionGranted = true, recordAvailable = true) }
        } else {
            emptyMap()
        }
        return ReverseOverview(state, defaults + access)
    }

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

    /**
     * The export off with [metrics] selected and their permissions missing -
     * the state a master tap asks for: the metrics were selected earlier,
     * the master switch was turned off since, and the permissions are gone.
     */
    private fun selectedUnpermitted(vararg metrics: ReverseMetric) {
        state = ReverseSyncState(metrics = metrics.toSet())
        access = metrics.associateWith { ReverseMetricAccess(permissionGranted = false, recordAvailable = true) }
    }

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
     * Catches the first tap on the master switch of a fresh install asking
     * for permissions the user never chose. On a fresh install the export is
     * entirely off and nothing is selected; the facade probes nothing, so
     * neither support nor permissions are known - and the tap must ask for
     * nothing: it turns the export on itself, the five rows appear all off,
     * and each metric's own switch then asks for exactly its own write
     * permission (Health Connect cannot be asked more narrowly than by the
     * set handed to its screen, so one permission per request is the only
     * exact request).
     */
    @Test
    fun `master_toggle_with_no_selection_asks_for_nothing_and_shows_the_rows`() {
        val vm = newViewModel()
        pump()
        assertFalse(reverse(vm).enabled)

        assertTrue("nothing to ask for", vm.prepareReverseMasterToggle().isEmpty())
        pump()

        assertEquals(listOf("enabled=true"), calls)
        assertTrue(state.enabled)
        assertTrue(reverse(vm).enabled)
        assertEquals("the five rows appear", ReverseMetric.entries, reverse(vm).rows.map { it.metric })
        assertTrue("all off", reverse(vm).rows.none { it.selected })
        assertTrue("nothing denied", reverse(vm).denied.isEmpty())

        // A metric's own switch asks for exactly its own permission: blood
        // oxygen is the one permission missing here.
        access = mapOf(ReverseMetric.SPO2 to ReverseMetricAccess(permissionGranted = false, recordAvailable = true))
        vm.refresh()
        pump()
        assertEquals(
            setOf(ReverseMetric.SPO2.writePermission),
            vm.prepareReverseMetricToggle(ReverseMetric.SPO2),
        )
        assertTrue("nothing applied before the answer", calls.none { it.endsWith("=true") && it != "enabled=true" })
    }

    /** Catches the master switch asking for a metric the user has not selected, or one the device cannot store (requirement R2: never wider). */
    @Test
    fun `master_toggle_with_a_selection_requests_only_selected_metrics`() {
        state = ReverseSyncState(metrics = setOf(ReverseMetric.HRV, ReverseMetric.SPO2, ReverseMetric.SKIN_TEMPERATURE))
        access = mapOf(
            ReverseMetric.HRV to ReverseMetricAccess(permissionGranted = false, recordAvailable = true),
            ReverseMetric.SPO2 to ReverseMetricAccess(permissionGranted = false, recordAvailable = true),
            ReverseMetric.SKIN_TEMPERATURE to ReverseMetricAccess(permissionGranted = false, recordAvailable = false),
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
        selectedUnpermitted(ReverseMetric.HRV, ReverseMetric.SPO2)
        val vm = newViewModel()
        pump()
        assertEquals(
            "the master asks only for the selected metrics still missing",
            setOf(ReverseMetric.HRV.writePermission, ReverseMetric.SPO2.writePermission),
            vm.prepareReverseMasterToggle(),
        )
        // The answer grants one of the two; the re-read sees it permitted.
        access = mapOf(ReverseMetric.SPO2 to ReverseMetricAccess(permissionGranted = false, recordAvailable = true))

        vm.onReversePermissionsResult(setOf(ReverseMetric.HRV.writePermission))
        pump()

        assertTrue(calls.contains("HRV=true"))
        assertTrue("selecting a metric turns the master switch on", state.enabled)
        assertTrue(reverse(vm).enabled)
        assertTrue(row(vm, ReverseMetric.HRV).selected)
        assertEquals("the other one is remembered as denied", setOf(ReverseMetric.SPO2), reverse(vm).denied)
    }

    /** Catches a dismissed permission screen switching anything on, or the export on, with nothing granted. */
    @Test
    fun `dismissed_result_leaves_the_export_off`() {
        selectedUnpermitted(ReverseMetric.HRV, ReverseMetric.SPO2)
        val vm = newViewModel()
        pump()
        vm.prepareReverseMasterToggle()

        vm.onReversePermissionsResult(emptySet())
        pump()

        assertTrue("nothing switched on: $calls", calls.isEmpty())
        assertFalse(state.enabled)
        assertFalse(reverse(vm).enabled)
        assertEquals("the selection stays as it was", setOf(ReverseMetric.HRV, ReverseMetric.SPO2), state.metrics)
        assertEquals(setOf(ReverseMetric.HRV, ReverseMetric.SPO2), reverse(vm).denied)
    }

    /** Catches a denied metric riding along with the granted ones (requirement R2: no switch left on without its permission). */
    @Test
    fun `partly_granted_result_switches_on_only_the_granted_ones`() {
        selectedUnpermitted(ReverseMetric.HRV, ReverseMetric.SPO2, ReverseMetric.RESPIRATION)
        val vm = newViewModel()
        pump()
        assertEquals(
            setOf(ReverseMetric.HRV.writePermission, ReverseMetric.SPO2.writePermission, ReverseMetric.RESPIRATION.writePermission),
            vm.prepareReverseMasterToggle(),
        )
        // The answer grants two; respiration stays unpermitted in the re-read.
        access = mapOf(ReverseMetric.RESPIRATION to ReverseMetricAccess(permissionGranted = false, recordAvailable = true))

        vm.onReversePermissionsResult(setOf(ReverseMetric.HRV.writePermission, ReverseMetric.SPO2.writePermission))
        pump()

        assertEquals(setOf("HRV=true", "SPO2=true"), calls.filter { it.endsWith("=true") }.toSet())
        assertEquals(setOf(ReverseMetric.RESPIRATION), reverse(vm).denied)
        assertEquals(R.string.reverse_hint_denied, row(vm, ReverseMetric.RESPIRATION).hintRes)
        // Selected and permitted, but no pass has run yet: "not yet".
        assertEquals(R.string.reverse_not_yet, row(vm, ReverseMetric.HRV).hintRes)
        assertTrue(state.enabled)
    }

    /** Catches two quick taps on the master switch opening two permission screens. */
    @Test
    fun `master_tapped_twice_quickly_opens_one_request`() {
        selectedUnpermitted(ReverseMetric.HRV, ReverseMetric.VO2_MAX)
        val vm = newViewModel()
        pump()

        val first = vm.prepareReverseMasterToggle()
        val second = vm.prepareReverseMasterToggle()

        assertEquals(setOf(ReverseMetric.HRV.writePermission, ReverseMetric.VO2_MAX.writePermission), first)
        assertTrue("a tap while a request is pending launches nothing", second.isEmpty())
        // The one screen that opened still finishes the request.
        access = mapOf(ReverseMetric.HRV to ReverseMetricAccess(permissionGranted = false, recordAvailable = true))
        vm.onReversePermissionsResult(setOf(ReverseMetric.VO2_MAX.writePermission))
        pump()
        assertTrue(calls.contains("VO2_MAX=true"))
        assertTrue("the granted metric keeps the export on", state.enabled)
    }

    /**
     * Catches a granted metric whose record type the device cannot store
     * being left selected (Android 13: skin temperature would be switched
     * on and show "Not supported"): it is switched back off, the metrics
     * that can sync stay on, and the master switch follows them.
     */
    @Test
    fun `granted_but_unsupported_metrics_are_switched_back_off`() {
        selectedUnpermitted(ReverseMetric.HRV, ReverseMetric.SKIN_TEMPERATURE)
        val vm = newViewModel()
        pump()
        assertEquals(
            setOf(ReverseMetric.HRV.writePermission, ReverseMetric.SKIN_TEMPERATURE.writePermission),
            vm.prepareReverseMasterToggle(),
        )
        // The answer granted both; the probe after it shows the device
        // cannot store one of them (HRV now reads as permitted).
        access = mapOf(ReverseMetric.SKIN_TEMPERATURE to ReverseMetricAccess(permissionGranted = true, recordAvailable = false))

        vm.onReversePermissionsResult(setOf(ReverseMetric.HRV.writePermission, ReverseMetric.SKIN_TEMPERATURE.writePermission))
        pump()

        assertEquals(listOf("HRV=true", "SKIN_TEMPERATURE=true", "SKIN_TEMPERATURE=false"), calls)
        assertEquals(setOf(ReverseMetric.HRV), state.metrics)
        assertTrue("a metric that can sync keeps the export on", state.enabled)
        assertTrue(reverse(vm).enabled)
        assertEquals("and the dropped one says why", R.string.reverse_hint_unsupported, row(vm, ReverseMetric.SKIN_TEMPERATURE).hintRes)
    }

    /**
     * Catches the export left on - or a metric left selected - when the
     * only granted metric turns out unavailable once probed: the export
     * stays off and the granted one is switched back off too.
     */
    @Test
    fun `granted_result_where_nothing_can_sync_leaves_the_export_off`() {
        selectedUnpermitted(ReverseMetric.HRV)
        val vm = newViewModel()
        pump()
        assertEquals(setOf(ReverseMetric.HRV.writePermission), vm.prepareReverseMasterToggle())
        // The grant landed, but the device cannot store the record after all.
        access = mapOf(ReverseMetric.HRV to ReverseMetricAccess(permissionGranted = true, recordAvailable = false))

        vm.onReversePermissionsResult(setOf(ReverseMetric.HRV.writePermission))
        pump()

        assertEquals(listOf("HRV=true", "HRV=false", "enabled=false"), calls)
        assertFalse(state.enabled)
        assertTrue(state.metrics.isEmpty())
        assertFalse(reverse(vm).enabled)
    }

    /**
     * Catches a metric's permission result turning the master switch back
     * on after the user turned it off meanwhile (selecting a metric turns
     * the master on in the engine): a metric request leaves the master
     * switch as the user left it, and keeps the metric selected.
     */
    @Test
    fun `a_metric_result_after_the_master_was_turned_off_does_not_reenable_it`() {
        state = ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.HRV))
        access = mapOf(ReverseMetric.SPO2 to ReverseMetricAccess(permissionGranted = false, recordAvailable = true))
        val vm = newViewModel()
        pump()
        assertEquals(setOf(ReverseMetric.SPO2.writePermission), vm.prepareReverseMetricToggle(ReverseMetric.SPO2))
        // Meanwhile, in another window, the user turns the master off.
        state = state.withEnabled(false)

        vm.onReversePermissionsResult(setOf(ReverseMetric.SPO2.writePermission))
        pump()

        assertEquals(listOf("SPO2=true", "enabled=false"), calls)
        assertFalse(state.enabled)
        assertEquals("the selection is kept for the next enable", setOf(ReverseMetric.HRV, ReverseMetric.SPO2), state.metrics)
        assertFalse(reverse(vm).enabled)
    }

    /**
     * The twin the guard above must not swallow: the master switch is on
     * when the metric's permission arrives, and it has to stay on. Catches
     * the METRIC guard of `applyReverseResult` being widened to every such
     * grant - turning the export off whenever a metric's permission lands
     * would stop the whole export after the user switched one more metric
     * on.
     */
    @Test
    fun `a_metric_granted_while_the_master_is_on_stays_on_and_turns_that_metric_on`() {
        state = ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.HRV))
        access = mapOf(ReverseMetric.SPO2 to ReverseMetricAccess(permissionGranted = false, recordAvailable = true))
        val vm = newViewModel()
        pump()
        assertEquals(setOf(ReverseMetric.SPO2.writePermission), vm.prepareReverseMetricToggle(ReverseMetric.SPO2))
        access = emptyMap() // the answer granted it: the re-read sees it permitted

        vm.onReversePermissionsResult(setOf(ReverseMetric.SPO2.writePermission))
        pump()

        assertEquals("only the granted metric is switched on - the master switch is not touched", listOf("SPO2=true"), calls)
        assertTrue("the master switch stays on", state.enabled)
        assertTrue(reverse(vm).enabled)
        assertTrue(row(vm, ReverseMetric.SPO2).selected)
        assertEquals(setOf(ReverseMetric.HRV, ReverseMetric.SPO2), state.metrics)
        assertTrue("a granted metric is not remembered as denied", reverse(vm).denied.isEmpty())
    }

    /** Catches a permission result that arrives with no request open - a late answer of a screen the user left - switching anything on or off. */
    @Test
    fun `a_result_without_a_pending_request_changes_nothing`() {
        state = ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.HRV))
        access = mapOf(ReverseMetric.SPO2 to ReverseMetricAccess(permissionGranted = false, recordAvailable = true))
        val vm = newViewModel()
        pump()
        val before = state

        vm.onReversePermissionsResult(setOf(ReverseMetric.HRV.writePermission))
        pump()

        assertTrue("no facade call without a request: $calls", calls.isEmpty())
        assertEquals(before, state)
        assertTrue(reverse(vm).enabled)
        assertEquals(setOf(ReverseMetric.HRV), reverse(vm).rows.filter { it.selected }.map { it.metric }.toSet())
        assertTrue("nothing is remembered as denied", reverse(vm).denied.isEmpty())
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

    /**
     * Catches a switch change that opens no permission screen never reaching
     * Home's export line: the shared machine re-reads its overview only on
     * a status refresh, so every applied change (master off, a permitted
     * metric turned on) must trigger one - otherwise Home keeps the line of
     * the previous switches until the next resume.
     */
    @Test
    fun `a_switch_change_refreshes_the_home_line`() {
        mainViewModel.refreshHcStatus()
        pumpUntil { it.hcAvailable == true && it.hcPermissionsGranted }
        assertEquals("the status refresh itself", listOf("home"), homeReads)
        state = ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.HRV))
        val vm = newViewModel()
        pump()
        assertEquals("the Settings block reads through its own seam", listOf("home"), homeReads)

        vm.onReverseMasterOff()
        pump()
        assertEquals(listOf("home", "home"), homeReads)

        vm.prepareReverseMetricToggle(ReverseMetric.SPO2) // permitted: applied at once, no screen
        pump()
        assertEquals(listOf("home", "home", "home"), homeReads)
    }

    // ------------------------------------------------------------------ //
    //  One metric                                                        //
    // ------------------------------------------------------------------ //

    /** Catches a permission screen for a metric Health Connect already permits (an earlier grant, the metric deselected since). */
    @Test
    fun `metric_toggle_with_permission_applies_without_a_request`() {
        state = ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.HRV))
        val vm = newViewModel()
        pump()

        assertTrue(vm.prepareReverseMetricToggle(ReverseMetric.SPO2).isEmpty())
        pump()

        assertEquals(listOf("SPO2=true"), calls)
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

    /** Catches an unsupported metric's tap opening a permission screen or changing the selection (the probe shows it before it is switched on). */
    @Test
    fun `unsupported_metric_toggle_changes_nothing`() {
        state = ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.HRV))
        access = mapOf(ReverseMetric.SKIN_TEMPERATURE to ReverseMetricAccess(permissionGranted = true, recordAvailable = false))
        val vm = newViewModel()
        pump()
        val before = state

        assertTrue(vm.prepareReverseMetricToggle(ReverseMetric.SKIN_TEMPERATURE).isEmpty())
        pump()

        assertTrue(calls.isEmpty())
        assertEquals(before, state)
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
     * Catches a tap before the first overview has landed opening a
     * permission screen or applying a change: nothing is known about the
     * export yet - neither what the user selected nor what Health Connect
     * permits - so both prepares answer "launch nothing" and call no seam
     * until the read arrives.
     */
    @Test
    fun `a_tap_before_the_first_overview_opens_nothing_and_changes_nothing`() {
        val vm = newViewModel()
        // The first read is queued on the test dispatcher and has not run yet.

        assertTrue("the master switch opens nothing", vm.prepareReverseMasterToggle().isEmpty())
        assertTrue("a metric's switch opens nothing", vm.prepareReverseMetricToggle(ReverseMetric.SPO2).isEmpty())
        pump() // the first read lands, then

        assertTrue("no switch was changed: $calls", calls.isEmpty())
        assertEquals(ReverseSyncState(), state)
        assertFalse(reverse(vm).enabled)
    }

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

    /**
     * Catches the export block keeping the numbers it loaded at screen entry
     * while a pass finishes behind it. Found on the owner's phone: Settings
     * was opened seconds after the first export started, and every row kept
     * saying "not exported yet" although the pass wrote records - the block
     * re-emitted the overview it already held and never re-read it. When the
     * shared sync state leaves its running flag, the block must read the
     * overview again: the written count, the last-export line, the rows'
     * hints and the diagnostics follow.
     */
    @Test
    fun `the_block_reloads_its_numbers_when_a_pass_ends`() {
        mainViewModel.refreshHcStatus()
        pumpUntil { it.hcAvailable == true && it.hcPermissionsGranted }
        state = ReverseSyncState(enabled = true, metrics = setOf(ReverseMetric.HRV))
        val vm = newViewModel(ReverseTexts(timeAgo = { "just now" }))
        pump()
        assertEquals("nothing written at screen entry", 0L, reverse(vm).recordsWritten)
        assertEquals(R.string.reverse_not_yet, row(vm, ReverseMetric.HRV).hintRes)

        fakeFacade.writtenByPass = 5
        mainViewModel.syncNow()
        pumpUntil { !it.hcSyncRunning }
        pump()

        assertEquals("the count written by the pass", 5L, reverse(vm).recordsWritten)
        assertEquals(1_700_000_000_005L, reverse(vm).lastPassEpochMs)
        assertEquals("the row now reports its last success", R.string.reverse_hint_ok, row(vm, ReverseMetric.HRV).hintRes)
        assertEquals("just now", row(vm, ReverseMetric.HRV).hintArg)
        assertEquals("the diagnostics follow the pass", "5", vm.about.value!!.reverseDiagnostics.single().statusText)
    }

    private fun row(vm: SettingsViewModel, metric: ReverseMetric) = reverse(vm).rows.single { it.metric == metric }
}
