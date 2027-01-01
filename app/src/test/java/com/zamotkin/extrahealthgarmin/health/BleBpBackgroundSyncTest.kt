package com.zamotkin.extrahealthgarmin.health

import com.zamotkin.extrahealthgarmin.data.UploadOutcome
import com.zamotkin.extrahealthgarmin.devices.SourceReadOutcome
import com.zamotkin.extrahealthgarmin.devices.SourceRegistry
import com.zamotkin.extrahealthgarmin.devices.api.BpReading
import com.zamotkin.extrahealthgarmin.devices.api.SourceReadResult
import com.zamotkin.extrahealthgarmin.devices.api.SyncMode
import com.zamotkin.extrahealthgarmin.devices.ble1810.Ble1810BpSourceType
import com.zamotkin.extrahealthgarmin.devices.healthconnect.HealthConnectBpSourceType
import com.zamotkin.extrahealthgarmin.devices.omron.OmronBleSourceType
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSource
import com.zamotkin.extrahealthgarmin.omron.data.OmronBpRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins [BleBpBackgroundSync] (task tefal2garmin-3uq, epic tefal2garmin-rgu
 * "Omron auto-read Phase 1") on the plain JVM: which stored rows a
 * background pass picks up (every autosync BLE source, slotted or slotless
 * - only autosync-off rows and the singleton Health Connect type are
 * skipped), the upload gate (only a store-confirmed successful read
 * uploads, through the same slot-scoped call the Measurements tab makes),
 * and the never-stop policy (KeyRejected and Timeout skip quietly without
 * uploading while the remaining sources still run; one source's throwing
 * seam neither prevents the next source's read nor fails the pass).
 *
 * Same harness conventions as MeasurementsViewModelTest: the REAL registry
 * type objects (plain JVM - Omron and 0x1810 as the BLE shapes, Health
 * Connect as the singleton), the read and upload passes as hand fakes
 * over call logs, the store rows as a mutable list behind the loader
 * seam. Real BLE runs only in the on-device verification.
 */
class BleBpBackgroundSyncTest {

    // ------------------------------------------------------------------ //
    //  Harness                                                           //
    // ------------------------------------------------------------------ //

    /** The production registry: Omron + 0x1810 (BLE) and Health Connect (singleton). */
    private val registry = SourceRegistry(
        listOf(OmronBleSourceType, Ble1810BpSourceType, HealthConnectBpSourceType)
    )

    /** What the loader seam answers; tests stage their rows here. */
    private var rows: List<ConnectedSource> = emptyList()

    /** Canned read outcomes per source id. */
    private val outcomes = mutableMapOf<String, SourceReadOutcome>()

    /** Source ids whose read seam throws instead of answering. */
    private val throwing = mutableSetOf<String>()

    /** Ids of the sources the pass read, in pass order. */
    private val readCalls = mutableListOf<String>()

    /** Slots the pass uploaded, in pass order. */
    private val uploadSlots = mutableListOf<Int>()

    private fun newPass() = BleBpBackgroundSync(
        sources = { rows },
        registry = registry,
        readSource = { source ->
            readCalls += source.id
            if (source.id in throwing) {
                throw RuntimeException("seam blew up for '${source.id}'")
            }
            outcomes[source.id]
                ?: SourceReadOutcome(SourceReadResult.Failed("no canned outcome for '${source.id}'"))
        },
        upload = { userSlot ->
            uploadSlots += userSlot
            UploadOutcome.NotNeeded
        },
    )

    // ------------------------------------------------------------------ //
    //  Fixtures                                                          //
    // ------------------------------------------------------------------ //

    /** An Omron-shaped row (BLE, SLOTS attribution) with the given knobs. */
    private fun omronSource(
        id: String,
        autoSync: Boolean = true,
        userSlot: Int? = 1,
    ) = ConnectedSource(
        id = id,
        sourceTypeId = "omron-ble",
        name = "OMRON M7 $id",
        address = "AA:BB:CC:DD:EE:FF",
        userSlot = userSlot,
        syncMode = SyncMode.CURRENT,
        autoSync = autoSync,
        createdAt = 1L,
    )

    /** A standard 0x1810 row (BLE, but slotless - NONE attribution). */
    private fun standardBleSource(id: String, autoSync: Boolean = true) = ConnectedSource(
        id = id,
        sourceTypeId = "ble-standard-1810",
        name = "Standard BLE $id",
        address = "AA:BB:CC:DD:EE:11",
        syncMode = SyncMode.HISTORY,
        autoSync = autoSync,
        createdAt = 1L,
    )

    /** A Health Connect row (singleton type - its connect step is a grant). */
    private fun hcSource(id: String) = ConnectedSource(
        id = id,
        sourceTypeId = "health-connect",
        name = "health-connect",
        syncMode = SyncMode.CURRENT,
        createdAt = 1L,
    )

    /** A successful read whose store step confirmed [inserted] + [duplicates] rows. */
    private fun success(inserted: Int, duplicates: Int = 0) = SourceReadOutcome(
        result = SourceReadResult.Success(listOf(reading(1_000))),
        stored = OmronBpRepository.StoreResult(insertedCount = inserted, duplicatesCount = duplicates)
    )

    /** A successful read whose store step wrote nothing (DAO failure). */
    private fun storeFailed() = SourceReadOutcome(
        result = SourceReadResult.Success(listOf(reading(1_000))),
        stored = OmronBpRepository.StoreResult(insertedCount = 0, duplicatesCount = 0, success = false)
    )

    private fun reading(timestampEpochSec: Long) = BpReading(
        timestampEpochSec = timestampEpochSec,
        systolic = 120,
        diastolic = 80,
        pulse = 70,
        userSlot = 1
    )

    // ------------------------------------------------------------------ //
    //  Selection                                                          //
    // ------------------------------------------------------------------ //

    @Test
    fun `reads every autosync ble source and uploads its slot`() = runTest {
        rows = listOf(
            omronSource("omron-1", userSlot = 1),
            omronSource("omron-2", userSlot = 2),
        )
        outcomes["omron-1"] = success(inserted = 2)
        // All-duplicates is still a confirmed store: the upload runs and the
        // coordinator's own pending check says NotNeeded - the tab's rule.
        outcomes["omron-2"] = success(inserted = 0, duplicates = 3)

        newPass().runPass()

        assertEquals(listOf("omron-1", "omron-2"), readCalls)
        assertEquals(listOf(1, 2), uploadSlots)
    }

    @Test
    fun `skips autosync-off and health connect sources`() = runTest {
        rows = listOf(
            omronSource("omron-off", autoSync = false),
            standardBleSource("ble-1810-off", autoSync = false),
            hcSource("hc-1"),
        )

        newPass().runPass()

        assertTrue(readCalls.isEmpty())
        assertTrue(uploadSlots.isEmpty())
    }

    /**
     * Task tefal2garmin-szf: a slotless standard 0x1810 source (NONE
     * attribution - its row can never carry a user slot, the add flow
     * stores null) with autosync on IS read unattended, exactly as the
     * README's "a BLE source with automatic upload on" promises and its
     * detail-screen toggle implies; its upload rides the app owner's slot,
     * the slot its readings are stored under. Health Connect stays out -
     * not by the slot clause but by its type shape (a singleton, not a
     * [com.zamotkin.extrahealthgarmin.devices.api.BleBpSourceType]).
     */
    @Test
    fun `reads a slotless standard ble source and uploads the app owner slot`() = runTest {
        rows = listOf(standardBleSource("ble-1810"))
        outcomes["ble-1810"] = success(inserted = 1)

        newPass().runPass()

        assertEquals(listOf("ble-1810"), readCalls)
        assertEquals(
            "a slotless source uploads the app owner's slot",
            listOf(BpReading.APP_OWNER_SLOT),
            uploadSlots
        )
    }

    // ------------------------------------------------------------------ //
    //  Upload gate                                                        //
    // ------------------------------------------------------------------ //

    @Test
    fun `uploads only after a store-confirmed successful read`() = runTest {
        rows = listOf(
            omronSource("omron-failed"),
            omronSource("omron-store-failed"),
            omronSource("omron-ok", userSlot = 2),
        )
        outcomes["omron-failed"] = SourceReadOutcome(SourceReadResult.Failed("device error"))
        outcomes["omron-store-failed"] = storeFailed()
        outcomes["omron-ok"] = success(inserted = 1)

        newPass().runPass()

        // Every candidate is read; only the store-confirmed success uploads.
        assertEquals(listOf("omron-failed", "omron-store-failed", "omron-ok"), readCalls)
        assertEquals(listOf(2), uploadSlots)
    }

    // ------------------------------------------------------------------ //
    //  Never-stop policy                                                  //
    // ------------------------------------------------------------------ //

    @Test
    fun `key rejected skips the upload and still processes the remaining sources`() = runTest {
        rows = listOf(
            omronSource("omron-rejected"),
            omronSource("omron-ok", userSlot = 2),
        )
        outcomes["omron-rejected"] = SourceReadOutcome(SourceReadResult.KeyRejected("wrong key"))
        outcomes["omron-ok"] = success(inserted = 1)

        // Terminal for the rejected source's pass only - no exception, no
        // upload, and the next source still reads and uploads.
        newPass().runPass()

        assertEquals(listOf("omron-rejected", "omron-ok"), readCalls)
        assertEquals(listOf(2), uploadSlots)
    }

    @Test
    fun `timeout is a silent skip without upload`() = runTest {
        rows = listOf(omronSource("omron-1"))
        outcomes["omron-1"] = SourceReadOutcome(SourceReadResult.Timeout("BLE scan timed out"))

        newPass().runPass()

        assertEquals(listOf("omron-1"), readCalls)
        assertTrue(uploadSlots.isEmpty())
    }

    @Test
    fun `disconnected is a silent skip without upload`() = runTest {
        rows = listOf(
            omronSource("omron-gone"),
            omronSource("omron-ok", userSlot = 2),
        )
        outcomes["omron-gone"] =
            SourceReadOutcome(SourceReadResult.Disconnected("GATT died mid-read"))
        outcomes["omron-ok"] = success(inserted = 1)

        // Expected in the background (the monitor went away mid-pass): the
        // source is skipped quietly and the next one still reads+uploads.
        newPass().runPass()

        assertEquals(listOf("omron-gone", "omron-ok"), readCalls)
        assertEquals(listOf(2), uploadSlots)
    }

    @Test
    fun `connection required skips the upload and still processes the remaining sources`() = runTest {
        rows = listOf(
            omronSource("omron-needs-user"),
            omronSource("omron-ok"),
        )
        outcomes["omron-needs-user"] =
            SourceReadOutcome(SourceReadResult.ConnectionRequired("bond removed; re-pairing needs the UI"))
        outcomes["omron-ok"] = success(inserted = 1)

        newPass().runPass()

        assertEquals(listOf("omron-needs-user", "omron-ok"), readCalls)
        assertEquals(listOf(1), uploadSlots)
    }

    // ------------------------------------------------------------------ //
    //  Mid-pass re-read rules (task tefal2garmin-szf)                    //
    // ------------------------------------------------------------------ //

    @Test
    fun `autosync turned off mid-pass skips the upload`() = runTest {
        rows = listOf(omronSource("omron-1", userSlot = 1))
        val pass = BleBpBackgroundSync(
            sources = { rows },
            registry = registry,
            readSource = { source ->
                readCalls += source.id
                // The user flips the toggle while the pass runs: the row the
                // re-read after the pass sees must decide, not the snapshot
                // the pass started from.
                rows = rows.map { it.takeIf { row -> row.id != source.id } ?: it.copy(autoSync = false) }
                success(inserted = 1)
            },
            upload = { userSlot ->
                uploadSlots += userSlot
                UploadOutcome.NotNeeded
            },
        )

        pass.runPass()

        assertEquals(listOf("omron-1"), readCalls)
        assertTrue("a mid-pass opt-out must suppress the upload", uploadSlots.isEmpty())
    }

    @Test
    fun `a source removed mid-pass uploads nothing`() = runTest {
        rows = listOf(omronSource("omron-1", userSlot = 1))
        val pass = BleBpBackgroundSync(
            sources = { rows },
            registry = registry,
            readSource = { source ->
                readCalls += source.id
                // The user removes the source while its pass runs: the
                // re-read finds no row and nothing is uploaded for it.
                rows = rows.filterNot { it.id == source.id }
                success(inserted = 2)
            },
            upload = { userSlot ->
                uploadSlots += userSlot
                UploadOutcome.NotNeeded
            },
        )

        pass.runPass()

        assertEquals(listOf("omron-1"), readCalls)
        assertTrue("a removed source must not upload", uploadSlots.isEmpty())
    }

    @Test
    fun `a slot cleared mid-pass uploads the app owner slot`() = runTest {
        rows = listOf(omronSource("omron-1", userSlot = 1))
        val pass = BleBpBackgroundSync(
            sources = { rows },
            registry = registry,
            readSource = { source ->
                readCalls += source.id
                // The user clears the slot picker while the pass runs: the
                // re-read sees no slot and the upload falls back to the app
                // owner's - the tab's rule.
                rows = rows.map { it.takeIf { row -> row.id != source.id } ?: it.copy(userSlot = null) }
                success(inserted = 1)
            },
            upload = { userSlot ->
                uploadSlots += userSlot
                UploadOutcome.NotNeeded
            },
        )

        pass.runPass()

        assertEquals(listOf("omron-1"), readCalls)
        assertEquals(
            "a cleared slot uploads the app owner's slot",
            listOf(BpReading.APP_OWNER_SLOT),
            uploadSlots
        )
    }

    @Test
    fun `a throwing read of one source neither stops the next source nor fails the pass`() = runTest {
        rows = listOf(
            omronSource("omron-broken"),
            omronSource("omron-ok"),
        )
        throwing += "omron-broken"
        outcomes["omron-ok"] = success(inserted = 1)

        // Must not throw: the phase survives a broken seam.
        newPass().runPass()

        assertEquals(listOf("omron-broken", "omron-ok"), readCalls)
        assertEquals(listOf(1), uploadSlots)
    }
}
