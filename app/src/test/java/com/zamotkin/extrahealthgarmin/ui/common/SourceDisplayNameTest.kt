package com.zamotkin.extrahealthgarmin.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [sourceServiceIdentity] tests (task
 * tefal2garmin-ui-shared-rendering-layer-ucq, epic
 * minimalist-ui-restructure; reworked for the owner-requested inversion:
 * the type's human name is the title, the raw BLE identity the quiet
 * service line): the pure half of the two-level naming rule. BLE device
 * names pass through verbatim (unicode, emoji - no trimming or escaping);
 * a blank BLE name falls back to the MAC address so a BLE source always
 * carries some service identity; singleton sources return the null marker
 * so the caller renders the primary line alone. The composable half
 * ([sourceNameUi]) only chains stringResource and stays out of JVM tests.
 */
class SourceDisplayNameTest {

    @Test
    fun `BLE source keeps its device name verbatim as the service line`() {
        assertEquals("Омрон 💪", sourceServiceIdentity("AA:BB:CC:DD:EE:FF", "Омрон 💪"))
    }

    @Test
    fun `blank BLE device name falls back to the address`() {
        assertEquals(
            "AA:BB:CC:DD:EE:FF",
            sourceServiceIdentity("AA:BB:CC:DD:EE:FF", " ")
        )
        assertEquals(
            "AA:BB:CC:DD:EE:FF",
            sourceServiceIdentity("AA:BB:CC:DD:EE:FF", "")
        )
    }

    @Test
    fun `singleton source has no service line`() {
        assertNull(sourceServiceIdentity(null, "healthconnect"))
    }
}
