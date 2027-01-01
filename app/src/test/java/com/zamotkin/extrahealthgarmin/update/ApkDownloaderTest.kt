package com.zamotkin.extrahealthgarmin.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * [ApkDownloader.download] against MockWebServer serving bytes: the three
 * checks (status, size, digest), the no-file guarantees of every failure,
 * redirect following, and the "already verified on disk" short cut.
 */
@Suppress("DEPRECATION") // DISCONNECT_DURING_RESPONSE_BODY is deprecated but honored in 4.12.0
class ApkDownloaderTest {

    private lateinit var server: MockWebServer
    private lateinit var downloader: ApkDownloader
    private lateinit var dir: File
    private lateinit var target: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        downloader = ApkDownloader(OkHttpUpdateHttp())
        dir = UpdateTestSupport.newTempDir("ehg-apk-downloader-")
        // The parent directory does not exist yet on purpose.
        target = dir.resolve("downloads").resolve("app.apk")
    }

    @After
    fun tearDown() {
        server.shutdown()
        dir.deleteRecursively()
    }

    private fun tmp(): File = File(target.parentFile, target.name + ".tmp")

    private fun serveApk() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(UpdateTestSupport.APK_BYTES)))
    }

    private fun release(
        apkSizeBytes: Long = UpdateTestSupport.APK_BYTES.size.toLong(),
        sha256Hex: String = UpdateTestSupport.APK_DIGEST_HEX,
        apkUrl: String = server.url("/app.apk").toString()
    ) = UpdateTestSupport.release(apkSizeBytes = apkSizeBytes, sha256Hex = sha256Hex, apkUrl = apkUrl)

    private suspend fun download(release: AppRelease) = downloader.download(release, target)

    private fun failedReason(result: ApkDownloader.DownloadResult): ApkDownloader.DownloadFailure {
        assertTrue("expected Failed, got $result", result is ApkDownloader.DownloadResult.Failed)
        return (result as ApkDownloader.DownloadResult.Failed).reason
    }

    private fun assertNothingOnDisk() {
        assertFalse("no file may stay under the target name: $target", target.exists())
        assertFalse("no temporary file may stay behind: ${tmp()}", tmp().exists())
    }

    // ------------------------------------------------------------------ //
    //  Spec scenarios (names match the task's TDD list 1:1)              //
    // ------------------------------------------------------------------ //

    @Test
    fun `matching_digest_verifies_and_leaves_no_tmp_file`() = runBlocking {
        serveApk()

        val result = download(release())

        assertEquals(ApkDownloader.DownloadResult.Verified(target, UpdateTestSupport.APK_BYTES.size.toLong()), result)
        assertArrayEquals(UpdateTestSupport.APK_BYTES, target.readBytes())
        assertEquals(
            "the parent directories are created and only the verified file stays",
            listOf("app.apk"),
            dir.walkTopDown().filter { it.isFile }.map { it.name }.toList()
        )
    }

    @Test
    fun `wrong_digest_fails_and_leaves_no_file`() = runBlocking {
        serveApk()

        val result = download(release(sha256Hex = UpdateTestSupport.OTHER_DIGEST_HEX))

        assertEquals(ApkDownloader.DownloadFailure.DIGEST_MISMATCH, failedReason(result))
        assertNothingOnDisk()
    }

    @Test
    fun `size_mismatch_fails_and_leaves_no_file`() = runBlocking {
        serveApk()

        val result = download(release(apkSizeBytes = UpdateTestSupport.APK_BYTES.size + 1L))

        assertEquals(ApkDownloader.DownloadFailure.SIZE_MISMATCH, failedReason(result))
        assertNothingOnDisk()
    }

    @Test
    fun `http_error_fails_and_leaves_no_file`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404).setBody("Not Found"))

        val result = download(release())

        assertTrue(result is ApkDownloader.DownloadResult.Failed)
        assertEquals(ApkDownloader.DownloadFailure.HTTP, (result as ApkDownloader.DownloadResult.Failed).reason)
        assertEquals("HTTP 404", result.detail)
        assertNothingOnDisk()
    }

    @Test
    fun `redirect_to_another_server_is_followed`() = runBlocking {
        val other = MockWebServer()
        other.start()
        try {
            other.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(UpdateTestSupport.APK_BYTES)))
            server.enqueue(
                MockResponse().setResponseCode(302)
                    .setHeader("Location", other.url("/release-assets/app.apk").toString())
            )

            val result = download(release(apkUrl = server.url("/releases/download/v3.5.0/app.apk").toString()))

            assertEquals(ApkDownloader.DownloadResult.Verified(target, UpdateTestSupport.APK_BYTES.size.toLong()), result)
            assertArrayEquals(UpdateTestSupport.APK_BYTES, target.readBytes())
            assertEquals("/releases/download/v3.5.0/app.apk", server.takeRequest().path)
            assertEquals("/release-assets/app.apk", other.takeRequest().path)
            assertEquals(1, server.requestCount)
            assertEquals(1, other.requestCount)
        } finally {
            other.shutdown()
        }
    }

    @Test
    fun `existing_verified_file_skips_the_download`() = runBlocking {
        target.parentFile?.mkdirs()
        target.writeBytes(UpdateTestSupport.APK_BYTES)

        val result = download(release())

        assertEquals(ApkDownloader.DownloadResult.Verified(target, UpdateTestSupport.APK_BYTES.size.toLong()), result)
        assertEquals("a re-check after a failed install must not download twice", 0, server.requestCount)
        assertFalse(tmp().exists())
    }

    @Test
    fun `existing_truncated_file_is_downloaded_again`() = runBlocking {
        target.parentFile?.mkdirs()
        target.writeBytes(UpdateTestSupport.APK_BYTES.copyOf(UpdateTestSupport.APK_BYTES.size - 100))
        serveApk()

        val result = download(release())

        assertEquals(ApkDownloader.DownloadResult.Verified(target, UpdateTestSupport.APK_BYTES.size.toLong()), result)
        assertArrayEquals(UpdateTestSupport.APK_BYTES, target.readBytes())
        assertEquals(1, server.requestCount)
        assertFalse(tmp().exists())
    }

    @Test
    fun `interrupted_download_leaves_no_file`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody(Buffer().write(UpdateTestSupport.APK_BYTES))
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
        )

        val result = download(release())

        assertEquals(ApkDownloader.DownloadFailure.NETWORK, failedReason(result))
        assertNothingOnDisk()
    }

    // ------------------------------------------------------------------ //
    //  More on-disk and transport cases                                  //
    // ------------------------------------------------------------------ //

    @Test
    fun `existing_file_with_the_same_size_but_other_bytes_is_replaced`() = runBlocking {
        val stale = UpdateTestSupport.APK_BYTES.copyOf().also { it[0] = (it[0] + 1).toByte() }
        target.parentFile?.mkdirs()
        target.writeBytes(stale)
        serveApk()

        val result = download(release())

        assertEquals(ApkDownloader.DownloadResult.Verified(target, UpdateTestSupport.APK_BYTES.size.toLong()), result)
        assertArrayEquals(UpdateTestSupport.APK_BYTES, target.readBytes())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `connection_refused_leaves_no_file_and_drops_the_stale_target`() = runBlocking {
        target.parentFile?.mkdirs()
        target.writeBytes(UpdateTestSupport.APK_BYTES.copyOf(16))
        val deadUrl = server.url("/app.apk").toString()
        server.shutdown()

        val result = download(release(apkUrl = deadUrl))

        assertEquals(ApkDownloader.DownloadFailure.NETWORK, failedReason(result))
        assertNothingOnDisk()
    }

    @Test
    fun `interrupted_download_removes_the_stale_target_too`() = runBlocking {
        target.parentFile?.mkdirs()
        target.writeBytes(UpdateTestSupport.APK_BYTES.copyOf(16))
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody(Buffer().write(UpdateTestSupport.APK_BYTES))
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
        )

        val result = download(release())

        assertEquals(ApkDownloader.DownloadFailure.NETWORK, failedReason(result))
        assertNothingOnDisk()
    }

    @Test
    fun `a_stale_temporary_file_is_overwritten_not_appended_to`() = runBlocking {
        target.parentFile?.mkdirs()
        tmp().writeBytes(ByteArray(50_000))
        serveApk()

        val result = download(release())

        assertEquals(ApkDownloader.DownloadResult.Verified(target, UpdateTestSupport.APK_BYTES.size.toLong()), result)
        assertArrayEquals(UpdateTestSupport.APK_BYTES, target.readBytes())
        assertFalse(tmp().exists())
    }

    @Test
    fun `http_error_removes_the_stale_target_too`() = runBlocking {
        target.parentFile?.mkdirs()
        target.writeBytes(UpdateTestSupport.APK_BYTES.copyOf(16))
        server.enqueue(MockResponse().setResponseCode(503).setBody("unavailable"))

        val result = download(release())

        assertEquals(ApkDownloader.DownloadFailure.HTTP, failedReason(result))
        assertNothingOnDisk()
    }

    // ------------------------------------------------------------------ //
    //  Never throws (R7)                                                 //
    // ------------------------------------------------------------------ //

    @Test
    fun `a_transport_failing_with_a_runtime_exception_leaves_no_file`() = runBlocking {
        target.parentFile?.mkdirs()
        target.writeBytes(UpdateTestSupport.APK_BYTES.copyOf(16))
        val failing = ApkDownloader(FakeUpdateHttp(failure = IllegalArgumentException("unable to parse url")))

        val result = failing.download(release(), target)

        assertEquals(ApkDownloader.DownloadFailure.NETWORK, failedReason(result))
        assertEquals("unable to parse url", (result as ApkDownloader.DownloadResult.Failed).detail)
        assertNothingOnDisk()
    }

    @Test
    fun `cancellation_is_rethrown_and_still_cleans_up`() = runBlocking {
        target.parentFile?.mkdirs()
        target.writeBytes(UpdateTestSupport.APK_BYTES.copyOf(16))
        val cancelling = ApkDownloader(FakeUpdateHttp(failure = CancellationException("cancelled")))

        try {
            cancelling.download(release(), target)
            fail("expected CancellationException")
        } catch (e: CancellationException) {
            assertEquals("cancelled", e.message)
        }

        assertNothingOnDisk()
    }
}
