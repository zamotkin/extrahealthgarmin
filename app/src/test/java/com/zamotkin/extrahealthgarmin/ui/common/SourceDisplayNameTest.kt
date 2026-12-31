package com.zamotkin.extrahealthgarmin.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [sourceDeviceNameOrNull] tests (task
 * tefal2garmin-ui-shared-rendering-layer-ucq, epic
 * minimalist-ui-restructure): the pure half of the sources-list naming
 * rule, previously copy-pasted in five screens. BLE names pass through
 * verbatim (unicode, emoji - no trimming or escaping); singletons and blank
 * BLE names return the null marker so the caller resolves the type's
 * display name. The composable half ([sourceDisplayName]) only chains
 * stringResource and stays out of JVM tests.
 */
class SourceDisplayNameTest {

    @Test
    fun `BLE source goes by its device name verbatim`() {
        assertEquals("Омрон 💪", sourceDeviceNameOrNull("AA:BB:CC:DD:EE:FF", "Омрон 💪"))
    }

    @Test
    fun `blank BLE device name yields the fallback marker`() {
        assertNull(sourceDeviceNameOrNull("AA:BB:CC:DD:EE:FF", " "))
        assertNull(sourceDeviceNameOrNull("AA:BB:CC:DD:EE:FF", ""))
    }

    @Test
    fun `singleton source has no device name`() {
        assertNull(sourceDeviceNameOrNull(null, "healthconnect"))
    }
}
