package com.zamotkin.extrahealthgarmin

import com.zamotkin.extrahealthgarmin.health.ReverseMetric
import com.zamotkin.extrahealthgarmin.update.AppVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pins the facts about the app that its documents must keep telling the
 * truth about, release after release (release 3.5.0 added the reverse
 * export, the self-update and a toolchain bump). A document that drifts back
 * to a stale claim fails the build instead of shipping.
 *
 * Plain JUnit on purpose: the documents are read as text from the repository
 * root, located the way [NoSensitiveDataInLogsTest] finds the module's
 * source roots — `user.dir` is the `app` module, its parent the root. The
 * test pins what goes stale (directions, endpoints, permissions, toolchain
 * versions, placeholders), never the prose. The toolchain versions are read
 * from the build files, so the comparison follows a bump: a build file that
 * moves and a document that does not fails the build as well.
 */
class DocumentationConsistencyTest {

    private val repoRoot: File =
        requireNotNull(File(requireNotNull(System.getProperty("user.dir"))).parentFile) { "the module directory has no parent" }

    private fun doc(path: String): String = File(repoRoot, path).readText()

    /** The two halves of a bilingual [text]: everything before [marker], and from it on. */
    private fun halves(text: String, marker: String, document: String): Pair<String, String> {
        val split = text.indexOf(marker)
        assertTrue("$document must carry the marker '$marker'", split > 0)
        return text.substring(0, split) to text.substring(split)
    }

    /**
     * The toolchain as the build files declare it - the truth the documents
     * are compared against, named by what a document calls it. Read on
     * first use; every pattern must match exactly once, so a renamed
     * dependency or a reformatted plugin block fails loudly instead of
     * passing on a version nothing declares any more.
     */
    private val toolchain: Map<String, String> by lazy {
        linkedMapOf(
            "Gradle wrapper" to versionIn("gradle/wrapper/gradle-wrapper.properties", WRAPPER_VERSION),
            "AGP" to pluginVersion("com.android.application"),
            "KSP" to pluginVersion("com.google.devtools.ksp"),
            "Compose plugin" to pluginVersion("org.jetbrains.kotlin.plugin.compose"),
            "kotlinx-coroutines" to versionIn("app/build.gradle", COROUTINES_VERSION),
            "mockito-core" to versionIn("app/build.gradle", MOCKITO_VERSION),
        )
    }

    /** The one version [pattern]'s first group names in the repository's [path]. */
    private fun versionIn(path: String, pattern: Regex): String {
        val versions = pattern.findAll(doc(path)).map { it.groupValues[1] }.distinct().toList()
        assertEquals("$path must declare the version $pattern matches exactly once, found $versions", 1, versions.size)
        return versions.single()
    }

    /** The version the root `build.gradle` `plugins {}` block declares for [id]. */
    private fun pluginVersion(id: String): String =
        versionIn("build.gradle", Regex("""id\s+['"]${Regex.escape(id)}['"]\s+version\s+['"]([^'"]+)['"]"""))

    // ------------------------------------------------------------------ //
    //  README                                                            //
    // ------------------------------------------------------------------ //

    @Test
    fun `readme names both sync directions and the updater`() {
        val readme = doc("README.md")
        assertTrue("the forward direction", "Health Connect → Garmin" in readme)
        assertTrue("the reverse direction", "Garmin Connect → Health Connect" in readme)
        assertTrue("the updater's feed endpoint", "api.github.com" in readme)
        assertTrue("the updater's install permission", "REQUEST_INSTALL_PACKAGES" in readme)
    }

    @Test
    fun `readme names the current toolchain`() {
        val readme = doc("README.md")
        listOf("Gradle wrapper", "AGP").forEach { name ->
            val version = toolchain.getValue(name)
            assertTrue("README.md must name the $name version $version", version in readme)
        }
    }

    @Test
    fun `the first link under the readme title is the project site`() {
        val readme = doc("README.md")
        val link = readme.indexOf("](http", readme.indexOf('#'))
        assertTrue("a link under the title", link >= 0)
        val url = readme.substring(link + 2, readme.indexOf(')', link))
        assertEquals("https://zamotkin.github.io/extrahealthgarmin/", url)
    }

    // ------------------------------------------------------------------ //
    //  CLAUDE.md                                                         //
    // ------------------------------------------------------------------ //

    @Test
    fun `claude_md names the current toolchain and no stale version`() {
        val claude = doc("CLAUDE.md")
        toolchain.forEach { (name, version) ->
            assertTrue("CLAUDE.md must name the $name version $version - bump the document together with the build file", version in claude)
        }
        STALE_TOOLCHAIN.forEach { stale ->
            assertFalse("CLAUDE.md still carries the stale '$stale'", stale in claude)
        }
    }

    @Test
    fun `claude_md maps the code of release 3_5_0`() {
        val claude = doc("CLAUDE.md")
        listOf(
            "garmin/wellness/",
            "update/",
            "reverse-sync-state.json",
            "ehg.selfUpdate"
        ).forEach { landmark ->
            assertTrue("CLAUDE.md must map $landmark", landmark in claude)
        }
    }

    // ------------------------------------------------------------------ //
    //  Privacy policy                                                    //
    // ------------------------------------------------------------------ //

    @Test
    fun `privacy policy names both github hosts in both languages`() {
        val (english, russian) = halves(doc("docs/privacy-policy.md"), "# Политика конфиденциальности", "The policy")
        listOf("English" to english, "Russian" to russian).forEach { (language, half) ->
            assertTrue("$language: the release feed host api.github.com", "api.github.com" in half)
            assertTrue("$language: the download host github.com", GITHUB_COM.containsMatchIn(half))
        }
    }

    @Test
    fun `privacy policy no longer claims the app only reads`() {
        val policy = doc("docs/privacy-policy.md")
        assertFalse(policy.contains("requests no Health Connect write permissions"))
        assertFalse(policy.contains("не запрашивает прав на запись"))
    }

    // ------------------------------------------------------------------ //
    //  Google Play                                                       //
    // ------------------------------------------------------------------ //

    @Test
    fun `play guide carries the play-build rule and every write permission`() {
        val guide = doc("knowledge/play-submission-guide.md")
        assertTrue("the rule every Play build follows", "-Pehg.selfUpdate=false" in guide)
        // The console names a permission the way the manifest spells its last segment (READ_WEIGHT, …).
        ReverseMetric.ALL_WRITE_PERMISSIONS.forEach { permission ->
            val consoleName = permission.substringAfterLast('.')
            assertTrue("the guide must declare $consoleName", consoleName in guide)
        }
    }

    @Test
    fun `play listing describes the reverse export in both languages and never the updater`() {
        val listing = doc("docs/play/listing.md")
        val lowered = listing.lowercase()
        NO_UPDATER_IN_A_PLAY_BUILD.forEach { needle ->
            assertFalse("a Play build has no updater, yet the listing says '$needle'", needle in lowered)
        }
        val (english, russian) = halves(lowered, "## русский", "The listing")
        assertTrue("English: skin temperature", "skin temperature" in english)
        assertTrue("Russian: температура кожи", "температур" in russian)
    }

    // ------------------------------------------------------------------ //
    //  Release notes                                                     //
    // ------------------------------------------------------------------ //

    @Test
    fun `release notes carry only the two named release gates`() {
        val gates = doc("RELEASE_NOTES.md").lines().filter { it.startsWith("RELEASE-GATE:") }
        gates.forEach { gate ->
            val name = gate.substringBefore(" — ")
            assertTrue("an unexpected gate line: $gate", name in RELEASE_GATES)
        }
        RELEASE_GATES.forEach { name ->
            assertTrue("'$name' may appear at most once", gates.count { it.startsWith(name) } <= 1)
        }
    }

    @Test
    fun `release notes name every permission release 3_5_0 adds`() {
        val notes = doc("RELEASE_NOTES.md")
        val newPermissions = ReverseMetric.ALL_WRITE_PERMISSIONS + listOf(
            "android.permission.REQUEST_INSTALL_PACKAGES",
            "android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION"
        )
        newPermissions.forEach { permission ->
            assertTrue("the upgrade notes must name $permission", permission in notes)
        }
    }

    /**
     * Catches a release built under the wrong name. The updater offers a
     * release by comparing the tag with the running `BuildConfig.VERSION_NAME`
     * while Android installs by versionCode: a v3.5.0 APK that still names
     * itself 3.4.0 is newer than itself on every install and would be
     * re-downloaded and reinstalled every 12 hours on every device, and a
     * name that does not parse keeps the updater silent forever. The first
     * `## Version` heading of the release notes is the version being shipped.
     */
    @Test
    fun `the build carries the version the release notes announce`() {
        val running = BuildConfig.VERSION_NAME
        val announced = VERSION_HEADING.find(doc("RELEASE_NOTES.md"))?.groupValues?.get(1)

        assertNotNull("VERSION_NAME must parse as a release version: '$running'", AppVersion.parse(running))
        assertNotNull("RELEASE_NOTES.md must open with a '## Version x.y.z' heading", announced?.let { AppVersion.parse(it) })
        assertEquals("bump versionName together with the release notes", AppVersion.parse(announced!!), AppVersion.parse(running))
    }

    private companion object {
        /** The newest release's heading: `## Version 3.5.0 — …`. */
        val VERSION_HEADING = Regex("^## Version (\\S+)", RegexOption.MULTILINE)

        /** The wrapper's version: the tail of `distributionUrl`, `gradle-9.9.4-bin.zip`. */
        val WRAPPER_VERSION = Regex("""distributionUrl=.*gradle-([A-Za-z0-9._-]+)-bin\.zip""")

        /** The production coroutines artifact's version in `app/build.gradle` (`-android`, never `-test`). */
        val COROUTINES_VERSION = Regex("""kotlinx-coroutines-android:([A-Za-z0-9._-]+)""")

        /** `mockito-core`'s version in `app/build.gradle` - the group's name keeps `mockito-inline`'s out. */
        val MOCKITO_VERSION = Regex("""org\.mockito:mockito-core:([A-Za-z0-9._-]+)""")

        /** What the documents carried before the current toolchain: the four versions of the previous one and the JDK it named. */
        val STALE_TOOLCHAIN = listOf("9.6.0", "9.4.1", "2.3.12", "2.2.10", "JDK 26")

        /** `github.com` as a host of its own — not the `api.` subdomain. */
        val GITHUB_COM = Regex("(?<!api\\.)github\\.com")

        /** A Play build (-Pehg.selfUpdate=false) has no updater and no GitHub endpoint; the listing must say none of it. */
        val NO_UPDATER_IN_A_PLAY_BUILD = listOf(
            "updater",
            "self-update",
            "selfupdate",
            "request_install_packages",
            "update_packages_without_user_action",
            "api.github.com"
        )

        /** The two pending verification lines the orchestrator replaces with the observed outcome. */
        val RELEASE_GATES = setOf("RELEASE-GATE: LIVE-CHECK", "RELEASE-GATE: EMULATOR-E2E")
    }
}
