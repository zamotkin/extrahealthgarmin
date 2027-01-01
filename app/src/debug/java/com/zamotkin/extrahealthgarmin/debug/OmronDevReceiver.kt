package com.zamotkin.extrahealthgarmin.debug

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.zamotkin.extrahealthgarmin.devices.omron.OmronBleSourceType
import com.zamotkin.extrahealthgarmin.omron.ble.FileKeyPersistence
import com.zamotkin.extrahealthgarmin.omron.ble.KeystoreAesPairingKeyCrypto
import com.zamotkin.extrahealthgarmin.omron.ble.OmronBleClient
import com.zamotkin.extrahealthgarmin.omron.ble.OmronBleResult
import com.zamotkin.extrahealthgarmin.omron.ble.OmronKeyStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * DEBUG-ONLY vehicle for bug tefal2garmin-20e (one-key-per-device migration
 * tooling). Never compiled into release. Actions:
 *
 * Program the stored key into the monitor (spec 3.2 registration flow,
 * monitor in -P- transfer mode):
 *   adb shell am broadcast \
 *     -a com.zamotkin.extrahealthgarmin.debug.PROGRAM_PAIRING_KEY \
 *     -n <app id>/<pkg>.debug.OmronDevReceiver
 *
 * Export the stored key as 32 hex chars to logcat (owner's own key, own
 * device, debug builds only):
 *   adb shell am broadcast -a ...EXPORT_PAIRING_KEY -n ...
 *
 * Import a 32-hex-char key, overwriting the stored one:
 *   adb shell am broadcast -a ...IMPORT_PAIRING_KEY --es key <32hex> -n ...
 *
 * Only the adb shell can send these broadcasts: the debug manifest guards
 * the receiver with the signature-level DUMP permission.
 */
class OmronDevReceiver : BroadcastReceiver() {

    /**
     * Debug-only tooling driven by the owner over adb (never compiled into
     * release): the receiver runs as the debug app, so the app's own runtime
     * Bluetooth permission (BLUETOOTH_CONNECT on API 31+, BLUETOOTH below)
     * is what its bond branch checks before touching the device.
     */
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        when (intent.action) {
            ACTION_PROGRAM_KEY -> runAsync(app) { keyStore ->
                val key = keyStore.getOrCreate()
                Log.i(TAG, "E2: programming the pairing key into the monitor (spec 3.2)...")
                when (val result = OmronBleClient.programPairingKey(app, key)) {
                    is OmronBleResult.Success ->
                        Log.i(TAG, "E2 SUCCESS: key programmed, unlock verified — readings should work now")
                    else ->
                        Log.w(TAG, "E2 FAILED: $result")
                }
            }
            ACTION_EXPORT_KEY -> runAsync(app) { keyStore ->
                val key = keyStore.getOrCreate()
                Log.i(TAG, "EXPORT_KEY_HEX: ${key.joinToString("") { "%02x".format(it) }}")
            }
            ACTION_BOND -> runAsync(app) { _ ->
                val address = intent.getStringExtra(EXTRA_ADDRESS)?.trim().orEmpty()
                if (!AddressPattern.matches(address)) {
                    // No device handle in the log (epic tefal2garmin-gar R1)
                    // - the operator supplied it via the broadcast extra.
                    Log.w(TAG, "BOND failed: malformed extra")
                    return@runAsync
                }
                if (!hasBluetoothConnectPermission(app)) {
                    Log.w(TAG, "BOND failed: Bluetooth connect permission not granted")
                    return@runAsync
                }
                val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
                val device = adapter.getRemoteDevice(address)
                // One state change is all the tool needs - the receiver
                // unregisters itself so no receiver leaks per invocation.
                val bondReceiver = object : BroadcastReceiver() {
                    override fun onReceive(ctx: Context, i: Intent) {
                        val state = i.getIntExtra(android.bluetooth.BluetoothDevice.EXTRA_BOND_STATE, -1)
                        val prev = i.getIntExtra(android.bluetooth.BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, -1)
                        Log.i(TAG, "BOND state: $prev -> $state (12=BONDED)")
                        try {
                            ctx.unregisterReceiver(this)
                        } catch (_: IllegalArgumentException) {
                            // Already unregistered (a duplicate broadcast was
                            // still queued) - the first event was logged.
                        }
                    }
                }
                app.registerReceiver(
                    bondReceiver,
                    IntentFilter(android.bluetooth.BluetoothDevice.ACTION_BOND_STATE_CHANGED),
                )
                // Lint cannot see the runtime check above, so the two
                // framework calls also handle the permission being revoked
                // mid-run (a SecurityException, never a suppression).
                val started = try {
                    device.createBond()
                } catch (e: SecurityException) {
                    // createBond() never started a bond, so no state change
                    // will arrive to unregister the receiver - unregister it
                    // here or this path would leak one per invocation.
                    try {
                        app.unregisterReceiver(bondReceiver)
                    } catch (_: IllegalArgumentException) {
                        // A queued state-change broadcast already unregistered
                        // it - nothing left to clean up.
                    }
                    Log.w(TAG, "BOND failed: SecurityException from createBond - permission revoked mid-run")
                    return@runAsync
                }
                val name = try {
                    device.name
                } catch (e: SecurityException) {
                    null
                }
                Log.i(TAG, "BOND createBond() started=$started for '${name ?: "unnamed device"}'")
            }
            ACTION_IMPORT_KEY -> runAsync(app) { keyStore ->
                val hex = intent.getStringExtra(EXTRA_KEY)?.trim().orEmpty()
                val key = hex.chunked(2).mapNotNull { it.toIntOrNull(16)?.toByte() }.toByteArray()
                if (key.size != 16) {
                    // No echo of the raw input: a truncated key is still key material.
                    Log.w(TAG, "IMPORT failed: expected 32 hex chars, parsed ${key.size} bytes")
                    return@runAsync
                }
                // Same key file the reads unlock with (OmronKeyStore's
                // getOrCreate loads it unchanged - never regenerated).
                FileKeyPersistence(File(app.filesDir, KEY_FILE)).save(KeystoreAesPairingKeyCrypto().encrypt(key))
                Log.i(TAG, "IMPORT SUCCESS: stored ${key.size}-byte key; next read unlocks with it")
            }
        }
    }

    private fun runAsync(app: Context, block: suspend (OmronKeyStore) -> Unit) {
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // Same file + crypto as OmronBleSourceType (private constant
                // there): the exported/imported key is exactly the one reads use.
                val keyStore = OmronKeyStore(
                    crypto = KeystoreAesPairingKeyCrypto(),
                    persistence = FileKeyPersistence(File(app.filesDir, KEY_FILE)),
                )
                block(keyStore)
            } catch (e: Exception) {
                Log.e(TAG, "dev action crashed", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    /**
     * The runtime permission createBond()/device.name need: BLUETOOTH_CONNECT
     * on API 31+, BLUETOOTH below. The receiver never requests a permission;
     * it just refuses to act without one.
     */
    @Suppress("DEPRECATION") // BLUETOOTH is the pre-31 name, deprecated on API 31+
    private fun hasBluetoothConnectPermission(app: Context): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Manifest.permission.BLUETOOTH_CONNECT
        } else {
            Manifest.permission.BLUETOOTH
        }
        return ContextCompat.checkSelfPermission(app, permission) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        private const val TAG = "OmronDevReceiver"

        /** The shared key-file constant - one name for every code path (epic tefal2garmin-gar R2). */
        private val KEY_FILE = OmronBleSourceType.PAIRING_KEY_FILE_NAME
        private val AddressPattern = Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$")
        const val ACTION_PROGRAM_KEY = "com.zamotkin.extrahealthgarmin.debug.PROGRAM_PAIRING_KEY"
        const val ACTION_EXPORT_KEY = "com.zamotkin.extrahealthgarmin.debug.EXPORT_PAIRING_KEY"
        const val ACTION_IMPORT_KEY = "com.zamotkin.extrahealthgarmin.debug.IMPORT_PAIRING_KEY"
        const val ACTION_BOND = "com.zamotkin.extrahealthgarmin.debug.CREATE_BOND"
        const val EXTRA_KEY = "key"
        const val EXTRA_ADDRESS = "address"
    }
}
