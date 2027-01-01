package com.zamotkin.extrahealthgarmin.devices.presence

import android.app.Activity
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.IntentSender
import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The outcome of one association attempt - the sealed result the settings
 * task (w48.3) branches on after the user's tap. [Failed]'s reason is a
 * stable marker on purpose: the framework's failure texts (the associate
 * callback's CharSequence, AOSP's DeviceNotAssociatedException message)
 * carry the DEVICE ADDRESS, which no surfaced reason may contain.
 */
sealed class AssociationOutcome {
    /** The user approved the dialog; [address] is the address asked for. */
    data class Associated(val address: String) : AssociationOutcome()

    /** The user cancelled or explicitly declined the dialog. */
    object Cancelled : AssociationOutcome()

    /** The flow failed before or during the dialog; see [Reason]. */
    data class Failed(val reason: Reason) : AssociationOutcome()

    /** Stable failure markers - never exception or framework text. */
    enum class Reason {
        /** No companion-device manager on this system. */
        NO_COMPANION_MANAGER,

        /** The framework refused the request or the dialog ended in error. */
        SYSTEM_ERROR,

        /** Launching the system dialog's IntentSender threw. */
        DIALOG_LAUNCH_FAILED,
    }
}

/**
 * One in-flight association attempt: the [CompanionDeviceManager.Callback]
 * plus the exactly-once bookkeeping shared by the callback channel (API 33+)
 * and the activity-result channel (every level). Internal on purpose - the
 * public surface is [AssociationFlow]; the JVM tests drive this session
 * directly because the SDK manager cannot be faked on the plain JVM.
 *
 * Channel precedence (AOSP CompanionDeviceManager.Callback docs): a failure
 * BEFORE the dialog was handed out is the flow's failure; once the dialog is
 * out, the activity result is the authority (a rejection arrives as
 * RESULT_CANCELED even though onFailure also fires around it).
 */
internal class AssociationSession(
    /** The address the association was requested for (our stored spelling). */
    val address: String,
    private val launchDialog: (IntentSender) -> Unit,
    private val onOutcome: (AssociationOutcome) -> Unit,
) : CompanionDeviceManager.Callback() {

    private val outcomeDelivered = AtomicBoolean(false)
    private val dialogDelivered = AtomicBoolean(false)
    private val dialogLaunched = AtomicBoolean(false)

    /** API 31-35 shape: the system hands the dialog over for the app to launch. */
    override fun onDeviceFound(intentSender: IntentSender) {
        offerDialog(intentSender)
    }

    /** API 36+ shape (renamed from onDeviceFound; only one ever fires). */
    override fun onAssociationPending(intentSender: IntentSender) {
        offerDialog(intentSender)
    }

    /** API 33+ shape: the association was created (with or without a dialog). */
    override fun onAssociationCreated(associationInfo: AssociationInfo) {
        // The payload is deliberately not read (not even its address): the
        // outcome reports the address this flow was asked for.
        deliver(AssociationOutcome.Associated(address))
    }

    /**
     * The framework failed. Before any dialog this is the flow's failure;
     * after the dialog it is shadowed by the activity result (a user
     * rejection fires onFailure around RESULT_CANCELED - the dialog result
     * must win, or a cancel would surface as an error).
     */
    override fun onFailure(error: CharSequence?) {
        // The error text is discarded unread: it can carry the address.
        if (dialogLaunched.get()) return
        deliver(AssociationOutcome.Failed(AssociationOutcome.Reason.SYSTEM_ERROR))
    }

    /** Hands the system dialog to the UI's launcher, exactly once. */
    fun offerDialog(intentSender: IntentSender) {
        if (dialogDelivered.getAndSet(true)) return
        dialogLaunched.set(true)
        try {
            launchDialog(intentSender)
        } catch (e: Exception) {
            deliver(AssociationOutcome.Failed(AssociationOutcome.Reason.DIALOG_LAUNCH_FAILED))
        }
    }

    /** Feeds the dialog's activity result in; a no-op once decided. */
    fun onDialogResult(resultCode: Int) {
        deliver(AssociationFlow.mapDialogResult(resultCode, address))
    }

    private fun deliver(outcome: AssociationOutcome) {
        if (outcomeDelivered.getAndSet(true)) return
        onOutcome(outcome)
    }
}

/**
 * The association entry point the settings task (w48.3) calls from the
 * user's tap: [begin] asks the system to associate one source's address
 * (a MAC address filter over a single device - bonded devices are searched
 * too, so the monitor need not be advertising), the system's dialog is
 * launched through the caller-supplied [begin]'s launchDialog lambda
 * (an ActivityResultContracts.StartIntentSenderForResult launcher - a
 * custom ActivityResultContract CANNOT drive this: the androidx registry
 * special-cases IntentSender inputs for its own StartIntentSenderForResult
 * contract and routes everything else through startActivity, which the
 * CDM dialog does not support; hence the coordinator-plus-lambda shape),
 * and the outcome arrives once through [AssociationOutcome].
 *
 * The ONLY place in the app that calls
 * [CompanionDeviceManager.associate] - no association is ever created
 * without the system dialog (epic anti-pattern).
 *
 * Result mapping (the dialog's activity result codes, per the
 * CompanionDeviceManager reference): RESULT_OK -1 -> Associated;
 * RESULT_CANCELED 0 and RESULT_USER_REJECTED 1 -> Cancelled;
 * RESULT_DISCOVERY_TIMEOUT 2 / RESULT_INTERNAL_ERROR 3 /
 * RESULT_SECURITY_ERROR 4 and anything unknown -> Failed(SYSTEM_ERROR).
 */
class AssociationFlow(
    private val managerProvider: () -> CompanionDeviceManager?,
) {

    constructor(context: Context) : this(
        managerProvider = {
            context.applicationContext.getSystemService(CompanionDeviceManager::class.java)
        }
    )

    private var session: AssociationSession? = null

    /**
     * Starts one association attempt for [address] (shown to the user as
     * [displayName] in the system dialog). [launchDialog] receives the
     * system dialog's IntentSender exactly once and must launch it for
     * result; its result code is fed back through [onDialogResult].
     * [onOutcome] fires exactly once per attempt.
     */
    fun begin(
        address: String,
        displayName: String,
        launchDialog: (IntentSender) -> Unit,
        onOutcome: (AssociationOutcome) -> Unit,
    ) {
        val manager = try {
            managerProvider()
        } catch (e: Exception) {
            null
        }
        if (manager == null) {
            onOutcome(AssociationOutcome.Failed(AssociationOutcome.Reason.NO_COMPANION_MANAGER))
            return
        }
        val newSession = AssociationSession(address, launchDialog, onOutcome)
        session = newSession
        try {
            val builder = AssociationRequest.Builder()
                .setSingleDevice(true)
                .addDeviceFilter(
                    BluetoothDeviceFilter.Builder().setAddress(address).build()
                )
            // The display name is a 33+ builder option; below it the dialog
            // simply shows the device's own name.
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                builder.setDisplayName(displayName)
            }
            // An explicit main Handler - equivalent to passing null: AOSP's
            // API 31-33 callback proxy applies Handler.mainIfNull(handler)
            // before constructing the proxy, so a null would land on the
            // main looper anyway (task w48.6, fix 1 corrected the earlier
            // claim that null meant dropped notifications). Kept explicit:
            // naming the thread beats leaning on the framework's default.
            manager.associate(builder.build(), newSession, Handler(Looper.getMainLooper()))
        } catch (e: Exception) {
            // e.g. the IllegalStateException the API 31-32 service throws
            // without the companion uses-feature declaration; the marker is
            // all the caller learns - never the exception text.
            session = null
            onOutcome(AssociationOutcome.Failed(AssociationOutcome.Reason.SYSTEM_ERROR))
        }
    }

    /** Feeds the dialog's activity result code back into the open attempt. */
    fun onDialogResult(resultCode: Int) {
        session?.onDialogResult(resultCode)
    }

    companion object {

        /** The dialog result decision table (see the class KDoc). */
        internal fun mapDialogResult(resultCode: Int, address: String): AssociationOutcome =
            when (resultCode) {
                Activity.RESULT_OK -> AssociationOutcome.Associated(address)
                Activity.RESULT_CANCELED,
                CompanionDeviceManager.RESULT_USER_REJECTED,
                -> AssociationOutcome.Cancelled

                else -> AssociationOutcome.Failed(AssociationOutcome.Reason.SYSTEM_ERROR)
            }
    }
}
