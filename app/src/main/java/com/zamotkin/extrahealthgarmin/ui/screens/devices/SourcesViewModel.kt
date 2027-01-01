package com.zamotkin.extrahealthgarmin.ui.screens.devices

import android.app.Application
import android.content.Context
import android.content.IntentSender
import android.util.Log
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.zamotkin.extrahealthgarmin.devices.SourceRegistry
import com.zamotkin.extrahealthgarmin.devices.api.BleBpSourceType
import com.zamotkin.extrahealthgarmin.devices.api.BpSourceType
import com.zamotkin.extrahealthgarmin.devices.api.SyncMode
import com.zamotkin.extrahealthgarmin.devices.presence.AssociationFlow
import com.zamotkin.extrahealthgarmin.devices.presence.AssociationOutcome
import com.zamotkin.extrahealthgarmin.devices.presence.PresenceWatchAvailability
import com.zamotkin.extrahealthgarmin.devices.presence.PresenceWatchPolicy
import com.zamotkin.extrahealthgarmin.devices.presence.PresenceWatchRearm
import com.zamotkin.extrahealthgarmin.devices.presence.SystemCompanionPresenceApi
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSource
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSourceStore
import com.zamotkin.extrahealthgarmin.health.HealthSyncWiring
import com.zamotkin.extrahealthgarmin.omron.data.BloodPressureDatabase
import com.zamotkin.extrahealthgarmin.omron.data.OmronBpRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Outcome of a confirmed delete-readings action. */
enum class DeleteReadingsResult { DELETED, FAILED }

/** The presence-watch row's render state for one source (task w48.3). */
data class PresenceWatchRowUi(
    /** BLE source on a supporting system - false hides the whole row. */
    val visible: Boolean,
    /** Automatic upload on - the row's only enable condition (epic RB3). */
    val enabled: Boolean,
    /** The stored flag, forced off while the source renders as a problem. */
    val checked: Boolean,
    /** The failure helper text is shown (unobservable, or the dialog said no). */
    val failed: Boolean,
)

/**
 * The ViewModel's seam over one association attempt flow (epic
 * tefal2garmin-w48, task w48.3): production wraps a single
 * [AssociationFlow] held for the ViewModel's lifetime - the flow instance
 * must outlive the system dialog, because the dialog's activity result is
 * routed back into it. The JVM tests fake this interface: the SDK manager
 * cannot be faked on the plain JVM (same reason AssociationFlowTest drives
 * the flow's session directly).
 */
interface WatchAssociation {

    /** See [AssociationFlow.begin]; [onOutcome] fires exactly once per attempt. */
    fun begin(
        address: String,
        displayName: String,
        launchDialog: (IntentSender) -> Unit,
        onOutcome: (AssociationOutcome) -> Unit,
    )

    /** Routes the dialog's activity result into the open attempt. */
    fun onDialogResult(resultCode: Int)

    /** Whether a [begin] attempt is still open (no outcome delivered yet). */
    fun hasOpenAttempt(): Boolean

    /**
     * Maps a dialog result no [begin] attempt is open for - the
     * process-death path, where the verdict must still finish the flow.
     */
    fun mapDialogResult(resultCode: Int, address: String): AssociationOutcome
}

/** [WatchAssociation] over one [AssociationFlow] instance. */
class FlowWatchAssociation(private val flow: AssociationFlow) : WatchAssociation {

    private var open = false

    override fun begin(
        address: String,
        displayName: String,
        launchDialog: (IntentSender) -> Unit,
        onOutcome: (AssociationOutcome) -> Unit,
    ) {
        open = true
        flow.begin(address, displayName, launchDialog) { outcome ->
            open = false
            onOutcome(outcome)
        }
    }

    override fun onDialogResult(resultCode: Int) = flow.onDialogResult(resultCode)

    override fun hasOpenAttempt(): Boolean = open

    override fun mapDialogResult(resultCode: Int, address: String): AssociationOutcome =
        AssociationFlow.mapDialogResult(resultCode, address)
}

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
 * the process-wide PresenceWatchRearm. Task w48.3 added the per-source
 * presence-watch setting ([setWatchPresence]): the row state
 * ([presenceWatchRowUi]), the turn-on protocol over the injected
 * [WatchAssociation] seam (an existing association saves silently; none
 * asks the system through exactly one dialog, and the flag moves only on
 * approval - RB3), and the dialog-result routing
 * ([deliverWatchDialogResult]) that stays correct across rotation and
 * process death. Opening the screen only ever SYNCS what is already
 * stored ([syncPresenceWatchFromStore]) - never an association.
 * Task w48.8 (the range review) moved that sync - and the syncs after a
 * turn-off or an approval - off the main thread: they run on an injected
 * dispatcher and publish their outcome from the coroutine; only the
 * tap-path association query stays synchronous, keeping the single-flight
 * guard sound.
 */
class SourcesViewModel(
    private val registry: SourceRegistry,
    private val store: ConnectedSourceStore,
    private val bpRepository: OmronBpRepository,
    private val removeDeviceBond: (address: String) -> Unit = {},
    private val forgetPresenceWatch: (source: ConnectedSource) -> Unit = {},
    private val resyncPresenceWatch: () -> Unit = {},
    private val presenceWatchAvailability: () -> Boolean = { false },
    private val hasWatchAssociation: (address: String) -> Boolean = { false },
    private val syncWatchedSources: (watched: List<ConnectedSource>) -> List<String> = { emptyList() },
    private val watchSyncDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val watchAssociation: WatchAssociation,
) : ViewModel() {

    private val _sources = MutableLiveData<List<ConnectedSource>>()
    val sources: LiveData<List<ConnectedSource>> = _sources

    private val _deleteResult = MutableLiveData<DeleteReadingsResult?>()
    /** Outcome of the last confirmed delete; null until one ran. */
    val deleteResult: LiveData<DeleteReadingsResult?> = _deleteResult

    /**
     * Source ids whose watch row shows the failure text: the unobservable
     * ids of the last sync plus the sources whose association attempt was
     * cancelled or failed. Both render as "switch off + explanation".
     */
    private val _watchProblems = MutableLiveData<Set<String>>(emptySet())
    val watchProblems: LiveData<Set<String>> = _watchProblems

    /** The unobservable ids the last direct sync reported (replaced wholesale). */
    private var unobservableIds: Set<String> = emptySet()

    /**
     * Serializes the direct watch syncs [syncPresenceWatchFromStore]
     * launches (task w48.8): the coroutines take turns through
     * read-sync-publish, so a later tap's outcome is never overwritten by
     * an earlier pass completing out of order on the IO pool - the last
     * call wins, exactly as the synchronous calls did. The re-arm chain's
     * own mutex, same style and same reason.
     */
    private val watchSyncMutex = Mutex()

    /** Sources whose association attempt ended without an approval. */
    private val failedAssociationIds = mutableSetOf<String>()

    /**
     * The source whose system dialog is out - the single-flight key: the
     * dialog's result is delivered against this id, and while an attempt
     * is open no second association is begun. A leftover id with NO open
     * attempt is stale (the dialog's result was lost); the next turn-on
     * tap recovers it instead of being swallowed forever.
     */
    private var dialogOutSourceId: String? = null

    /** One availability verdict per ViewModel (stable for the process). */
    private val presenceWatchSupported: Boolean by lazy { presenceWatchAvailability() }

    init {
        refresh()
        syncPresenceWatchFromStore()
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
        val saved = store.update(sourceId) {
            // Epic tefal2garmin-w48, RB5 + task w48.3: autosync off clears
            // the watch flag in the SAME row update, so the row shows the
            // truth after a restart (turning upload back on does not
            // resurrect the watch - the user re-taps the setting).
            it.copy(autoSync = enabled, watchPresence = enabled && it.watchPresence)
        }
        if (saved) {
            // The observed set is recomputed from the store, so this works
            // even when the flag was flipped through the store API rather
            // than this ViewModel.
            resyncPresenceWatch()
            if (!enabled) {
                // A source that no longer uploads has nothing to report.
                unobservableIds -= sourceId
                failedAssociationIds.remove(sourceId)
                pushWatchProblems()
            }
            refresh()
        }
        return saved
    }

    // ------------------------------------------------------------------ //
    //  Presence-watch setting (epic tefal2garmin-w48, task w48.3)        //
    // ------------------------------------------------------------------ //

    /**
     * The watch row's render state for one stored source: visible only for
     * BLE sources on systems that can observe companion presence, enabled
     * only while automatic upload is on, checked per the stored flag -
     * except a source the controller reports as unobservable renders OFF
     * with [failed] set (the association was revoked in system settings
     * while the flag stayed on), and so does a cancelled or failed
     * association attempt. The screen passes its observed
     * [watchProblems] value so the row recomposes when the set moves;
     * callers without an observation get the live value.
     */
    fun presenceWatchRowUi(
        source: ConnectedSource,
        problems: Set<String> = _watchProblems.value.orEmpty(),
    ): PresenceWatchRowUi {
        val ble = source.address != null &&
            registry.type(source.sourceTypeId) is BleBpSourceType
        return PresenceWatchRowUi(
            visible = ble && presenceWatchSupported,
            enabled = source.autoSync,
            checked = source.watchPresence && source.id !in problems,
            failed = source.id in problems,
        )
    }

    /**
     * The watch row's switch (task w48.3, epic RB3). Turning OFF saves the
     * flag as false and syncs. Turning ON does nothing while automatic
     * upload is off (the row is disabled); with an association already
     * held for the source's address it saves the flag and syncs silently -
     * no dialog; otherwise it asks the system for the association through
     * exactly one dialog ([launchDialog] receives the system dialog's
     * IntentSender and must launch it for result) and only an approval
     * saves the flag. A cancellation or failure leaves the flag false and
     * marks the row's failure text. A turn-on tap also recovers a routing
     * id a lost dialog result left stale. The only caller is the user's
     * tap.
     */
    fun setWatchPresence(
        source: ConnectedSource,
        enabled: Boolean,
        launchDialog: (IntentSender) -> Unit,
    ) {
        if (!enabled) {
            val saved = store.update(source.id) { it.copy(watchPresence = false) }
            if (saved) {
                refresh()
                syncPresenceWatchFromStore()
            }
            return
        }
        if (!presenceWatchSupported) return
        if (!source.autoSync) return // RB3: the row is disabled - nothing to turn on
        val address = source.address ?: return
        // This association query deliberately stays on the tap's thread
        // (task w48.8, fix 2): it gates the synchronous single-flight
        // protocol below, and moving it behind a dispatcher would let two
        // quick taps both pass the open-attempt guard (RB3 pins exactly
        // one dialog).
        if (hasWatchAssociation(address)) {
            saveWatchFlagAndSync(source.id)
            return
        }
        // One association request at a time: an open attempt blocks the
        // next tap (two quick taps while the dialog is really out still
        // produce one request). A routing id left over WITHOUT an open
        // attempt is stale - the dialog's result was lost (the host
        // activity finished while the dialog was out) or fired without
        // one (the API 33+ association-created side channel) - so the tap
        // retargets it and a fresh attempt begins instead of every later
        // tap being silently swallowed for the ViewModel's lifetime.
        if (watchAssociation.hasOpenAttempt()) return
        dialogOutSourceId = source.id
        watchAssociation.begin(address, source.name, launchDialog) { outcome ->
            handleWatchAssociationOutcome(source.id, outcome)
        }
    }

    /**
     * The system dialog's activity result, delivered by the screen's
     * launcher (the screen's remembered state names the source, so the
     * result finds its owner after rotation AND after process death). For
     * an attempt this ViewModel began, the flow's own session decides - a
     * no-op when the outcome already beat the dialog result (the API 33+
     * association-created side channel). An attempt this ViewModel never
     * saw (process death ate it while the dialog stayed open) is finished
     * from the system's own verdict: an approval still saves the flag.
     */
    fun deliverWatchDialogResult(sourceId: String, resultCode: Int) {
        if (dialogOutSourceId == sourceId) {
            dialogOutSourceId = null
            watchAssociation.onDialogResult(resultCode)
            return
        }
        if (watchAssociation.hasOpenAttempt()) return // not ours to finish
        val source = store.load().firstOrNull { it.id == sourceId } ?: return
        handleWatchAssociationOutcome(
            sourceId,
            watchAssociation.mapDialogResult(resultCode, source.address.orEmpty()),
        )
    }

    /**
     * Reconciles the observed set with what the store says should be
     * watched and records the unobservable ids for the row state. Pure
     * observation bookkeeping - no association is ever created here (the
     * epic's screen-open anti-pattern), so opening the screen is safe.
     *
     * OFF THE MAIN THREAD (task w48.8, fix 1): the controller's
     * synchronous sync is binder IPC per watched source and can wait on
     * the controller's state lock while a background re-arm holds it, so
     * the store read and the sync run on the injected
     * [watchSyncDispatcher] and the outcome publishes from the coroutine
     * (construction, turn-off and approval all land here). The row keeps
     * its current state until the result arrives - no flicker; a
     * ViewModel cleared mid-flight cancels the publish; a seam throwing
     * past its never-throws contract is swallowed, never escaping into
     * the scope.
     */
    private fun syncPresenceWatchFromStore() {
        if (!presenceWatchSupported) return
        viewModelScope.launch {
            watchSyncMutex.withLock {
                val unobservable = try {
                    withContext(watchSyncDispatcher) {
                        syncWatchedSources(
                            PresenceWatchPolicy.watched(store.load(), available = true)
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The seam broke past its never-throws contract: keep
                    // the last state and let the next sync retry.
                    return@withLock
                }
                unobservableIds = unobservable.toSet()
                pushWatchProblems()
            }
        }
    }

    private fun handleWatchAssociationOutcome(sourceId: String, outcome: AssociationOutcome) {
        when (outcome) {
            is AssociationOutcome.Associated -> saveWatchFlagAndSync(sourceId)

            is AssociationOutcome.Cancelled,
            is AssociationOutcome.Failed,
            -> {
                // Cancelled arrives only through the dialog result, which
                // clears the routing key itself; a Failed attempt must
                // never leave a dialog flagged out (the pre-dialog and
                // launch-failure paths deliver no result at all).
                if (outcome is AssociationOutcome.Failed) dialogOutSourceId = null
                failedAssociationIds.add(sourceId)
                pushWatchProblems()
            }
        }
    }

    /**
     * Saves the flag as true and syncs - only when the row still exists:
     * the row-atomic update returns false for a source removed elsewhere,
     * so a late verdict cannot resurrect a deleted row. The stream re-reads
     * the store either way: a verdict for a row that vanished meanwhile
     * must not leave its ghost on screen.
     */
    private fun saveWatchFlagAndSync(sourceId: String) {
        val saved = store.update(sourceId) { it.copy(watchPresence = true) }
        if (saved) {
            failedAssociationIds.remove(sourceId)
            syncPresenceWatchFromStore()
        }
        refresh()
    }

    private fun pushWatchProblems() {
        _watchProblems.value = unobservableIds + failedAssociationIds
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
            // Epic tefal2garmin-w48, task w48.3: the presence-watch setting's
            // collaborators. The controller behind the sync seam stays the
            // process-wide one (PresenceWatchRearm.controller memoizes it);
            // the association query rides the same system seam the
            // controller wraps (SystemCompanionPresenceApi over the app's
            // CompanionDeviceManager), and the association dialog flow is
            // held by the ViewModel for its lifetime - one flow instance
            // outlives the dialog it began.
            val presenceApi = SystemCompanionPresenceApi(application)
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
                presenceWatchAvailability = {
                    PresenceWatchAvailability.isSupported(application)
                },
                hasWatchAssociation = presenceApi::hasAssociation,
                syncWatchedSources = { watched ->
                    PresenceWatchRearm.controller(application).sync(watched).unobservable
                },
                // Task w48.8, fix 1: the controller sync (binder IPC per
                // watched source) must not run on the main thread.
                watchSyncDispatcher = Dispatchers.IO,
                watchAssociation = FlowWatchAssociation(AssociationFlow(application)),
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }

    private companion object {
        private const val TAG = "SourcesViewModel"
    }
}
