package com.zamotkin.extrahealthgarmin.ui.screens.devices

import android.app.Application
import android.util.Log
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.zamotkin.extrahealthgarmin.devices.SourceRegistry
import com.zamotkin.extrahealthgarmin.devices.api.BpSourceType
import com.zamotkin.extrahealthgarmin.devices.api.SyncMode
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSource
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSourceStore
import com.zamotkin.extrahealthgarmin.health.HealthSyncWiring
import com.zamotkin.extrahealthgarmin.omron.ble.PairingKeyHex
import com.zamotkin.extrahealthgarmin.omron.data.OmronBpRepository
import com.zamotkin.extrahealthgarmin.ui.screens.measurements.MeasurementsViewModelFactory
import com.zamotkin.extrahealthgarmin.devices.omron.OmronBleSourceType
import kotlinx.coroutines.launch

/** Outcome of a confirmed delete-readings action. */
enum class DeleteReadingsResult { DELETED, FAILED }

/**
 * Outcome of a pairing-key import (bug tefal2garmin-20e): the typed hex
 * parsed and was stored ([IMPORTED]), the input was not 32 hex characters
 * ([INVALID_KEY]), the source's type does not offer imports at all
 * ([NOT_IMPORTABLE]), or the key store write failed ([STORE_FAILED]).
 */
enum class ImportKeyResult { IMPORTED, INVALID_KEY, NOT_IMPORTABLE, STORE_FAILED }

/**
 * Backs the connected-sources list and detail screens (task
 * tefal2garmin-app-redesign-v3-xlg.3): loads [ConnectedSourceStore] into
 * LiveData and removes a confirmed source. Removal touches ONLY the
 * connection - readings already stored in the Room database are kept (the
 * spec pins this: family history stays, only the link goes). Task xlg.5
 * added the per-source sync-mode switch ([setSyncMode]) the detail
 * screen's History/Current toggle drives. Task ui-settings-restructure
 * (epic minimalist-ui-restructure) relocated the destructive readings
 * management from the Settings top level into the source detail, so the
 * confirmed delete flows ([deleteReadingsForUser] / [deleteAllReadings])
 * live here too - the same never-throws [OmronBpRepository] calls the old
 * SettingsViewModel routed to, not a second implementation. Task
 * ui-measurements-slim relocated the per-source autosync toggle from the
 * Measurements source card into the source detail ([setAutoSync]).
 */
class SourcesViewModel(
    private val registry: SourceRegistry,
    private val store: ConnectedSourceStore,
    private val bpRepository: OmronBpRepository,
    private val storeImportedPairingKey: (typeId: String, key: ByteArray) -> Boolean = { _, _ -> false },
) : ViewModel() {

    private val _sources = MutableLiveData<List<ConnectedSource>>()
    val sources: LiveData<List<ConnectedSource>> = _sources

    private val _deleteResult = MutableLiveData<DeleteReadingsResult?>()
    /** Outcome of the last confirmed delete; null until one ran. */
    val deleteResult: LiveData<DeleteReadingsResult?> = _deleteResult

    init {
        refresh()
    }

    /** Re-reads the store (first entry and every return to the screen). */
    fun refresh() {
        _sources.value = store.load()
    }

    /** The registry type behind a stored source, or null for an unknown id. */
    fun typeOf(sourceTypeId: String): BpSourceType? = registry.type(sourceTypeId)

    /**
     * Removes one connected source after the user confirmed. True when the
     * store was updated; false when the write failed or the id is unknown -
     * the store's never-throws contract holds here too. The write is the
     * store's row-atomic [ConnectedSourceStore.remove] (task xlg.16): the
     * old whole-list save could silently revert a row-level write (anchor,
     * fallback flag, mode toggle) a background read pass landed between
     * its load and its save.
     */
    fun remove(id: String): Boolean {
        val removed = store.remove(id)
        if (removed) refresh()
        return removed
    }

    /**
     * Switches [sourceId]'s sync mode (task tefal2garmin-app-redesign-v3-
     * xlg.5, epic R5): the History/Current toggle in the source detail.
     * The mode must be one the source TYPE supports - a Current-only
     * source (Health Connect) never takes History - and the write goes
     * through [ConnectedSourceStore.update] so it cannot lose a concurrent
     * anchor write of a background read. True when the store holds the new
     * mode (a no-op counts); false when the id is unknown, the type does
     * not support the mode, or the write failed - the old mode stays.
     */
    fun setSyncMode(sourceId: String, syncMode: SyncMode): Boolean {
        val source = store.load().firstOrNull { it.id == sourceId } ?: return false
        val supported = registry.type(source.sourceTypeId)
            ?.capabilities
            ?.supportedSyncModes
            // Unknown type: nothing to validate the request against, and
            // the detail screen renders no toggle for it either.
            ?: return false
        if (syncMode !in supported) return false
        if (source.syncMode == syncMode) return true // already stored - no write
        val saved = store.update(sourceId) { it.copy(syncMode = syncMode) }
        if (saved) refresh()
        return saved
    }

    /**
     * Switches [sourceId]'s per-source autosync flag (task
     * ui-measurements-slim, epic minimalist-ui-restructure): the toggle the
     * Measurements source card owned before, relocated into the source
     * detail. Same routing as every row-level change here - the store's
     * row-atomic [ConnectedSourceStore.update], not a second
     * implementation - so a concurrent anchor write of a background pass
     * cannot be lost. True when the store holds the new value; false when
     * the id is unknown or the write failed - the old flag stays.
     */
    fun setAutoSync(sourceId: String, enabled: Boolean): Boolean {
        val saved = store.update(sourceId) { it.copy(autoSync = enabled) }
        if (saved) refresh()
        return saved
    }

    // ------------------------------------------------------------------ //
    //  Destructive readings management                                   //
    // ------------------------------------------------------------------ //

    /**
     * Confirmed "delete readings by user": deletes every stored reading of
     * [userSlot] (the other slot's rows are untouched) through the
     * never-throws repository. Garmin-uploaded readings are NOT removed
     * there. The outcome lands on [deleteResult].
     */
    fun deleteReadingsForUser(userSlot: Int) {
        viewModelScope.launch {
            setDeleteResult(if (bpRepository.deleteForUser(userSlot)) {
                DeleteReadingsResult.DELETED
            } else {
                DeleteReadingsResult.FAILED
            })
        }
    }

    /**
     * Confirmed "delete all readings": deletes every stored reading through
     * the never-throws repository. Garmin-uploaded readings are NOT removed
     * there. The outcome lands on [deleteResult].
     */
    fun deleteAllReadings() {
        viewModelScope.launch {
            setDeleteResult(if (bpRepository.deleteAll()) {
                DeleteReadingsResult.DELETED
            } else {
                DeleteReadingsResult.FAILED
            })
        }
    }

    private fun setDeleteResult(result: DeleteReadingsResult) {
        _deleteResult.value = result
    }

    // ------------------------------------------------------------------ //
    //  Pairing-key import (bug tefal2garmin-20e)                         //
    // ------------------------------------------------------------------ //

    private val _importKeyResult = MutableLiveData<ImportKeyResult?>()

    /** Outcome of the last import attempt; null until one ran. */
    val importKeyResult: LiveData<ImportKeyResult?> = _importKeyResult

    private companion object {
        private const val TAG = "SourcesViewModel"
    }

    /**
     * Replaces the stored pairing key of [sourceId]'s type with the typed
     * 32-hex-character key of ANOTHER installation (the monitor remembers
     * one host key, so moving to a new phone or away from a vendor app
     * means carrying the old key over - the generated one is refused).
     * Renders only for [importablePairingKey] types; the key file is shared
     * per type, so one import repairs every source of that type and the
     * next read pass picks the new key up (a fresh store is built per
     * pass). The outcome lands on [importKeyResult].
     */
    fun importPairingKey(sourceId: String, hex: String) {
        Log.i(TAG, "importPairingKey: sourceId=$sourceId hexLen=${hex.length}")
        viewModelScope.launch {
            val source = store.load().firstOrNull { it.id == sourceId }
            val importable = source?.let {
                registry.type(it.sourceTypeId)?.capabilities?.importablePairingKey
            } == true
            _importKeyResult.value = if (source == null || !importable) {
                Log.i(TAG, "importPairingKey: not importable (source=${source?.id})")
                ImportKeyResult.NOT_IMPORTABLE
            } else {
                val key = PairingKeyHex.parse(hex)
                when {
                    key == null -> ImportKeyResult.INVALID_KEY
                    storeImportedPairingKey(source.sourceTypeId, key) -> {
                        Log.i(TAG, "importPairingKey: imported ${key.size}B key")
                        ImportKeyResult.IMPORTED
                    }
                    else -> ImportKeyResult.STORE_FAILED
                }
            }
        }
    }
}

/**
 * Manual wiring for [SourcesViewModel] (no DI framework - same style as
 * ui.MainViewModelFactory): the real registry, the app's shared
 * connected-source store, and the never-throws repository over the
 * process-wide Room database (owned by [MeasurementsViewModelFactory] - one
 * SQLite connection must serve every caller; the same wiring
 * SettingsViewModelFactory used before the destructive actions moved here).
 */
@Suppress("UNCHECKED_CAST")
class SourcesViewModelFactory(
    private val application: Application,
) : ViewModelProvider.Factory {

    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(SourcesViewModel::class.java)) {
            return SourcesViewModel(
                registry = HealthSyncWiring.sourceRegistry(),
                store = HealthSyncWiring.connectedSourceStore(application),
                bpRepository = OmronBpRepository(
                    dao = MeasurementsViewModelFactory.database(application).dao(),
                    onError = { e -> Log.w(TAG, "BP repository failure: ${e.message}") },
                ),
                // Bug tefal2garmin-20e: the key import writes the same
                // encrypted file every omron read unlocks with
                // (OmronBleSourceType.storePairingKey); omron-ble is the
                // only importable type today - a future second one
                // dispatches on the type id here, same as the add-source
                // flow's key seams.
                storeImportedPairingKey = { _, key ->
                    try {
                        OmronBleSourceType.storePairingKey(application, key)
                        true
                    } catch (e: Exception) {
                        Log.w(TAG, "Pairing key import failed: ${e.message}")
                        false
                    }
                },
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }

    private companion object {
        private const val TAG = "SourcesViewModel"
    }
}
