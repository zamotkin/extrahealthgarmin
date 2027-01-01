package com.zamotkin.extrahealthgarmin.update

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory

/**
 * Shared helpers of the update package's tests: the in-memory [UpdateHttp]
 * fake, a deterministic test APK, its SHA-256 and a feed-body builder in the
 * shape GitHub answers for `releases/latest`. Not a test class.
 */
internal object UpdateTestSupport {

    /** A fixed "now" the rate-limit tests measure against. */
    const val NOW_MS: Long = 1_800_000_000_000L

    /** A valid 64-hex-character digest that matches no real bytes. */
    const val OTHER_DIGEST_HEX: String = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    /** Deterministic pseudo-random bytes standing in for the APK. */
    val APK_BYTES: ByteArray = ByteArray(8_192) { ((it * 31 + 7) % 251).toByte() }
    val APK_DIGEST_HEX: String = sha256Hex(APK_BYTES)

    const val APK_URL: String =
        "https://github.com/zamotkin/extrahealthgarmin/releases/download/v3.5.0/ExtraHealthGarmin-v3.5.0.apk"

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    fun sha256Hex(file: File): String = sha256Hex(file.readBytes())

    /** A fresh directory under the system temp folder - never inside the repository. */
    fun newTempDir(prefix: String = "ehg-update-test-"): File = createTempDirectory(prefix).toFile()

    fun release(
        tag: String = "v3.5.0",
        apkSizeBytes: Long = APK_BYTES.size.toLong(),
        sha256Hex: String = APK_DIGEST_HEX,
        apkUrl: String = APK_URL
    ) = AppRelease(
        tag = tag,
        version = AppVersion.parse(tag) ?: AppVersion(3, 5, 0),
        title = "Release ${tag.removePrefix("v")}",
        apkUrl = apkUrl,
        apkSizeBytes = apkSizeBytes,
        sha256Hex = sha256Hex
    )

    fun apkAsset(
        name: String = "ExtraHealthGarmin-v3.5.0.apk",
        size: Any = APK_BYTES.size.toLong(),
        digest: Any? = "sha256:$APK_DIGEST_HEX", // null = the key is absent
        url: Any? = APK_URL
    ): JSONObject = JSONObject().put("name", name)
        .put("content_type", "application/vnd.android.package-archive")
        .put("size", size)
        .put("browser_download_url", url ?: JSONObject.NULL)
        .apply { if (digest != null) put("digest", digest) }

    fun releaseBody(
        tag: String = "v3.5.0",
        name: Any? = "v3.5.0 — Read Right After Each Measurement",
        draft: Boolean = false,
        prerelease: Boolean = false,
        assets: JSONArray = JSONArray().put(apkAsset())
    ): JSONObject = JSONObject()
        .put("tag_name", tag)
        .put("name", name ?: JSONObject.NULL)
        .put("draft", draft)
        .put("prerelease", prerelease)
        .put("assets", assets)
}

/**
 * In-memory [UpdateHttp]: every call is recorded, every reply is scripted,
 * and [failure] (when set) is thrown like a transport error.
 */
internal class FakeUpdateHttp(
    private val reply: BufferedReply = BufferedReply(200, emptyMap(), "{}"),
    private val failure: Exception? = null
) : UpdateHttp {

    val getUrls = mutableListOf<String>()
    val getHeaders = mutableListOf<Map<String, String>>()
    val downloadUrls = mutableListOf<String>()
    val downloadTargets = mutableListOf<File>()

    override suspend fun get(url: String, headers: Map<String, String>): BufferedReply {
        getUrls += url
        getHeaders += headers
        failure?.let { throw it }
        return reply
    }

    override suspend fun download(url: String, target: File): StreamedReply {
        downloadUrls += url
        downloadTargets += target
        failure?.let { throw it }
        return StreamedReply(200, 0L)
    }
}
