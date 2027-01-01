package com.zamotkin.extrahealthgarmin.update

import org.json.JSONObject

/**
 * Serialises an [AppRelease] for the preferences file behind
 * [AppUpdateStore.pending] - the one piece of update state that must
 * survive a process death between "found" and "installed".
 *
 * [fromJson] re-checks every invariant the feed guarantees for an
 * [AppRelease] (see its KDoc) and answers null for anything it cannot read
 * completely or that breaks one: a corrupt or tampered store must never
 * turn into a release the app would download and install.
 */
object AppReleaseCodec {

    fun toJson(release: AppRelease): String = JSONObject()
        .put(KEY_TAG, release.tag)
        .put(KEY_VERSION, "${release.version.major}.${release.version.minor}.${release.version.patch}")
        .put(KEY_TITLE, release.title)
        .put(KEY_APK_URL, release.apkUrl)
        .put(KEY_APK_SIZE, release.apkSizeBytes)
        .put(KEY_SHA256_HEX, release.sha256Hex)
        .toString()

    /** The release in [text], or null when [text] is not a complete, invariant-keeping release object. Never throws. */
    fun fromJson(text: String): AppRelease? = try {
        JSONObject(text).let(::releaseOf)
    } catch (e: Exception) {
        null
    }

    private fun releaseOf(root: JSONObject): AppRelease? {
        val tag = textOf(root, KEY_TAG)
        if (tag.isEmpty()) return null
        val version = AppVersion.parse(tag) ?: return null
        if (AppVersion.parse(textOf(root, KEY_VERSION)) != version) return null
        // The title is shown as text and checked no further than being present.
        if (root.isNull(KEY_TITLE)) return null
        val url = textOf(root, KEY_APK_URL)
        if (!url.startsWith(HTTPS_PREFIX, ignoreCase = true)) return null
        val sizeValue = root.opt(KEY_APK_SIZE)
        if (sizeValue !is Number) return null
        val size = sizeValue.toLong()
        if (size <= 0) return null
        val digest = textOf(root, KEY_SHA256_HEX)
        if (!isSha256Hex(digest)) return null
        return AppRelease(
            tag = tag,
            version = version,
            title = root.optString(KEY_TITLE),
            apkUrl = url,
            apkSizeBytes = size,
            sha256Hex = digest
        )
    }

    /** A string member, blank when it is absent or JSON `null` (Android's `optString` answers "null" for a JSON null). */
    private fun textOf(json: JSONObject, key: String): String =
        if (json.isNull(key)) "" else json.optString(key)

    /** Exactly 64 lower-case hexadecimal characters - the feed's normalisation of the published `sha256:` digest. */
    private fun isSha256Hex(digest: String): Boolean =
        digest.length == SHA256_HEX_LENGTH && digest.all { it in '0'..'9' || it in 'a'..'f' }

    private const val HTTPS_PREFIX = "https://"
    private const val SHA256_HEX_LENGTH = 64
    private const val KEY_TAG = "tag"
    private const val KEY_VERSION = "version"
    private const val KEY_TITLE = "title"
    private const val KEY_APK_URL = "apkUrl"
    private const val KEY_APK_SIZE = "apkSizeBytes"
    private const val KEY_SHA256_HEX = "sha256Hex"
}
