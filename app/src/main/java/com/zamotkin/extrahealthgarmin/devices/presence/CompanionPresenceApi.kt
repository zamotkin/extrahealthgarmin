package com.zamotkin.extrahealthgarmin.devices.presence

import android.companion.AssociationInfo
import android.companion.CompanionDeviceManager
import android.companion.DeviceNotAssociatedException
import android.companion.ObservingDevicePresenceRequest
import android.content.Context
import android.os.Build
import android.util.Log

/**
 * The outcome of one mutating [CompanionPresenceApi] operation - the
 * devices/presence mirror of the app's never-throw gateways (ADR-09):
 * callers branch on variants, nothing is ever thrown.
 */
sealed interface PresenceOperationResult {
    /** The framework accepted the call (or it was already a no-op). */
    object Success : PresenceOperationResult

    /** No association exists for the address, so the operation cannot apply. */
    object NotAssociated : PresenceOperationResult

    /**
     * The framework rejected the call or threw. Carries no text on purpose:
     * the framework's exception messages (AOSP's
     * DeviceNotAssociatedException) contain the device address, which no
     * surfaced reason may reveal (epic tefal2garmin-gar); the caller that
     * needs detail logs the exception class at the seam.
     */
    object Failed : PresenceOperationResult
}

/**
 * The app's seam over [CompanionDeviceManager] (epic tefal2garmin-w48, task
 * w48.2): everything the presence watch needs from the system - whether an
 * association exists for an address, its id, starting and stopping presence
 * observation, and revoking the association. The production implementation
 * is [SystemCompanionPresenceApi]; unit tests fake this interface (the SDK
 * class cannot be instrumented on the JVM harness).
 */
interface CompanionPresenceApi {

    /** Whether the app holds a device association for [address]. */
    fun hasAssociation(address: String): Boolean

    /**
     * The system's association id for [address], or null when there is no
     * association - or no id to know: below API 33 the framework exposes
     * addresses only, so the id is unknowable there and the String-shaped
     * operations are used instead.
     */
    fun associationId(address: String): Int?

    /** Starts system-side presence observation for the associated [address]. */
    fun startObserving(address: String): PresenceOperationResult

    /** Stops presence observation for [address]; idempotent. */
    fun stopObserving(address: String): PresenceOperationResult

    /** Removes the device association for [address]; idempotent. */
    fun revokeAssociation(address: String): PresenceOperationResult
}

/** One association as the adapter resolved it from the system's own lists. */
private data class ResolvedAssociation(
    /** The system's id (API 33+); null below 33 where ids are not exposed. */
    val id: Int?,
    /** The system's own spelling of the address, for the String-shaped APIs. */
    val systemAddress: String,
)

/**
 * [CompanionPresenceApi] over the real [CompanionDeviceManager] (epic
 * tefal2garmin-w48, task w48.2). Every platform difference and every
 * framework exception stops at this class: callers see the seam's Boolean,
 * Int? and [PresenceOperationResult] shapes, never an Android type or a
 * thrown exception.
 *
 * API-level mapping (verified against the SDK jars, android-31/34/35/36 -
 * see the task report): 31-32 expose the String observation APIs and the
 * address-list [CompanionDeviceManager.getAssociations]; 33 adds
 * [AssociationInfo], [CompanionDeviceManager.getMyAssociations] and the id
 * disassociate; 36 deprecates the String observation pair in favour of
 * [ObservingDevicePresenceRequest] built with the association id. The
 * String-address APIs are CASE-SENSITIVE below 33 (CompanionDeviceManager
 * reference), so every String call below 36 passes the address exactly as
 * the system itself spells it in its association lists - never our stored
 * copy - after matching the two case-insensitively.
 *
 * Level plumbing (task w48.6): the level checks read the internal
 * [apiLevel] provider (defaulting to [Build.VERSION.SDK_INT], the seam
 * style of health/BleBpSyncScheduler) through the [apiAtLeast31] /
 * [apiAtLeast33] / [apiAtLeast36] predicates - annotated
 * [androidx.annotation.ChecksSdkIntAtLeast] so every framework call below
 * them still sits under a guard lint can verify. The no-manager path is
 * driven on the JVM through that seam at forced levels 31 and 36
 * (SystemCompanionPresenceApiTest): the stubbed jar leaves SDK_INT at 0,
 * so without the seam those tests would return at the level gate and never
 * consult the manager. The API-33-only and API-36-only payload types are
 * kept out of every field, supertype and method signature of this class
 * (which every API level from 31 loads) and out of its unguarded code:
 * [Api33AssociationPayload] and [Api36ObservationCalls] are separate types
 * the guarded branches alone reference, so nothing below their level ever
 * links their members (the Android-16 observation overloads do not even
 * exist in the android-35 runtime - referencing them from here made the
 * ART linker log "blocked, linking, denied" warnings on API 35).
 */
class SystemCompanionPresenceApi(
    private val managerProvider: () -> CompanionDeviceManager?,
) : CompanionPresenceApi {

    constructor(context: Context) : this(
        managerProvider = {
            context.applicationContext.getSystemService(CompanionDeviceManager::class.java)
        }
    )

    override fun hasAssociation(address: String): Boolean {
        if (!apiAtLeast31()) return false
        val manager = manager() ?: return false
        return resolve(address, manager) != null
    }

    override fun associationId(address: String): Int? {
        if (!apiAtLeast31()) return null
        val manager = manager() ?: return null
        return resolve(address, manager)?.id
    }

    override fun startObserving(address: String): PresenceOperationResult {
        if (!apiAtLeast31()) return PresenceOperationResult.NotAssociated
        val manager = manager() ?: return PresenceOperationResult.NotAssociated
        val association = resolve(address, manager)
            // The association may have been revoked in system settings while
            // our flag stayed on: report it instead of throwing below.
            ?: return PresenceOperationResult.NotAssociated
        return try {
            if (apiAtLeast36()) {
                val id = association.id
                    // Unreachable on 36+ (ids always exist from 33 on), but a
                    // null id must never reach setAssociationId.
                    ?: return PresenceOperationResult.NotAssociated
                Api36ObservationCalls.start(manager, id)
            } else {
                manager.startObservingDevicePresence(association.systemAddress)
            }
            PresenceOperationResult.Success
        } catch (e: Exception) {
            logFailure("startObserving", e)
            resultOf(e)
        }
    }

    override fun stopObserving(address: String): PresenceOperationResult {
        if (!apiAtLeast31()) return PresenceOperationResult.Success
        val manager = manager() ?: return PresenceOperationResult.Success
        val association = resolve(address, manager)
            // Nothing associated means nothing observed - the desired state.
            ?: return PresenceOperationResult.Success
        return try {
            if (apiAtLeast36()) {
                val id = association.id ?: return PresenceOperationResult.Success
                Api36ObservationCalls.stop(manager, id)
            } else {
                manager.stopObservingDevicePresence(association.systemAddress)
            }
            PresenceOperationResult.Success
        } catch (e: DeviceNotAssociatedException) {
            // Already gone: the desired state.
            PresenceOperationResult.Success
        } catch (e: Exception) {
            logFailure("stopObserving", e)
            resultOf(e)
        }
    }

    override fun revokeAssociation(address: String): PresenceOperationResult {
        if (!apiAtLeast31()) return PresenceOperationResult.Success
        val manager = manager() ?: return PresenceOperationResult.Success
        val association = resolve(address, manager)
            // Nothing to revoke - idempotent success.
            ?: return PresenceOperationResult.Success
        return try {
            if (apiAtLeast33()) {
                val id = association.id ?: error("API 33+ resolves ids")
                manager.disassociate(id)
            } else {
                manager.disassociate(association.systemAddress)
            }
            PresenceOperationResult.Success
        } catch (e: Exception) {
            logFailure("disassociate", e)
            resultOf(e)
        }
    }

    // ------------------------------------------------------------------ //
    //  Resolution                                                        //
    // ------------------------------------------------------------------ //

    private fun manager(): CompanionDeviceManager? = try {
        managerProvider()
    } catch (e: Exception) {
        Log.w(TAG, "Companion manager unavailable: ${e.javaClass.simpleName}")
        null
    }

    private fun resolve(
        address: String,
        manager: CompanionDeviceManager,
    ): ResolvedAssociation? = try {
        if (apiAtLeast33()) {
            manager.getMyAssociations()
                .firstOrNull { matchesAddress(Api33AssociationPayload.systemAddressOf(it), address) }
                ?.let {
                    ResolvedAssociation(
                        id = it.getId(),
                        systemAddress = Api33AssociationPayload.systemAddressOf(it)
                            ?: normalize(address),
                    )
                }
        } else {
            manager.getAssociations()
                .firstOrNull { matchesAddress(it, address) }
                ?.let { ResolvedAssociation(id = null, systemAddress = it) }
        }
    } catch (e: Exception) {
        logFailure("resolve", e)
        null
    }

    private fun logFailure(operation: String, e: Exception) {
        // Exception class only - AOSP messages carry the device address.
        Log.w(TAG, "$operation failed: ${e.javaClass.simpleName}")
    }

    companion object {

        private const val TAG = "SystemCompanionApi"

        /**
         * The SDK-level seam - the JVM unit tests swap it
         * (Build.VERSION fields are not settable on the stubbed android.jar);
         * the seam style of health/BleBpSyncScheduler.apiLevel.
         */
        internal var apiLevel: () -> Int = { Build.VERSION.SDK_INT }

        @androidx.annotation.ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
        private fun apiAtLeast31(): Boolean = apiLevel() >= Build.VERSION_CODES.S

        @androidx.annotation.ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
        private fun apiAtLeast33(): Boolean = apiLevel() >= Build.VERSION_CODES.TIRAMISU

        @androidx.annotation.ChecksSdkIntAtLeast(api = Build.VERSION_CODES.BAKLAVA)
        private fun apiAtLeast36(): Boolean = apiLevel() >= Build.VERSION_CODES.BAKLAVA

        /**
         * The comparison form of a BLE address: trimmed and upper-cased -
         * the system's lists and our stored rows agree on it whatever their
         * original case was.
         */
        internal fun normalize(address: String): String = address.trim().uppercase()

        /** Whether [deviceAddress] (the system's, possibly null) is [wanted]. */
        internal fun matchesAddress(deviceAddress: String?, wanted: String): Boolean =
            deviceAddress != null && normalize(deviceAddress) == normalize(wanted)

        /**
         * The sealed mapping of one framework exception: the association is
         * gone (the checked signal of the String observation APIs), or the
         * stable rejected marker. Never the exception text.
         *
         * RequiresApi because the exception type itself is API 31+; every
         * production caller runs under the per-method API-level guard.
         */
        @androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
        internal fun resultOf(e: Exception): PresenceOperationResult = when (e) {
            is DeviceNotAssociatedException -> PresenceOperationResult.NotAssociated
            else -> PresenceOperationResult.Failed
        }
    }
}

/**
 * The API-33-only [AssociationInfo] payload access, isolated in its own
 * [androidx.annotation.RequiresApi] type (task w48.6, fix 5): the type
 * appears in NO field, supertype or method signature of
 * [SystemCompanionPresenceApi] - the class every API level from 31 loads -
 * only inside this type's method bodies, which nothing below API 33
 * executes. ([AssociationInfo] does not exist in the android-31 runtime
 * at all.)
 */
@androidx.annotation.RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal object Api33AssociationPayload {

    /** The association's address as the system spells it, if it has one. */
    fun systemAddressOf(info: AssociationInfo): String? = try {
        info.getDeviceMacAddress()?.toString()
    } catch (e: Exception) {
        null
    }
}

/**
 * The Android-16 (API 36) observation calls, isolated in their own
 * [androidx.annotation.RequiresApi] type (task w48.6, fix 5): the
 * request-shaped observation overloads do not exist below API 36 (the
 * android-35 runtime has no [ObservingDevicePresenceRequest] at all), and
 * a reference from [SystemCompanionPresenceApi] - a class every API level
 * from 31 loads - made the ART linker log
 * "Accessing hidden method ... startObservingDevicePresence ...
 * (blocked, linking, denied)" on API 35. Older levels never load this
 * type: only the apiAtLeast36() branch references it.
 */
@androidx.annotation.RequiresApi(Build.VERSION_CODES.BAKLAVA)
internal object Api36ObservationCalls {

    /** Starts observing through the association-id request (API 36 shape). */
    fun start(manager: CompanionDeviceManager, associationId: Int) {
        manager.startObservingDevicePresence(
            ObservingDevicePresenceRequest.Builder().setAssociationId(associationId).build()
        )
    }

    /** Stops observing through the association-id request (API 36 shape). */
    fun stop(manager: CompanionDeviceManager, associationId: Int) {
        manager.stopObservingDevicePresence(
            ObservingDevicePresenceRequest.Builder().setAssociationId(associationId).build()
        )
    }
}
