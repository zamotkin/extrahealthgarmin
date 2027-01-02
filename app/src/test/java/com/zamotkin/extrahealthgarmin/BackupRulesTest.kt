package com.zamotkin.extrahealthgarmin

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the privacy policy's promise that no reading leaves the device in a
 * backup (docs/privacy-policy.md, section 4): every file that carries
 * blood-pressure or hydration readings — the Room database with its WAL and
 * SHM companions, the upload journal, and the two state files that keep full
 * readings while they wait for a pulse or for Garmin's daily total
 * (`blood-pressure-sync.json`, `hydration-sync.json`) — is excluded from
 * Android's cloud backup and device-to-device transfer, in both rule files
 * and in every section of them. Losing the two state files in a restore costs
 * only a fresh changes token; a reading restored onto another device cannot be
 * taken back.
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

    /** Every reading-carrying file and database is excluded, by its own domain, from [section]. */
    private fun assertReadingsExcluded(section: String, sectionName: String, document: String) {
        val excludes = Regex("<exclude\\s+domain=\"(file|database)\"\\s+path=\"([^\"]+)\"\\s*/?>")
            .findAll(section).map { it.groupValues[1] to it.groupValues[2] }.toSet()
        EXCLUDED_FILES.forEach { path ->
            assertTrue("$document's $sectionName section must exclude the file $path — it carries readings", "file" to path in excludes)
        }
        EXCLUDED_DATABASES.forEach { path ->
            assertTrue("$document's $sectionName section must exclude the database $path — it carries readings", "database" to path in excludes)
        }
    }

    /** The API < 31 rules: one root element, and it must keep every reading out of the auto-backup. */
    @Test
    fun `backup rules exclude every reading carrying file from the full backup`() {
        val xml = rules("backup_rules.xml")
        assertReadingsExcluded(sectionOf(xml, "full-backup-content", "backup_rules.xml"), "full-backup-content", "backup_rules.xml")
    }

    /** The API 31+ rules: cloud backup and device transfer each, so a reading never leaves the device either way. */
    @Test
    fun `data extraction rules exclude every reading carrying file from cloud backup and device transfer`() {
        val xml = rules("data_extraction_rules.xml")
        listOf("cloud-backup", "device-transfer").forEach { section ->
            assertReadingsExcluded(sectionOf(xml, section, "data_extraction_rules.xml"), section, "data_extraction_rules.xml")
        }
    }

    private companion object {
        /** The files in `filesDir` that carry readings: the BP upload journal and the two sync state files. */
        val EXCLUDED_FILES = listOf("bp_upload_journal.json", "blood-pressure-sync.json", "hydration-sync.json")

        /** The blood-pressure Room database and its write-ahead log and shared-memory companions. */
        val EXCLUDED_DATABASES = listOf("blood_pressure.db", "blood_pressure.db-wal", "blood_pressure.db-shm")
    }
}
