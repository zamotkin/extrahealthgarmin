package com.zamotkin.extrahealthgarmin.devices.presence

import android.companion.DeviceNotAssociatedException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the framework-free parts of [SystemCompanionPresenceApi] (epic
 * tefal2garmin-w48, task w48.2): the address normalisation and matching the
 * association queries are built on (trimmed, case-insensitive - the SDK jar
 * documents that String addresses are case-sensitive below API 33, so the
 * adapter compares normalised and hands the SYSTEM's own spelling back to
 * the String APIs), the exception mapping (DeviceNotAssociatedException to
 * NotAssociated, everything else to a stable marker that carries NO
 * exception text - an AOSP DeviceNotAssociatedException message contains the
 * device address), and the no-manager behaviour (the companion feature
 * absent: queries answer "nothing", stop/revoke are vacuous successes,
 * start is NotAssociated).
 *
 * Harness notes (returnDefaultValues, no Robolectric, no class-mocking -
 * the inline mock maker cannot instrument android.jar classes on the
 * current JDK): [DeviceNotAssociatedException] has only a package-private
 * constructor in the SDK stub, so the mapping test builds it reflectively,
 * the same trick MonitorPresenceServiceTest uses for AssociationInfo.
 */
class SystemCompanionPresenceApiTest {

    // ------------------------------------------------------------------ //
    //  Address normalisation and matching                                //
    // ------------------------------------------------------------------ //

    @Test
    fun `normalisation trims and upper-cases`() {
        assertEquals(
            "AA:BB:CC:DD:EE:FF",
            SystemCompanionPresenceApi.normalize("  aa:bb:cc:dd:ee:ff "),
        )
        assertEquals(
            "AA:BB:CC:DD:EE:FF",
            SystemCompanionPresenceApi.normalize("AA:BB:CC:DD:EE:FF"),
        )
    }

    @Test
    fun `matching is null-safe and case-insensitive after trimming`() {
        assertTrue(
            SystemCompanionPresenceApi.matchesAddress(
                "AA:BB:CC:DD:EE:FF",
                " aa:bb:cc:dd:ee:ff ",
            )
        )
        assertFalse(SystemCompanionPresenceApi.matchesAddress(null, "AA:BB:CC:DD:EE:FF"))
        assertFalse(SystemCompanionPresenceApi.matchesAddress("", "AA:BB:CC:DD:EE:FF"))
        assertFalse(SystemCompanionPresenceApi.matchesAddress("AA:00:00:00:00:01", "AA:BB:CC:DD:EE:FF"))
    }

    // ------------------------------------------------------------------ //
    //  Exception mapping                                                 //
    // ------------------------------------------------------------------ //

    /**
     * A bare [DeviceNotAssociatedException] for the JVM harness: the SDK
     * stub keeps only a package-private no-arg constructor, so the instance
     * comes from reflection.
     */
    private fun deviceNotAssociated(): DeviceNotAssociatedException =
        DeviceNotAssociatedException::class.java.getDeclaredConstructor()
            .apply { isAccessible = true }
            .newInstance()

    @Test
    fun `device-not-associated maps to NotAssociated`() {
        assertEquals(
            PresenceOperationResult.NotAssociated,
            SystemCompanionPresenceApi.resultOf(deviceNotAssociated()),
        )
    }

    @Test
    fun `any other exception maps to a marker without exception text`() {
        val result = SystemCompanionPresenceApi.resultOf(
            // An address deliberately inside the message: it must not be
            // reachable from the result - Failed carries an enum only.
            RuntimeException("Device AA:BB:CC:DD:EE:FF is not associated"),
        )

        assertEquals(PresenceOperationResult.Failed, result)
    }

    // ------------------------------------------------------------------ //
    //  No companion-device manager                                       //
    // ------------------------------------------------------------------ //

    private val api = SystemCompanionPresenceApi(managerProvider = { null })

    @Test
    fun `without a manager there is no association`() {
        assertFalse(api.hasAssociation("AA:BB:CC:DD:EE:FF"))
        assertNull(api.associationId("AA:BB:CC:DD:EE:FF"))
    }

    @Test
    fun `without a manager start reports NotAssociated`() {
        assertEquals(
            PresenceOperationResult.NotAssociated,
            api.startObserving("AA:BB:CC:DD:EE:FF"),
        )
    }

    @Test
    fun `without a manager stop and revoke are vacuous successes`() {
        assertEquals(PresenceOperationResult.Success, api.stopObserving("AA:BB:CC:DD:EE:FF"))
        assertEquals(PresenceOperationResult.Success, api.revokeAssociation("AA:BB:CC:DD:EE:FF"))
    }
}
