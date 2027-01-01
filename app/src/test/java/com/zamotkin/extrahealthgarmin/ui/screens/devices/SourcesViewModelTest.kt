package com.zamotkin.extrahealthgarmin.ui.screens.devices

import android.app.Activity
import android.content.IntentSender
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.zamotkin.extrahealthgarmin.devices.SourceRegistry
import com.zamotkin.extrahealthgarmin.devices.api.SyncMode
import com.zamotkin.extrahealthgarmin.devices.healthconnect.HealthConnectBpSourceType
import com.zamotkin.extrahealthgarmin.devices.omron.OmronBleSourceType
import com.zamotkin.extrahealthgarmin.devices.presence.AssociationFlow
import com.zamotkin.extrahealthgarmin.devices.presence.AssociationOutcome
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSource
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSourceStore
import com.zamotkin.extrahealthgarmin.devices.store.FileConnectedSourceStore
import com.zamotkin.extrahealthgarmin.omron.data.BloodPressureDao
import com.zamotkin.extrahealthgarmin.omron.data.BloodPressureRecordEntity
import com.zamotkin.extrahealthgarmin.omron.data.OmronBpRepository
import java.io.File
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
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Pins [SourcesViewModel] (task tefal2garmin-app-redesign-v3-xlg.3): the
 * store load/refresh mapping and the removal logic - only the confirmed
 * connection is removed (readings stay in Room by construction: nothing
 * here touches the database), an unknown id saves nothing, and a failed
 * write keeps the old list. Task xlg.16 (the xlg.5 review) additionally
 * pins that remove is the store's ROW-ATOMIC operation, not a whole-list
 * load-modify-save that could revert a concurrent row-level write. Task
 * ui-settings-restructure relocated the destructive readings management
 * from the Settings top level into the source detail, so the ViewModel
 * now also owns the confirmed delete flows (per-slot and wipe-all) -
 * the same never-throws [OmronBpRepository] calls SettingsViewModel
 * routed to before. Task ui-measurements-slim relocated the per-source
 * autosync toggle from the Measurements source card into the source
 * detail ([SourcesViewModel.setAutoSync]). Epic tefal2garmin-w48, task
 * w48.3: the presence-watch setting - the row's visibility/enabled/
 * checked/failure state, the turn-on protocol (existing association ->
 * silent save; none -> exactly one association request, and the flag
 * moves only on approval), the turn-off and autosync-off flag clearing,
 * the unobservable rendering, and the dialog-result routing for both a
 * living attempt and one process death ate. Task w48.7 (the setting
 * review) pins the routing at the ViewModel level - cancel and
 * discovery-timeout results driven through deliverWatchDialogResult -
 * and the stale-guard recovery: a turn-on tap after a lost dialog
 * result issues a fresh request instead of being swallowed forever.
 * Task w48.8 (the range review) moves the ViewModel's controller syncs
 * onto an injected dispatcher: constructing the ViewModel runs no
 * controller sync on the main dispatcher (it runs when that dispatcher
 * advances), the outcome still publishes into the row state, and a seam
 * that throws past its never-throws contract never escapes.
 * The registry is the real
 * one (plain-JVM objects, same as SourceRegistryTest); the store and
 * the association seam are hand fakes. The string-parity test keeps the
 * two locales' key sets identical (the four watch strings of this task
 * included).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SourcesViewModelTest {

    @get:Rule
    val instantExecutorRule = InstantTaskExecutorRule()

    private val testDispatcher = StandardTestDispatcher()

    /**
     * The dispatcher the ViewModel's controller syncs run on (task
     * w48.8): a SECOND virtual scheduler, so the tests can prove the
     * sync never runs on the main dispatcher and pump it separately.
     */
    private val ioDispatcher = StandardTestDispatcher()

    /** In-memory DAO recording the destructive calls (the surface under test). */
    private class FakeBpDao : BloodPressureDao {
        val deletedForUser = mutableListOf<Int>()
        var deleteAllCalls = 0
        var failDeletes = false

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
        override suspend fun latestOverall(limit: Int) =
            emptyList<BloodPressureRecordEntity>()

        override suspend fun deleteAll() {
            if (failDeletes) throw IllegalStateException("DAO down")
            deleteAllCalls++
        }

        override suspend fun deleteForUser(userSlot: Int) {
            if (failDeletes) throw IllegalStateException("DAO down")
            deletedForUser += userSlot
        }
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeStore(var sources: List<ConnectedSource>) : ConnectedSourceStore {
        val saved = mutableListOf<List<ConnectedSource>>()
        val removed = mutableListOf<String>()
        var failSave = false

        override fun load(): List<ConnectedSource> = sources

        override fun save(sources: List<ConnectedSource>): Boolean {
            if (failSave) return false
            saved += sources
            this.sources = sources
            return true
        }

        /**
         * Mirrors the production [FileConnectedSourceStore] override: one
         * atomic list change that never routes through the whole-list
         * [save] seam (a single-threaded fake, so plain state logic is
         * equally atomic) - which is what lets the tests see a ViewModel
         * that writes whole stale lists.
         */
        override fun remove(id: String): Boolean {
            if (sources.none { it.id == id }) return false
            if (failSave) return false
            removed += id
            sources = sources.filterNot { it.id == id }
            return true
        }
    }

    private val omronSource = ConnectedSource(
        id = "id-1",
        sourceTypeId = "omron-ble",
        name = "OMRON M7",
        address = "AA:BB:CC:DD:EE:FF",
        createdAt = 1L
    )
    private val hcSource = ConnectedSource(
        id = "id-2",
        sourceTypeId = "health-connect",
        name = "health-connect",
        createdAt = 2L
    )
    private val store = FakeStore(listOf(omronSource, hcSource))
    private val dao = FakeBpDao()
    private val repository = OmronBpRepository(dao)
    private val removedBonds = mutableListOf<String>()
    private val forgottenWatchSources = mutableListOf<ConnectedSource>()
    private var watchResyncs = 0

    /** The presence-watch availability verdict the ViewModel reads (default: supporting). */
    private var presenceAvailability = true

    /** Addresses the fake reports as already associated system-side. */
    private val associatedAddresses = mutableSetOf<String>()

    /** Every watched list handed to the sync seam, in order. */
    private val syncedWatchedSources = mutableListOf<List<ConnectedSource>>()

    /** What the sync seam reports back as unobservable source ids. */
    private var unobservableResult: List<String> = emptyList()

    /** Makes the sync seam throw past its never-throws contract (task w48.8). */
    private var syncExplodes = false

    private val watchAssociation = FakeWatchAssociation()

    private fun newViewModel(): SourcesViewModel = SourcesViewModel(
        registry = SourceRegistry(listOf(OmronBleSourceType, HealthConnectBpSourceType)),
        store = store,
        bpRepository = repository,
        removeDeviceBond = { address -> removedBonds += address },
        forgetPresenceWatch = { source -> forgottenWatchSources += source },
        resyncPresenceWatch = { watchResyncs++ },
        presenceWatchAvailability = { presenceAvailability },
        hasWatchAssociation = { address -> address in associatedAddresses },
        syncWatchedSources = { watched ->
            syncedWatchedSources += watched
            if (syncExplodes) throw IllegalStateException("controller blew up")
            unobservableResult
        },
        watchSyncDispatcher = ioDispatcher,
        watchAssociation = watchAssociation,
    )

    /**
     * Drains every pending watch sync (task w48.8): one sync starts on
     * the main dispatcher, hops to the injected dispatcher for the
     * controller call and hops back to publish, and a sync queued behind
     * the serialization mutex adds another hop pair - so a few rounds of
     * BOTH schedulers, each advanced until idle, drains whatever the test
     * queued (advancing an already-idle scheduler is a no-op).
     */
    private fun pumpWatchSyncs() {
        repeat(4) {
            testDispatcher.scheduler.advanceUntilIdle()
            ioDispatcher.scheduler.advanceUntilIdle()
        }
        testDispatcher.scheduler.advanceUntilIdle()
    }

    /**
     * The association seam fake (task w48.3): records every attempt, keeps
     * the open-attempt flag the ViewModel's single-flight guard reads, and
     * maps dialog results with the SAME decision table the production seam
     * uses ([AssociationFlow.mapDialogResult] - reusing it here is the
     * point: the mapping is subtle and must not be re-derived per caller).
     */
    private class FakeWatchAssociation : WatchAssociation {
        class Attempt(
            val address: String,
            val displayName: String,
            val launchDialog: (IntentSender) -> Unit,
            val onOutcome: (AssociationOutcome) -> Unit,
        )

        val attempts = mutableListOf<Attempt>()
        val dialogResults = mutableListOf<Int>()
        private var open: Attempt? = null

        override fun begin(
            address: String,
            displayName: String,
            launchDialog: (IntentSender) -> Unit,
            onOutcome: (AssociationOutcome) -> Unit,
        ) {
            // The open flag clears when the outcome fires - mirroring the
            // production FlowWatchAssociation wrapper the ViewModel's
            // single-flight guard reads through hasOpenAttempt().
            Attempt(address, displayName, launchDialog) { outcome ->
                open = null
                onOutcome(outcome)
            }.also {
                attempts += it
                open = it
            }
        }

        override fun onDialogResult(resultCode: Int) {
            dialogResults += resultCode
            val attempt = open ?: return
            open = null
            attempt.onOutcome(AssociationFlow.mapDialogResult(resultCode, attempt.address))
        }

        override fun hasOpenAttempt(): Boolean = open != null

        override fun mapDialogResult(resultCode: Int, address: String): AssociationOutcome =
            AssociationFlow.mapDialogResult(resultCode, address)
    }

    // ------------------------------------------------------------------ //
    //  Remove drops the OS bond (bug tefal2garmin-20e follow-up)         //
    // ------------------------------------------------------------------ //

    @Test
    fun `load exposes the connected sources`() {
        val vm = newViewModel()
        assertEquals(listOf(omronSource, hcSource), vm.sources.value)
    }

    @Test
    fun `refresh re-reads the store`() {
        val vm = newViewModel()
        store.sources = listOf(omronSource)
        vm.refresh()
        assertEquals(listOf(omronSource), vm.sources.value)
    }

    @Test
    fun `remove deletes only the confirmed connection`() {
        val vm = newViewModel()
        assertTrue(vm.remove("id-1"))
        // Task xlg.16: the removal is the store's row-atomic operation -
        // one delegated call, never a whole-list save the ViewModel built
        // from a stale load (that save could revert a background pass's
        // row-level write).
        assertEquals(listOf("id-1"), store.removed)
        assertTrue(store.saved.isEmpty())
        assertEquals(listOf(hcSource), store.sources)
        assertEquals(listOf(hcSource), vm.sources.value)
        // Bug tefal2garmin-20e follow-up: the BLE source's OS bond goes
        // with the row - a leftover bond desyncs the next pairing dance.
        assertEquals(listOf("AA:BB:CC:DD:EE:FF"), removedBonds)
    }

    @Test
    fun `remove of a bondless singleton source touches no bond`() {
        val vm = newViewModel()
        assertTrue(vm.remove("id-2")) // Health Connect: no address
        assertTrue(removedBonds.isEmpty())
    }

    @Test
    fun `failed remove drops no bond`() {
        store.failSave = true
        val vm = newViewModel()
        assertFalse(vm.remove("id-1"))
        assertTrue(removedBonds.isEmpty()) // the row is still there - bond stays
    }

    @Test
    fun `remove keeps a row-level update that landed after the screen loaded its list`() {
        // A background read pass (anchor/fallback bookkeeping) lands while
        // the screen shows the list it loaded on entry - the row-atomic
        // removal must not revert it.
        val vm = newViewModel()
        store.sources = listOf(
            omronSource,
            hcSource.copy(lastReadAnchor = 42L, fullReadFallbackPending = true)
        )

        assertTrue(vm.remove("id-1"))

        val survivor = store.sources.single()
        assertEquals("id-2", survivor.id)
        assertEquals(42L, survivor.lastReadAnchor)
        assertTrue(survivor.fullReadFallbackPending)
    }

    @Test
    fun `remove of an unknown id saves nothing`() {
        val vm = newViewModel()
        assertFalse(vm.remove("no-such-id"))
        assertTrue(store.removed.isEmpty())
        assertTrue(store.saved.isEmpty())
        assertEquals(listOf(omronSource, hcSource), vm.sources.value)
    }

    @Test
    fun `remove reports a failed write and keeps the list`() {
        store.failSave = true
        val vm = newViewModel()
        assertFalse(vm.remove("id-2"))
        assertTrue(store.removed.isEmpty())
        assertTrue(store.saved.isEmpty())
        assertEquals(listOf(omronSource, hcSource), vm.sources.value)
    }

    @Test
    fun `typeOf resolves the registry type behind a stored source`() {
        val vm = newViewModel()
        assertEquals(OmronBleSourceType, vm.typeOf("omron-ble"))
        assertEquals(HealthConnectBpSourceType, vm.typeOf("health-connect"))
        assertNull(vm.typeOf("no-such-type"))
    }

    // ------------------------------------------------------------------ //
    //  Sync-mode toggle (task tefal2garmin-app-redesign-v3-xlg.5)        //
    // ------------------------------------------------------------------ //

    @Test
    fun `setSyncMode persists a current-history-current switch`() {
        val vm = newViewModel()
        store.sources = listOf(omronSource.copy(syncMode = SyncMode.CURRENT))

        assertTrue(vm.setSyncMode("id-1", SyncMode.HISTORY))
        assertTrue(vm.setSyncMode("id-1", SyncMode.CURRENT))

        assertEquals(SyncMode.CURRENT, store.saved.last().single().syncMode)
        assertEquals(SyncMode.CURRENT, vm.sources.value?.single()?.syncMode)
    }

    @Test
    fun `setSyncMode rejects a mode the source type does not support`() {
        val vm = newViewModel()
        // Health Connect is Current-only; its History is not selectable.
        store.sources = listOf(hcSource.copy(syncMode = SyncMode.CURRENT))

        assertFalse(vm.setSyncMode("id-2", SyncMode.HISTORY))

        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun `setSyncMode of an unknown id saves nothing`() {
        val vm = newViewModel()

        assertFalse(vm.setSyncMode("no-such-id", SyncMode.CURRENT))

        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun `setSyncMode to the stored mode is a no-op`() {
        val vm = newViewModel()

        assertTrue(vm.setSyncMode("id-1", SyncMode.HISTORY))

        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun `setSyncMode reports a failed write and keeps the list`() {
        store.failSave = true
        val vm = newViewModel()

        assertFalse(vm.setSyncMode("id-1", SyncMode.CURRENT))

        assertTrue(store.saved.isEmpty())
        assertEquals(listOf(omronSource, hcSource), vm.sources.value)
    }

    // ------------------------------------------------------------------ //
    //  Autosync toggle (task ui-measurements-slim: relocated from the    //
    //  Measurements source card into the source detail)                  //
    // ------------------------------------------------------------------ //

    @Test
    fun `setAutoSync persists the flag through the store and refreshes the list`() {
        val vm = newViewModel()

        assertTrue(vm.setAutoSync("id-1", false))
        assertFalse(store.sources.single { it.id == "id-1" }.autoSync)
        assertFalse(vm.sources.value.orEmpty().single { it.id == "id-1" }.autoSync)

        assertTrue(vm.setAutoSync("id-1", true))
        assertTrue(store.sources.single { it.id == "id-1" }.autoSync)
        assertTrue(vm.sources.value.orEmpty().single { it.id == "id-1" }.autoSync)
    }

    @Test
    fun `setAutoSync of an unknown id saves nothing`() {
        val vm = newViewModel()

        assertFalse(vm.setAutoSync("no-such-id", false))

        assertTrue(store.saved.isEmpty())
        assertEquals(listOf(omronSource, hcSource), vm.sources.value)
    }

    @Test
    fun `setAutoSync reports a failed write and keeps the old flag`() {
        store.failSave = true
        val vm = newViewModel()

        assertFalse(vm.setAutoSync("id-1", false))

        assertTrue("the stored flag never changed", store.sources.single { it.id == "id-1" }.autoSync)
    }

    // ------------------------------------------------------------------ //
    //  Destructive readings management (task ui-settings-restructure:   //
    //  relocated from the Settings top level into the source detail)     //
    // ------------------------------------------------------------------ //

    @Test
    fun `delete result stays null until a confirmed delete runs`() {
        val vm = newViewModel()

        assertNull(vm.deleteResult.value)
    }

    @Test
    fun `confirmed delete by user invokes exactly the deleteForUser call`() {
        val vm = newViewModel()

        vm.deleteReadingsForUser(2)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(listOf(2), dao.deletedForUser)
        assertEquals(0, dao.deleteAllCalls)
        assertEquals(DeleteReadingsResult.DELETED, vm.deleteResult.value)
    }

    @Test
    fun `confirmed delete all invokes exactly the deleteAll call`() {
        val vm = newViewModel()

        vm.deleteAllReadings()
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(dao.deletedForUser.isEmpty())
        assertEquals(1, dao.deleteAllCalls)
        assertEquals(DeleteReadingsResult.DELETED, vm.deleteResult.value)
    }

    @Test
    fun `a DAO failure surfaces as the failed result instead of throwing`() {
        dao.failDeletes = true
        val vm = newViewModel()

        vm.deleteAllReadings()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(DeleteReadingsResult.FAILED, vm.deleteResult.value)
    }

    // ------------------------------------------------------------------ //
    //  Presence-watch hooks (epic tefal2garmin-w48, task w48.2)          //
    //  ------------------------------------------------------------------ //

    @Test
    fun `remove revokes the removed source's presence watch`() {
        val vm = newViewModel()

        assertTrue(vm.remove("id-1"))

        // Next to the bond removal (epic RB5: removing the source stops the
        // watch and revokes the association): the whole removed row is
        // handed over - the controller needs the address, not the id alone.
        assertEquals(listOf(omronSource), forgottenWatchSources)
    }

    @Test
    fun `failed remove forgets no presence watch`() {
        store.failSave = true
        val vm = newViewModel()

        assertFalse(vm.remove("id-1"))

        assertTrue(forgottenWatchSources.isEmpty())
    }

    @Test
    fun `turning autosync off re-syncs the observed set`() {
        val vm = newViewModel()

        assertTrue(vm.setAutoSync("id-1", enabled = false))

        // Epic RB5: autosync off turns the watch off - the observed set is
        // recomputed (the hook must work even when the flag was flipped
        // through the store API, so it re-reads rather than patching).
        assertEquals(1, watchResyncs)
    }

    @Test
    fun `failed autosync write re-syncs nothing`() {
        store.failSave = true
        val vm = newViewModel()

        assertFalse(vm.setAutoSync("id-1", enabled = false))

        assertEquals(0, watchResyncs)
    }

    // ------------------------------------------------------------------ //
    //  Presence-watch setting (epic tefal2garmin-w48, task w48.3)        //
    //  ------------------------------------------------------------------ //

    @Test
    fun `watch row is visible for a BLE source on a supporting system`() {
        val vm = newViewModel()

        val row = vm.presenceWatchRowUi(omronSource)

        assertTrue(row.visible)
        assertTrue(row.enabled)
        assertFalse(row.checked)
    }

    @Test
    fun `watch row is hidden for a Health Connect source`() {
        val vm = newViewModel()

        assertFalse(vm.presenceWatchRowUi(hcSource).visible)
    }

    @Test
    fun `watch row is hidden when the system cannot watch presence`() {
        presenceAvailability = false
        val vm = newViewModel()

        assertFalse(vm.presenceWatchRowUi(omronSource).visible)
        // Nothing is asked of the controller on an unsupported system.
        assertTrue(syncedWatchedSources.isEmpty())
    }

    @Test
    fun `watch row is disabled while automatic upload is off`() {
        store.sources = listOf(omronSource.copy(autoSync = false))
        val vm = newViewModel()

        val row = vm.presenceWatchRowUi(store.sources.single())

        assertTrue(row.visible)
        assertFalse(row.enabled)
    }

    @Test
    fun `turning the watch on with an existing association saves the flag and syncs without a dialog`() {
        val vm = newViewModel()
        associatedAddresses += "AA:BB:CC:DD:EE:FF"

        vm.setWatchPresence(omronSource, enabled = true) { }
        pumpWatchSyncs()

        assertTrue(store.sources.single { it.id == "id-1" }.watchPresence)
        // The entry sync plus the save's sync - and no dialog anywhere.
        assertEquals(2, syncedWatchedSources.size)
        assertEquals(listOf(omronSource.copy(watchPresence = true)), syncedWatchedSources.last())
        assertTrue(watchAssociation.attempts.isEmpty())
    }

    @Test
    fun `turning the watch on without an association requests it for the right source`() {
        val vm = newViewModel()

        vm.setWatchPresence(omronSource, enabled = true) { }

        val attempt = watchAssociation.attempts.single()
        assertEquals("AA:BB:CC:DD:EE:FF", attempt.address)
        assertEquals("OMRON M7", attempt.displayName)
        // The flag waits for the system's verdict - only the entry sync ran.
        pumpWatchSyncs()
        assertFalse(store.sources.single { it.id == "id-1" }.watchPresence)
        assertEquals(1, syncedWatchedSources.size)
        assertTrue(watchAssociation.hasOpenAttempt())
    }

    @Test
    fun `association approval saves the flag and syncs the watch`() {
        val vm = newViewModel()
        vm.setWatchPresence(omronSource, enabled = true) { }
        val attempt = watchAssociation.attempts.single()

        attempt.onOutcome(AssociationOutcome.Associated("AA:BB:CC:DD:EE:FF"))
        pumpWatchSyncs()

        assertTrue(store.sources.single { it.id == "id-1" }.watchPresence)
        assertEquals(2, syncedWatchedSources.size)
        assertFalse(vm.watchProblems.value.orEmpty().contains("id-1"))
    }

    @Test
    fun `association cancellation keeps the flag off and marks the failure`() {
        val vm = newViewModel()
        vm.setWatchPresence(omronSource, enabled = true) { }
        val attempt = watchAssociation.attempts.single()

        attempt.onOutcome(AssociationOutcome.Cancelled)
        pumpWatchSyncs()

        assertFalse(store.sources.single { it.id == "id-1" }.watchPresence)
        assertEquals("no sync for a cancelled attempt", 1, syncedWatchedSources.size)
        assertTrue(vm.watchProblems.value.orEmpty().contains("id-1"))
        val row = vm.presenceWatchRowUi(store.sources.single { it.id == "id-1" })
        assertFalse(row.checked)
        assertTrue(row.failed)
    }

    @Test
    fun `association failure keeps the flag off and marks the failure`() {
        val vm = newViewModel()
        vm.setWatchPresence(omronSource, enabled = true) { }
        val attempt = watchAssociation.attempts.single()

        attempt.onOutcome(
            AssociationOutcome.Failed(AssociationOutcome.Reason.SYSTEM_ERROR)
        )
        pumpWatchSyncs()

        assertFalse(store.sources.single { it.id == "id-1" }.watchPresence)
        assertEquals(1, syncedWatchedSources.size)
        assertTrue(vm.watchProblems.value.orEmpty().contains("id-1"))
    }

    @Test
    fun `a failed association attempt can be retried`() {
        val vm = newViewModel()
        vm.setWatchPresence(omronSource, enabled = true) { }
        watchAssociation.attempts.single()
            .onOutcome(AssociationOutcome.Failed(AssociationOutcome.Reason.DIALOG_LAUNCH_FAILED))

        vm.setWatchPresence(omronSource, enabled = true) { }

        assertEquals(2, watchAssociation.attempts.size)
    }

    @Test
    fun `turning the watch off saves false and syncs`() {
        store.sources = listOf(omronSource.copy(watchPresence = true))
        val vm = newViewModel()

        vm.setWatchPresence(store.sources.single(), enabled = false) { }
        pumpWatchSyncs()

        assertFalse(store.sources.single { it.id == "id-1" }.watchPresence)
        assertEquals(2, syncedWatchedSources.size)
    }

    @Test
    fun `turning the watch on with automatic upload off changes nothing`() {
        store.sources = listOf(omronSource.copy(autoSync = false))
        val vm = newViewModel()

        vm.setWatchPresence(store.sources.single(), enabled = true) { }
        pumpWatchSyncs()

        assertFalse(store.sources.single { it.id == "id-1" }.watchPresence)
        assertTrue(watchAssociation.attempts.isEmpty())
        assertEquals(1, syncedWatchedSources.size)
    }

    @Test
    fun `a failed watch write keeps the flag off and syncs nothing`() {
        associatedAddresses += "AA:BB:CC:DD:EE:FF"
        store.failSave = true
        val vm = newViewModel()

        vm.setWatchPresence(omronSource, enabled = true) { }
        pumpWatchSyncs()

        assertFalse(store.sources.single { it.id == "id-1" }.watchPresence)
        assertEquals(1, syncedWatchedSources.size)
    }

    @Test
    fun `turning automatic upload off clears the watch flag in the same row update`() {
        store.sources = listOf(omronSource.copy(watchPresence = true))
        val vm = newViewModel()

        assertTrue(vm.setAutoSync("id-1", enabled = false))

        val row = store.sources.single { it.id == "id-1" }
        assertFalse(row.autoSync)
        assertFalse("the stored flag must not survive a restart", row.watchPresence)
        assertEquals(1, watchResyncs)
    }

    @Test
    fun `a controller result naming the source unobservable shows the switch off with the failure text`() {
        store.sources = listOf(omronSource.copy(watchPresence = true))
        unobservableResult = listOf("id-1")
        val vm = newViewModel()
        pumpWatchSyncs()

        // The entry sync ran the policy: the watched list carried the row.
        assertEquals(listOf(store.sources.single()), syncedWatchedSources.single())

        val row = vm.presenceWatchRowUi(store.sources.single())
        assertFalse("unobservable renders off whatever the store says", row.checked)
        assertTrue(row.failed)
    }

    @Test
    fun `two quick taps issue at most one association request`() {
        val vm = newViewModel()

        vm.setWatchPresence(omronSource, enabled = true) { }
        vm.setWatchPresence(omronSource, enabled = true) { }

        assertEquals(1, watchAssociation.attempts.size)
    }

    @Test
    fun `a turn-on tap after a lost dialog result recovers with a fresh request`() {
        val vm = newViewModel()
        vm.setWatchPresence(omronSource, enabled = true) { }
        // The dialog's activity result is lost (the host activity finished
        // while the dialog was out): the attempt's outcome fires without
        // the screen's launcher ever delivering the result, so the routing
        // id is left behind with no open attempt.
        watchAssociation.attempts.single().onOutcome(AssociationOutcome.Cancelled)

        vm.setWatchPresence(omronSource, enabled = true) { }

        // The stale id no longer swallows the tap - a fresh request begins.
        assertEquals(2, watchAssociation.attempts.size)
        assertEquals("AA:BB:CC:DD:EE:FF", watchAssociation.attempts.last().address)

        // And the fresh attempt's approval saves the flag.
        vm.deliverWatchDialogResult("id-1", Activity.RESULT_OK)
        pumpWatchSyncs()
        assertTrue(store.sources.single { it.id == "id-1" }.watchPresence)
        assertFalse(vm.watchProblems.value.orEmpty().contains("id-1"))
    }

    @Test
    fun `the dialog result is routed into the open attempt`() {
        val vm = newViewModel()
        vm.setWatchPresence(omronSource, enabled = true) { }

        vm.deliverWatchDialogResult("id-1", Activity.RESULT_OK)
        pumpWatchSyncs()

        assertEquals(listOf(Activity.RESULT_OK), watchAssociation.dialogResults)
        assertTrue(store.sources.single { it.id == "id-1" }.watchPresence)
        assertEquals(2, syncedWatchedSources.size)
    }

    @Test
    fun `a cancelled dialog result keeps the flag off and marks the failure`() {
        val vm = newViewModel()
        vm.setWatchPresence(omronSource, enabled = true) { }

        vm.deliverWatchDialogResult("id-1", Activity.RESULT_CANCELED)
        pumpWatchSyncs()

        // The result was routed into the open attempt, where the flow's
        // decision table maps RESULT_CANCELED to Cancelled.
        assertEquals(listOf(Activity.RESULT_CANCELED), watchAssociation.dialogResults)
        assertFalse(store.sources.single { it.id == "id-1" }.watchPresence)
        assertEquals("no sync for a cancelled attempt", 1, syncedWatchedSources.size)
        assertTrue(vm.watchProblems.value.orEmpty().contains("id-1"))
        val row = vm.presenceWatchRowUi(store.sources.single { it.id == "id-1" })
        assertFalse(row.checked)
        assertTrue(row.failed)
    }

    @Test
    fun `a discovery timeout dialog result keeps the flag off and marks the failure`() {
        val vm = newViewModel()
        vm.setWatchPresence(omronSource, enabled = true) { }

        vm.deliverWatchDialogResult("id-1", 2) // CompanionDeviceManager.RESULT_DISCOVERY_TIMEOUT
        pumpWatchSyncs()

        // Routed into the open attempt, where the decision table maps the
        // timeout to Failed(SYSTEM_ERROR).
        assertEquals(listOf(2), watchAssociation.dialogResults)
        assertFalse(store.sources.single { it.id == "id-1" }.watchPresence)
        assertEquals(1, syncedWatchedSources.size)
        assertTrue(vm.watchProblems.value.orEmpty().contains("id-1"))
        val row = vm.presenceWatchRowUi(store.sources.single { it.id == "id-1" })
        assertFalse(row.checked)
        assertTrue(row.failed)
    }

    @Test
    fun `a dialog result that outlives its attempt still saves the flag`() {
        // Process death: the screen's saved state still names the source,
        // but this fresh ViewModel never saw the attempt begin.
        val vm = newViewModel()

        vm.deliverWatchDialogResult("id-1", Activity.RESULT_OK)
        pumpWatchSyncs()

        assertTrue("no session to feed", watchAssociation.dialogResults.isEmpty())
        assertTrue(store.sources.single { it.id == "id-1" }.watchPresence)
        assertEquals(2, syncedWatchedSources.size)
    }

    @Test
    fun `a source removed between tap and verdict is not resurrected`() {
        val vm = newViewModel()
        vm.setWatchPresence(omronSource, enabled = true) { }
        val attempt = watchAssociation.attempts.single()
        store.sources = listOf(hcSource) // removed elsewhere meanwhile

        attempt.onOutcome(AssociationOutcome.Associated("AA:BB:CC:DD:EE:FF"))

        assertTrue(store.sources.none { it.id == "id-1" })
        assertEquals(listOf(hcSource), vm.sources.value)
    }

    // ------------------------------------------------------------------ //
    // Watch syncs off the main dispatcher (task w48.8, fix 4)           //
    // ------------------------------------------------------------------ //

    @Test
    fun `construction runs no controller sync on the main dispatcher`() {
        store.sources = listOf(omronSource.copy(watchPresence = true))
        val vm = newViewModel()

        // The main side drained to its first suspension point: the
        // controller's synchronous sync - binder IPC per watched source,
        // possibly waiting on the controller's lock while a background
        // re-arm holds it - never ran on the main dispatcher (it would
        // have under the old construction-time call).
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(syncedWatchedSources.isEmpty())

        // It runs on the injected dispatcher instead, once that side
        // advances.
        ioDispatcher.scheduler.advanceUntilIdle()
        assertEquals(
            listOf(listOf(omronSource.copy(watchPresence = true))),
            syncedWatchedSources,
        )
        // The row state is still the initial one: nothing published yet.
        assertTrue(vm.watchProblems.value.orEmpty().isEmpty())
    }

    @Test
    fun `the entry sync's unobservable result still reaches the row state`() {
        store.sources = listOf(omronSource.copy(watchPresence = true))
        unobservableResult = listOf("id-1")
        val vm = newViewModel()

        // Before the sync reports (main drained, injected dispatcher not
        // yet advanced) the row keeps its initial state - no flicker to
        // "off plus failure" ahead of the truth.
        testDispatcher.scheduler.advanceUntilIdle()
        val rowBefore = vm.presenceWatchRowUi(store.sources.single())
        assertTrue(rowBefore.checked)
        assertFalse(rowBefore.failed)

        pumpWatchSyncs()

        // After the hop back the outcome is published and the row tells
        // the truth it always told - off plus failure.
        assertTrue(vm.watchProblems.value.orEmpty().contains("id-1"))
        val rowAfter = vm.presenceWatchRowUi(store.sources.single())
        assertFalse(rowAfter.checked)
        assertTrue(rowAfter.failed)
    }

    @Test
    fun `a sync that throws past its never-throws contract never escapes construction`() {
        store.sources = listOf(omronSource.copy(watchPresence = true))
        syncExplodes = true
        val vm = newViewModel()

        // Reaching the assertions at all is half the proof: the thrown
        // exception must not escape into the scope (or the test). And
        // nothing is published - the row keeps its initial state.
        pumpWatchSyncs()

        assertTrue(vm.watchProblems.value.orEmpty().isEmpty())
        assertFalse(vm.presenceWatchRowUi(store.sources.single()).failed)
    }

    @Test
    fun `a ViewModel cleared while the entry sync is in flight publishes nothing and throws nothing`() {
        store.sources = listOf(omronSource.copy(watchPresence = true))
        unobservableResult = listOf("id-1")
        val viewModelStore = ViewModelStore()
        val vm = ViewModelProvider(
            viewModelStore,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = newViewModel() as T
            },
        )[SourcesViewModel::class.java]

        // The sync is parked between its main-side launch and its
        // controller call when the ViewModel goes away.
        testDispatcher.scheduler.advanceUntilIdle()
        viewModelStore.clear()

        // Reaching the assertions is the proof: the cancellation never
        // escapes, and the cancelled publish never lands.
        pumpWatchSyncs()
        assertTrue(vm.watchProblems.value.orEmpty().isEmpty())
        assertFalse(vm.presenceWatchRowUi(store.sources.single()).failed)
    }

    // ------------------------------------------------------------------ //
    //  String parity (both locales carry the same keys)                  //
    //  ------------------------------------------------------------------ //

    @Test
    fun `english and russian string keys are in parity`() {
        val en = stringKeys("values")
        val ru = stringKeys("values-ru")

        assertEquals("every English key has a Russian twin", en, ru)
    }

    /** The name attributes of one locale's strings.xml (module dir or repo root). */
    private fun stringKeys(localeDir: String): Set<String> {
        val file = listOf(File("src/main/res"), File("app/src/main/res"))
            .map { File(it, "$localeDir/strings.xml") }
            .firstOrNull { it.isFile }
            ?: error("strings.xml not found for $localeDir")
        val namePattern = Regex("""<string\s+name="([^"]+)"""")
        return namePattern.findAll(file.readText())
            .mapTo(mutableSetOf()) { it.groupValues[1] }
    }
}
