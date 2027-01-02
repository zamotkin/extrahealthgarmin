package com.zamotkin.extrahealthgarmin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Guard of the 3.5.0 demo screenshots (task rl2a): the seed receiver
 * `com.zamotkin.extrahealthgarmin.debug.DemoDataReceiver` and the two
 * Health Connect write permissions its weigh-in step needs exist for the
 * debug build only. The sources are read as text - plain JUnit, the way
 * [NoSensitiveDataInLogsTest] locates module files - and the receiver is
 * named by string on purpose: a test that imported it could not compile
 * for the release variant, which must stay unaware of it.
 *
 *  - no shipped source set but `debug` (main, release, a future variant)
 *    mentions the receiver, its two actions or the two write permissions;
 *  - the debug manifest declares the receiver exported under the
 *    signature-level DUMP guard, so only the adb shell can send it a
 *    broadcast (the OmronDevReceiver pattern), plus the two write
 *    permissions (Health Connect lists them for the debug app only because
 *    the debug manifest declares them).
 */
class DemoDataIsDebugOnlyTest {

    @Test
    fun `the seed is referenced from the debug source set only`() {
        val module = moduleDir()
        val violations = referencesOutsideDebug(module)
        assertTrue(
            "Demo data seeding must stay in the debug source set:\n" + violations.joinToString("\n"),
            violations.isEmpty()
        )
        // The scan must have seen the production sources: a renamed module
        // layout may not silence it.
        assertTrue("the scan found too few sources", scannedSourceCount(module) > 100)
    }

    @Test
    fun `the debug manifest declares the receiver under the dump guard`() {
        val manifest = File(moduleDir(), "src/debug/AndroidManifest.xml").readText()
        val tag = Regex("<receiver\\b[^>]*>").findAll(manifest).firstOrNull { RECEIVER_CLASS in it.value }
        assertNotNull("the debug manifest must declare $RECEIVER_CLASS", tag)
        val declared = tag!!.value
        assertTrue("the receiver must be exported for adb broadcasts: $declared", "android:exported=\"true\"" in declared)
        assertTrue("only the adb shell may trigger the seed: $declared", "android:permission=\"android.permission.DUMP\"" in declared)
        WRITE_PERMISSIONS.forEach { permission ->
            assertTrue("the debug manifest must declare $permission for the weigh-in step", "android:name=\"$permission\"" in manifest)
        }
    }

    @Test
    fun `the receiver lives in the debug source set and owns both actions`() {
        val receiver = File(moduleDir(), "src/debug/java/com/zamotkin/extrahealthgarmin/debug/DemoDataReceiver.kt")
        assertTrue("${receiver.path} must exist", receiver.isFile)
        val text = receiver.readText()
        listOf(ACTION_SEED, ACTION_CLEAR).forEach { action ->
            assertTrue("the receiver must define $action", action in text)
        }
    }

    /** The scan is not vacuous: a reference planted under a shipped root is reported, and the debug root is exempt. */
    @Test
    fun `a reference outside the debug source set is reported`() {
        val module = Files.createTempDirectory("demo-guard").toFile()
        val main = module.resolve("src/main/java").apply { mkdirs() }
        module.resolve("src/debug/java").apply { mkdirs() }
        main.resolve("A.kt").writeText("val a = \"$ACTION_SEED\"")
        module.resolve("src/debug/java/DemoDataReceiver.kt").writeText("class DemoDataReceiver")

        assertEquals(
            listOf("src/main/java/A.kt: SEED_DEMO_DATA"),
            referencesOutsideDebug(module)
        )

        main.resolve("A.kt").writeText("val a = 1")
        assertTrue(referencesOutsideDebug(module).isEmpty())
    }

    /** The module directory the unit tests run in (the app module), the same lookup the other source-reading guards use. */
    private fun moduleDir(): File = File(requireNotNull(System.getProperty("user.dir")))

    /** Every source root that ships in a non-debug build: the folders under `src/` except the debug and the test sets. */
    private fun shippedRoots(module: File): List<File> =
        module.resolve("src").listFiles().orEmpty()
            .filter { it.isDirectory && it.name !in EXEMPT_ROOTS }

    private fun textFiles(root: File): List<File> =
        root.walkTopDown().filter { it.isFile && it.extension in TEXT_EXTENSIONS }.toList()

    private fun scannedSourceCount(module: File): Int = shippedRoots(module).sumOf { textFiles(it).size }

    /** `[file]: [needle]` for every needle found in a text file of a shipped root. */
    private fun referencesOutsideDebug(module: File): List<String> =
        shippedRoots(module).flatMap { textFiles(it) }
            .flatMap { file ->
                val text = file.readText()
                NEEDLES.filter { it in text }.map { needle -> "${file.relativeTo(module)}: $needle" }
            }

    private companion object {
        const val RECEIVER_CLASS = "com.zamotkin.extrahealthgarmin.debug.DemoDataReceiver"
        const val ACTION_SEED = "SEED_DEMO_DATA"
        const val ACTION_CLEAR = "CLEAR_DEMO_DATA"

        /** The Health Connect write permissions of the seed's weigh-in step. */
        val WRITE_PERMISSIONS = listOf(
            "android.permission.health.WRITE_WEIGHT",
            "android.permission.health.WRITE_BODY_FAT"
        )

        /** What may not appear outside the debug source set: the receiver, its actions, the seed's write permissions. */
        val NEEDLES = listOf(RECEIVER_CLASS, ACTION_SEED, ACTION_CLEAR) + WRITE_PERMISSIONS

        /** `debug` is where the seed may live; `test`/`androidTest` are never shipped. */
        val EXEMPT_ROOTS = setOf("debug", "test", "androidTest")

        /** Source-like files; binaries (icons, fonts) are skipped. */
        val TEXT_EXTENSIONS = setOf("kt", "java", "xml", "kts", "gradle", "pro", "json", "properties", "txt", "cfg", "toml")
    }
}
