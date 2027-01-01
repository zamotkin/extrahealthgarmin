package com.zamotkin.extrahealthgarmin.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [AppRelease] is the value the later tasks (install controller, state
 * machine) diff and carry around: every field is a constructor property, so
 * equality and copy cover all five - two releases that differ in the digest
 * alone are never the same release.
 */
class AppReleaseTest {

    @Test
    fun `releases_differing_only_in_digest_are_not_equal`() {
        val a = release(sha256Hex = "a".repeat(64))
        val b = release(sha256Hex = "b".repeat(64))

        assertNotEquals(a, b)
        assertEquals(a, release(sha256Hex = "a".repeat(64)))
    }

    @Test
    fun `copy_keeps_the_other_fields`() {
        val a = release(sha256Hex = "a".repeat(64))

        val b = a.copy(version = AppVersion(3, 6, 0))

        assertEquals(AppVersion(3, 6, 0), b.version)
        assertEquals(a.tag, b.tag)
        assertEquals(a.title, b.title)
        assertEquals(a.apkUrl, b.apkUrl)
        assertEquals(a.apkSizeBytes, b.apkSizeBytes)
        assertEquals(a.sha256Hex, b.sha256Hex)
    }

    @Test
    fun `a_release_carries_the_feed_shape`() {
        val a = release()

        assertEquals("v3.4.0", a.tag)
        assertEquals(AppVersion(3, 4, 0), a.version)
        assertEquals(4_280_053L, a.apkSizeBytes)
        assertTrue(a.apkUrl.startsWith("https://"))
        assertEquals(64, a.sha256Hex.length)
    }

    private fun release(
        sha256Hex: String = DIGEST_HEX
    ) = AppRelease(
        tag = "v3.4.0",
        version = AppVersion(3, 4, 0),
        title = "v3.4.0 — Read Right After Each Measurement",
        apkUrl = "https://github.com/zamotkin/extrahealthgarmin/releases/download/v3.4.0/ExtraHealthGarmin-v3.4.0.apk",
        apkSizeBytes = 4_280_053L,
        sha256Hex = sha256Hex
    )

    private companion object {
        const val DIGEST_HEX = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    }
}
