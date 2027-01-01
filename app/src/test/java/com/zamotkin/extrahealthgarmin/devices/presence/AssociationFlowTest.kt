package com.zamotkin.extrahealthgarmin.devices.presence

import android.content.IntentSender
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins [AssociationFlow] (epic tefal2garmin-w48, task w48.2) on the plain
 * JVM: the system dialog result mapping (approved -> Associated carrying
 * the requested address; user cancel and user reject -> Cancelled; the
 * discovery-timeout/internal/security result codes -> Failed with a stable
 * reason marker), the exactly-once outcome delivery across the two channels
 * AOSP uses (the Callback.onAssociationCreated side channel, API 33+, and
 * the activity result every level delivers), the dialog IntentSender being
 * handed to the launcher exactly once however often the callback shapes
 * fire, and the failure paths that must never leak an exception text (an
 * AOSP failure message can carry the device address - Failed carries an
 * enum only).
 *
 * Harness notes (returnDefaultValues, no Robolectric, no class-mocking):
 * the flow's session is an internal CompanionDeviceManager.Callback the
 * tests drive DIRECTLY - no manager is ever needed; IntentSender has no
 * public constructor in the SDK stub, so the tests build one reflectively
 * (the same trick MonitorPresenceServiceTest uses for AssociationInfo).
 */
class AssociationFlowTest {

    private val address = "AA:BB:CC:DD:EE:FF"

    /** A bare IntentSender for the JVM harness (package-private ctor -> reflection). */
    private fun newIntentSender(): IntentSender =
        IntentSender::class.java.getDeclaredConstructor()
            .apply { isAccessible = true }
            .newInstance()

    private fun newSession(
        launched: MutableList<IntentSender> = mutableListOf(),
        outcomes: MutableList<AssociationOutcome> = mutableListOf(),
        launchBehavior: (IntentSender) -> Unit = { launched += it },
    ) = AssociationSession(
        address = address,
        launchDialog = launchBehavior,
        onOutcome = { outcomes += it },
    )

    // ------------------------------------------------------------------ //
    //  The dialog result mapping                                         //
    // ------------------------------------------------------------------ //

    @Test
    fun `approved result maps to Associated with the requested address`() {
        assertEquals(
            AssociationOutcome.Associated(address),
            AssociationFlow.mapDialogResult(-1, address), // Activity.RESULT_OK
        )
    }

    @Test
    fun `implicit and explicit user cancellations map to Cancelled`() {
        assertEquals(
            AssociationOutcome.Cancelled,
            AssociationFlow.mapDialogResult(0, address), // RESULT_CANCELED
        )
        assertEquals(
            AssociationOutcome.Cancelled,
            AssociationFlow.mapDialogResult(1, address), // RESULT_USER_REJECTED
        )
    }

    @Test
    fun `timeout internal and security error codes map to Failed`() {
        assertEquals(
            AssociationOutcome.Failed(AssociationOutcome.Reason.SYSTEM_ERROR),
            AssociationFlow.mapDialogResult(2, address), // RESULT_DISCOVERY_TIMEOUT
        )
        assertEquals(
            AssociationOutcome.Failed(AssociationOutcome.Reason.SYSTEM_ERROR),
            AssociationFlow.mapDialogResult(3, address), // RESULT_INTERNAL_ERROR
        )
        assertEquals(
            AssociationOutcome.Failed(AssociationOutcome.Reason.SYSTEM_ERROR),
            AssociationFlow.mapDialogResult(4, address), // RESULT_SECURITY_ERROR
        )
    }

    // ------------------------------------------------------------------ //
    //  The session (callback + result plumbing)                          //
    // ------------------------------------------------------------------ //

    @Test
    fun `the dialog sender is delivered to the launcher exactly once`() {
        val launched = mutableListOf<IntentSender>()
        val outcomes = mutableListOf<AssociationOutcome>()
        val session = newSession(launched, outcomes)
        val sender = newIntentSender()

        // Both callback shapes fire (the API 36 rename; a hypothetical
        // double dispatch) - the dialog must launch once. Asserted by size
        // and identity: the SDK stub's equals() always answers false, so
        // collection equality would lie.
        session.onDeviceFound(sender)
        session.onAssociationPending(sender)

        assertEquals(1, launched.size)
        assertTrue(launched[0] === sender)
    }

    @Test
    fun `a throwing launcher maps to Failed with the launch marker`() {
        val outcomes = mutableListOf<AssociationOutcome>()
        val session = newSession(
            outcomes = outcomes,
            launchBehavior = { throw android.content.ActivityNotFoundException("nope") },
        )

        session.onDeviceFound(newIntentSender())

        assertEquals(
            listOf(AssociationOutcome.Failed(AssociationOutcome.Reason.DIALOG_LAUNCH_FAILED)),
            outcomes,
        )
    }

    @Test
    fun `an early framework failure before any dialog maps to Failed`() {
        val outcomes = mutableListOf<AssociationOutcome>()
        val session = newSession(outcomes = outcomes)

        // The CharSequence is deliberately an address-carrying text: the
        // outcome must be a marker, never the error text.
        session.onFailure("Association for device AA:BB:CC:DD:EE:FF failed")

        assertEquals(
            listOf(AssociationOutcome.Failed(AssociationOutcome.Reason.SYSTEM_ERROR)),
            outcomes,
        )
    }

    @Test
    fun `a framework failure after the dialog launched is left to the dialog result`() {
        val outcomes = mutableListOf<AssociationOutcome>()
        val session = newSession(outcomes = outcomes)

        session.onDeviceFound(newIntentSender())
        // The user rejected inside the dialog: onFailure fires around the
        // activity result; the dialog result is the authority.
        session.onFailure("user rejected")

        assertEquals(emptyList<AssociationOutcome>(), outcomes)

        session.onDialogResult(0) // RESULT_CANCELED

        assertEquals(listOf(AssociationOutcome.Cancelled), outcomes)
    }

    @Test
    fun `association created reports Associated once and the later dialog result is ignored`() {
        val outcomes = mutableListOf<AssociationOutcome>()
        val session = newSession(outcomes = outcomes)

        session.onAssociationCreated(
            android.companion.AssociationInfo::class.java
                .getDeclaredConstructor()
                .apply { isAccessible = true }
                .newInstance()
        )
        session.onDialogResult(-1) // RESULT_OK arrives too (AOSP sends both)

        assertEquals(listOf(AssociationOutcome.Associated(address)), outcomes)
    }

    @Test
    fun `a dialog result before any outcome is delivered reports it`() {
        val outcomes = mutableListOf<AssociationOutcome>()
        val session = newSession(outcomes = outcomes)
        session.onDeviceFound(newIntentSender())

        session.onDialogResult(-1)

        assertEquals(listOf(AssociationOutcome.Associated(address)), outcomes)
    }

    // ------------------------------------------------------------------ //
    //  begin: the manager-less entry point                               //
    // ------------------------------------------------------------------ //

    @Test
    fun `begin without a companion manager reports Failed with the manager marker`() {
        val flow = AssociationFlow(managerProvider = { null })
        val outcomes = mutableListOf<AssociationOutcome>()

        flow.begin(
            address = address,
            displayName = "OMRON M7",
            launchDialog = { },
            onOutcome = { outcomes += it },
        )

        assertEquals(
            listOf(AssociationOutcome.Failed(AssociationOutcome.Reason.NO_COMPANION_MANAGER)),
            outcomes,
        )
    }

    @Test
    fun `dialog results before begin are ignored`() {
        val flow = AssociationFlow(managerProvider = { null })

        flow.onDialogResult(-1)

        // No crash, no outcome - nothing has begun.
    }
}
