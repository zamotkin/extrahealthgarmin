package com.zamotkin.extrahealthgarmin.update

/**
 * The one release the update flow works with, distilled from GitHub's
 * `releases/latest` answer by [GitHubReleaseFeed]: the release the app may
 * update to and the single APK asset it ships.
 *
 * Invariants the feed guarantees (see [GitHubReleaseFeed.fetchLatest]):
 * [tag] parses into [version]; [apkSizeBytes] is positive; [sha256Hex] is
 * exactly 64 lower-case hexadecimal characters - the `sha256:` digest the
 * GitHub API publishes for the asset, which [ApkDownloader] requires the
 * downloaded bytes to match before anything is installed.
 */
data class AppRelease(
    val tag: String,              // "v3.5.0"
    val version: AppVersion,
    val title: String,            // the release name, or the tag when the name is blank
    val apkUrl: String,           // https download URL of the APK asset
    val apkSizeBytes: Long,       // > 0
    val sha256Hex: String         // 64 lowercase hexadecimal characters
)
