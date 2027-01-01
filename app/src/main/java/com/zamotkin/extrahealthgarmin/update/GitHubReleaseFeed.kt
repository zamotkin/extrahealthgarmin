package com.zamotkin.extrahealthgarmin.update

import kotlinx.coroutines.CancellationException
import org.json.JSONException
import org.json.JSONObject

/**
 * Outcome of one read of GitHub's `releases/latest` feed.
 *
 *  - [Release] - the feed answered with a release version that carries
 *    exactly one APK asset with a SHA-256 digest.
 *  - [NotOffered] - the feed answered, but there is nothing to offer (not a
 *    release version, a draft or a pre-release).
 *  - [RateLimited] - GitHub refused the call for now; [retryAtEpochMs] is
 *    when to ask again.
 *  - [Failed] - the feed could not be read; [reason] tells the caller what
 *    went wrong, [detail] carries the HTTP code or the transport message.
 */
sealed class FeedResult {
    data class Release(val release: AppRelease) : FeedResult()
    object NotOffered : FeedResult()
    data class RateLimited(val retryAtEpochMs: Long) : FeedResult()
    data class Failed(val reason: FeedFailure, val detail: String) : FeedResult()
}

/** Why [FeedResult.Failed] has nothing to offer. */
enum class FeedFailure {
    /** A status outside 2xx that is not a rate limit. */
    HTTP,

    /** Transport failure (no connection, dropped midway). */
    NETWORK,

    /** Not a JSON object, a blank tag or a non-positive asset size. */
    MALFORMED,

    /** No asset ends with `.apk`. */
    NO_APK,

    /** More than one asset ends with `.apk` - which one to take is unclear. */
    AMBIGUOUS_APK,

    /** The APK asset publishes no `sha256:<64 hex>` digest. */
    NO_DIGEST,

    /** The APK asset is not served over https. */
    INSECURE_URL
}

/**
 * Reads `GET apiBaseUrl + "/releases/latest"` of the GitHub API (epic
 * "Self-update from GitHub Releases", R1) and distills the answer into an
 * [AppRelease], or explains why there is nothing to offer.
 *
 * The call is unauthenticated: a single `Accept: application/vnd.github+json`
 * header and nothing else, no credential is ever sent - which is why the
 * 60-calls-per-hour rate limit is mapped onto [FeedResult.RateLimited]
 * instead of an error. Never throws; a cancellation of the calling coroutine
 * propagates (R7).
 *
 * The constructor is internal because its [http] type is: a public
 * constructor cannot expose an internal parameter type.
 */
class GitHubReleaseFeed internal constructor(
    private val http: UpdateHttp,
    private val apiBaseUrl: String = DEFAULT_API_BASE,
    private val clock: () -> Long = System::currentTimeMillis
) {

    suspend fun fetchLatest(): FeedResult {
        val reply = try {
            http.get(apiBaseUrl + LATEST_PATH, mapOf("Accept" to ACCEPT_HEADER))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return FeedResult.Failed(FeedFailure.NETWORK, detail(e))
        }
        return try {
            read(reply)
        } catch (e: Exception) {
            FeedResult.Failed(FeedFailure.MALFORMED, detail(e))
        }
    }

    /** Steps 3-7 of the contract: the status, the body as a JSON object, the draft/pre-release flags and the tag. */
    private fun read(reply: BufferedReply): FeedResult {
        if (reply.code == HTTP_FORBIDDEN || reply.code == HTTP_TOO_MANY_REQUESTS) return rateLimited(reply)
        if (reply.code !in HTTP_OK_RANGE) return FeedResult.Failed(FeedFailure.HTTP, "HTTP ${reply.code}")
        val body = reply.body?.trim().orEmpty()
        if (body.isEmpty()) return FeedResult.Failed(FeedFailure.MALFORMED, "empty body")
        val root = parseObject(body)
            ?: return FeedResult.Failed(FeedFailure.MALFORMED, "not a JSON object")
        if (root.optBoolean(KEY_DRAFT, false) || root.optBoolean(KEY_PRERELEASE, false)) {
            return FeedResult.NotOffered
        }
        val tag = textOf(root, KEY_TAG_NAME).trim()
        if (tag.isEmpty()) return FeedResult.Failed(FeedFailure.MALFORMED, "blank tag_name")
        val version = AppVersion.parse(tag) ?: return FeedResult.NotOffered
        return releaseOf(root, tag, version)
    }

    /** Steps 8-12 of the contract: the single APK asset, its https URL, digest and size - and the release around them. */
    private fun releaseOf(root: JSONObject, tag: String, version: AppVersion): FeedResult {
        // The published APK name is hand-made, so the asset is selected by
        // its extension and never by a fixed name.
        val assets = root.optJSONArray(KEY_ASSETS)
        val apks = (0 until (assets?.length() ?: 0))
            .mapNotNull { assets?.optJSONObject(it) }
            .filter { textOf(it, KEY_NAME).endsWith(APK_SUFFIX, ignoreCase = true) }
        val asset = when (apks.size) {
            0 -> return FeedResult.Failed(FeedFailure.NO_APK, "no asset ends with $APK_SUFFIX")
            1 -> apks[0]
            else -> return FeedResult.Failed(FeedFailure.AMBIGUOUS_APK, "${apks.size} assets end with $APK_SUFFIX")
        }

        val url = textOf(asset, KEY_DOWNLOAD_URL)
        if (!url.startsWith(HTTPS_PREFIX, ignoreCase = true)) {
            return FeedResult.Failed(FeedFailure.INSECURE_URL, "download URL is not https")
        }
        val digest = normalizedSha256(textOf(asset, KEY_DIGEST))
            ?: return FeedResult.Failed(FeedFailure.NO_DIGEST, "digest is not sha256:<64 hex>")
        val size = asset.optLong(KEY_SIZE, 0L)
        if (size <= 0) return FeedResult.Failed(FeedFailure.MALFORMED, "asset size is not positive")

        val name = textOf(root, KEY_NAME).trim()
        return FeedResult.Release(
            AppRelease(
                tag = tag,
                version = version,
                title = name.ifEmpty { tag },
                apkUrl = url,
                apkSizeBytes = size,
                sha256Hex = digest
            )
        )
    }

    /** The body as a JSON object; null for anything that is not one (an array, a string, invalid JSON). */
    private fun parseObject(body: String): JSONObject? = try {
        JSONObject(body)
    } catch (e: JSONException) {
        null
    }

    /**
     * A string member, blank when it is absent or JSON `null`. Android's
     * `optString` answers "null" for a JSON null where the JVM library
     * answers the default, and GitHub publishes `"name": null` for a
     * nameless release - so the null is checked explicitly on both.
     */
    private fun textOf(json: JSONObject, key: String): String =
        if (json.isNull(key)) "" else json.optString(key)

    /** `x-ratelimit-reset` is epoch seconds; missing or unparsable - one hour from now. */
    private fun rateLimited(reply: BufferedReply): FeedResult.RateLimited {
        val retryAtMs = reply.headers[HEADER_RATE_LIMIT_RESET]
            ?.trim()
            ?.toLongOrNull()
            ?.times(1000L)
        return FeedResult.RateLimited(retryAtMs ?: clock() + RATE_LIMIT_FALLBACK_MS)
    }

    /** `sha256:` + exactly 64 hexadecimal characters, lower-cased; anything else is null. */
    private fun normalizedSha256(digest: String): String? {
        val text = digest.lowercase()
        if (!text.startsWith(SHA256_PREFIX)) return null
        val hex = text.substring(SHA256_PREFIX.length)
        if (hex.length != SHA256_HEX_LENGTH || hex.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
        return hex
    }

    private fun detail(e: Exception): String = e.message ?: e.javaClass.simpleName

    companion object {
        const val DEFAULT_API_BASE = "https://api.github.com/repos/zamotkin/extrahealthgarmin"
        const val LATEST_PATH = "/releases/latest"

        private const val ACCEPT_HEADER = "application/vnd.github+json"
        private const val HEADER_RATE_LIMIT_RESET = "x-ratelimit-reset"
        private const val RATE_LIMIT_FALLBACK_MS = 60L * 60L * 1000L
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private val HTTP_OK_RANGE = 200..299
        private const val HTTPS_PREFIX = "https://"
        private const val APK_SUFFIX = ".apk"
        private const val SHA256_PREFIX = "sha256:"
        private const val SHA256_HEX_LENGTH = 64
        private const val KEY_TAG_NAME = "tag_name"
        private const val KEY_NAME = "name"
        private const val KEY_DRAFT = "draft"
        private const val KEY_PRERELEASE = "prerelease"
        private const val KEY_ASSETS = "assets"
        private const val KEY_SIZE = "size"
        private const val KEY_DIGEST = "digest"
        private const val KEY_DOWNLOAD_URL = "browser_download_url"
    }
}
