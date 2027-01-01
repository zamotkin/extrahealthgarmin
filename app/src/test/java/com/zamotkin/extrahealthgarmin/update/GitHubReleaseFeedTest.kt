package com.zamotkin.extrahealthgarmin.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * [GitHubReleaseFeed.fetchLatest] against MockWebServer in the shape GitHub
 * answers for `releases/latest`: the request it makes (path, Accept, never
 * an Authorization), every failure reason of [FeedFailure], and the
 * rate-limit mapping.
 */
class GitHubReleaseFeedTest {

    private lateinit var server: MockWebServer
    private lateinit var feed: GitHubReleaseFeed

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        feed = feedOn(server)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun feedOn(target: MockWebServer) = GitHubReleaseFeed(
        http = OkHttpUpdateHttp(),
        apiBaseUrl = target.url("/").toString().trimEnd('/'),
        clock = { UpdateTestSupport.NOW_MS }
    )

    private fun json(body: String) = MockResponse().setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(body)

    private fun enqueue(body: JSONObject) = server.enqueue(json(body.toString()))

    private fun failureOf(result: FeedResult): FeedResult.Failed {
        assertTrue("expected Failed, got $result", result is FeedResult.Failed)
        return result as FeedResult.Failed
    }

    private fun releaseOf(result: FeedResult): AppRelease {
        assertTrue("expected Release, got $result", result is FeedResult.Release)
        return (result as FeedResult.Release).release
    }

    // ------------------------------------------------------------------ //
    //  Spec scenarios (names match the task's TDD list 1:1)              //
    // ------------------------------------------------------------------ //

    @Test
    fun `latest_release_parses_tag_title_and_apk_asset`() = runBlocking {
        enqueue(
            UpdateTestSupport.releaseBody(
                tag = "v3.4.0",
                name = "v3.4.0 — Read Right After Each Measurement",
                assets = JSONArray().put(UpdateTestSupport.apkAsset(name = "ExtraHealthGarmin-v3.4.0.apk"))
            )
        )

        val release = releaseOf(feed.fetchLatest())

        assertEquals("v3.4.0", release.tag)
        assertEquals(AppVersion(3, 4, 0), release.version)
        assertEquals("v3.4.0 — Read Right After Each Measurement", release.title)
        assertEquals(UpdateTestSupport.APK_URL, release.apkUrl)
        assertEquals(UpdateTestSupport.APK_BYTES.size.toLong(), release.apkSizeBytes)
        assertEquals(UpdateTestSupport.APK_DIGEST_HEX, release.sha256Hex)
    }

    @Test
    fun `request_hits_the_latest_path_with_github_json_and_no_authorization`() = runBlocking {
        enqueue(UpdateTestSupport.releaseBody())

        feed.fetchLatest()

        assertEquals(1, server.requestCount)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/releases/latest", request.path)
        assertEquals("application/vnd.github+json", request.getHeader("Accept"))
        assertNull("the check is unauthenticated - no credential may ever be sent", request.getHeader("Authorization"))
        assertNull(request.getHeader("Cookie"))
    }

    @Test
    fun `uppercase_apk_asset_and_digest_are_accepted`() = runBlocking {
        enqueue(
            UpdateTestSupport.releaseBody(
                assets = JSONArray().put(
                    UpdateTestSupport.apkAsset(
                        name = "EXTRAHEALTHGARMIN-V3.5.0.APK",
                        digest = "sha256:" + UpdateTestSupport.APK_DIGEST_HEX.uppercase()
                    )
                )
            )
        )

        val release = releaseOf(feed.fetchLatest())

        assertEquals(UpdateTestSupport.APK_URL, release.apkUrl)
        assertEquals("the digest is normalized to lower case", UpdateTestSupport.APK_DIGEST_HEX, release.sha256Hex)
    }

    @Test
    fun `two_apk_assets_fail_as_ambiguous`() = runBlocking {
        enqueue(
            UpdateTestSupport.releaseBody(
                assets = JSONArray()
                    .put(UpdateTestSupport.apkAsset(name = "app.apk"))
                    .put(UpdateTestSupport.apkAsset(name = "APP.APK"))
            )
        )

        val failed = failureOf(feed.fetchLatest())

        assertEquals(FeedFailure.AMBIGUOUS_APK, failed.reason)
        assertFalse(failed.detail.isBlank())
    }

    @Test
    fun `no_apk_asset_fails`() = runBlocking {
        enqueue(
            UpdateTestSupport.releaseBody(
                assets = JSONArray().put(UpdateTestSupport.apkAsset(name = "ExtraHealthGarmin-v3.5.0.zip"))
            )
        )

        assertEquals(FeedFailure.NO_APK, failureOf(feed.fetchLatest()).reason)
    }

    @Test
    fun `missing_digest_fails`() = runBlocking {
        enqueue(UpdateTestSupport.releaseBody(assets = JSONArray().put(UpdateTestSupport.apkAsset(digest = null))))

        assertEquals(FeedFailure.NO_DIGEST, failureOf(feed.fetchLatest()).reason)
    }

    @Test
    fun `non_sha256_digest_fails`() = runBlocking {
        enqueue(
            UpdateTestSupport.releaseBody(
                assets = JSONArray().put(UpdateTestSupport.apkAsset(digest = "sha512:" + UpdateTestSupport.APK_DIGEST_HEX))
            )
        )

        assertEquals(FeedFailure.NO_DIGEST, failureOf(feed.fetchLatest()).reason)
    }

    @Test
    fun `http_download_url_fails_as_insecure`() = runBlocking {
        enqueue(
            UpdateTestSupport.releaseBody(
                assets = JSONArray().put(UpdateTestSupport.apkAsset(url = "http://github.com/zamotkin/app.apk"))
            )
        )

        assertEquals(FeedFailure.INSECURE_URL, failureOf(feed.fetchLatest()).reason)
    }

    @Test
    fun `forbidden_with_reset_header_is_rate_limited_at_that_time`() = runBlocking {
        val resetEpochSeconds = 1_700_000_000L
        server.enqueue(
            MockResponse().setResponseCode(403)
                .setHeader("x-ratelimit-reset", resetEpochSeconds.toString())
                .setBody("""{"message":"API rate limit exceeded"}""")
        )

        val result = feed.fetchLatest()

        assertEquals(FeedResult.RateLimited(resetEpochSeconds * 1000L), result)
    }

    @Test
    fun `rate_limited_without_reset_header_waits_one_hour`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429).setBody("too many requests"))

        val result = feed.fetchLatest()

        assertEquals(FeedResult.RateLimited(UpdateTestSupport.NOW_MS + 60L * 60L * 1000L), result)
    }

    @Test
    fun `server_error_fails_as_http`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500).setBody("boom"))

        val failed = failureOf(feed.fetchLatest())

        assertEquals(FeedFailure.HTTP, failed.reason)
        assertEquals("HTTP 500", failed.detail)
    }

    @Test
    fun `array_body_fails_as_malformed`() = runBlocking {
        server.enqueue(json("[]"))

        assertEquals(FeedFailure.MALFORMED, failureOf(feed.fetchLatest()).reason)
    }

    @Test
    fun `blank_tag_fails_as_malformed`() = runBlocking {
        enqueue(UpdateTestSupport.releaseBody(tag = ""))
        assertEquals(FeedFailure.MALFORMED, failureOf(feed.fetchLatest()).reason)

        val withoutTag = UpdateTestSupport.releaseBody()
        withoutTag.remove("tag_name")
        enqueue(withoutTag)
        assertEquals(FeedFailure.MALFORMED, failureOf(feed.fetchLatest()).reason)
    }

    @Test
    fun `unparseable_tag_is_not_offered`() = runBlocking {
        enqueue(UpdateTestSupport.releaseBody(tag = "release-3.5.0"))

        assertEquals(FeedResult.NotOffered, feed.fetchLatest())
    }

    @Test
    fun `draft_and_prerelease_are_not_offered`() = runBlocking {
        enqueue(UpdateTestSupport.releaseBody(draft = true))
        assertEquals(FeedResult.NotOffered, feed.fetchLatest())

        enqueue(UpdateTestSupport.releaseBody(prerelease = true))
        assertEquals(FeedResult.NotOffered, feed.fetchLatest())
    }

    @Test
    fun `blank_release_name_falls_back_to_tag`() = runBlocking {
        enqueue(UpdateTestSupport.releaseBody(name = "   "))
        assertEquals("v3.5.0", releaseOf(feed.fetchLatest()).title)

        enqueue(UpdateTestSupport.releaseBody(name = null))
        assertEquals("v3.5.0", releaseOf(feed.fetchLatest()).title)
    }

    @Test
    fun `connection_refused_fails_as_network`() = runBlocking {
        val deadFeed = feedOn(server)
        server.shutdown()

        val failed = failureOf(deadFeed.fetchLatest())

        assertEquals(FeedFailure.NETWORK, failed.reason)
        assertFalse(failed.detail.isBlank())
    }

    // ------------------------------------------------------------------ //
    //  More feed shapes                                                   //
    // ------------------------------------------------------------------ //

    @Test
    fun `string_body_fails_as_malformed`() = runBlocking {
        server.enqueue(json("\"text\""))

        assertEquals(FeedFailure.MALFORMED, failureOf(feed.fetchLatest()).reason)
    }

    @Test
    fun `html_and_empty_bodies_fail_as_malformed`() = runBlocking {
        server.enqueue(json("<html><body>Not found</body></html>"))
        assertEquals(FeedFailure.MALFORMED, failureOf(feed.fetchLatest()).reason)

        server.enqueue(json(""))
        assertEquals(FeedFailure.MALFORMED, failureOf(feed.fetchLatest()).reason)

        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Length", "0"))
        assertEquals(FeedFailure.MALFORMED, failureOf(feed.fetchLatest()).reason)
    }

    @Test
    fun `apk_sidecar_and_zip_assets_are_not_the_apk`() = runBlocking {
        enqueue(
            UpdateTestSupport.releaseBody(
                assets = JSONArray()
                    .put(UpdateTestSupport.apkAsset(name = "ExtraHealthGarmin-v3.5.0.apk.sha256"))
                    .put(UpdateTestSupport.apkAsset(name = "ExtraHealthGarmin-v3.5.0.zip"))
                    .put(UpdateTestSupport.apkAsset(name = "release-notes.apk.txt"))
            )
        )

        assertEquals(FeedFailure.NO_APK, failureOf(feed.fetchLatest()).reason)
    }

    @Test
    fun `the_apk_is_picked_out_among_other_assets`() = runBlocking {
        enqueue(
            UpdateTestSupport.releaseBody(
                assets = JSONArray()
                    .put(UpdateTestSupport.apkAsset(name = "ExtraHealthGarmin-v3.5.0.apk.sha256"))
                    .put(UpdateTestSupport.apkAsset(name = "ExtraHealthGarmin-v3.5.0.zip"))
                    .put(UpdateTestSupport.apkAsset(name = "app.apk"))
            )
        )

        assertEquals(UpdateTestSupport.APK_URL, releaseOf(feed.fetchLatest()).apkUrl)
    }

    @Test
    fun `missing_assets_fail_as_no_apk`() = runBlocking {
        val body = UpdateTestSupport.releaseBody()
        body.remove("assets")
        enqueue(body)
        assertEquals(FeedFailure.NO_APK, failureOf(feed.fetchLatest()).reason)

        enqueue(UpdateTestSupport.releaseBody(assets = JSONArray()))
        assertEquals(FeedFailure.NO_APK, failureOf(feed.fetchLatest()).reason)
    }

    @Test
    fun `numeric_size_as_string_is_read`() = runBlocking {
        enqueue(UpdateTestSupport.releaseBody(assets = JSONArray().put(UpdateTestSupport.apkAsset(size = "4280053"))))

        assertEquals(4_280_053L, releaseOf(feed.fetchLatest()).apkSizeBytes)
    }

    @Test
    fun `non_positive_size_is_malformed`() = runBlocking {
        enqueue(UpdateTestSupport.releaseBody(assets = JSONArray().put(UpdateTestSupport.apkAsset(size = 0))))
        assertEquals(FeedFailure.MALFORMED, failureOf(feed.fetchLatest()).reason)

        enqueue(UpdateTestSupport.releaseBody(assets = JSONArray().put(UpdateTestSupport.apkAsset(size = -5))))
        assertEquals(FeedFailure.MALFORMED, failureOf(feed.fetchLatest()).reason)

        val withoutSize = UpdateTestSupport.releaseBody(assets = JSONArray().put(UpdateTestSupport.apkAsset()))
        withoutSize.getJSONArray("assets").getJSONObject(0).remove("size")
        enqueue(withoutSize)
        assertEquals(FeedFailure.MALFORMED, failureOf(feed.fetchLatest()).reason)
    }

    @Test
    fun `short_or_non_hex_digest_fails`() = runBlocking {
        enqueue(UpdateTestSupport.releaseBody(assets = JSONArray().put(UpdateTestSupport.apkAsset(digest = "sha256:" + "a".repeat(63)))))
        assertEquals(FeedFailure.NO_DIGEST, failureOf(feed.fetchLatest()).reason)

        enqueue(UpdateTestSupport.releaseBody(assets = JSONArray().put(UpdateTestSupport.apkAsset(digest = "sha256:" + "g".repeat(64)))))
        assertEquals(FeedFailure.NO_DIGEST, failureOf(feed.fetchLatest()).reason)

        enqueue(UpdateTestSupport.releaseBody(assets = JSONArray().put(UpdateTestSupport.apkAsset(digest = UpdateTestSupport.APK_DIGEST_HEX))))
        assertEquals(FeedFailure.NO_DIGEST, failureOf(feed.fetchLatest()).reason)
    }

    @Test
    fun `https_scheme_in_upper_case_is_accepted`() = runBlocking {
        enqueue(UpdateTestSupport.releaseBody(assets = JSONArray().put(UpdateTestSupport.apkAsset(url = "HTTPS://GitHub.com/z/app.apk"))))

        assertEquals("HTTPS://GitHub.com/z/app.apk", releaseOf(feed.fetchLatest()).apkUrl)
    }

    @Test
    fun `missing_download_url_fails_as_insecure`() = runBlocking {
        val asset = UpdateTestSupport.apkAsset()
        asset.remove("browser_download_url")
        enqueue(UpdateTestSupport.releaseBody(assets = JSONArray().put(asset)))

        assertEquals(FeedFailure.INSECURE_URL, failureOf(feed.fetchLatest()).reason)
    }

    @Test
    fun `json_null_string_members_read_as_blank`() = runBlocking {
        // GitHub publishes "name": null for a nameless release; every other
        // string member is read the same way.
        val nullTag = UpdateTestSupport.releaseBody()
        nullTag.put("tag_name", JSONObject.NULL)
        enqueue(nullTag)
        assertEquals(FeedFailure.MALFORMED, failureOf(feed.fetchLatest()).reason)

        enqueue(UpdateTestSupport.releaseBody(assets = JSONArray().put(UpdateTestSupport.apkAsset(digest = JSONObject.NULL))))
        assertEquals(FeedFailure.NO_DIGEST, failureOf(feed.fetchLatest()).reason)

        enqueue(UpdateTestSupport.releaseBody(assets = JSONArray().put(UpdateTestSupport.apkAsset(url = JSONObject.NULL))))
        assertEquals(FeedFailure.INSECURE_URL, failureOf(feed.fetchLatest()).reason)
    }

    @Test
    fun `forbidden_with_unparseable_reset_header_waits_one_hour`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(403).setHeader("x-ratelimit-reset", "soon").setBody("{}"))

        val result = feed.fetchLatest()

        assertEquals(FeedResult.RateLimited(UpdateTestSupport.NOW_MS + 60L * 60L * 1000L), result)
    }

    @Test
    fun `not_found_fails_as_http`() = runBlocking {
        // A repository without any release yet.
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"message":"Not Found"}"""))

        val failed = failureOf(feed.fetchLatest())

        assertEquals(FeedFailure.HTTP, failed.reason)
        assertEquals("HTTP 404", failed.detail)
    }

    // ------------------------------------------------------------------ //
    //  Never throws (R7)                                                 //
    // ------------------------------------------------------------------ //

    @Test
    fun `a_transport_failing_with_a_runtime_exception_is_a_network_failure`() = runBlocking {
        val feed = feedOn(
            FakeUpdateHttp(failure = IllegalArgumentException("unable to parse url"))
        )

        val failed = failureOf(feed.fetchLatest())

        assertEquals(FeedFailure.NETWORK, failed.reason)
        assertEquals("unable to parse url", failed.detail)
    }

    @Test
    fun `cancellation_is_rethrown_not_swallowed`() = runBlocking {
        val feed = feedOn(FakeUpdateHttp(failure = CancellationException("cancelled")))

        try {
            feed.fetchLatest()
            fail("expected CancellationException")
        } catch (e: CancellationException) {
            assertEquals("cancelled", e.message)
        }
    }

    /** The feed over an arbitrary transport; the MockWebServer-based one keeps the clock fixed too. */
    private fun feedOn(http: UpdateHttp) = GitHubReleaseFeed(
        http = http,
        clock = { UpdateTestSupport.NOW_MS }
    )
}
