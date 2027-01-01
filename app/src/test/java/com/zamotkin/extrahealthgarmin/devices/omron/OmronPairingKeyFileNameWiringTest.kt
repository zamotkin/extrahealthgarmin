package com.zamotkin.extrahealthgarmin.devices.omron

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pins the pairing-key file-name wiring (epic tefal2garmin-gar R2, audit
 * fix 5): a source saved earlier keeps working only while every code path
 * finds the stored key under the SAME file name - the type's read/auto-key
 * paths ([OmronBleSourceType.createFromDevice] /
 * [OmronBleSourceType.obtainAutoPairingKeyRef]), the add-source factory's
 * guided pairing (ui/screens/devices/AddSourceViewModelFactory) and the
 * debug receiver's key import/export.
 *
 * The factory and the debug receiver are Android-bound (Application,
 * Bluetooth, the AndroidKeyStore) and cannot run in this module's JVM unit
 * tests - the factory's guided-pairing lambda would drive real BLE - so
 * the wiring is pinned the way NoSensitiveDataInLogsTest pins its rules:
 * by scanning the sources. The file name literal may exist exactly once
 * (the constant in [OmronBleSourceType]); every other site must reference
 * the constant, and the stored-key ref the flow persists is that name.
 */
class OmronPairingKeyFileNameWiringTest {

    /** The historical file name - R2 forbids changing it (stored keys). */
    private val KEY_FILE_LITERAL = "omron-pairing-key"

    private val moduleDir = File(requireNotNull(System.getProperty("user.dir")))

    private fun source(relativePath: String): String {
        val file = File(moduleDir, relativePath)
        assertTrue("source not found under the module dir: $relativePath", file.isFile)
        return file.readText()
    }

    /** Every Kotlin source line that carries the file name literal. */
    private fun literalHits(): List<Pair<File, String>> =
        listOf("src/main/java", "src/debug/java").flatMap { root ->
            moduleDir.resolve(root).walkTopDown()
                .filter { it.isFile && it.name.endsWith(".kt") }
                .flatMap { file ->
                    file.readText().lineSequence()
                        .filter { it.contains("\"$KEY_FILE_LITERAL\"") }
                        .map { file to it }
                }
        }

    @Test
    fun `the file name is one plain segment so every filesDir resolution agrees`() {
        val name = OmronBleSourceType.PAIRING_KEY_FILE_NAME
        // Every consumer resolves the ref as File(filesDir, ref) - a path
        // separator in the name would break that contract and move the file.
        assertTrue("the key file name must be a single path segment: $name", !name.contains('/'))
        assertEquals(name, File(File("filesDir"), name).name)
    }

    @Test
    fun `the file name literal exists exactly once and only as the type's constant`() {
        val hits = literalHits()
        assertEquals(
            "the pairing-key file name literal must live only in the " +
                "OmronBleSourceType constant:\n$hits",
            1,
            hits.size
        )
        val (file, line) = hits.single()
        assertTrue(
            "the literal must live in devices/omron/OmronBleSource.kt: $file",
            file.invariantSeparatorsPath.endsWith("devices/omron/OmronBleSource.kt")
        )
        assertTrue(
            "the literal must be the PAIRING_KEY_FILE_NAME constant: $line",
            line.contains("PAIRING_KEY_FILE_NAME")
        )
    }

    @Test
    fun `the type returns the file name as the stored-key ref`() {
        // The ref the add-source flow persists into ConnectedSource.pairingKeyRef
        // IS the file name the read path opens - one name, one file.
        val typeSource = source("src/main/java/com/zamotkin/extrahealthgarmin/devices/omron/OmronBleSource.kt")
        assertTrue(
            "obtainAutoPairingKeyRef must return PAIRING_KEY_FILE_NAME",
            typeSource.contains("return PAIRING_KEY_FILE_NAME")
        )
    }

    @Test
    fun `the add-source factory builds its guided-pairing key store on the shared constant`() {
        val factorySource = source(
            "src/main/java/com/zamotkin/extrahealthgarmin/ui/screens/devices/AddSourceViewModel.kt"
        )
        assertTrue(
            "the factory's guided pairing must resolve the key file through " +
                "OmronBleSourceType.PAIRING_KEY_FILE_NAME (no private literal)",
            factorySource.contains("OmronBleSourceType.PAIRING_KEY_FILE_NAME")
        )
    }

    @Test
    fun `the debug receiver aliases the shared constant`() {
        val receiverSource = source(
            "src/debug/java/com/zamotkin/extrahealthgarmin/debug/OmronDevReceiver.kt"
        )
        assertTrue(
            "the debug key import/export must alias OmronBleSourceType.PAIRING_KEY_FILE_NAME",
            receiverSource.contains("OmronBleSourceType.PAIRING_KEY_FILE_NAME")
        )
    }
}
