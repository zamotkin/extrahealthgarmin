package com.zamotkin.extrahealthgarmin.update

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * [AppUpdateChecker.check] over a fake transport: the version decision (R2 -
 * only strictly newer is offered), and each [FeedResult] variant passed
 * through onto [CheckResult].
 */
class AppUpdateCheckerTest {

    private fun feed(http: UpdateHttp) = GitHubReleaseFeed(http)

    private fun feedReply(body: String) = BufferedReply(200, emptyMap(), body)

    private fun checker(http: UpdateHttp, currentVersionName: String) =
        AppUpdateChecker(feed(http), currentVersionName = { currentVersionName })

    // ------------------------------------------------------------------ //
    //  Spec scenarios (names match the task's TDD list 1:1)              //
    // ------------------------------------------------------------------ //

    @Test
    fun `newer_release_is_available`() = runBlocking {
        val http = FakeUpdateHttp(reply = feedReply(UpdateTestSupport.releaseBody(tag = "v3.5.0").toString()))

        val result = checker(http, currentVersionName = "3.4.0").check()

        assertTrue("expected Available, got $result", result is CheckResult.Available)
        val release = (result as CheckResult.Available).release
        assertEquals("v3.5.0", release.tag)
        assertEquals(AppVersion(3, 5, 0), release.version)
        assertEquals(UpdateTestSupport.APK_URL, release.apkUrl)
        assertEquals(UpdateTestSupport.APK_DIGEST_HEX, release.sha256Hex)
        assertEquals(
            "the check hits GitHub's public latest-release feed with a single GET",
            listOf(GitHubReleaseFeed.DEFAULT_API_BASE + GitHubReleaseFeed.LATEST_PATH),
            http.getUrls
        )
    }

    @Test
    fun `same_version_is_up_to_date`() = runBlocking {
        val http = FakeUpdateHttp(reply = feedReply(UpdateTestSupport.releaseBody(tag = "v3.4.0").toString()))

        assertEquals(CheckResult.UpToDate, checker(http, currentVersionName = "3.4.0").check())
    }

    @Test
    fun `older_tag_is_up_to_date`() = runBlocking {
        val http = FakeUpdateHttp(reply = feedReply(UpdateTestSupport.releaseBody(tag = "v3.4.9").toString()))

        assertEquals(CheckResult.UpToDate, checker(http, currentVersionName = "3.5.0").check())
    }

    @Test
    fun `unparseable_current_version_fails_without_offering`() = runBlocking {
        val http = FakeUpdateHttp(reply = feedReply(UpdateTestSupport.releaseBody(tag = "v99.0.0").toString()))

        val result = checker(http, currentVersionName = "3.5").check()

        assertEquals(CheckResult.Failed("current version unparseable"), result)
        assertTrue("nothing is ever offered to such a build - not even a feed read", http.getUrls.isEmpty())
    }

    @Test
    fun `rate_limit_passes_through`() = runBlocking {
        val http = FakeUpdateHttp(
            reply = BufferedReply(403, mapOf("x-ratelimit-reset" to "1700000000"), "{}")
        )

        val result = checker(http, currentVersionName = "3.4.0").check()

        assertEquals(CheckResult.RateLimited(1_700_000_000_000L), result)
    }

    @Test
    fun `feed_failure_passes_through_with_its_reason`() = runBlocking {
        val http = FakeUpdateHttp(failure = IOException("connection refused"))

        val result = checker(http, currentVersionName = "3.4.0").check()

        assertEquals(CheckResult.Failed("NETWORK: connection refused"), result)
    }

    // ------------------------------------------------------------------ //
    //  More pass-through cases                                            //
    // ------------------------------------------------------------------ //

    @Test
    fun `http_failure_passes_through_with_its_reason`() = runBlocking {
        val http = FakeUpdateHttp(reply = BufferedReply(500, emptyMap(), "boom"))

        assertEquals(CheckResult.Failed("HTTP: HTTP 500"), checker(http, currentVersionName = "3.4.0").check())
    }

    @Test
    fun `nothing_offered_by_the_feed_is_up_to_date`() = runBlocking {
        val http = FakeUpdateHttp(reply = feedReply(UpdateTestSupport.releaseBody(prerelease = true).toString()))

        assertEquals(CheckResult.UpToDate, checker(http, currentVersionName = "3.4.0").check())
    }

    @Test
    fun `a_tag_with_prefix_is_compared_numerically_with_the_version_name`() = runBlocking {
        val http = FakeUpdateHttp(reply = feedReply(UpdateTestSupport.releaseBody(tag = "v3.10.0").toString()))

        assertTrue(checker(http, currentVersionName = "3.9.0").check() is CheckResult.Available)
    }
}
