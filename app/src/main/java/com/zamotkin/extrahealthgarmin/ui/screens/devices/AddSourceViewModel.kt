package com.zamotkin.extrahealthgarmin.ui.screens.devices

import android.app.Application
import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.zamotkin.extrahealthgarmin.R
import com.zamotkin.extrahealthgarmin.devices.SourceRegistry
import com.zamotkin.extrahealthgarmin.devices.api.BleBpSourceType
import com.zamotkin.extrahealthgarmin.devices.api.BleSourceScanner
import com.zamotkin.extrahealthgarmin.devices.api.BpSourceType
import com.zamotkin.extrahealthgarmin.devices.api.DiscoveredBleDevice
import com.zamotkin.extrahealthgarmin.devices.api.SyncMode
import com.zamotkin.extrahealthgarmin.devices.api.UserAttribution
import com.zamotkin.extrahealthgarmin.devices.ble.BleServiceScanner
import com.zamotkin.extrahealthgarmin.devices.omron.OmronBleSource
import com.zamotkin.extrahealthgarmin.devices.omron.OmronBleSourceType
import com.zamotkin.extrahealthgarmin.omron.ble.FileKeyPersistence
import com.zamotkin.extrahealthgarmin.omron.ble.KeystoreAesPairingKeyCrypto
import com.zamotkin.extrahealthgarmin.omron.ble.OmronBleClient
import com.zamotkin.extrahealthgarmin.omron.ble.OmronBleResult
import com.zamotkin.extrahealthgarmin.omron.ble.OmronKeyStore
import java.io.File
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSource
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSourceStore
import com.zamotkin.extrahealthgarmin.health.HealthPermissions
import com.zamotkin.extrahealthgarmin.health.HealthSyncWiring
import com.zamotkin.extrahealthgarmin.omron.ble.missingPermissions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * One pickable source type in the add-source flow - the registry's
 * [BpSourceType] flattened to what the picker renders and the save step
 * needs. Carrying the capabilities here (instead of the screens
 * re-consulting the registry) is what keeps the flow capability-driven: the
 * standard 0x1810 driver (task xlg.9) registers its type and the picker,
 * the pair step and the saved defaults follow with no flow changes.
 *
 * @property supportsUserSlots whether readings carry a device user slot
 *   (the one-time pick of task xlg.4 renders for such types)
 * @property userSlots the pickable device user slots, 1-based; empty when
 *   [supportsUserSlots] is false (nothing to configure)
 */
data class SourceTypeOption(
    val typeId: String,
    @StringRes val nameRes: Int,
    val isBle: Boolean,
    val requiresPairingKey: Boolean,
    val supportsUserSlots: Boolean,
    val userSlots: List<Int>,
    val supportedSyncModes: Set<SyncMode>,
)

/**
 * UI state machine of the add-source flow (task
 * tefal2garmin-app-redesign-v3-xlg.3): type picker -> BLE scan -> per-type
 * pair step -> save. Same convention as the app's other UI state machines:
 * the state carries NO user-visible text, only markers - every message is
 * resolved from an R.string by the screen.
 */
sealed interface AddSourceUiState {

    /** Step 1 - pick the source type; [options] mirrors the registry. */
    data class TypePicker(val options: List<SourceTypeOption>) : AddSourceUiState

    /**
     * BLE runtime permissions are missing; [permissions] is the set the
     * screen should request. [denied] marks a refused request - the
     * explanatory retry state (a denial never crashes or hangs silently).
     */
    data class BlePermissionsRequired(
        val option: SourceTypeOption,
        val permissions: List<String>,
        val denied: Boolean = false,
    ) : AddSourceUiState

    /**
     * Scanning for devices of the chosen BLE type. [devices] accumulates
     * live, deduped by address (the first advertisement wins).
     */
    data class Scanning(
        val option: SourceTypeOption,
        val devices: List<DiscoveredBleDevice>,
    ) : AddSourceUiState

    /** Scan stopped; the list stays selectable and a new scan can start. */
    data class Found(
        val option: SourceTypeOption,
        val devices: List<DiscoveredBleDevice>,
    ) : AddSourceUiState

    /**
     * Connect step, shaped by the type's capabilities: [device] is the scan
     * pick (null for singleton sources such as Health Connect); a
     * key-requiring BLE type shows the guided-pairing instructions (the
     * app supplies the key - the user enters nothing); a singleton renders
     * the permission step ([permissionGranted] after the pre-check,
     * [permissionDenied] after a refused grant). SLOTS-attribution types
     * pick their device user once here (task xlg.4): [selectedUserSlot] is
     * the pick, [slotError] marks a save attempted without one.
     */
    data class Pairing(
        val option: SourceTypeOption,
        val device: DiscoveredBleDevice? = null,
        val permissionGranted: Boolean = false,
        val permissionDenied: Boolean = false,
        val selectedUserSlot: Int? = null,
        val slotError: Boolean = false,
    ) : AddSourceUiState

    /**
     * The guided device pairing pass is running (bug tefal2garmin-20e): the
     * app connects, the monitor's SMP Security Request brings up the OS
     * pairing dialog (the user confirms once), and the app-level key is
     * programmed while that completes - so the saved source reads right
     * away instead of failing its first unlock. [keyRef] is the already
     * obtained stored-key reference [persist] writes into the row.
     */
    data class PairingDevice(
        val option: SourceTypeOption,
        val device: DiscoveredBleDevice?,
        val selectedUserSlot: Int?,
        val keyRef: String,
    ) : AddSourceUiState

    /** The ConnectedSource row is being persisted. */
    data object Saving : AddSourceUiState

    /** Saved; [source] is the persisted row. */
    data class Done(val source: ConnectedSource) : AddSourceUiState

    /**
     * Terminal failure. [messageRes] is the localized primary message;
     * [detail] is a raw non-localized diagnostic shown beneath it.
     */
    data class Error(@StringRes val messageRes: Int, val detail: String? = null) : AddSourceUiState
}

/**
 * Drives the add-source flow state machine (task xlg.3). Every environment
 * dependency is an injected seam, so the whole machine is unit-testable
 * with fakes: scanning runs through [BleSourceScanner] (never inside a
 * Composable), persistence through [ConnectedSourceStore], the
 * app-supplied pairing key (task xlg.17) through [obtainPairingKeyRef],
 * permissions through [missingBlePermissions] and [hcBpPermissionGranted].
 *
 * Scan lifecycle: at most one live [BleSourceScanner.ScanSession]; late
 * callbacks after stop are dropped by session generation (a second guard
 * on top of the scanner's own), and [onCleared] - back navigation pops the
 * flow destination - stops the scan so no scanner leaks.
 *
 * Open solely so the unit test can subclass it and simulate [onCleared].
 */
open class AddSourceViewModel(
    private val registry: SourceRegistry,
    private val store: ConnectedSourceStore,
    private val scannerFor: (BleBpSourceType) -> BleSourceScanner?,
    private val missingBlePermissions: () -> List<String>,
    private val hcBpPermissionGranted: suspend () -> Boolean,
    private val obtainPairingKeyRef: (typeId: String) -> String,
    private val guidedPairing: suspend (typeId: String) -> String? = { null },
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val _uiState = MutableLiveData<AddSourceUiState>()
    val uiState: LiveData<AddSourceUiState> = _uiState

    private val typesById: Map<String, BpSourceType> = registry.types.associateBy { it.typeId }

    /** The live scan's session; null while no scan is running. */
    private var scanSession: BleSourceScanner.ScanSession? = null

    /** Bumped on every stop/start - callbacks of a dead generation are dropped. */
    private var scanGeneration = 0

    init {
        _uiState.value = AddSourceUiState.TypePicker(registry.types.map(::asOption))
    }

    // ------------------------------------------------------------------ //
    //  Type picker                                                       //
    // ------------------------------------------------------------------ //

    /** Step 1: the user picked a source type from the picker. */
    fun onSelectOption(option: SourceTypeOption) {
        when (typesById[option.typeId]) {
            is BleBpSourceType -> startBleFlow(option)
            null -> Unit
            else -> startSingletonFlow(option)
        }
    }

    private fun startBleFlow(option: SourceTypeOption) {
        val missing = try {
            missingBlePermissions()
        } catch (e: Exception) {
            // The check is a pure grant lookup - treat a failure as
            // "granted" and let the scanner report an honest error instead.
            Log.w(TAG, "BLE permission check failed: ${e.message}")
            emptyList()
        }
        if (missing.isNotEmpty()) {
            _uiState.value = AddSourceUiState.BlePermissionsRequired(option, missing)
            return
        }
        startScan(option)
    }

    /**
     * Singleton path (Health Connect today): the connect step is the
     * permission grant, so the flow enters the pair step and pre-checks
     * whether the grant is already there (the screen then offers Save
     * instead of a redundant system dialog).
     */
    private fun startSingletonFlow(option: SourceTypeOption) {
        _uiState.value = AddSourceUiState.Pairing(option)
        viewModelScope.launch {
            val granted = try {
                hcBpPermissionGranted()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Health Connect status check failed: ${e.message}")
                false
            }
            val state = _uiState.value as? AddSourceUiState.Pairing ?: return@launch
            if (state.option.typeId == option.typeId) {
                _uiState.value = state.copy(permissionGranted = granted)
            }
        }
    }

    // ------------------------------------------------------------------ //
    //  Permissions                                                       //
    // ------------------------------------------------------------------ //

    /** The permission set the Health Connect grant step asks for. */
    fun hcPermissionsToRequest(): Set<String> = setOf(HealthPermissions.READ_BLOOD_PRESSURE)

    /** BLE runtime-permission result; the scan starts when everything landed. */
    fun onBlePermissionsResult(granted: Map<String, Boolean>) {
        val state = _uiState.value as? AddSourceUiState.BlePermissionsRequired ?: return
        val stillMissing = state.permissions.filter { granted[it] != true }
        if (stillMissing.isEmpty()) {
            startScan(state.option)
        } else {
            _uiState.value = state.copy(permissions = stillMissing, denied = true)
        }
    }

    /** Health Connect grant result: granted => save, refused => explain. */
    fun onHcPermissionsResult(granted: Set<String>) {
        val state = _uiState.value as? AddSourceUiState.Pairing ?: return
        if (state.option.isBle) return
        if (HealthPermissions.READ_BLOOD_PRESSURE in granted) {
            saveSource()
        } else {
            _uiState.value = state.copy(permissionDenied = true)
        }
    }

    /**
     * The Health Connect permission screen could not launch (provider not
     * installed or needs an update) - an honest error instead of a crash;
     * the Home tab keeps the Play Store fallback for that case.
     */
    fun onHcPermissionsUnavailable() {
        _uiState.value = AddSourceUiState.Error(R.string.add_source_hc_unavailable)
    }

    // ------------------------------------------------------------------ //
    //  Scan                                                              //
    // ------------------------------------------------------------------ //

    private fun startScan(option: SourceTypeOption) {
        val type = typesById[option.typeId] as? BleBpSourceType
        val scanner = try {
            type?.let(scannerFor)
        } catch (e: Exception) {
            Log.e(TAG, "Scanner lookup failed", e)
            null
        }
        if (type == null || scanner == null) {
            _uiState.value = AddSourceUiState.Error(
                messageRes = R.string.add_source_scan_error,
                detail = "no scanner for ${option.typeId}"
            )
            return
        }
        stopScanSession()
        val generation = ++scanGeneration
        _uiState.value = AddSourceUiState.Scanning(option, emptyList())
        scanSession = try {
            scanner.start(
                onDevice = { device ->
                    if (generation == scanGeneration) onDeviceFound(device)
                },
                onError = { reason ->
                    if (generation == scanGeneration) onScanError(reason)
                },
            )
        } catch (e: Exception) {
            // The seam promises no throws, but a broken implementation must
            // not kill the flow.
            onScanError(e.message ?: e.javaClass.simpleName)
            null
        }
    }

    private fun onDeviceFound(device: DiscoveredBleDevice) {
        val state = _uiState.value as? AddSourceUiState.Scanning ?: return
        if (state.devices.any { it.address == device.address }) return
        _uiState.value = state.copy(devices = state.devices + device)
    }

    private fun onScanError(reason: String) {
        stopScanSession()
        _uiState.value = AddSourceUiState.Error(
            messageRes = R.string.add_source_scan_error,
            detail = reason
        )
    }

    /** Stops the scan and keeps the found list selectable. */
    fun stopScan() {
        stopScanSession()
        val state = _uiState.value as? AddSourceUiState.Scanning ?: return
        _uiState.value = AddSourceUiState.Found(state.option, state.devices)
    }

    /** From Found: restarts the scan with a fresh live list. */
    fun scanAgain() {
        val state = _uiState.value as? AddSourceUiState.Found ?: return
        startScan(state.option)
    }

    private fun stopScanSession() {
        scanSession?.stop()
        scanSession = null
        scanGeneration++
    }

    // ------------------------------------------------------------------ //
    //  Pair + save                                                       //
    // ------------------------------------------------------------------ //

    /** The user picked a device from the (live or stopped) scan list. */
    fun selectDevice(device: DiscoveredBleDevice) {
        val option = when (val state = _uiState.value) {
            is AddSourceUiState.Scanning -> state.option
            is AddSourceUiState.Found -> state.option
            else -> return
        }
        stopScanSession()
        _uiState.value = AddSourceUiState.Pairing(option, device)
    }

    /**
     * The one-time device user pick (task xlg.4, epic R4): stores the choice
     * in the pairing state — it is written to [ConnectedSource.userSlot] on
     * save and shown read-only in the source detail afterwards. A no-op for
     * types without user attribution.
     */
    fun selectUserSlot(slot: Int) {
        val state = _uiState.value as? AddSourceUiState.Pairing ?: return
        if (!state.option.supportsUserSlots) return
        _uiState.value = state.copy(selectedUserSlot = slot, slotError = false)
    }

    /**
     * Saves the source with no key input: keyless types (standard 0x1810)
     * persist directly; key-requiring types (the Omron flow) first obtain
     * the app-supplied key through the seam - one random 16-byte key per
     * install, stored by the key store - and then run the GUIDED DEVICE
     * PAIRING (bug tefal2garmin-20e) before the row is saved: the app
     * connects, the monitor's SMP Security Request brings up the OS
     * pairing dialog (the user confirms it once on the screen the
     * PairingDevice state instructs), and the app-level key is programmed
     * into the monitor while that completes, so the first read unlocks
     * instead of answering "key not registered". A failed pass saves
     * nothing - the error state tells the user to put the monitor in
     * transfer mode and retry.
     */
    fun saveSource() {
        val state = _uiState.value as? AddSourceUiState.Pairing ?: return
        if (state.option.requiresPairingKey) {
            if (missingUserSlot(state)) return
            val keyRef = try {
                obtainPairingKeyRef(state.option.typeId)
            } catch (e: Exception) {
                Log.e(TAG, "Automatic pairing key failed", e)
                _uiState.value = AddSourceUiState.Error(
                    messageRes = R.string.add_source_save_error,
                    detail = e.message
                )
                return
            }
            _uiState.value =
                AddSourceUiState.PairingDevice(state.option, state.device, state.selectedUserSlot, keyRef)
            viewModelScope.launch {
                val failure = try {
                    guidedPairing(state.option.typeId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    e.message ?: e.javaClass.simpleName
                }
                val current = _uiState.value as? AddSourceUiState.PairingDevice ?: return@launch
                if (failure == null) {
                    persist(current.option, current.device, current.keyRef, current.selectedUserSlot)
                } else {
                    _uiState.value = AddSourceUiState.Error(
                        messageRes = R.string.add_source_pairing_failed,
                        detail = failure,
                    )
                }
            }
            return
        }
        if (missingUserSlot(state)) return
        persist(state.option, state.device, null, state.selectedUserSlot)
    }

    /**
     * True when a SLOTS-attribution type has no user pick yet — marks the
     * state so the screen can demand the pick. Changing the slot later is
     * remove-and-re-add by design (epic R4): nothing here can be edited
     * once saved.
     */
    private fun missingUserSlot(state: AddSourceUiState.Pairing): Boolean {
        if (!state.option.supportsUserSlots || state.selectedUserSlot != null) return false
        _uiState.value = state.copy(slotError = true)
        return true
    }

    private fun persist(
        option: SourceTypeOption,
        device: DiscoveredBleDevice?,
        pairingKeyRef: String?,
        userSlot: Int?,
    ) {
        _uiState.value = AddSourceUiState.Saving
        val source = ConnectedSource(
            id = UUID.randomUUID().toString(),
            sourceTypeId = option.typeId,
            // BLE sources are named after the device (fallback: the
            // address); singleton sources have no device name - the
            // list/detail screens render the type's display name for them.
            name = device?.let { it.name.ifEmpty { it.address } } ?: option.typeId,
            address = device?.address,
            pairingKeyRef = pairingKeyRef,
            // The one-time user pick; null for types without user
            // attribution (selectUserSlot is a no-op for them, so a NONE
            // source can never carry a slot here).
            userSlot = userSlot,
            syncMode = defaultSyncMode(option),
            createdAt = clock(),
        )
        // Row-atomic append (task xlg.16): the old whole-list
        // load-modify-save could silently revert a row-level write (anchor,
        // fallback flag, mode toggle) a background read pass landed between
        // its load and its save.
        val saved = store.add(source)
        _uiState.value = if (saved) {
            AddSourceUiState.Done(source)
        } else {
            AddSourceUiState.Error(R.string.add_source_save_error)
        }
    }

    /**
     * HISTORY when the type supports it (the store default), else the one
     * mode it supports (Health Connect is Current-only).
     */
    private fun defaultSyncMode(option: SourceTypeOption): SyncMode =
        if (SyncMode.HISTORY in option.supportedSyncModes) {
            SyncMode.HISTORY
        } else {
            option.supportedSyncModes.first()
        }

    /** Terminal states offer a fresh start. */
    fun reset() {
        stopScanSession()
        _uiState.value = AddSourceUiState.TypePicker(registry.types.map(::asOption))
    }

    override fun onCleared() {
        // Back navigation pops the flow destination - the scan must not leak.
        stopScanSession()
        super.onCleared()
    }

    private fun asOption(type: BpSourceType): SourceTypeOption = SourceTypeOption(
        typeId = type.typeId,
        nameRes = type.displayNameRes,
        isBle = type is BleBpSourceType,
        requiresPairingKey = type.capabilities.requiresPairingKey,
        supportsUserSlots = type.capabilities.userAttribution == UserAttribution.SLOTS,
        userSlots = type.capabilities.userSlots,
        supportedSyncModes = type.capabilities.supportedSyncModes,
    )

    private companion object {
        const val TAG = "AddSourceViewModel"
    }
}

/**
 * Manual wiring for [AddSourceViewModel] (no DI framework - same style as
 * ui.MainViewModelFactory): the seams get their production
 * implementations, all of them Android-bound and therefore kept out of the
 * ViewModel - the BLE scanner (devices/ble), the Omron pairing-key store,
 * the permission lookups and the Health Connect status facade.
 */
@Suppress("UNCHECKED_CAST")
class AddSourceViewModelFactory(
    private val application: Application,
) : ViewModelProvider.Factory {

    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(AddSourceViewModel::class.java)) {
            return createInstance(application) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }

    companion object {

        fun createInstance(application: Application): AddSourceViewModel {
            val facade = HealthSyncWiring.facade(application)
            val scanner = BleServiceScanner(application)
            return AddSourceViewModel(
                registry = HealthSyncWiring.sourceRegistry(),
                store = HealthSyncWiring.connectedSourceStore(application),
                scannerFor = { _ -> scanner },
                missingBlePermissions = { missingPermissions(application) },
                hcBpPermissionGranted = { facade.status().bloodPressureGranted },
                obtainPairingKeyRef = { _ ->
                    // Task xlg.17: generates the key on first use (the
                    // unregistered monitor accepts any 16-byte key) and
                    // returns the stored-key ref for the saved source.
                    OmronBleSourceType.obtainAutoPairingKeyRef(application)
                },
                // Bug tefal2garmin-20e: the guided pairing pass - connect,
                // let the monitor's SMP Security Request bring up the OS
                // pairing dialog, program the app key while that completes
                // (OmronPairingSession, spec 3.2). Null = success; the
                // returned string rides along as the error detail.
                guidedPairing = { typeId ->
                    when (typeId) {
                        OmronBleSource.TYPE_ID -> {
                            val keyStore = OmronKeyStore(
                                crypto = KeystoreAesPairingKeyCrypto(),
                                // The same key file OmronBleSourceType reads:
                                // the shared constant, so a key stored by any
                                // code path is found by every other (epic
                                // tefal2garmin-gar R2).
                                persistence = FileKeyPersistence(
                                    File(application.filesDir, OmronBleSourceType.PAIRING_KEY_FILE_NAME)
                                ),
                            )
                            when (val r = OmronBleClient.programPairingKey(
                                application,
                                keyStore.getOrCreate(),
                                // The onboarding window: the user holds the
                                // monitor's Bluetooth button while the loop
                                // runs - the spec's 10 x 1 s budget is too
                                // tight for that (bug tefal2garmin-20e).
                                programModeAttempts = 30,
                            )) {
                                is OmronBleResult.Success -> null
                                is OmronBleResult.BondingRequired -> r.reason
                                is OmronBleResult.AuthFailed -> r.reason
                                is OmronBleResult.Timeout -> r.state
                                is OmronBleResult.Disconnected -> r.state
                                is OmronBleResult.Failed -> r.reason
                            }
                        }

                        else -> "no guided pairing for $typeId"
                    }
                },
            )
        }
    }
}
