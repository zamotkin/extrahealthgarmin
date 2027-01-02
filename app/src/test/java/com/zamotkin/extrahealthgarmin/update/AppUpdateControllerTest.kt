package com.zamotkin.extrahealthgarmin.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException

/**
 * [AppUpdateController] against the real [AppUpdateChecker] and the real
 * [ApkDownloader] over a scripted [UpdateHttp], with fake installer,
 * environment and store: every row of the decision table, the never-throw
 * rule (R7) and the two paths that must never install by themselves.
 *
 * Each test is named after the bug it catches.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppUpdateControllerTest {

    private companion object {
        const val RATE_LIMIT_RESET_SECONDS = "1800003600"
        val RATE_LIMIT_RETRY_AT_MS: Long = 1_800_003_600_000L
        /** A reset two days after [UpdateTestSupport.NOW_MS]: past the next interval, so the hold-back is visible. */
        const val RATE_LIMIT_RESET_IN_TWO_DAYS_SECONDS = "1800172800"
        val RATE_LIMIT_RETRY_IN_TWO_DAYS_AT_MS: Long = 1_800_172_800_000L
    }

    private lateinit var dir: File
    private lateinit var http: ScriptedHttp
    private lateinit var installer: FakeInstaller
    private lateinit var environment: FakeEnvironment
    private lateinit var store: MemoryStore
    private val announced = mutableListOf<AppRelease>()
    private var now: Long = UpdateTestSupport.NOW_MS

    @Before
    fun setUp() {
        dir = UpdateTestSupport.newTempDir("ehg-update-controller-")
        http = ScriptedHttp()
        installer = FakeInstaller()
        environment = FakeEnvironment()
        store = MemoryStore()
        now = UpdateTestSupport.NOW_MS
        runningVersion = "3.4.0"
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun TestScope.io(): CoroutineDispatcher = UnconfinedTestDispatcher(testScheduler)

    /** The running version both the checker and the controller see; "3.4.0" unless a test says otherwise. */
    private var runningVersion: String = "3.4.0"

    private fun controller(
        io: CoroutineDispatcher,
        onAnnounced: suspend (AppRelease) -> Unit = { announced += it },
        afterCommit: () -> Unit = {}
    ) = AppUpdateController(
        checker = AppUpdateChecker(GitHubReleaseFeed(http)) { runningVersion },
        downloader = ApkDownloader(http),
        installer = installer,
        environment = environment,
        store = store,
        updatesDir = dir,
        clock = { now },
        ioDispatcher = io,
        onAnnounced = onAnnounced,
        currentVersionName = { runningVersion },
        afterCommit = afterCommit
    )

    private fun feedReply(tag: String) =
        BufferedReply(200, emptyMap(), UpdateTestSupport.releaseBody(tag = tag).toString())

    private fun rateLimitedReply() = BufferedReply(403, mapOf("x-ratelimit-reset" to RATE_LIMIT_RESET_SECONDS), "{}")

    /** The release the feed body above distills into (the name comes from the body). */
    private fun fedRelease(tag: String = "v3.5.0") = UpdateTestSupport.release(
        tag = tag,
        apkUrl = UpdateTestSupport.APK_URL
    ).copy(title = "$tag — Read Right After Each Measurement")

    private fun filesOnDisk(): List<String> = dir.listFiles()?.map { it.name }?.sorted() ?: emptyList()

    private fun assertAvailable(expectedTag: String, state: UpdateState) {
        assertTrue("expected Available($expectedTag), got $state", state is UpdateState.Available)
        assertEquals(expectedTag, (state as UpdateState.Available).release.tag)
    }

    // ------------------------------------------------------------------ //
    //  Automatic check (app open and background pass)                    //
    // ------------------------------------------------------------------ //

    @Test
    fun `automatic_check_is_silent_when_up_to_date`() = runTest {
        http.replies += feedReply("v3.4.0")
        val controller = controller(io())

        controller.checkAutomatically()

        assertEquals(UpdateState.Idle, controller.state.value)
        assertNull(store.pending)
        assertNull(store.lastError)
        assertEquals("the check time is remembered", now, store.lastCheckEpochMs)
        assertTrue("nothing to announce", announced.isEmpty())
        assertTrue("nothing to install", installer.installed.isEmpty())
    }

    @Test
    fun `automatic_check_respects_the_twelve_hour_throttle`() = runTest {
        http.replies += feedReply("v3.5.0")
        http.replies += feedReply("v3.5.0")
        val controller = controller(io())

        controller.checkAutomatically()
        controller.checkAutomatically()
        assertEquals("two calls, one feed request", 1, http.gets)

        now += UpdateThrottle.INTERVAL_MS
        controller.checkAutomatically()
        assertEquals("due again after the interval", 2, http.gets)
    }

    @Test
    fun `rate_limit_sets_the_retry_time_and_stays_silent`() = runTest {
        http.replies += rateLimitedReply()
        val controller = controller(io())

        controller.checkAutomatically()

        assertEquals(UpdateState.Idle, controller.state.value)
        assertEquals(RATE_LIMIT_RETRY_AT_MS, store.notBeforeEpochMs)
        assertEquals(now, store.lastCheckEpochMs)
        assertNull("a rate limit is not an error the user must see", store.lastError)
        assertTrue(announced.isEmpty())
    }

    @Test
    fun `feed_failure_stays_silent_but_is_remembered`() = runTest {
        http.failure = IOException("connection refused")
        val controller = controller(io())

        controller.checkAutomatically()

        assertEquals(UpdateState.Idle, controller.state.value)
        assertEquals("NETWORK", store.lastError)
        assertFalse(
            "a system exception's message never reaches the store",
            store.lastError.orEmpty().contains("connection refused")
        )
        assertEquals(now, store.lastCheckEpochMs)
    }

    @Test
    fun `automatic_check_installs_by_itself_when_permitted_and_in_background`() = runTest {
        environment.canInstall = true
        environment.foreground = false
        http.replies += feedReply("v3.5.0")
        val controller = controller(io())

        controller.checkAutomatically()

        assertEquals(UpdateState.Installing, controller.state.value)
        val expected = File(dir, "v3.5.0.apk")
        assertEquals("the installer gets the verified file and nothing else", listOf(expected), installer.installed)
        assertArrayEquals(UpdateTestSupport.APK_BYTES, expected.readBytes())
        assertEquals(1, http.downloads.size)
        assertEquals("v3.5.0", store.pending?.tag)
        assertEquals(UpdateTestSupport.APK_DIGEST_HEX, store.pending?.sha256Hex)
        assertNull(store.lastError)
        assertEquals(now, store.lastCheckEpochMs)
        assertTrue("an install made by itself is not announced", announced.isEmpty())
        assertEquals(0, installer.abandons)
    }

    @Test
    fun `automatic_check_only_announces_without_the_permission`() = runTest {
        environment.canInstall = false
        http.replies += feedReply("v3.5.0")
        val controller = controller(io())

        controller.checkAutomatically()

        assertAvailable("v3.5.0", controller.state.value)
        assertEquals("v3.5.0", store.pending?.tag)
        assertTrue("nothing is downloaded without the permission", http.downloads.isEmpty())
        assertTrue("the installer is never called without the permission", installer.installed.isEmpty())
        assertEquals(listOf("v3.5.0"), announced.map { it.tag })
    }

    @Test
    fun `automatic_check_postpones_the_install_while_in_the_foreground`() = runTest {
        environment.canInstall = true
        environment.foreground = true
        http.replies += feedReply("v3.5.0")
        val controller = controller(io())

        controller.checkAutomatically()

        assertAvailable("v3.5.0", controller.state.value)
        assertEquals("v3.5.0", store.pending?.tag)
        assertTrue("nothing is downloaded in the foreground", http.downloads.isEmpty())
        assertTrue("the installer is never called in the foreground", installer.installed.isEmpty())
        assertEquals("the postponed release is announced once", listOf("v3.5.0"), announced.map { it.tag })
    }

    @Test
    fun `automatic_updates_off_disables_automatic_checks`() = runTest {
        http.replies += feedReply("v3.5.0")
        val controller = controller(io())
        assertTrue("automatic updates are on by default", controller.autoUpdates)

        controller.setAutoUpdates(false)
        controller.checkAutomatically()

        assertFalse(controller.autoUpdates)
        assertEquals(0, http.gets)
        assertEquals(UpdateState.Idle, controller.state.value)
        assertNull("a skipped check is not a check", store.lastCheckEpochMs)

        controller.setAutoUpdates(true)
        controller.checkAutomatically()
        assertEquals("on again: due whenever the throttle allows", 1, http.gets)
    }

    // ------------------------------------------------------------------ //
    //  Manual check ("Check now")                                        //
    // ------------------------------------------------------------------ //

    @Test
    fun `check_now_ignores_the_throttle_and_never_installs_without_a_tap`() = runTest {
        environment.canInstall = true
        environment.foreground = false
        http.replies += feedReply("v3.5.0")
        http.replies += feedReply("v3.5.0")
        val controller = controller(io())

        controller.checkNow()
        controller.checkNow()

        assertEquals("the button always asks the feed", 2, http.gets)
        assertAvailable("v3.5.0", controller.state.value)
        assertTrue("no download without a tap", http.downloads.isEmpty())
        assertTrue("no install without a tap", installer.installed.isEmpty())
        assertTrue("a manual check is not announced", announced.isEmpty())
    }

    @Test
    fun `check_now_shows_a_failure`() = runTest {
        http.replies += BufferedReply(500, emptyMap(), "boom")
        http.replies += rateLimitedReply()
        val controller = controller(io())

        controller.checkNow()
        assertEquals(UpdateState.Failed("HTTP 500"), controller.state.value)

        controller.checkNow()
        assertEquals(UpdateState.Failed("RATE_LIMITED"), controller.state.value)

        http.failure = IOException("connection refused")
        controller.checkNow()
        assertEquals(UpdateState.Failed("NETWORK"), controller.state.value)
        assertFalse(controller.state.value.toString().contains("connection refused"))
        assertEquals("the manual failure is remembered too", "NETWORK", store.lastError)
        assertNull("a manual check leaves the throttle bookkeeping alone", store.lastCheckEpochMs)
    }

    @Test
    fun `check_now_shows_up_to_date`() = runTest {
        store.pending = UpdateTestSupport.release()
        http.replies += feedReply("v3.4.0")
        val controller = controller(io())
        assertAvailable("v3.5.0", controller.state.value)

        controller.checkNow()

        assertEquals(UpdateState.UpToDate, controller.state.value)
        assertNull("nothing newer: the pending release is dropped", store.pending)
    }

    // ------------------------------------------------------------------ //
    //  The user's tap and the permission screen                          //
    // ------------------------------------------------------------------ //

    @Test
    fun `tap_without_permission_asks_for_it_and_downloads_nothing`() = runTest {
        val pending = UpdateTestSupport.release()
        store.pending = pending
        environment.canInstall = false
        val controller = controller(io())

        controller.userTappedUpdate()

        assertEquals(UpdateState.NeedsPermission(pending), controller.state.value)
        assertTrue(http.downloads.isEmpty())
        assertTrue(installer.installed.isEmpty())
    }

    @Test
    fun `tap_with_permission_downloads_and_installs`() = runTest {
        store.pending = UpdateTestSupport.release()
        environment.canInstall = true
        environment.foreground = true // a tap may install in the foreground
        val controller = controller(io())

        controller.userTappedUpdate()

        assertEquals(UpdateState.Installing, controller.state.value)
        val expected = File(dir, "v3.5.0.apk")
        assertEquals(listOf(expected), installer.installed)
        assertArrayEquals(UpdateTestSupport.APK_BYTES, expected.readBytes())
        assertEquals(1, http.downloads.size)
    }

    @Test
    fun `tap_with_no_pending_release_checks_first`() = runTest {
        environment.canInstall = false
        http.replies += feedReply("v3.5.0")
        val controller = controller(io())

        controller.userTappedUpdate()

        assertEquals("the tap checks the feed once", 1, http.gets)
        assertEquals("then goes on to the permission", UpdateState.NeedsPermission(fedRelease()), controller.state.value)
        assertTrue(http.downloads.isEmpty())

        store.pending = null
        http.replies += feedReply("v3.4.0")
        controller.userTappedUpdate()
        assertEquals("nothing newer: the tap ends as a check", UpdateState.UpToDate, controller.state.value)
        assertEquals(2, http.gets)
    }

    @Test
    fun `returning_with_permission_starts_the_install`() = runTest {
        store.pending = UpdateTestSupport.release()
        environment.canInstall = false
        val controller = controller(io())
        controller.userTappedUpdate()
        assertEquals(UpdateState.NeedsPermission(UpdateTestSupport.release()), controller.state.value)

        environment.canInstall = true
        controller.onPermissionScreenClosed()

        assertEquals(UpdateState.Installing, controller.state.value)
        assertEquals(listOf(File(dir, "v3.5.0.apk")), installer.installed)
        assertEquals(1, http.downloads.size)
    }

    @Test
    fun `returning_without_permission_keeps_the_notice`() = runTest {
        val pending = UpdateTestSupport.release()
        store.pending = pending
        environment.canInstall = false
        val controller = controller(io())
        controller.userTappedUpdate()

        controller.onPermissionScreenClosed()

        assertEquals(UpdateState.Available(pending), controller.state.value)
        assertEquals("the release stays pending", pending, store.pending)
        assertTrue(http.downloads.isEmpty())
        assertTrue(installer.installed.isEmpty())
    }

    @Test
    fun `declining_the_permission_returns_to_the_notice`() = runTest {
        val pending = UpdateTestSupport.release()
        store.pending = pending
        environment.canInstall = false
        val controller = controller(io())
        controller.userTappedUpdate()
        assertEquals(UpdateState.NeedsPermission(pending), controller.state.value)

        controller.permissionDeclined()

        assertEquals(UpdateState.Available(pending), controller.state.value)
        assertEquals(pending, store.pending)
        assertTrue(http.downloads.isEmpty())
        assertTrue("a declined tap is not announced", announced.isEmpty())
    }

    @Test
    fun `declining_outside_the_permission_state_changes_nothing`() = runTest {
        val controller = controller(io())
        assertEquals(UpdateState.Idle, controller.state.value)

        controller.permissionDeclined()
        assertEquals(UpdateState.Idle, controller.state.value)

        controller.onInstallResult(InstallOutcome.Failed("STATUS_FAILURE_STORAGE"))
        controller.permissionDeclined()
        assertEquals("no pending release: still the same failure", UpdateState.Failed("STATUS_FAILURE_STORAGE"), controller.state.value)
    }

    // ------------------------------------------------------------------ //
    //  Download and install outcomes                                     //
    // ------------------------------------------------------------------ //

    @Test
    fun `download_failure_reports_the_reason_and_leaves_no_file`() = runTest {
        store.pending = UpdateTestSupport.release()
        environment.canInstall = true
        http.downloadStatus = 503
        val controller = controller(io())

        controller.userTappedUpdate()

        assertEquals(UpdateState.Failed("HTTP 503"), controller.state.value)
        assertEquals("no apk, no temporary file", emptyList<String>(), filesOnDisk())
        assertTrue(installer.installed.isEmpty())
    }

    @Test
    fun `an_unverified_download_never_reaches_the_installer`() = runTest {
        store.pending = UpdateTestSupport.release(sha256Hex = UpdateTestSupport.OTHER_DIGEST_HEX)
        environment.canInstall = true
        val controller = controller(io())

        controller.userTappedUpdate()

        assertEquals(UpdateState.Failed("DIGEST_MISMATCH"), controller.state.value)
        assertEquals(emptyList<String>(), filesOnDisk())
        assertTrue("the installer only ever sees a Verified file", installer.installed.isEmpty())
    }

    @Test
    fun `immediate_install_failure_deletes_the_file`() = runTest {
        store.pending = UpdateTestSupport.release()
        environment.canInstall = true
        installer.reply = InstallRequest.Failed("IllegalStateException")
        val controller = controller(io())

        controller.userTappedUpdate()

        assertEquals(UpdateState.Failed("IllegalStateException"), controller.state.value)
        assertEquals(1, installer.installed.size)
        assertEquals("the verified apk does not linger after a failed session", emptyList<String>(), filesOnDisk())
    }

    @Test
    fun `installed_clears_pending_error_and_file_and_abandons`() = runTest {
        store.pending = UpdateTestSupport.release()
        store.lastError = "NETWORK"
        environment.canInstall = true
        val controller = controller(io())
        controller.userTappedUpdate()
        assertEquals(UpdateState.Installing, controller.state.value)
        assertEquals(listOf("v3.5.0.apk"), filesOnDisk())

        controller.onInstallResult(InstallOutcome.Installed)

        assertEquals(UpdateState.Idle, controller.state.value)
        assertNull(store.pending)
        assertNull(store.lastError)
        assertEquals(emptyList<String>(), filesOnDisk())
        assertEquals(1, installer.abandons)
    }

    @Test
    fun `awaiting_user_confirmation_stays_installing`() = runTest {
        store.pending = UpdateTestSupport.release()
        environment.canInstall = true
        val controller = controller(io())
        controller.userTappedUpdate()

        controller.onInstallResult(InstallOutcome.AwaitingUserConfirmation)

        assertEquals(UpdateState.Installing, controller.state.value)
        assertEquals("the release stays pending until the user decides", "v3.5.0", store.pending?.tag)
        assertEquals("the apk stays: Android 8-11 may still install it", listOf("v3.5.0.apk"), filesOnDisk())
        assertEquals("the session is not given up while the system asks", 0, installer.abandons)
    }

    @Test
    fun `failed_install_reports_the_reason_and_abandons`() = runTest {
        store.pending = UpdateTestSupport.release()
        environment.canInstall = true
        val controller = controller(io())
        controller.userTappedUpdate()
        assertEquals(UpdateState.Installing, controller.state.value)

        controller.onInstallResult(InstallOutcome.Failed("STATUS_FAILURE_CONFLICT"))

        assertEquals(UpdateState.Failed("STATUS_FAILURE_CONFLICT"), controller.state.value)
        assertEquals("STATUS_FAILURE_CONFLICT", store.lastError)
        assertNull("the release is not kept pending: it is remembered by tag instead", store.pending)
        assertEquals("v3.5.0", store.failedTag)
        assertEquals(emptyList<String>(), filesOnDisk())
        assertEquals(1, installer.abandons)
    }

    // ------------------------------------------------------------------ //
    //  Files, concurrency, cancellation, persistence                     //
    // ------------------------------------------------------------------ //

    @Test
    fun `a_new_release_replaces_the_pending_file`() = runTest {
        store.pending = UpdateTestSupport.release("v3.5.0")
        File(dir, "v3.5.0.apk").writeBytes(UpdateTestSupport.APK_BYTES)
        File(dir, "v3.5.0.apk.tmp").writeBytes(ByteArray(10))
        environment.canInstall = false
        http.replies += feedReply("v3.6.0")
        val controller = controller(io())

        controller.checkNow()

        assertAvailable("v3.6.0", controller.state.value)
        assertEquals("v3.6.0", store.pending?.tag)
        assertEquals("the old apk and every temporary file are gone", emptyList<String>(), filesOnDisk())

        File(dir, "v3.6.0.apk").writeBytes(UpdateTestSupport.APK_BYTES)
        http.replies += feedReply("v3.6.0")
        controller.checkNow()
        assertEquals(
            "the same release again keeps its verified file (no second download)",
            listOf("v3.6.0.apk"),
            filesOnDisk()
        )
    }

    @Test
    fun `unsafe_tag_stays_inside_the_updates_directory`() = runTest {
        store.pending = AppRelease(
            tag = "v3.5.0/../../x",
            version = AppVersion(99, 0, 0),
            title = "x",
            apkUrl = UpdateTestSupport.APK_URL,
            apkSizeBytes = UpdateTestSupport.APK_BYTES.size.toLong(),
            sha256Hex = UpdateTestSupport.APK_DIGEST_HEX
        )
        environment.canInstall = true
        val controller = controller(io())

        controller.userTappedUpdate()

        val installed = installer.installed.single()
        assertEquals(dir.canonicalFile, installed.canonicalFile.parentFile)
        assertEquals("v3.5.0_.._.._x.apk", installed.name)
        assertFalse("nothing escapes the updates directory", File(dir.parentFile, "x.apk").exists())
    }

    @Test
    fun `two_concurrent_triggers_download_once`() = runTest {
        val io = io()
        environment.canInstall = true
        http.replies += feedReply("v3.5.0")
        val gate = CompletableDeferred<Unit>()
        http.gate = gate
        val controller = controller(io)

        val automatic = async(io) { controller.checkAutomatically() }
        assertTrue("the automatic pass is inside its download", controller.state.value is UpdateState.Downloading)

        val tap = async(io) { controller.userTappedUpdate() }
        assertTrue("the tap waits for the running pass", controller.state.value is UpdateState.Downloading)
        gate.complete(Unit)
        automatic.await()
        tap.await()

        assertEquals("one download for both triggers", 1, http.downloads.size)
        assertEquals("one session for one release", 1, installer.installed.size)
        assertEquals(UpdateState.Installing, controller.state.value)
    }

    @Test
    fun `cancellation_is_rethrown`() = runTest {
        val pending = UpdateTestSupport.release()
        store.pending = pending
        environment.canInstall = true
        http.downloadFailure = CancellationException("cancelled")
        val controller = controller(io())

        try {
            controller.userTappedUpdate()
            fail("expected CancellationException")
        } catch (e: CancellationException) {
            assertEquals("cancelled", e.message)
        }

        assertEquals("the state is not left at Downloading", UpdateState.Available(pending), controller.state.value)
        assertTrue(installer.installed.isEmpty())

        http.downloadFailure = null
        controller.userTappedUpdate()
        assertEquals("the lock is released for the next trigger", UpdateState.Installing, controller.state.value)
    }

    @Test
    fun `pending_release_survives_a_new_controller`() = runTest {
        http.replies += feedReply("v3.5.0")
        val first = controller(io())
        first.checkNow()
        first.setAutoUpdates(false)

        val second = controller(io())

        assertAvailable("v3.5.0", second.state.value)
        assertFalse(second.autoUpdates)
        environment.canInstall = false
        second.userTappedUpdate()
        assertEquals("and the next controller can act on it", UpdateState.NeedsPermission(fedRelease()), second.state.value)
    }

    // ------------------------------------------------------------------ //
    //  Announcements                                                     //
    // ------------------------------------------------------------------ //

    @Test
    fun `automatic_check_announces_what_it_cannot_install`() = runTest {
        environment.canInstall = false
        http.replies += feedReply("v3.5.0")
        val controller = controller(io())

        controller.checkAutomatically()
        assertEquals("announced once", listOf("v3.5.0"), announced.map { it.tag })

        controller.checkNow()
        assertEquals("a manual check is not announced", listOf("v3.5.0"), announced.map { it.tag })

        announced.clear()
        environment.canInstall = true
        environment.foreground = false
        now += UpdateThrottle.INTERVAL_MS
        http.replies += feedReply("v3.5.0")
        controller.checkAutomatically()
        assertEquals(UpdateState.Installing, controller.state.value)
        assertTrue("an install made by itself is not announced", announced.isEmpty())
    }

    @Test
    fun `a_failing_announcement_does_not_break_the_pass`() = runTest {
        environment.canInstall = false
        http.replies += feedReply("v3.5.0")
        val controller = controller(io()) { throw IllegalStateException("notification channel closed") }

        controller.checkAutomatically()

        assertAvailable("v3.5.0", controller.state.value)
        assertEquals("v3.5.0", store.pending?.tag)
        assertEquals(now, store.lastCheckEpochMs)
    }

    // ------------------------------------------------------------------ //
    //  Review fixes: the commit race, the committed session, notices     //
    // ------------------------------------------------------------------ //

    @Test
    fun `an_outcome_arriving_during_the_commit_wins_over_installing`() = runTest {
        store.pending = UpdateTestSupport.release()
        environment.canInstall = true
        val controller = controller(io())
        installer.whileCommitting = { controller.onInstallResult(InstallOutcome.Failed("STATUS_FAILURE_INVALID"), sessionId = 1) }

        controller.userTappedUpdate()

        assertEquals("the synchronous failure is not overwritten by Installing", UpdateState.Failed("STATUS_FAILURE_INVALID"), controller.state.value)
        assertEquals(emptyList<String>(), filesOnDisk())
        assertEquals(1, installer.abandons)
        assertNull(store.pending)
        assertEquals("v3.5.0", store.failedTag)

        // No release is pending any more: the tap checks the feed and goes straight on.
        installer.whileCommitting = null
        http.replies += feedReply("v3.5.0")
        controller.userTappedUpdate()
        assertEquals("the committed flag was released: a tap retries", UpdateState.Installing, controller.state.value)
        assertEquals(2, installer.installed.size)
    }

    @Test
    fun `a_confirmation_arriving_during_the_commit_keeps_the_session`() = runTest {
        store.pending = UpdateTestSupport.release()
        environment.canInstall = true
        val controller = controller(io())
        val seenInsideTheCommit = mutableListOf<UpdateState>()
        installer.whileCommitting = {
            controller.onInstallResult(InstallOutcome.AwaitingUserConfirmation, sessionId = 1)
            seenInsideTheCommit += controller.state.value
        }

        controller.userTappedUpdate()

        assertEquals("nothing is applied while the commit is in flight", listOf(UpdateState.Downloading), seenInsideTheCommit)
        assertEquals(UpdateState.Installing, controller.state.value)
        assertEquals("the session is not given up while the system asks", 0, installer.abandons)
        assertEquals(listOf("v3.5.0.apk"), filesOnDisk())

        controller.onInstallResult(InstallOutcome.Installed, sessionId = 1)
        assertEquals(UpdateState.Idle, controller.state.value)
        assertEquals(1, installer.abandons)
    }

    @Test
    fun `check_now_during_a_committed_session_does_not_allow_a_second_install`() = runTest {
        store.pending = UpdateTestSupport.release()
        environment.canInstall = true
        val controller = controller(io())
        controller.userTappedUpdate()
        controller.onInstallResult(InstallOutcome.AwaitingUserConfirmation, sessionId = 1)
        assertEquals(UpdateState.Installing, controller.state.value)
        http.replies += feedReply("v3.5.0")

        controller.checkNow()
        assertEquals(UpdateState.Installing, controller.state.value)
        assertEquals("the manual check is skipped while a session is committed", 0, http.gets)

        controller.userTappedUpdate()
        controller.onPermissionScreenClosed()
        controller.permissionDeclined()
        assertEquals(UpdateState.Installing, controller.state.value)
        assertEquals("one session only", 1, installer.installed.size)
        assertEquals("the live session is never given up", 0, installer.abandons)

        now += UpdateThrottle.INTERVAL_MS
        controller.checkAutomatically()
        assertEquals("an automatic pass does not hide the committed session either", UpdateState.Installing, controller.state.value)
        assertEquals(1, installer.installed.size)
        assertTrue("and does not announce the release again", announced.isEmpty())

        controller.onInstallResult(InstallOutcome.Installed, sessionId = 1)
        assertEquals(UpdateState.Idle, controller.state.value)
    }

    @Test
    fun `an_outcome_of_an_abandoned_session_is_ignored`() = runTest {
        store.pending = UpdateTestSupport.release()
        environment.canInstall = true
        val controller = controller(io())
        controller.userTappedUpdate()
        controller.onInstallResult(InstallOutcome.Failed("STATUS_FAILURE_CONFLICT"), sessionId = 1)
        assertEquals(1, installer.abandons)

        // The refused release is no longer pending: the tap checks the feed first.
        http.replies += feedReply("v3.5.0")
        controller.userTappedUpdate()
        assertEquals(UpdateState.Installing, controller.state.value)
        assertEquals(2, installer.installed.size)

        // Giving session 1 up made the system report STATUS_FAILURE_ABORTED for
        // it - through the same PendingIntent, while session 2 is live.
        controller.onInstallResult(InstallOutcome.Failed("STATUS_FAILURE_ABORTED"), sessionId = 1)

        assertEquals(UpdateState.Installing, controller.state.value)
        assertEquals("the live session is not given up", 1, installer.abandons)
        assertEquals("the stale failure does not overwrite the remembered one", "STATUS_FAILURE_CONFLICT", store.lastError)
        assertEquals(listOf("v3.5.0.apk"), filesOnDisk())

        controller.onInstallResult(InstallOutcome.Installed, sessionId = 2)
        assertEquals(UpdateState.Idle, controller.state.value)
        assertEquals(2, installer.abandons)
    }

    @Test
    fun `an_outcome_without_a_session_id_is_still_applied`() = runTest {
        store.pending = UpdateTestSupport.release()
        environment.canInstall = true
        val controller = controller(io())
        controller.userTappedUpdate()
        assertEquals(UpdateState.Installing, controller.state.value)

        controller.onInstallResult(InstallOutcome.Installed)

        assertEquals("unknown session: nothing to compare against", UpdateState.Idle, controller.state.value)
        assertEquals(1, installer.abandons)
    }

    @Test
    fun `a_terminal_status_applied_between_the_drain_and_the_publish_is_not_overwritten`() = runTest {
        store.pending = UpdateTestSupport.release()
        environment.canInstall = true
        lateinit var controller: AppUpdateController
        controller = controller(
            io = io(),
            afterCommit = {
                // The receiver read `committing == false` and applies a terminal status
                // right after the coroutine's drain found nothing.
                controller.onInstallResult(InstallOutcome.Failed("STATUS_FAILURE_STORAGE"), sessionId = 1)
            }
        )

        controller.userTappedUpdate()

        assertEquals(UpdateState.Failed("STATUS_FAILURE_STORAGE"), controller.state.value)
        assertEquals(emptyList<String>(), filesOnDisk())
        assertEquals(1, installer.abandons)
        assertNull(store.pending)
        assertEquals("v3.5.0", store.failedTag)
    }

    @Test
    fun `a_confirmation_for_an_unknown_session_still_blocks_a_second_install`() = runTest {
        // The process that committed died before the status arrived: neither the
        // controller nor the installer knows the session.
        val pending = UpdateTestSupport.release()
        store.pending = pending
        environment.canInstall = true
        val controller = controller(io())
        assertEquals(UpdateState.Available(pending), controller.state.value)

        controller.onInstallResult(InstallOutcome.AwaitingUserConfirmation, sessionId = 7)

        assertEquals(UpdateState.Installing, controller.state.value)
        controller.userTappedUpdate()
        controller.checkNow()
        assertEquals("one confirmation is live: no second session", 0, installer.installed.size)
        assertEquals(UpdateState.Installing, controller.state.value)
        assertEquals(0, installer.abandons)

        controller.onInstallResult(InstallOutcome.Failed("STATUS_FAILURE_ABORTED"), sessionId = 7)
        assertEquals("the user's answer settles it", UpdateState.Failed("STATUS_FAILURE_ABORTED"), controller.state.value)
        http.replies += feedReply("v3.5.0") // no release is pending any more: the tap checks the feed first
        controller.userTappedUpdate()
        assertEquals(UpdateState.Installing, controller.state.value)
        assertEquals(1, installer.installed.size)
    }

    @Test
    fun `a_failure_drained_after_a_cancelled_commit_is_not_replaced_by_the_notice`() = runTest {
        val pending = UpdateTestSupport.release()
        store.pending = pending
        environment.canInstall = true
        val controller = controller(io())
        installer.whileCommitting = { controller.onInstallResult(InstallOutcome.Failed("STATUS_FAILURE_INVALID"), sessionId = 1) }
        installer.thrown = CancellationException("cancelled")

        try {
            controller.userTappedUpdate()
            fail("expected CancellationException")
        } catch (e: CancellationException) {
            assertEquals("cancelled", e.message)
        }

        assertEquals(UpdateState.Failed("STATUS_FAILURE_INVALID"), controller.state.value)
        assertEquals(emptyList<String>(), filesOnDisk())
        assertEquals(1, installer.abandons)
        assertNull("a failed install leaves no pending release behind the notice", store.pending)
        assertEquals("v3.5.0", store.failedTag)
    }

    @Test
    fun `a_rate_limited_automatic_check_keeps_a_pending_release_available`() = runTest {
        val pending = UpdateTestSupport.release()
        store.pending = pending
        http.replies += rateLimitedReply()
        val controller = controller(io())

        controller.checkAutomatically()

        assertEquals(UpdateState.Available(pending), controller.state.value)
        assertEquals(RATE_LIMIT_RETRY_AT_MS, store.notBeforeEpochMs)
        assertEquals(now, store.lastCheckEpochMs)
        assertNull(store.lastError)
    }

    @Test
    fun `a_failed_automatic_check_keeps_a_pending_release_available`() = runTest {
        val pending = UpdateTestSupport.release()
        store.pending = pending
        http.failure = IOException("connection refused")
        val controller = controller(io())

        controller.checkAutomatically()

        assertEquals(UpdateState.Available(pending), controller.state.value)
        assertEquals("NETWORK", store.lastError)
        assertEquals(pending, store.pending)
    }

    @Test
    fun `a_failed_manual_check_keeps_a_pending_release_available`() = runTest {
        val pending = UpdateTestSupport.release()
        store.pending = pending
        http.replies += BufferedReply(500, emptyMap(), "boom")
        http.replies += rateLimitedReply()
        val controller = controller(io())

        controller.checkNow()
        assertEquals(UpdateState.Available(pending), controller.state.value)
        assertEquals("HTTP 500", store.lastError)

        controller.checkNow()
        assertEquals(UpdateState.Available(pending), controller.state.value)
        assertEquals("RATE_LIMITED", store.lastError)

        environment.canInstall = true
        controller.userTappedUpdate()
        assertEquals("the notice is still reachable", UpdateState.Installing, controller.state.value)
    }

    @Test
    fun `a_failed_manual_check_without_a_pending_release_shows_the_failure`() = runTest {
        http.replies += BufferedReply(500, emptyMap(), "boom")
        val controller = controller(io())

        controller.checkNow()

        assertEquals(UpdateState.Failed("HTTP 500"), controller.state.value)
        assertEquals("HTTP 500", store.lastError)
    }

    @Test
    fun `a_pending_release_not_newer_than_the_running_version_is_dropped_on_start`() = runTest {
        store.pending = UpdateTestSupport.release("v3.4.0")
        File(dir, "v3.4.0.apk").writeBytes(UpdateTestSupport.APK_BYTES)
        runningVersion = "3.4.0" // the new version, after the install that killed the old process

        val controller = controller(io())

        assertEquals(UpdateState.Idle, controller.state.value)
        assertNull(store.pending)
        assertEquals(emptyList<String>(), filesOnDisk())

        store.pending = UpdateTestSupport.release("v3.3.0")
        File(dir, "v3.3.0.apk").writeBytes(UpdateTestSupport.APK_BYTES)
        assertEquals(UpdateState.Idle, controller(io()).state.value)
        assertNull("older than the running version is dropped too", store.pending)
        assertEquals(emptyList<String>(), filesOnDisk())

        store.pending = UpdateTestSupport.release("v3.5.0")
        assertAvailable("v3.5.0", controller(io()).state.value)
        assertEquals("v3.5.0", store.pending?.tag)

        runningVersion = ""
        assertAvailable("v3.5.0", controller(io()).state.value)
        assertEquals("an unknown running version never drops", "v3.5.0", store.pending?.tag)
    }

    @Test
    fun `declining_with_a_pending_release_in_the_notice_state_changes_nothing`() = runTest {
        val pending = UpdateTestSupport.release()
        store.pending = pending
        environment.canInstall = true
        val controller = controller(io())
        assertEquals(UpdateState.Available(pending), controller.state.value)

        controller.permissionDeclined()
        assertEquals(UpdateState.Available(pending), controller.state.value)

        controller.userTappedUpdate()
        controller.onInstallResult(InstallOutcome.Failed("STATUS_FAILURE_CONFLICT"), sessionId = 1)
        assertNull(store.pending)
        assertEquals("v3.5.0", store.failedTag)
        controller.permissionDeclined()
        assertEquals("a failed install is not turned back into the notice", UpdateState.Failed("STATUS_FAILURE_CONFLICT"), controller.state.value)

        http.replies += feedReply("v3.5.0") // no release is pending any more: the tap checks the feed first
        controller.userTappedUpdate()
        controller.onInstallResult(InstallOutcome.AwaitingUserConfirmation, sessionId = 2)
        controller.permissionDeclined()
        assertEquals("nor is a committed session", UpdateState.Installing, controller.state.value)
    }

    // ------------------------------------------------------------------ //
    //  An uninstallable release is not retried by the automatic path      //
    //  (security review of 3.5.0): the system's terminal failure is        //
    //  remembered by tag, so no device with the install permission         //
    //  re-downloads the same APK every 12 hours; only a newer release, or  //
    //  the user's own retry, moves on.                                     //
    // ------------------------------------------------------------------ //

    /** A permitted, background automatic install of `v3.5.0` that the system refuses for good. */
    private suspend fun TestScope.refuseFirstInstall(controller: AppUpdateController, reason: String = "STATUS_FAILURE_CONFLICT") {
        environment.canInstall = true
        environment.foreground = false
        http.replies += feedReply("v3.5.0")
        controller.checkAutomatically()
        assertEquals(UpdateState.Installing, controller.state.value)

        controller.onInstallResult(InstallOutcome.Failed(reason), sessionId = 1)

        assertEquals(UpdateState.Failed(reason), controller.state.value)
    }

    @Test
    fun `an_uninstallable_release_is_not_retried_by_the_automatic_path`() = runTest {
        val controller = controller(io())
        refuseFirstInstall(controller)

        // The feed still answers the same tag, check after check.
        now += UpdateThrottle.INTERVAL_MS
        http.replies += feedReply("v3.5.0")
        controller.checkAutomatically()
        now += UpdateThrottle.INTERVAL_MS
        http.replies += feedReply("v3.5.0")
        controller.checkAutomatically()

        assertEquals("the installer was called exactly once", 1, installer.installed.size)
        assertEquals("the APK was downloaded exactly once", 1, http.downloads.size)
        assertTrue("no notification was posted", announced.isEmpty())
        assertEquals("and nothing shows: the skip is silent", UpdateState.Idle, controller.state.value)
        assertEquals("the refused release is remembered by tag", "v3.5.0", store.failedTag)
        assertEquals("v3.5.0", controller.failedTag)
        assertEquals("its reason stays in Diagnostics", "STATUS_FAILURE_CONFLICT", controller.lastError)
    }

    @Test
    fun `a_manual_check_still_offers_the_failed_release`() = runTest {
        val controller = controller(io())
        refuseFirstInstall(controller)

        http.replies += feedReply("v3.5.0")
        controller.checkNow()

        assertAvailable("v3.5.0", controller.state.value)
        assertEquals("v3.5.0", store.pending?.tag)
        assertEquals(1, http.downloads.size) // only the refused one: a manual check never downloads
        assertEquals("the memory stays while the user has not retried", "v3.5.0", store.failedTag)
    }

    @Test
    fun `a_newer_release_is_installed_by_the_automatic_path`() = runTest {
        val controller = controller(io())
        refuseFirstInstall(controller)

        now += UpdateThrottle.INTERVAL_MS
        http.replies += feedReply("v3.6.0")
        controller.checkAutomatically()

        assertEquals(UpdateState.Installing, controller.state.value)
        assertEquals(2, installer.installed.size)
        assertEquals("the newer release is the pending one", "v3.6.0", store.pending?.tag)
        assertNull("a newer tag clears the memory", store.failedTag)
    }

    @Test
    fun `a_successful_manual_retry_clears_the_memory`() = runTest {
        val controller = controller(io())
        refuseFirstInstall(controller)

        // The user retries on purpose: a tap on the stale notice checks the feed and goes straight on.
        http.replies += feedReply("v3.5.0")
        controller.userTappedUpdate()
        assertEquals(UpdateState.Installing, controller.state.value)
        assertEquals("the failed tag stays until the retry succeeds", "v3.5.0", store.failedTag)

        controller.onInstallResult(InstallOutcome.Installed, sessionId = 2)

        assertEquals(UpdateState.Idle, controller.state.value)
        assertNull(store.pending)
        assertNull("a successful install clears the memory", store.failedTag)
        assertNull(store.lastError)
    }

    @Test
    fun `the_failed_tag_is_cleared_by_setting_it_to_null`() = runTest {
        environment.canInstall = true
        environment.foreground = false
        store.failedTag = "v3.5.0"
        http.replies += feedReply("v3.5.0")
        val controller = controller(io())

        controller.checkAutomatically()
        assertEquals("a remembered tag is skipped", 0, installer.installed.size)
        assertTrue(announced.isEmpty())

        store.failedTag = null
        now += UpdateThrottle.INTERVAL_MS
        http.replies += feedReply("v3.5.0")
        controller.checkAutomatically()

        assertEquals("null clears: the release installs by itself again", 1, installer.installed.size)
        assertEquals(UpdateState.Installing, controller.state.value)
    }

    // ------------------------------------------------------------------ //
    //  Test audit of 3.5.0: a committed session owns the pending slot, a   //
    //  request the installer refuses at once is remembered too, and the    //
    //  rate limit holds the automatic check until its reset time           //
    // ------------------------------------------------------------------ //

    /**
     * Catches an automatic check during a committed session overwriting the
     * pending release with a newer one the feed carries meanwhile: the
     * session's release is what a terminal failure is remembered by and
     * what the notice shows once the user declines, and its APK must stay
     * for Android 8-11, which may still install it. The check keeps its
     * bookkeeping only.
     */
    @Test
    fun `an_automatic_check_during_a_committed_session_leaves_the_pending_release_alone`() = runTest {
        environment.canInstall = true
        environment.foreground = false
        http.replies += feedReply("v3.5.0")
        val controller = controller(io())
        controller.checkAutomatically()
        assertEquals(UpdateState.Installing, controller.state.value)
        controller.onInstallResult(InstallOutcome.AwaitingUserConfirmation, sessionId = 1)
        assertEquals(listOf("v3.5.0.apk"), filesOnDisk())

        // Twelve hours later the feed has moved on; the user has not answered the system yet.
        now += UpdateThrottle.INTERVAL_MS
        http.replies += feedReply("v3.6.0")
        controller.checkAutomatically()

        assertEquals("the session's release stays pending", "v3.5.0", store.pending?.tag)
        assertEquals("its apk stays: Android 8-11 may still install it", listOf("v3.5.0.apk"), filesOnDisk())
        assertEquals("no second session", 1, installer.installed.size)
        assertEquals("the live session is not given up", 0, installer.abandons)
        assertEquals(UpdateState.Installing, controller.state.value)
        assertTrue("nothing is announced over a committed session", announced.isEmpty())
        assertNull("the memory of a refused install is not touched either", store.failedTag)
        assertEquals("the check keeps its bookkeeping", now, store.lastCheckEpochMs)
        assertEquals("and asks no feed: a committed session can do nothing with an answer", 1, http.gets)
    }

    /**
     * Catches a terminal install failure remembered by whatever release is
     * pending when the system reports, instead of by the release the
     * session was installing: with the two different, the automatic path
     * would skip the newer release and keep offering the refused one.
     */
    @Test
    fun `a_failed_install_remembers_the_release_it_tried_to_install`() = runTest {
        store.pending = UpdateTestSupport.release("v3.5.0")
        environment.canInstall = true
        val controller = controller(io())
        controller.userTappedUpdate()
        controller.onInstallResult(InstallOutcome.AwaitingUserConfirmation, sessionId = 1)
        assertEquals(UpdateState.Installing, controller.state.value)
        // Meanwhile the pending slot names another release - as an older
        // build's automatic check, or another process, would leave it.
        store.pending = UpdateTestSupport.release("v3.6.0")

        controller.onInstallResult(InstallOutcome.Failed("STATUS_FAILURE_CONFLICT"), sessionId = 1)

        assertEquals("remembered by the release the session installed", "v3.5.0", store.failedTag)
        assertEquals("v3.5.0", controller.failedTag)
        assertEquals("STATUS_FAILURE_CONFLICT", store.lastError)
        assertNull(store.pending)
        assertEquals(UpdateState.Failed("STATUS_FAILURE_CONFLICT"), controller.state.value)

        // So the automatic path installs the newer release instead of skipping it.
        environment.foreground = false
        http.replies += feedReply("v3.6.0")
        controller.checkAutomatically()

        assertEquals(UpdateState.Installing, controller.state.value)
        assertEquals(listOf(File(dir, "v3.5.0.apk"), File(dir, "v3.6.0.apk")), installer.installed)
        assertNull("the newer release clears the memory", store.failedTag)
    }

    /**
     * Catches a request the installer refuses at once (no session could be
     * created: a managed device, storage full) being forgotten: the file is
     * deleted, but the release stays pending - and every twelve-hour pass
     * downloads and fails again. The refusal is remembered like a terminal
     * status; the manual paths still offer the release.
     */
    @Test
    fun `a_refused_install_request_is_not_retried_by_the_automatic_path`() = runTest {
        environment.canInstall = true
        environment.foreground = false
        installer.reply = InstallRequest.Failed("IllegalStateException")
        http.replies += feedReply("v3.5.0")
        val controller = controller(io())

        controller.checkAutomatically()
        assertEquals(UpdateState.Failed("IllegalStateException"), controller.state.value)
        assertEquals(emptyList<String>(), filesOnDisk())

        // The feed still answers the same tag, check after check.
        now += UpdateThrottle.INTERVAL_MS
        http.replies += feedReply("v3.5.0")
        controller.checkAutomatically()
        now += UpdateThrottle.INTERVAL_MS
        http.replies += feedReply("v3.5.0")
        controller.checkAutomatically()

        assertEquals("the installer was called exactly once", 1, installer.installed.size)
        assertEquals("the APK was downloaded exactly once", 1, http.downloads.size)
        assertTrue("no notification was posted", announced.isEmpty())
        assertEquals("nothing shows: the skip is silent", UpdateState.Idle, controller.state.value)
        assertEquals("the refusal is remembered by tag", "v3.5.0", store.failedTag)
        assertNull("the refused release is not kept pending", store.pending)
        assertEquals("its reason stays in Diagnostics", "IllegalStateException", store.lastError)
        assertEquals(emptyList<String>(), filesOnDisk())

        http.replies += feedReply("v3.5.0")
        controller.checkNow()
        assertAvailable("v3.5.0", controller.state.value)
        assertEquals("the memory stays while the user has not retried", "v3.5.0", store.failedTag)
    }

    /**
     * Catches the rate-limit retry time being written but not honoured: a
     * 403 with a reset two days ahead holds the automatic check - even once
     * the twelve-hour interval has passed - until that time, then the check
     * runs and installs as usual.
     */
    @Test
    fun `the_rate_limit_holds_the_automatic_check_until_the_reset_time`() = runTest {
        environment.canInstall = true
        environment.foreground = false
        http.replies += BufferedReply(403, mapOf("x-ratelimit-reset" to RATE_LIMIT_RESET_IN_TWO_DAYS_SECONDS), "{}")
        val controller = controller(io())

        controller.checkAutomatically()
        assertEquals(UpdateState.Idle, controller.state.value)
        assertEquals(RATE_LIMIT_RETRY_IN_TWO_DAYS_AT_MS, store.notBeforeEpochMs)

        // One interval later the feed would answer a release, but the reset time has not come.
        now += UpdateThrottle.INTERVAL_MS
        http.replies += feedReply("v3.5.0")
        controller.checkAutomatically()
        assertEquals("no request before the reset time", 1, http.gets)
        assertEquals(UpdateState.Idle, controller.state.value)
        assertTrue(installer.installed.isEmpty())
        assertEquals("a held check is not a check", UpdateTestSupport.NOW_MS, store.lastCheckEpochMs)

        // At the reset time the check runs, and installs.
        now = RATE_LIMIT_RETRY_IN_TWO_DAYS_AT_MS
        controller.checkAutomatically()
        assertEquals(2, http.gets)
        assertEquals(UpdateState.Installing, controller.state.value)
        assertEquals(listOf(File(dir, "v3.5.0.apk")), installer.installed)
        assertEquals(now, store.lastCheckEpochMs)
    }

    // ------------------------------------------------------------------ //
    //  Fakes                                                             //
    // ------------------------------------------------------------------ //

    /**
     * The scripted transport: feed replies come off a queue, the download
     * writes [downloadBytes] (a 503 or a thrown [downloadFailure] when
     * asked to) and may wait on [gate] so a test can observe a pass that is
     * still running.
     */
    private class ScriptedHttp : UpdateHttp {
        val replies = ArrayDeque<BufferedReply>()
        var failure: Exception? = null
        val downloads = mutableListOf<File>()
        var downloadStatus = 200
        var downloadBytes: ByteArray = UpdateTestSupport.APK_BYTES
        var downloadFailure: Exception? = null
        var gate: CompletableDeferred<Unit>? = null
        var gets = 0

        override suspend fun get(url: String, headers: Map<String, String>): BufferedReply {
            gets++
            failure?.let { throw it }
            return replies.removeFirst()
        }

        override suspend fun download(url: String, target: File): StreamedReply {
            downloads += target
            gate?.await()
            downloadFailure?.let { throw it }
            target.outputStream().use { it.write(downloadBytes) }
            return StreamedReply(downloadStatus, downloadBytes.size.toLong())
        }
    }

    /**
     * Records every call; a committed session gets the next id, which
     * [committedSessionId] reports back like the real installer does,
     * [whileCommitting] runs inside [install] - the way the system reports
     * a validation failure synchronously during `commit()` - and [thrown]
     * makes the call die that way (a cancellation) after that.
     */
    private class FakeInstaller : UpdateInstaller {
        val installed = mutableListOf<File>()
        var reply: InstallRequest = InstallRequest.Submitted
        var abandons = 0
        var committedId: Int? = null
            private set
        var whileCommitting: (() -> Unit)? = null
        var thrown: Exception? = null
        private var nextSessionId = 1

        override fun install(apk: File): InstallRequest {
            installed += apk
            whileCommitting?.invoke()
            thrown?.let { throw it }
            if (reply is InstallRequest.Submitted) committedId = nextSessionId++
            return reply
        }

        override fun abandon() {
            abandons++
            committedId = null
        }

        override fun committedSessionId(): Int? = committedId
    }

    private class FakeEnvironment(
        var canInstall: Boolean = false,
        var foreground: Boolean = false
    ) : UpdateEnvironment {
        override fun canInstallPackages(): Boolean = canInstall
        override fun isAppInForeground(): Boolean = foreground
    }

    private class MemoryStore : AppUpdateStore {
        override var autoUpdates = true
        override var lastCheckEpochMs: Long? = null
        override var notBeforeEpochMs = 0L
        override var pending: AppRelease? = null
        override var lastError: String? = null
        override var failedTag: String? = null
    }
}
