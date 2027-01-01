package com.zamotkin.extrahealthgarmin.garmin

import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * GarminTokenStore tests. Robolectric cannot run on this repo's JDK 26
 * toolchain (see app/build.gradle), so the SharedPreferences adapter is
 * replaced by an in-memory [TokenPersistence] fake and the crypto by a
 * [TokenCrypto] fake — the store's logic (roundtrip, clear, fail-safe on
 * corruption/crypto failure) is fully covered either way.
 */
class GarminTokenStoreTest {

    private class FakeCrypto : TokenCrypto {
        var failing = false

        /** Thrown for [CORRUPTED_BLOB] when set, in place of the unparseable text. */
        var failureOnCorrupted: Exception? = null

        override fun encrypt(plaintext: String): String {
            if (failing) throw TokenCryptoException("keystore unavailable (test)")
            return "enc($plaintext)"
        }

        override fun decrypt(stored: String): String {
            if (failing) throw TokenCryptoException("keystore unavailable (test)")
            if (stored == CORRUPTED_BLOB) {
                failureOnCorrupted?.let { throw it }
                return "not-json-at-all{{{"
            }
            return stored.removePrefix("enc(").removeSuffix(")")
        }
    }

    private class FakePersistence : TokenPersistence {
        var stored: String? = null
        override fun read(): String? = stored
        override fun write(value: String) {
            stored = value
        }
        override fun remove() {
            stored = null
        }
    }

    private val crypto = FakeCrypto()
    private val persistence = FakePersistence()
    private val store = GarminTokenStore(persistence, crypto)

    @Test
    fun `save_load_roundtrip`() {
        val tokens = GarminTokens(
            diToken = "jwt-access",
            diRefreshToken = "jwt-refresh",
            diClientId = "GARMIN_CONNECT_MOBILE_ANDROID_DI_2025Q2"
        )

        store.save(tokens)

        // The persisted blob must have gone through the crypto layer...
        assertTrue("blob must be the encrypted form, was: ${persistence.stored}",
            persistence.stored!!.startsWith("enc("))
        assertFalse("blob must not be raw plaintext", persistence.stored == rawJson(tokens))

        // ...and come back out unchanged.
        val loaded = store.load()
        assertNotNull(loaded)
        assertEquals(tokens, loaded)
    }

    @Test
    fun `clear_wipes_stored_tokens`() {
        store.save(GarminTokens("a", "b", "c"))
        assertNotNull(store.load())

        store.clear()

        assertNull("load after clear must return null", store.load())
        assertNull("persistence must be emptied", persistence.stored)
    }

    @Test
    fun `corrupted_blob_treated_as_absent`() {
        persistence.stored = CORRUPTED_BLOB

        val loaded = store.load()

        assertNull("corrupted blob must read as absent, was $loaded", loaded)
    }

    /**
     * Catches an exception's message reaching the log while the blob is read
     * (RS-4 review): on Android a JSONException's message ends with the text
     * being parsed - the DECRYPTED token blob - and a crypto layer's or any
     * other exception's message may quote it as well. A corrupt blob carrying
     * a sentinel must never see that sentinel logged, whichever of the three
     * catches handles it; what is logged is the exception's simple class name.
     */
    @Test
    fun `a_corrupt_blob_is_logged_by_exception_class_only`() {
        val warnings = mutableListOf<String>()
        val store = GarminTokenStore(persistence, crypto) { warnings += it }
        persistence.stored = CORRUPTED_BLOB

        // The parser quoting the text it was given, the way Android's does:
        crypto.failureOnCorrupted = JSONException("Unterminated object at 60 [character 61 line 1] of $SENTINEL")
        assertNull("a blob the parser rejects reads as absent", store.load())
        // The crypto layer's own message may quote the blob too:
        crypto.failureOnCorrupted = TokenCryptoException("Tag mismatch near $SENTINEL")
        assertNull("a blob the crypto layer rejects reads as absent", store.load())
        // ...and so may any other exception:
        crypto.failureOnCorrupted = IllegalStateException("bad tag in $SENTINEL")
        assertNull("a blob an unexpected error rejects reads as absent", store.load())

        assertEquals("one warning per failed load", 3, warnings.size)
        warnings.forEach { line ->
            assertFalse("the blob must never reach the log: $line", line.contains(SENTINEL))
        }
        assertTrue("the parser's failure is logged by class: ${warnings[0]}", warnings[0].contains("JSONException"))
        assertTrue("the crypto failure is logged by class: ${warnings[1]}", warnings[1].contains("TokenCryptoException"))
        assertTrue("an unexpected failure is logged by class: ${warnings[2]}", warnings[2].contains("IllegalStateException"))
    }

    @Test
    fun `crypto_failure_treated_as_absent_and_save_fail_safe`() {
        // Loading through a broken keystore degrades to "no tokens"...
        persistence.stored = "enc(whatever)"
        crypto.failing = true
        assertNull("crypto failure must read as absent", store.load())

        // ...and saving through it never throws and never persists plaintext.
        persistence.stored = null
        store.save(GarminTokens("a", "b", "c"))
        assertNull("save during crypto failure must not persist anything",
            persistence.stored)
        try {
            store.load()
        } catch (e: Exception) {
            fail("load must never throw, got $e")
        }
    }

    private fun rawJson(tokens: GarminTokens): String =
        "{\"di_token\":\"${tokens.diToken}\"," +
            "\"di_refresh_token\":\"${tokens.diRefreshToken}\"," +
            "\"di_client_id\":\"${tokens.diClientId}\"}"

    companion object {
        private const val CORRUPTED_BLOB = "!!!not-base64-ciphertext!!!"

        /** Stands in for a token value inside the decrypted text; it must never reach a log line. */
        private const val SENTINEL = "eyJhbGciOiJSUzI1NiJ9.SENTINEL-DI-TOKEN"
    }
}
