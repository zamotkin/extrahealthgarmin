package com.zamotkin.extrahealthgarmin

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the privacy policy's promise that no measurement value leaves the
 * device in a backup (docs/privacy-policy.md, section 4): every file that
 * holds a measurement value — the Room database with its WAL and SHM
 * companions, the blood-pressure upload journal, the two state files that
 * keep full blood-pressure or hydration readings while they wait for a pulse
 * or for Garmin's daily total (`blood-pressure-sync.json`,
 * `hydration-sync.json`), the weigh-in upload journal (`upload_journal.json`,
 * every uploaded weigh-in as time and weight), the weigh-in sync state
 * (`hc-sync-state.json`, the cached body height) and the folder of the
 * standard-BLE fingerprint journals (`ble1810-fingerprints/`, the dedup
 * fingerprints of clock-less readings) — is excluded from Android's cloud
 * backup and device-to-device transfer, in both rule files and in every
 * section of them. A reading restored onto another device cannot be taken
 * back.
 *
 * The last three are excluded as a whole folder or file because Android's
 * backup rules take no wildcards — which is why the fingerprint journals
 * (one file per monitor, named with the monitor's address) live in a folder
 * of their own (`Ble1810FingerprintJournalTest` pins the move).
 *
 * Plain JUnit on purpose: the rules are read as text from the module's source
 * root (`user.dir` is the `app` module, the way [DocumentationConsistencyTest]
 * finds the repository root) — no XML parser, so a failure names the exact
 * line that is missing.
 */
class BackupRulesTest {

    private val moduleDir: File = File(requireNotNull(System.getProperty("user.dir")))

    private fun rules(name: String): String = File(moduleDir, "src/main/res/xml/$name").readText()

    /** The content of the `<[section]>` element of [xml]: from its opening tag to its closing tag. */
    private fun sectionOf(xml: String, section: String, document: String): String {
        val open = Regex("<$section(?:\\s[^>]*)?>").find(xml)
            ?: error("$document has no <$section> section")
        val close = xml.indexOf("</$section>", open.range.last + 1)
        assertTrue("$document's <$section> section is never closed", close > 0)
        return xml.substring(open.range.last + 1, close)
    }

    /** Every file and database that holds a measurement value is excluded, by its own domain, from [section]. */
    private fun assertMeasurementValuesExcluded(section: String, sectionName: String, document: String) {
        val excludes = Regex("<exclude\\s+domain=\"(file|database)\"\\s+path=\"([^\"]+)\"\\s*/?>")
            .findAll(section).map { it.groupValues[1] to it.groupValues[2] }.toSet()
        EXCLUDED_FILES.forEach { path ->
            assertTrue("$document's $sectionName section must exclude the file $path — it holds measurement values", "file" to path in excludes)
        }
        EXCLUDED_DATABASES.forEach { path ->
            assertTrue("$document's $sectionName section must exclude the database $path — it holds measurement values", "database" to path in excludes)
        }
    }

    /** The API < 31 rules: one root element, and it must keep every measurement value out of the auto-backup. */
    @Test
    fun `backup rules exclude every file that holds a measurement value from the full backup`() {
        val xml = rules("backup_rules.xml")
        assertMeasurementValuesExcluded(sectionOf(xml, "full-backup-content", "backup_rules.xml"), "full-backup-content", "backup_rules.xml")
    }

    /** The API 31+ rules: cloud backup and device transfer each, so a measurement value never leaves the device either way. */
    @Test
    fun `data extraction rules exclude every file that holds a measurement value from cloud backup and device transfer`() {
        val xml = rules("data_extraction_rules.xml")
        listOf("cloud-backup", "device-transfer").forEach { section ->
            assertMeasurementValuesExcluded(sectionOf(xml, section, "data_extraction_rules.xml"), section, "data_extraction_rules.xml")
        }
    }

    private companion object {
        /**
         * The `file` domain entries under `filesDir` that hold measurement values: the two upload journals, the
         * three state files and the folder of the standard-BLE fingerprint journals.
         */
        val EXCLUDED_FILES = listOf(
            "bp_upload_journal.json",
            "blood-pressure-sync.json",
            "hydration-sync.json",
            "upload_journal.json",
            "hc-sync-state.json",
            "ble1810-fingerprints"
        )

        /** The blood-pressure Room database and its write-ahead log and shared-memory companions. */
        val EXCLUDED_DATABASES = listOf("blood_pressure.db", "blood_pressure.db-wal", "blood_pressure.db-shm")
    }
}
