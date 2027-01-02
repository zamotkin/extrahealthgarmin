package com.zamotkin.extrahealthgarmin.ui

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.zamotkin.extrahealthgarmin.data.GarminUploadOrchestrator
import com.zamotkin.extrahealthgarmin.health.HcSdkStatus
import com.zamotkin.extrahealthgarmin.health.HcStatusSnapshot
import com.zamotkin.extrahealthgarmin.health.HealthPermissions
import com.zamotkin.extrahealthgarmin.health.HealthSyncFacade
import com.zamotkin.extrahealthgarmin.health.SyncResult
import com.zamotkin.extrahealthgarmin.health.WeighInMeasurement
import com.zamotkin.extrahealthgarmin.omron.BloodPressureReading
import com.zamotkin.extrahealthgarmin.omron.data.BloodPressureDao
import com.zamotkin.extrahealthgarmin.omron.data.BloodPressureRecordEntity
import com.zamotkin.extrahealthgarmin.omron.data.OmronBpRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito
import java.time.Duration
import java.time.Instant

/**
 * Pins the MainViewModel Health Connect state machine (task 2b): the
 * sdkStatus/granted snapshot mapping, the syncNow result mapping (lastSync
 * and pending updates, Retryable never advancing lastSync, LoginRequired
 * surfacing the connect entry point — dialog only for manual taps) and the
 * 5-minute onResume throttle under a fake clock.
 *
 * Same harness conventions as MainViewModelUploadTest: no Robolectric,
 * Dispatchers.Main swapped for a StandardTestDispatcher, LiveData read under
 * InstantTaskExecutorRule, and the [HealthSyncFacade] is a hand fake (it is
 * already an interface — no Mockito answer dance needed for it; the
 * orchestrator mock only supplies hasStoredToken).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelSyncTest {

    @get:Rule
    val instantExecutorRule = InstantTaskExecutorRule()

    private val testDispatcher = StandardTestDispatcher()

    private lateinit var viewModel: MainViewModel

    // Fake facade state
    private var hcSdkStatus: HcSdkStatus = HcSdkStatus.Available
    private var hcGranted: Boolean = true
    private var hcBloodPressureGranted: Boolean = false
    private var hcHydrationGranted: Boolean = false
    private var hcSyncResult: SyncResult = SyncResult.Idle
    private var hcLastSyncBeforeAnySync: Long? = null
    private var hcLastSyncAfterSync: Long? = null
    private var syncCalls = 0

    /** The optional phases after the weigh-in pass (bug tefal2garmin-9i9l). */
    private var bpSyncCalls = 0
    private var hydrationSyncCalls = 0
    private var reverseSyncCalls = 0

    /** Newest weigh-in the fake provider holds (task ui-home-dashboard). */
    private var hcLastWeighIn: WeighInMeasurement? = null

    /**
     * The Home BP block's local table (owner request: the latest reading
     * under the weigh-in hero): the rows the in-memory fake DAO answers.
     */
    private class FakeBpDao : BloodPressureDao {
        var rows: List<BloodPressureRecordEntity> = emptyList()

        override suspend fun latestOverall(limit: Int): List<BloodPressureRecordEntity> =
            rows.sortedByDescending { it.timestampEpochSec }.take(limit)

        override suspend fun insertIgnoreAll(
            records: List<BloodPressureRecordEntity>
        ): List<Long> = records.map { -1L }

        override suspend fun unsyncedForUser(userSlot: Int) = emptyList<BloodPressureRecordEntity>()
        override suspend fun unsyncedAll() = emptyList<BloodPressureRecordEntity>()
        override suspend fun markSynced(timestampEpochSec: Long, userSlot: Int) = Unit
        override suspend fun latest(userSlot: Int, limit: Int) =
            emptyList<BloodPressureRecordEntity>()
        override suspend fun allForUser(userSlot: Int) = emptyList<BloodPressureRecordEntity>()
        override suspend fun allForSource(sourceId: String, userSlot: Int?) =
            emptyList<BloodPressureRecordEntity>()
        override suspend fun unsyncedForSource(sourceId: String, userSlot: Int?) =
            emptyList<BloodPressureRecordEntity>()
        override suspend fun allForSources(sourceIds: List<String>) =
            emptyList<BloodPressureRecordEntity>()
        override suspend fun deleteAll() = Unit
        override suspend fun deleteForUser(userSlot: Int) = Unit
    }

    private val bpDao = FakeBpDao()
    private val bpRepository = OmronBpRepository(bpDao)

    /** Fake clock — tests advance it to drive the onResume throttle. */
    private var nowMs = 1_000_000L

    private val backfillWindows = mutableListOf<Duration>()

    private val fakeFacade = object : HealthSyncFacade {
        // Mirrors the production facade invariant: no granted permissions
        // without an available provider.
        override suspend fun status() =
            HcStatusSnapshot(
                hcSdkStatus,
                hcGranted && hcSdkStatus == HcSdkStatus.Available,
                bloodPressureGranted = hcBloodPressureGranted,
                hydrationGranted = hcHydrationGranted
            )

        override suspend fun sync(): SyncResult {
            syncCalls++
            return hcSyncResult
        }

        override suspend fun syncBloodPressure(): com.zamotkin.extrahealthgarmin.health.BloodPressureResult {
            bpSyncCalls++
            return com.zamotkin.extrahealthgarmin.health.BloodPressureResult.NOT_ENABLED
        }

        override suspend fun syncHydration(): com.zamotkin.extrahealthgarmin.health.HydrationResult {
            hydrationSyncCalls++
            return com.zamotkin.extrahealthgarmin.health.HydrationResult.NOT_ENABLED
        }

        override suspend fun syncReverse(): com.zamotkin.extrahealthgarmin.health.ReverseSyncResult {
            reverseSyncCalls++
            return com.zamotkin.extrahealthgarmin.health.ReverseSyncResult.INACTIVE
        }

        override suspend fun backfill(window: Duration): SyncResult {
            backfillWindows += window
            return hcSyncResult
        }

        override fun lastSyncEpochMs(): Long? =
            if (syncCalls > 0) hcLastSyncAfterSync else hcLastSyncBeforeAnySync

        override suspend fun lastWeighIn(): WeighInMeasurement? = hcLastWeighIn

        override fun permissionsToRequest() = HealthPermissions.REQUIRED_PERMISSIONS
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val orchestrator = Mockito.mock(GarminUploadOrchestrator::class.java)
        viewModel = MainViewModel(
            garminUploader = orchestrator,
            application = Application(),
            bpRepository = bpRepository,
            hcFacade = fakeFacade,
            clock = { nowMs }
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /**
     * Advances the test scheduler until [predicate] holds on the current
     * state (same robust poll loop as MainViewModelUploadTest).
     */
    private fun pumpUntil(timeoutMs: Long = 10_000, predicate: (MainUiState) -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            testDispatcher.scheduler.advanceUntilIdle()
            val state = viewModel.uiState.value
            if (state != null && predicate(state)) return
            Thread.sleep(20)
        }
        fail("Timed out waiting for the sync state machine; last state: ${viewModel.uiState.value}")
    }

    /** Lets pending coroutines run to completion when no state change is expected. */
    private fun drain() {
        testDispatcher.scheduler.advanceUntilIdle()
        Thread.sleep(20)
        testDispatcher.scheduler.advanceUntilIdle()
    }

    private fun refreshReady() {
        viewModel.refreshHcStatus()
        pumpUntil { it.hcAvailable == true && it.hcPermissionsGranted }
    }

    // ------------------------------------------------------------------ //
    //  refreshHcStatus: sdkStatus x granted -> UI state                   //
    // ------------------------------------------------------------------ //

    @Test
    fun `refresh maps available plus granted to ready state`() {
        hcLastSyncBeforeAnySync = 42L

        refreshReady()

        val state = viewModel.uiState.value!!
        assertEquals(true, state.hcAvailable)
        assertTrue(state.hcPermissionsGranted)
        assertEquals("persisted last sync must surface on refresh", 42L, state.hcLastSyncEpochMs)
        assertFalse(state.hcSyncRunning)
    }

    @Test
    fun `refresh and permission result map the optional blood pressure and water reads`() {
        refreshReady()
        var state = viewModel.uiState.value!!
        assertFalse(state.hcBloodPressureGranted)
        assertFalse(state.hcHydrationGranted)

        hcBloodPressureGranted = true
        hcHydrationGranted = true
        refreshReady()
        pumpUntil { it.hcBloodPressureGranted && it.hcHydrationGranted }

        // A permission-screen result without them (user unticked both) clears the flags.
        hcBloodPressureGranted = false
        hcHydrationGranted = false
        viewModel.onHcPermissionsResult(HealthPermissions.REQUIRED_PERMISSIONS)
        drain()
        state = viewModel.uiState.value!!
        assertFalse(state.hcBloodPressureGranted)
        assertFalse(state.hcHydrationGranted)

        hcBloodPressureGranted = true
        viewModel.onHcPermissionsResult(
            HealthPermissions.REQUIRED_PERMISSIONS + HealthPermissions.READ_BLOOD_PRESSURE
        )
        drain()
        assertTrue(viewModel.uiState.value!!.hcBloodPressureGranted)
        assertFalse(viewModel.uiState.value!!.hcHydrationGranted)
    }

    @Test
    fun `refresh maps not installed to unavailable without permissions`() {
        hcSdkStatus = HcSdkStatus.NotInstalled
        hcGranted = false

        viewModel.refreshHcStatus()
        pumpUntil { it.hcAvailable == false }

        val state = viewModel.uiState.value!!
        assertEquals(false, state.hcAvailable)
        assertFalse(state.hcPermissionsGranted)
    }

    @Test
    fun `refresh maps needs update to unavailable`() {
        hcSdkStatus = HcSdkStatus.NeedsUpdate

        viewModel.refreshHcStatus()
        pumpUntil { it.hcAvailable == false }

        assertFalse(viewModel.uiState.value!!.hcPermissionsGranted)
    }

    @Test
    fun `refresh maps available without grant to needs permission`() {
        hcGranted = false

        viewModel.refreshHcStatus()
        pumpUntil { it.hcAvailable == true }

        val state = viewModel.uiState.value!!
        assertEquals(true, state.hcAvailable)
        assertFalse(state.hcPermissionsGranted)
    }

    @Test
    fun `permission result re-derives the granted flag from the foreground set`() {
        hcGranted = false
        viewModel.refreshHcStatus()
        pumpUntil { it.hcAvailable == true }

        // Full grant (foreground + background): granted, and the follow-up
        // status refresh (provider truth) agrees.
        hcGranted = true
        viewModel.onHcPermissionsResult(HealthPermissions.REQUIRED_PERMISSIONS)
        pumpUntil { it.hcPermissionsGranted }

        // Grant without the optional background read: still granted.
        viewModel.onHcPermissionsResult(HealthPermissions.FOREGROUND_READ_PERMISSIONS)
        drain()
        assertTrue(viewModel.uiState.value!!.hcPermissionsGranted)

        // Partial grant (provider truth back to not granted): not granted.
        hcGranted = false
        viewModel.onHcPermissionsResult(setOf(HealthPermissions.READ_WEIGHT))
        pumpUntil { !it.hcPermissionsGranted }
    }

    // ------------------------------------------------------------------ //
    //  syncNow: SyncResult -> UI state                                    //
    // ------------------------------------------------------------------ //

    @Test
    fun `syncNow success updates last sync and pending count`() {
        hcSyncResult = SyncResult.Uploaded(2)
        hcLastSyncAfterSync = nowMs
        refreshReady()

        viewModel.syncNow()
        pumpUntil { it.uploadStatus == GarminUploadStatus.SUCCESS }

        val state = viewModel.uiState.value!!
        assertEquals("last sync must come from the (advanced) state store", nowMs, state.hcLastSyncEpochMs)
        assertEquals(0, state.hcPendingCount)
        assertEquals(2, state.uploadedCount)
        assertEquals(2, state.totalRecords)
        assertFalse(state.hcSyncRunning)
        assertNull(state.hcSyncError)
    }

    @Test
    fun `backfill runs the facade backfill with the chosen window`() {
        hcSyncResult = SyncResult.Uploaded(3)
        refreshReady()

        viewModel.backfill(Duration.ofDays(7))
        pumpUntil { it.uploadStatus == GarminUploadStatus.SUCCESS }

        assertEquals(listOf(Duration.ofDays(7)), backfillWindows)
        assertEquals("backfill must not run a regular sync pass", 0, syncCalls)
        assertEquals(3, viewModel.uiState.value!!.uploadedCount)
        assertFalse(viewModel.uiState.value!!.hcSyncRunning)
    }

    @Test
    fun `syncNow idle maps to not needed and clears pending`() {
        hcSyncResult = SyncResult.Idle
        hcLastSyncAfterSync = nowMs
        refreshReady()

        viewModel.syncNow()
        pumpUntil { it.uploadStatus == GarminUploadStatus.NOT_NEEDED }

        assertEquals(0, viewModel.uiState.value!!.hcPendingCount)
    }

    @Test
    fun `syncNow partial reports pending failures`() {
        hcSyncResult = SyncResult.PartialUploaded(1, listOf("row 2 rejected by Garmin"))
        hcLastSyncAfterSync = nowMs
        refreshReady()

        viewModel.syncNow()
        pumpUntil { it.uploadStatus == GarminUploadStatus.PARTIAL }

        val state = viewModel.uiState.value!!
        assertEquals("pending count is the failed remainder", 1, state.hcPendingCount)
        assertEquals(1, state.uploadedCount)
        assertEquals("total must be uploaded plus failed", 2, state.totalRecords)
        assertEquals(listOf("row 2 rejected by Garmin"), state.uploadMessages)
    }

    @Test
    fun `syncNow retryable sets sync error WITHOUT advancing last sync`() {
        hcSyncResult = SyncResult.Retryable
        hcLastSyncBeforeAnySync = 500L
        // The engine leaves the store untouched on Retryable — the facade
        // therefore still reports the old timestamp after the failed pass.
        hcLastSyncAfterSync = 500L
        refreshReady()

        viewModel.syncNow()
        pumpUntil { it.uploadStatus == GarminUploadStatus.RETRYABLE }

        val state = viewModel.uiState.value!!
        assertNotNull("Retryable must set the sync error marker", state.hcSyncError)
        assertEquals(MainViewModel.HC_SYNC_ERROR_RETRYABLE, state.hcSyncError)
        assertEquals(
            "last sync must NOT advance past a retryable pass",
            500L,
            state.hcLastSyncEpochMs
        )
    }

    @Test
    fun `syncNow login required opens the login dialog for the manual tap`() {
        hcSyncResult = SyncResult.LoginRequired
        refreshReady()

        viewModel.syncNow()
        pumpUntil { it.uploadStatus == GarminUploadStatus.LOGIN_REQUIRED }

        val state = viewModel.uiState.value!!
        assertTrue("manual LoginRequired must open the login dialog", state.showLoginDialog)
        assertFalse("connect entry point must reappear", state.garminConnected)
        assertEquals(MainViewModel.HC_SYNC_ERROR_LOGIN_REQUIRED, state.hcSyncError)
        assertNull("nothing was persisted, last sync stays unknown", state.hcLastSyncEpochMs)
    }

    @Test
    fun `syncNow facade exception maps to sync error without advancing last sync`() {
        var throwOnSync = true
        val crashingFacade = object : HealthSyncFacade {
            override suspend fun status() = HcStatusSnapshot(HcSdkStatus.Available, true)
            override suspend fun sync(): SyncResult {
                syncCalls++
                if (throwOnSync) throw IllegalStateException("provider died")
                return SyncResult.Idle
            }
            override suspend fun backfill(window: Duration): SyncResult = sync()
            override fun lastSyncEpochMs(): Long? = null
            override fun permissionsToRequest() = HealthPermissions.REQUIRED_PERMISSIONS
        }
        val orchestrator = Mockito.mock(GarminUploadOrchestrator::class.java)
        viewModel = MainViewModel(orchestrator, Application(), bpRepository, crashingFacade, { nowMs })
        viewModel.refreshHcStatus()
        pumpUntil { it.hcAvailable == true }

        viewModel.syncNow()
        pumpUntil { it.hcSyncError != null }

        val state = viewModel.uiState.value!!
        assertEquals("provider died", state.hcSyncError)
        assertFalse(state.hcSyncRunning)
        assertNull(state.hcLastSyncEpochMs)
    }

    @Test
    fun `syncNow without hc availability is a no-op`() {
        hcSdkStatus = HcSdkStatus.NotInstalled
        hcGranted = false
        viewModel.refreshHcStatus()
        pumpUntil { it.hcAvailable == false }

        viewModel.syncNow()
        drain()

        assertEquals("no sync may start while HC is unavailable", 0, syncCalls)
        assertEquals("no phase at all runs without the provider", 0, bpSyncCalls)
        assertEquals(0, hydrationSyncCalls)
        assertEquals(0, reverseSyncCalls)
    }

    // ------------------------------------------------------------------ //
    //  onScreenResume: auto sync + 5-minute throttle                       //
    // ------------------------------------------------------------------ //

    @Test
    fun `onScreenResume auto syncs when never synced and never pops the login dialog`() {
        hcSyncResult = SyncResult.LoginRequired
        hcLastSyncAfterSync = null

        viewModel.onScreenResume()
        pumpUntil { it.uploadStatus == GarminUploadStatus.LOGIN_REQUIRED }

        val state = viewModel.uiState.value!!
        assertEquals(1, syncCalls)
        assertFalse(
            "auto pass must never pop the login dialog — connect button instead",
            state.showLoginDialog
        )
        assertFalse(state.garminConnected)
    }

    @Test
    fun `onScreenResume throttles the second call within 5 minutes`() {
        hcSyncResult = SyncResult.Idle
        hcLastSyncAfterSync = nowMs

        viewModel.onScreenResume()
        pumpUntil { it.uploadStatus == GarminUploadStatus.NOT_NEEDED }
        assertEquals(1, syncCalls)

        nowMs += 60_000 // 1 minute later — inside the throttle window
        viewModel.onScreenResume()
        drain()

        assertEquals("second resume within 5 minutes must not sync again", 1, syncCalls)
    }

    @Test
    fun `onScreenResume syncs again after the 5-minute window`() {
        hcSyncResult = SyncResult.Idle
        hcLastSyncAfterSync = nowMs

        viewModel.onScreenResume()
        pumpUntil { it.uploadStatus == GarminUploadStatus.NOT_NEEDED }

        nowMs += MainViewModel.RESUME_SYNC_THROTTLE_MS + 1
        viewModel.onScreenResume()
        pumpUntil { syncCalls == 2 }

        assertEquals(2, syncCalls)
    }

    @Test
    fun `onScreenResume skips syncing while permissions are missing`() {
        hcGranted = false

        viewModel.onScreenResume()
        drain()

        assertEquals("no sync may start without the read permissions", 0, syncCalls)
        assertFalse(viewModel.uiState.value!!.hcPermissionsGranted)
    }

    @Test
    fun `permissionsToRequest delegates to the facade`() {
        assertEquals(
            HealthPermissions.REQUIRED_PERMISSIONS,
            viewModel.permissionsToRequest()
        )
    }

    // ------------------------------------------------------------------ //
    //  Last weigh-in exposure for the Home hero (task ui-home-dashboard)  //
    // ------------------------------------------------------------------ //

    private fun heroWeighIn(
        epochMs: Long,
        weightKg: Float,
        percentFat: Float?,
        bmi: Float?
    ) = WeighInMeasurement(
        recordId = "w-$epochMs",
        timestamp = Instant.ofEpochMilli(epochMs),
        weightKg = weightKg,
        percentFat = percentFat,
        boneMassKg = null,
        leanBodyMassKg = null,
        bodyWaterPercent = null,
        basalMetabolicRateKcal = null,
        bmi = bmi,
        sourceAppPackage = "com.example.scale"
    )

    @Test
    fun `refresh surfaces the last weigh-in as read-only hero data`() {
        hcLastWeighIn = heroWeighIn(
            epochMs = 1_767_135_600_000L,
            weightKg = 79.65f,
            percentFat = 21.9f,
            bmi = 24.6f
        )

        refreshReady()

        val hero = viewModel.uiState.value!!.lastWeighIn
        assertNotNull("the hero must surface the provider's newest weigh-in", hero)
        assertEquals(79.65f, hero!!.weightKg)
        assertEquals(21.9f, hero.percentFat)
        assertEquals(24.6f, hero.bmi)
        assertEquals(1_767_135_600_000L, hero.timestampEpochMs)
        assertTrue("a completed read must mark the hero loaded", viewModel.uiState.value!!.lastWeighInLoaded)
    }

    @Test
    fun `refresh with no weigh-in at all marks the hero loaded and empty`() {
        hcLastWeighIn = null

        refreshReady()

        val state = viewModel.uiState.value!!
        assertNull("no weigh-in exists — the hero stays null, not zero", state.lastWeighIn)
        assertTrue("loaded-and-empty must be distinguishable from not-read-yet", state.lastWeighInLoaded)
    }

    @Test
    fun `refresh keeps the hero unloaded while Health Connect is unavailable`() {
        hcSdkStatus = HcSdkStatus.NotInstalled
        hcGranted = false
        hcLastWeighIn = heroWeighIn(1L, 80f, null, null)

        viewModel.refreshHcStatus()
        pumpUntil { it.hcAvailable == false }

        val state = viewModel.uiState.value!!
        assertNull("no provider read may happen while HC is unavailable", state.lastWeighIn)
        assertFalse(state.lastWeighInLoaded)
    }

    @Test
    fun `last-weigh-in read failure is swallowed without touching the state`() {
        val flakyFacade = object : HealthSyncFacade {
            override suspend fun status() = HcStatusSnapshot(HcSdkStatus.Available, true)
            override suspend fun sync(): SyncResult = SyncResult.Idle
            override suspend fun backfill(window: Duration): SyncResult = SyncResult.Idle
            override fun lastSyncEpochMs(): Long? = null
            override suspend fun lastWeighIn(): WeighInMeasurement? =
                throw IllegalStateException("provider vanished")
            override fun permissionsToRequest() = HealthPermissions.REQUIRED_PERMISSIONS
        }
        val orchestrator = Mockito.mock(GarminUploadOrchestrator::class.java)
        viewModel = MainViewModel(orchestrator, Application(), bpRepository, flakyFacade, { nowMs })

        viewModel.refreshHcStatus()
        pumpUntil { it.hcAvailable == true }

        val state = viewModel.uiState.value!!
        assertNull(state.lastWeighIn)
        assertFalse("a failed read must not claim loaded-and-empty", state.lastWeighInLoaded)
        assertNull("the status refresh itself stays unaffected", state.hcSyncError)
    }

    @Test
    fun `syncNow refreshes the hero after the pass`() {
        hcLastWeighIn = heroWeighIn(1_000L, 80.0f, 20.0f, 24.0f)
        refreshReady()

        // A newer weigh-in lands in the provider between refresh and sync.
        hcLastWeighIn = heroWeighIn(2_000L, 79.5f, 21.5f, 24.4f)
        viewModel.syncNow()
        pumpUntil { it.lastWeighIn?.timestampEpochMs == 2_000L }

        val hero = viewModel.uiState.value!!.lastWeighIn!!
        assertEquals(79.5f, hero.weightKg)
        assertEquals(21.5f, hero.percentFat)
        assertEquals(24.4f, hero.bmi)
    }

    // ------------------------------------------------------------------ //
    //  Latest blood pressure for the Home block (owner request)          //
    // ------------------------------------------------------------------ //

    private fun bpRow(
        timestampEpochSec: Long,
        systolic: Int,
        diastolic: Int,
        pulse: Int
    ) = BloodPressureRecordEntity(
        timestampEpochSec = timestampEpochSec,
        systolic = systolic,
        diastolic = diastolic,
        pulse = pulse,
        mov = false,
        ihb = false,
        userSlot = 1
    )

    @Test
    fun `refresh surfaces the newest stored blood pressure for the Home block`() {
        bpDao.rows = listOf(
            bpRow(timestampEpochSec = 1_000, systolic = 118, diastolic = 76, pulse = 58),
            bpRow(timestampEpochSec = 9_000, systolic = 128, diastolic = 78, pulse = 60),
            bpRow(timestampEpochSec = 5_000, systolic = 135, diastolic = 85, pulse = 70),
        )

        refreshReady()

        val bp = viewModel.uiState.value!!.lastBloodPressure
        assertNotNull("a stored reading must surface as the Home block", bp)
        assertEquals("the newest row wins", 9_000L, bp!!.timestampEpochSec)
        assertEquals(128, bp.systolic)
        assertEquals(78, bp.diastolic)
        assertEquals(60, bp.pulse)
    }

    @Test
    fun `refresh with no blood pressure readings leaves the Home block absent`() {
        refreshReady()

        assertNull(
            "no readings exist — Home stays exactly as today",
            viewModel.uiState.value!!.lastBloodPressure
        )
    }

    @Test
    fun `syncNow refreshes the blood pressure block after the pass`() {
        refreshReady()

        // A Read-now elsewhere stores a newer reading after the refresh.
        bpDao.rows = listOf(bpRow(timestampEpochSec = 7_000, systolic = 122, diastolic = 79, pulse = 61))
        viewModel.syncNow()
        pumpUntil { it.lastBloodPressure?.timestampEpochSec == 7_000L }

        assertEquals(122, viewModel.uiState.value!!.lastBloodPressure!!.systolic)
    }

    @Test
    fun `latestBpUi picks the newest row regardless of the caller's ordering`() {
        fun row(timestampEpochSec: Long) = BloodPressureReading(
            timestampEpochSec = timestampEpochSec,
            systolic = 120,
            diastolic = 80,
            pulse = 60,
            mov = false,
            ihb = false,
            userSlot = 1
        )

        val unordered = listOf(row(3_000), row(9_000), row(1_000))
        assertEquals(9_000L, latestBpUi(unordered)!!.timestampEpochSec)
        assertNull("empty input maps to no block at all", latestBpUi(emptyList()))
    }
}
