package com.zamotkin.extrahealthgarmin.update

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttp
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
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
 * [OkHttpUpdateHttp] against MockWebServer: the wire shape of the two GETs
 * (lower-case header names, the caller's headers, OkHttp's generic
 * `User-Agent` and never an `Authorization`), redirect following (GitHub's
 * download URL answers a 302), the "no partial target" promise and the
 * documented default client.
 */
@Suppress("DEPRECATION") // DISCONNECT_DURING_RESPONSE_BODY is deprecated but honored in 4.12.0
class OkHttpUpdateHttpTest {

    private lateinit var server: MockWebServer
    private lateinit var http: OkHttpUpdateHttp
    private lateinit var dir: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        http = OkHttpUpdateHttp()
        dir = UpdateTestSupport.newTempDir("ehg-okhttp-update-")
    }

    @After
    fun tearDown() {
        server.shutdown()
        dir.deleteRecursively()
    }

    private fun url(path: String = "/releases/latest"): String = server.url(path).toString()

    @Test
    fun `get_returns_the_status_lower_case_headers_and_body`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(403)
                .setHeader("X-RateLimit-Reset", "1700000000")
                .setHeader("Content-Type", "application/json")
                .setBody("""{"message":"API rate limit exceeded"}""")
        )

        val reply = http.get(url(), emptyMap())

        assertEquals(403, reply.code)
        assertEquals("""{"message":"API rate limit exceeded"}""", reply.body)
        assertEquals("1700000000", reply.headers["x-ratelimit-reset"])
        assertEquals("application/json", reply.headers["content-type"])
        assertTrue("header names must be lower-case: ${reply.headers.keys}", reply.headers.keys.all { it == it.lowercase() })
    }

    @Test
    fun `get_is_a_plain_get_with_the_given_headers_and_the_generic_okhttp_user_agent`() = runBlocking {
        server.enqueue(MockResponse().setBody("{}"))

        http.get(url(), mapOf("Accept" to "application/vnd.github+json"))

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/releases/latest", request.path)
        assertEquals("application/vnd.github+json", request.getHeader("Accept"))
        assertEquals(
            "the client identifies itself with OkHttp's default, nothing about the user",
            "okhttp/" + OkHttp.VERSION,
            request.getHeader("User-Agent")
        )
        assertNull("no credential is ever sent", request.getHeader("Authorization"))
        assertEquals(0L, request.bodySize)
    }

    @Test
    fun `get_throws_io_exception_when_the_connection_is_refused`() = runBlocking {
        val deadUrl = deadServerUrl()

        try {
            http.get(deadUrl, emptyMap())
            fail("expected IOException")
        } catch (e: IOException) {
            // expected: transport failures surface as IOException, nothing else
        }
    }

    @Test
    fun `download_streams_the_body_into_the_target_and_reports_its_size`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(UpdateTestSupport.APK_BYTES)))
        val target = dir.resolve("app.apk.tmp")

        val reply = http.download(url("/app.apk"), target)

        assertEquals(200, reply.code)
        assertEquals(UpdateTestSupport.APK_BYTES.size.toLong(), reply.bytes)
        assertArrayEquals(UpdateTestSupport.APK_BYTES, target.readBytes())
        assertEquals(UpdateTestSupport.APK_DIGEST_HEX, UpdateTestSupport.sha256Hex(target))
    }

    @Test
    fun `download_follows_a_redirect`() = runBlocking {
        val other = MockWebServer()
        other.start()
        try {
            other.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(UpdateTestSupport.APK_BYTES)))
            server.enqueue(
                MockResponse().setResponseCode(302)
                    .setHeader("Location", other.url("/release-assets/app.apk").toString())
            )
            val target = dir.resolve("app.apk.tmp")

            val reply = http.download(url("/releases/download/v3.5.0/app.apk"), target)

            assertEquals(200, reply.code)
            assertEquals(UpdateTestSupport.APK_BYTES.size.toLong(), reply.bytes)
            assertEquals("/releases/download/v3.5.0/app.apk", server.takeRequest().path)
            assertEquals("/release-assets/app.apk", other.takeRequest().path)
            assertArrayEquals(UpdateTestSupport.APK_BYTES, target.readBytes())
        } finally {
            other.shutdown()
        }
    }

    @Test
    fun `download_leaves_no_partial_target_when_the_server_drops_midway`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody(Buffer().write(UpdateTestSupport.APK_BYTES))
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
        )
        val target = dir.resolve("app.apk.tmp")

        try {
            http.download(url("/app.apk"), target)
            fail("expected IOException")
        } catch (e: IOException) {
            // expected: the declared Content-Length is never reached
        }

        assertFalse("a partial target must not survive: ${target.length()} bytes", target.exists())
    }

    @Test
    fun `download_leaves_no_target_when_the_connection_is_refused`() = runBlocking {
        val target = dir.resolve("app.apk.tmp")

        try {
            http.download(deadServerUrl(), target)
            fail("expected IOException")
        } catch (e: IOException) {
            // expected
        }

        assertFalse(target.exists())
    }

    @Test
    fun `default_client_has_the_documented_timeouts_and_follows_redirects`() {
        val client = OkHttpUpdateHttp.defaultClient()

        assertEquals("connect timeout", 20_000, client.connectTimeoutMillis)
        assertEquals("read timeout", 60_000, client.readTimeoutMillis)
        assertEquals("no overall call timeout: a slow link may take minutes", 0, client.callTimeoutMillis)
        assertTrue("GitHub's download URL is a 302", client.followRedirects)
        assertFalse("an HTTPS-to-HTTP redirect is never followed: the APK must travel over HTTPS", client.followSslRedirects)
        assertTrue("no interceptor, no logger of the update wire", client.interceptors.isEmpty())
    }

    /** The URL of this server after it has been shut down - nothing listens on the port. */
    private fun deadServerUrl(): String {
        val dead = url()
        server.shutdown()
        return dead
    }
}
