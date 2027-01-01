package com.zamotkin.extrahealthgarmin.update

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException

/**
 * The [UpdateHttp] seam: the two reply holders carry exactly what the feed
 * and the downloader read out of them, and the seam is implementable as a
 * plain in-memory fake (which [AppUpdateCheckerTest] uses) that can fail
 * with an [IOException] exactly like the OkHttp transport.
 */
class UpdateHttpTest {

    @Test
    fun `buffered_reply_keeps_status_headers_and_body`() {
        val reply = BufferedReply(403, mapOf("x-ratelimit-reset" to "1700000000"), "{}")

        assertEquals(403, reply.code)
        assertEquals("1700000000", reply.headers["x-ratelimit-reset"])
        assertEquals("{}", reply.body)
        assertNull(BufferedReply(204, emptyMap(), null).body)
    }

    @Test
    fun `streamed_reply_keeps_status_and_byte_count`() {
        val reply = StreamedReply(200, 4_280_053L)

        assertEquals(200, reply.code)
        assertEquals(4_280_053L, reply.bytes)
    }

    @Test
    fun `a_fake_transport_fits_the_seam_and_reports_its_calls`() = runBlocking {
        val http = FakeUpdateHttp(reply = BufferedReply(200, emptyMap(), "{}"))
        val target = File("app.apk.tmp") // recorded only, never written

        val buffered = http.get("https://example.invalid/latest", mapOf("Accept" to "application/json"))
        val streamed = http.download("https://example.invalid/app.apk", target)

        assertEquals("{}", buffered.body)
        assertEquals(200, streamed.code)
        assertEquals(listOf("https://example.invalid/latest"), http.getUrls)
        assertEquals(listOf(mapOf("Accept" to "application/json")), http.getHeaders)
        assertEquals(listOf("https://example.invalid/app.apk"), http.downloadUrls)
        assertEquals(listOf(target), http.downloadTargets)
    }

    @Test
    fun `a_fake_transport_can_fail_with_io_exception`() = runBlocking {
        val http = FakeUpdateHttp(failure = IOException("connection refused"))

        try {
            http.get("https://example.invalid/latest", emptyMap())
            fail("expected IOException")
        } catch (e: IOException) {
            assertEquals("connection refused", e.message)
        }
        assertEquals(1, http.getUrls.size)
    }
}
