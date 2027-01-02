package com.zamotkin.extrahealthgarmin.devices.ble1810

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * [Ble1810FingerprintJournal] tests (task tefal2garmin-app-redesign-v3-xlg.9):
 * the occurrence-counting dedup for timestamp-less records, the pass-through
 * of timestamp-carrying records, and the file persistence (roundtrip,
 * corrupted file, merge-on-save, the excluded folder and the move of a
 * journal written before it existed). File-based like
 * [com.zamotkin.extrahealthgarmin.devices.store.ConnectedSourceStoreTest]:
 * plain JVM with a temp folder; android.util.Log runs against stubbed
 * framework methods and org.json comes from the JVM test dependency. Every
 * address and value below is synthetic.
 */
class Ble1810FingerprintJournalTest {

    private companion object {
        /** A synthetic BLE address — no real monitor's. */
        const val ADDRESS = "AA:BB:CC:DD:EE:FF"

        /** The journal folder under `filesDir`, the literal the backup rules exclude. */
        const val FOLDER = "ble1810-fingerprints"
    }

    @get:Rule
    val tmp = TemporaryFolder()

    private fun measurement(
        systolic: Int,
        timestampEpochSec: Long? = null
    ): Ble1810Measurement = Ble1810Measurement(
        systolicMmHg = systolic,
        diastolicMmHg = 80,
        mapMmHg = 102,
        pulseBpm = 64,
        timestampEpochSec = timestampEpochSec ?: 1_000,
        timestampFromDeviceClock = timestampEpochSec != null,
        userId = null,
        status = Ble1810MeasurementStatus(
            bodyMovement = false,
            cuffTooLoose = false,
            irregularPulse = false,
            improperPosition = false,
            raw = 0
        )
    )

    private fun journal(): Ble1810FingerprintJournal =
        Ble1810FingerprintJournal.inFilesDir(tmp.root, ADDRESS)

    // ------------------------------------------------------------------ //
    //  Occurrence counting (timestamp-less records)                       //
    // ------------------------------------------------------------------ //

    @Test
    fun `first pass delivers every timestamp-less record`() {
        val journal = journal()

        val delivered = journal.filterUnseen(listOf(measurement(120), measurement(125)))

        assertEquals(listOf(120, 125), delivered.map { it.systolicMmHg })
        journal.markSeen(delivered)
        assertEquals(2, journal.fingerprintCount())
    }

    @Test
    fun `full re-read of the same records delivers nothing`() {
        val journal = journal()
        val burst = listOf(measurement(120), measurement(125))
        journal.markSeen(journal.filterUnseen(burst))

        assertEquals(emptyList<Ble1810Measurement>(), journal.filterUnseen(burst))
    }

    @Test
    fun `a re-read extended by new records delivers only the new ones`() {
        val journal = journal()
        journal.markSeen(journal.filterUnseen(listOf(measurement(120), measurement(125))))

        val delivered = journal.filterUnseen(
            listOf(measurement(120), measurement(125), measurement(130))
        )

        assertEquals(listOf(130), delivered.map { it.systolicMmHg })
    }

    @Test
    fun `two identical records in one burst are both delivered, then both recognized`() {
        val journal = journal()
        val burst = listOf(measurement(120), measurement(120))

        val firstPass = journal.filterUnseen(burst)
        journal.markSeen(firstPass)

        assertEquals(2, firstPass.size)
        assertEquals(emptyList<Ble1810Measurement>(), journal.filterUnseen(burst))
    }

    @Test
    fun `different values never dedup each other`() {
        val journal = journal()
        journal.markSeen(journal.filterUnseen(listOf(measurement(120))))

        val delivered = journal.filterUnseen(listOf(measurement(126)))

        assertEquals(1, delivered.size)
    }

    // ------------------------------------------------------------------ //
    //  Timestamp-carrying records                                         //
    // ------------------------------------------------------------------ //

    @Test
    fun `timestamp-carrying records pass through and never touch the journal`() {
        val journal = journal()
        val deviceTimed = measurement(120, timestampEpochSec = 1_760_000_000)

        val firstPass = journal.filterUnseen(listOf(deviceTimed))
        journal.markSeen(firstPass)
        val secondPass = journal.filterUnseen(listOf(deviceTimed))

        assertEquals(1, firstPass.size)
        assertEquals(1, secondPass.size) // identity is the stable device time, dedup is downstream
        assertEquals(0, journal.fingerprintCount())
    }

    // ------------------------------------------------------------------ //
    //  Persistence                                                        //
    // ------------------------------------------------------------------ //

    @Test
    fun `counts survive a new journal instance from the same file`() {
        val burst = listOf(measurement(120), measurement(125))
        journal().let { first ->
            first.markSeen(first.filterUnseen(burst))
        }

        val reloaded = journal()

        assertEquals(emptyList<Ble1810Measurement>(), reloaded.filterUnseen(burst))
    }

    @Test
    fun `a corrupted journal file loads empty, never throws`() {
        val file = File(folder(), Ble1810FingerprintJournal.fileNameFor(ADDRESS)).apply { parentFile.mkdirs() }
        file.writeText("not json at all")

        val journal = journal()

        assertEquals(0, journal.fingerprintCount())
        assertEquals(1, journal.filterUnseen(listOf(measurement(120))).size)
    }

    // ------------------------------------------------------------------ //
    //  The excluded folder (security review of 3.5.0)                      //
    //  Android's backup rules take no wildcards, so the journals - one    //
    //  file per monitor, named with the monitor's address - live in a     //
    //  folder that backup_rules.xml / data_extraction_rules.xml exclude   //
    //  as a whole; a journal from before the folder existed is moved in.  //
    // ------------------------------------------------------------------ //

    /** The journal file of [ADDRESS] as an earlier version of the app wrote it: directly under `filesDir`. */
    private fun legacyFile(): File = File(tmp.root, Ble1810FingerprintJournal.fileNameFor(ADDRESS))

    /** The journal file of [ADDRESS] inside the excluded folder. */
    private fun folderFile(): File = File(folder(), Ble1810FingerprintJournal.fileNameFor(ADDRESS))

    private fun folder(): File = File(tmp.root, FOLDER)

    /** A legacy journal holding one count for the [measurement] with systolic 120. */
    private fun writeLegacyJournal() {
        legacyFile().writeText("""{"counts":{"${measurement(120).valueFingerprint()}":1}}""")
    }

    @Test
    fun `a_legacy_journal_is_moved_into_the_excluded_folder`() {
        writeLegacyJournal()

        val journal = journal()

        assertFalse("the legacy file is gone", legacyFile().exists())
        assertTrue("the journal lives in the excluded folder", folderFile().isFile)
        assertEquals("its counts came along", 1, journal.fingerprintCount())
        assertEquals(emptyList<Ble1810Measurement>(), journal.filterUnseen(listOf(measurement(120))))

        journal.markSeen(journal.filterUnseen(listOf(measurement(125))))

        assertFalse("nothing is written back to the legacy location", legacyFile().exists())
        assertEquals("and the folder file holds both counts", 2, journal().fingerprintCount())
    }

    @Test
    fun `a_journal_without_a_legacy_file_starts_in_the_folder`() {
        val journal = journal()
        journal.markSeen(journal.filterUnseen(listOf(measurement(120), measurement(125))))

        assertTrue("the journal lives in the excluded folder", folderFile().isFile)
        assertEquals("the folder holds the journal and no temporary file", listOf(folderFile().name), folder().listFiles()?.map { it.name })
        assertEquals("and nothing is written directly under filesDir", listOf(FOLDER), tmp.root.listFiles()?.map { it.name })

        assertEquals(emptyList<Ble1810Measurement>(), journal().filterUnseen(listOf(measurement(120), measurement(125))))
    }

    @Test
    fun `a_failed_move_keeps_using_the_legacy_file`() {
        writeLegacyJournal()
        // A directory in the way of the new file: the move cannot succeed.
        folderFile().apply { parentFile.mkdirs(); mkdirs(); resolve("in-the-way").writeText("") }
        assertTrue(folderFile().isDirectory)

        val journal = journal()

        assertEquals("the legacy counts are loaded", 1, journal.fingerprintCount())
        journal.markSeen(journal.filterUnseen(listOf(measurement(125))))

        assertTrue("the legacy file stays - the journal keeps using it in place", legacyFile().isFile)
        assertTrue("the obstruction is left alone", folderFile().isDirectory)
        assertEquals("the new count is persisted into the legacy file", 2, JSONObject(legacyFile().readText()).getJSONObject("counts").length())

        val reloaded = journal()
        assertEquals(
            "a new instance reads the same legacy file: nothing is imported twice",
            emptyList<Ble1810Measurement>(),
            reloaded.filterUnseen(listOf(measurement(120), measurement(125)))
        )
    }

    @Test
    fun `merge-on-save keeps counts another instance persisted`() {
        val first = journal()
        val second = journal() // constructed before first saved anything

        first.markSeen(first.filterUnseen(listOf(measurement(120))))
        second.markSeen(second.filterUnseen(listOf(measurement(125))))

        val reloaded = journal()
        assertEquals(
            emptyList<Ble1810Measurement>(),
            reloaded.filterUnseen(listOf(measurement(120), measurement(125)))
        )
    }

    @Test
    fun `journal file name dashes the MAC colons`() {
        assertEquals(
            "ble1810-AA-BB-CC-DD-EE-FF-fingerprints.json",
            Ble1810FingerprintJournal.fileNameFor(ADDRESS)
        )
    }
}
