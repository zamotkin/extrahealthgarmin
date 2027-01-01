package com.zamotkin.extrahealthgarmin.ui.screens.devices

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.zamotkin.extrahealthgarmin.devices.SourceRegistry
import com.zamotkin.extrahealthgarmin.devices.api.SyncMode
import com.zamotkin.extrahealthgarmin.devices.healthconnect.HealthConnectBpSourceType
import com.zamotkin.extrahealthgarmin.devices.omron.OmronBleSourceType
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSource
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSourceStore
import com.zamotkin.extrahealthgarmin.devices.store.FileConnectedSourceStore
import com.zamotkin.extrahealthgarmin.omron.ble.PairingKeyHex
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
 * detail ([SourcesViewModel.setAutoSync]). The registry is the real one
 * (plain-JVM objects, same as SourceRegistryTest); the store is a hand
 * fake.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SourcesViewModelTest {

    @get:Rule
    val instantExecutorRule = InstantTaskExecutorRule()

    private val testDispatcher = StandardTestDispatcher()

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

    private fun newViewModel(): SourcesViewModel = SourcesViewModel(
        registry = SourceRegistry(listOf(OmronBleSourceType, HealthConnectBpSourceType)),
        store = store,
        bpRepository = repository
    )

    // ------------------------------------------------------------------ //
    //  Pairing-key import (bug tefal2garmin-20e)                         //
    //  The monitor remembers one host key: the repair for a rejected     //
    //  generated key is importing the other installation's key.          //
    // ------------------------------------------------------------------ //

    private val importedKeys = mutableListOf<Pair<String, ByteArray>>()

    private fun newImportViewModel(storeSucceeds: Boolean = true): SourcesViewModel =
        SourcesViewModel(
            registry = SourceRegistry(listOf(OmronBleSourceType, HealthConnectBpSourceType)),
            store = store,
            bpRepository = repository,
            storeImportedPairingKey = { typeId, key ->
                importedKeys += typeId to key
                storeSucceeds
            },
        )

    @Test
    fun `import stores the parsed key for an importable source`() {
        val vm = newImportViewModel()
        vm.importPairingKey("id-1", " 00112233445566778899aabbccddeEFF ")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, importedKeys.size)
        assertEquals("omron-ble", importedKeys[0].first)
        // Whitespace and case tolerated on the way in, canonical lowercase out.
        assertEquals("00112233445566778899aabbccddeeff", PairingKeyHex.format(importedKeys[0].second))
        assertEquals(ImportKeyResult.IMPORTED, vm.importKeyResult.value)
    }

    @Test
    fun `import rejects malformed hex without touching the key store`() {
        val vm = newImportViewModel()
        vm.importPairingKey("id-1", "not-hex-at-all")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(ImportKeyResult.INVALID_KEY, vm.importKeyResult.value)
        assertTrue(importedKeys.isEmpty())
    }

    @Test
    fun `import is not offered for sources without the capability`() {
        val vm = newImportViewModel()
        // id-2 is the Health Connect singleton - keyless, never importable.
        vm.importPairingKey("id-2", "00112233445566778899aabbccddeeff")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(ImportKeyResult.NOT_IMPORTABLE, vm.importKeyResult.value)
        assertTrue(importedKeys.isEmpty())
    }

    @Test
    fun `import of an unknown source id is not importable`() {
        val vm = newImportViewModel()
        vm.importPairingKey("missing", "00112233445566778899aabbccddeeff")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(ImportKeyResult.NOT_IMPORTABLE, vm.importKeyResult.value)
        assertTrue(importedKeys.isEmpty())
    }

    @Test
    fun `import reports a failed key-store write`() {
        val vm = newImportViewModel(storeSucceeds = false)
        vm.importPairingKey("id-1", "00112233445566778899aabbccddeeff")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, importedKeys.size) // the write was attempted
        assertEquals(ImportKeyResult.STORE_FAILED, vm.importKeyResult.value)
    }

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
}
