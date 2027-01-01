package com.zamotkin.extrahealthgarmin.devices.presence

import com.zamotkin.extrahealthgarmin.devices.api.SyncMode
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins [PresenceWatchPolicy.watched] (epic tefal2garmin-w48, task w48.1) on
 * the plain JVM: which stored rows a presence watch applies to (BLE rows -
 * the ones carrying a BLE address - with BOTH the per-source watch flag and
 * the post-read autosync upload on), and the availability gate (an
 * unavailable system watches nothing, whatever the rows say). Pure
 * function, no Android types - the harness stages plain rows.
 */
class PresenceWatchPolicyTest {

    // ------------------------------------------------------------------ //
    //  Fixtures                                                          //
    // ------------------------------------------------------------------ //

    /** An Omron-shaped row (BLE, with address) with the given knobs. */
    private fun omronRow(
        id: String,
        autoSync: Boolean = true,
        watchPresence: Boolean = true,
    ) = ConnectedSource(
        id = id,
        sourceTypeId = "omron-ble",
        name = "OMRON M7 $id",
        address = "AA:BB:CC:DD:EE:FF",
        userSlot = 1,
        syncMode = SyncMode.CURRENT,
        autoSync = autoSync,
        watchPresence = watchPresence,
        createdAt = 1L,
    )

    /** A standard 0x1810 row (BLE too, slotless). */
    private fun standardBleRow(
        id: String,
        autoSync: Boolean = true,
        watchPresence: Boolean = true,
    ) = ConnectedSource(
        id = id,
        sourceTypeId = "ble-standard-1810",
        name = "Standard BLE $id",
        address = "AA:BB:CC:DD:EE:11",
        syncMode = SyncMode.HISTORY,
        autoSync = autoSync,
        watchPresence = watchPresence,
        createdAt = 1L,
    )

    /** A Health Connect row (singleton type - never a BLE address). */
    private fun hcRow() = ConnectedSource(
        id = "hc",
        sourceTypeId = "health-connect",
        name = "Health Connect",
        syncMode = SyncMode.CURRENT,
        autoSync = true,
        watchPresence = true,
        createdAt = 1L,
    )

    // ------------------------------------------------------------------ //
    //  Which rows are watched                                            //
    // ------------------------------------------------------------------ //

    @Test
    fun `ble rows with autosync and the flag on are watched`() {
        val watched = listOf(omronRow("omron"), standardBleRow("ble"))

        assertEquals(watched, PresenceWatchPolicy.watched(watched, available = true))
    }

    @Test
    fun `a health connect source is never watched whatever its flags say`() {
        assertEquals(
            emptyList<ConnectedSource>(),
            PresenceWatchPolicy.watched(listOf(hcRow()), available = true)
        )
    }

    @Test
    fun `a ble source with autosync off is not watched`() {
        assertEquals(
            emptyList<ConnectedSource>(),
            PresenceWatchPolicy.watched(listOf(omronRow("omron", autoSync = false)), available = true)
        )
    }

    @Test
    fun `a ble source with the presence flag off is not watched`() {
        assertEquals(
            emptyList<ConnectedSource>(),
            PresenceWatchPolicy.watched(listOf(omronRow("omron", watchPresence = false)), available = true)
        )
    }

    @Test
    fun `only the matching rows of a mixed list are watched`() {
        val rows = listOf(
            hcRow(),
            omronRow("omron-autosync-off", autoSync = false),
            omronRow("omron-flag-off", watchPresence = false),
            omronRow("omron-watched"),
            standardBleRow("ble-watched"),
        )

        val ids = PresenceWatchPolicy.watched(rows, available = true).map { it.id }

        assertEquals(listOf("omron-watched", "ble-watched"), ids)
    }

    // ------------------------------------------------------------------ //
    //  Availability gate and order                                       //
    // ------------------------------------------------------------------ //

    @Test
    fun `an unavailable system watches nothing regardless of flags`() {
        val rows = listOf(omronRow("omron"), standardBleRow("ble"), hcRow())

        assertEquals(emptyList<ConnectedSource>(), PresenceWatchPolicy.watched(rows, available = false))
    }

    @Test
    fun `the watched set does not depend on input order`() {
        val rows = listOf(omronRow("omron"), standardBleRow("ble"))

        val forward = PresenceWatchPolicy.watched(rows, available = true).map { it.id }
        val backward = PresenceWatchPolicy.watched(rows.reversed(), available = true)
            .sortedBy { it.id }
            .map { it.id }

        assertEquals(forward.sorted(), backward)
        assertTrue(forward.containsAll(listOf("omron", "ble")))
    }
}
