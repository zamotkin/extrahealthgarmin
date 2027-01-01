package com.zamotkin.extrahealthgarmin.ui.screens.devices

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.zamotkin.extrahealthgarmin.devices.SourceRegistry
import com.zamotkin.extrahealthgarmin.devices.api.BpSourceType
import com.zamotkin.extrahealthgarmin.devices.api.SyncMode
import com.zamotkin.extrahealthgarmin.devices.presence.PresenceWatchRearm
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSource
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSourceStore
import com.zamotkin.extrahealthgarmin.health.HealthSyncWiring
import com.zamotkin.extrahealthgarmin.omron.data.BloodPressureDatabase
import com.zamotkin.extrahealthgarmin.omron.data.OmronBpRepository
import kotlinx.coroutines.launch

/** Outcome of a confirmed delete-readings action. */
enum class DeleteReadingsResult { DELETED, FAILED }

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
 * Measurements source card into the source detail ([setAutoSync]). Epic
 * tefal2garmin-w48 (task w48.2) added the presence-watch hooks: removal
 * forgets the source's watch ([forgetPresenceWatch], next to the bond
 * removal) and autosync changes re-sync the observed set
 * ([resyncPresenceWatch]) - both injected lambdas, wired in the factory to
 * the process-wide PresenceWatchRearm.
 */
class SourcesViewModel(
    private val registry: SourceRegistry,
    private val store: ConnectedSourceStore,
    private val bpRepository: OmronBpRepository,
    private val removeDeviceBond: (address: String) -> Unit = {},
    private val forgetPresenceWatch: (source: ConnectedSource) -> Unit = {},
    private val resyncPresenceWatch: () -> Unit = {},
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
     * its load and its save. A BLE source's OS bond goes with it (owner
     * request, bug tefal2garmin-20e follow-up): a leftover bond makes the
     * next pairing of the same device run on a desynced link (the device
     * answers PIN_OR_KEY_MISSING and refuses program mode), so "remove" is
     * the clean start-over it reads as. Bondless singleton sources pass no
     * address and skip it.
     */
    fun remove(id: String): Boolean {
        val source = store.load().firstOrNull { it.id == id }
        val removed = store.remove(id)
        if (removed) {
            source?.address?.let(removeDeviceBond)
            // Epic tefal2garmin-w48, RB5: removing the source stops its
            // presence watch and revokes the association (best-effort, like
            // the bond removal above - a dead system service must not fail
            // the removal). The whole ROW goes over: the controller works by
            // address and guards shared-address twins by id.
            source?.let(forgetPresenceWatch)
            refresh()
        }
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
        if (saved) {
            // Epic tefal2garmin-w48, RB5: autosync off turns the watch off
            // (and back on when re-enabled) - the observed set is recomputed
            // from the store, so this works even when the flag was flipped
            // through the store API rather than this ViewModel.
            resyncPresenceWatch()
            refresh()
        }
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
                    dao = BloodPressureDatabase.get(application).dao(),
                    onError = { e -> Log.w(TAG, "BP repository failure: ${e.message}") },
                ),
                // Owner request (bug tefal2garmin-20e follow-up): removing a
                // BLE source drops its OS bond too, so re-adding the device
                // starts from a clean pairing dance instead of a desynced
                // link. removeBond is a hidden API - reflection, best
                // effort, never fails the removal.
                removeDeviceBond = { address ->
                    try {
                        val adapter = (application.getSystemService(Context.BLUETOOTH_SERVICE)
                            as android.bluetooth.BluetoothManager).adapter
                        val device = adapter.getRemoteDevice(address)
                        val removeBond = device.javaClass.getMethod("removeBond")
                        val ok = removeBond.invoke(device) as? Boolean ?: true
                        Log.i(TAG, "removeBond -> $ok")
                    } catch (e: Exception) {
                        Log.w(TAG, "removeBond failed: ${e.javaClass.simpleName}")
                    }
                },
                // Epic tefal2garmin-w48, task w48.2: the presence-watch
                // hooks share the process-wide controller
                // (PresenceWatchRearm.controller memoizes it - a second
                // instance would lose track of what is already observed).
                forgetPresenceWatch = { source ->
                    PresenceWatchRearm.controller(application).forget(source)
                },
                resyncPresenceWatch = { PresenceWatchRearm.rearm(application) },
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }

    private companion object {
        private const val TAG = "SourcesViewModel"
    }
}
