package com.zamotkin.extrahealthgarmin.update

/**
 * Outcome of one [AppUpdateChecker.check].
 *
 *  - [UpToDate] - nothing to offer: the latest release is not a release
 *    version, or is equal to / older than the running one.
 *  - [Available] - a release strictly newer than the running one.
 *  - [RateLimited] - GitHub refused the feed for now; [retryAtEpochMs] is
 *    when to ask again.
 *  - [Failed] - the check could not be made; [reason] names the cause.
 */
sealed class CheckResult {
    object UpToDate : CheckResult()
    data class Available(val release: AppRelease) : CheckResult()
    data class RateLimited(val retryAtEpochMs: Long) : CheckResult()
    data class Failed(val reason: String) : CheckResult()
}

/**
 * The update decision (epic "Self-update from GitHub Releases", R2): reads
 * the latest release through [GitHubReleaseFeed] and offers it only when its
 * tag is strictly newer than the running version. [currentVersionName]
 * supplies `BuildConfig.VERSION_NAME` in production; a build whose version
 * does not parse is never offered anything. Never throws; a cancellation of
 * the calling coroutine propagates (R7).
 */
class AppUpdateChecker(
    private val feed: GitHubReleaseFeed,
    private val currentVersionName: () -> String   // BuildConfig.VERSION_NAME in production
) {

    suspend fun check(): CheckResult {
        val current = AppVersion.parse(currentVersionName())
            ?: return CheckResult.Failed(CURRENT_VERSION_UNPARSEABLE)
        return when (val latest = feed.fetchLatest()) {
            is FeedResult.Release ->
                if (latest.release.version > current) CheckResult.Available(latest.release)
                else CheckResult.UpToDate
            FeedResult.NotOffered -> CheckResult.UpToDate
            is FeedResult.RateLimited -> CheckResult.RateLimited(latest.retryAtEpochMs)
            is FeedResult.Failed -> CheckResult.Failed("${latest.reason}: ${latest.detail}")
        }
    }

    private companion object {
        private const val CURRENT_VERSION_UNPARSEABLE = "current version unparseable"
    }
}
