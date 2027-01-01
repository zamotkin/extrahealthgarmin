package com.zamotkin.extrahealthgarmin.update

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [AppReleaseCodec]: a release round-trips through the preferences file
 * unchanged, and anything the codec cannot read completely - or that would
 * break an [AppRelease] invariant - reads back as null, so a corrupt store
 * can never make the app install something the feed never offered.
 */
class AppReleaseCodecTest {

    private val release = AppRelease(
        tag = "v3.5.0",
        version = AppVersion(3, 5, 0),
        title = "Read \"Right\" — после каждого измерения",
        apkUrl = UpdateTestSupport.APK_URL,
        apkSizeBytes = UpdateTestSupport.APK_BYTES.size.toLong(),
        sha256Hex = UpdateTestSupport.APK_DIGEST_HEX
    )

    private fun json(text: String): JSONObject? = try {
        JSONObject(text)
    } catch (e: org.json.JSONException) {
        null
    }

    @Test
    fun `round_trip_keeps_every_field`() {
        val restored = AppReleaseCodec.fromJson(AppReleaseCodec.toJson(release))

        assertEquals("data-class equality covers all six fields", release, restored)
    }

    @Test
    fun `null_and_blank_are_null`() {
        assertNull(AppReleaseCodec.fromJson("null"))
        assertNull(AppReleaseCodec.fromJson(""))
        assertNull(AppReleaseCodec.fromJson("   \n"))
    }

    @Test
    fun `missing_field_is_null`() {
        val complete = JSONObject(AppReleaseCodec.toJson(release))
        val keys = complete.keys().asSequence().toList()
        assertEquals(6, keys.size)

        for (key in keys) {
            val withoutOne = JSONObject(complete.toString()).apply { remove(key) }
            assertNull("a release without $key cannot be read completely", AppReleaseCodec.fromJson(withoutOne.toString()))
        }
    }

    @Test
    fun `non_sha256_digest_is_null`() {
        fun withDigest(digest: Any?): String = JSONObject(AppReleaseCodec.toJson(release))
            .put("sha256Hex", digest ?: JSONObject.NULL)
            .toString()

        assertNull("too short", AppReleaseCodec.fromJson(withDigest("0123")))
        assertNull("the sha256: prefix is not part of the hex", AppReleaseCodec.fromJson(withDigest("sha256:${UpdateTestSupport.APK_DIGEST_HEX}")))
        assertNull("upper case is not the feed's normalisation", AppReleaseCodec.fromJson(withDigest(UpdateTestSupport.APK_DIGEST_HEX.uppercase())))
        assertNull("not hexadecimal", AppReleaseCodec.fromJson(withDigest("z".repeat(64))))
        assertNull("absent as JSON null", AppReleaseCodec.fromJson(withDigest(null)))
    }

    // ------------------------------------------------------------------ //
    //  More corrupt-store cases                                           //
    // ------------------------------------------------------------------ //

    @Test
    fun `a_version_that_does_not_match_the_tag_is_null`() {
        val otherVersion = JSONObject(AppReleaseCodec.toJson(release)).put("version", "3.6.0").toString()
        val unparseableTag = JSONObject(AppReleaseCodec.toJson(release)).put("tag", "v3.5").toString()
        val blankTag = JSONObject(AppReleaseCodec.toJson(release)).put("tag", " ").toString()

        assertNull(AppReleaseCodec.fromJson(otherVersion))
        assertNull(AppReleaseCodec.fromJson(unparseableTag))
        assertNull(AppReleaseCodec.fromJson(blankTag))
    }

    @Test
    fun `an_http_url_is_null`() {
        val plain = JSONObject(AppReleaseCodec.toJson(release))
            .put("apkUrl", UpdateTestSupport.APK_URL.replace("https://", "http://"))
            .toString()

        assertNull("the APK only ever travels over https", AppReleaseCodec.fromJson(plain))
    }

    @Test
    fun `a_non_positive_size_is_null`() {
        fun withSize(size: Any): String = JSONObject(AppReleaseCodec.toJson(release)).put("apkSizeBytes", size).toString()

        assertNull(AppReleaseCodec.fromJson(withSize(0)))
        assertNull(AppReleaseCodec.fromJson(withSize(-1)))
        assertNull(AppReleaseCodec.fromJson(withSize("8192")))
    }

    @Test
    fun `invalid_json_is_null`() {
        assertNull(AppReleaseCodec.fromJson("{"))
        assertNull(AppReleaseCodec.fromJson(JSONArray().toString()))
        assertNull(AppReleaseCodec.fromJson("\"v3.5.0\""))
        assertNull(AppReleaseCodec.fromJson("{}"))
    }

    @Test
    fun `the_json_is_an_object_with_the_release_fields_and_nothing_else`() {
        val parsed = json(AppReleaseCodec.toJson(release))!!

        assertEquals(
            setOf("tag", "version", "title", "apkUrl", "apkSizeBytes", "sha256Hex"),
            parsed.keys().asSequence().toSet()
        )
        assertEquals("3.5.0", parsed.getString("version"))
        assertEquals(UpdateTestSupport.APK_BYTES.size.toLong(), parsed.getLong("apkSizeBytes"))
    }
}
