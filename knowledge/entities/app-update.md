---
type: entity
title: App update — the self-update from GitHub Releases
status: current
generated: 2027-01-02
tags: [update, package-installer, github, release]
---
**Responsibility.** Keeps the GitHub-Release APK current by itself (ADR-13):
checks the project's latest release, verifies the APK against the digest
GitHub publishes, installs it through a `PackageInstaller` session — by itself
only with the install permission and only from the background, otherwise after
one tap that asks for that permission once — and never throws or fails a sync
pass. Not part of a Google Play build (`-Pehg.selfUpdate=false`). Files:
`update/*.kt`, `ui/updates/AppUpdateUi.kt`, `ui/common/UpdateStatusUi.kt`, the
manifest receiver `.update.UpdateStatusReceiver`, `StripSelfUpdateManifestTask`
in `app/build.gradle`.

**Key API.**
- `AppVersion.parse(tag)` — `MAJOR.MINOR.PATCH` with one optional leading `v`;
  `Comparable` numerically component by component; anything else is null.
- `AppRelease(tag, version, title, apkUrl, apkSizeBytes, sha256Hex)` — the
  distilled release; `AppReleaseCodec` its JSON form for the store.
- `GitHubReleaseFeed.fetchLatest(): FeedResult` — `Release`, `NotOffered`
  (draft, pre-release, unparseable tag), `RateLimited(retryAtEpochMs)` (403/429,
  from `x-ratelimit-reset`, else +1 h), `Failed(FeedFailure, detail)` with
  `FeedFailure` = HTTP, NETWORK, MALFORMED, NO_APK, AMBIGUOUS_APK, NO_DIGEST,
  INSECURE_URL. `DEFAULT_API_BASE = "https://api.github.com/repos/zamotkin/extrahealthgarmin"`,
  `LATEST_PATH = "/releases/latest"`; the request carries only
  `Accept: application/vnd.github+json`.
- `ApkDownloader.download(release, target): DownloadResult` — `Verified(file, bytes)`
  or `Failed(DownloadFailure, detail)` (HTTP, NETWORK, SIZE_MISMATCH,
  DIGEST_MISMATCH); checks status, byte count, SHA-256 in that order; a target
  already verified is reused without a request.
- `UpdateInstaller.install(apk): InstallRequest` (`Submitted`/`Failed`),
  `abandon()`, `committedSessionId()`; `InstallOutcome` = `Installed`,
  `AwaitingUserConfirmation`, `Failed(reason)`; `UpdateStatusMapper.outcomeOf(status)`
  maps every `PackageInstaller.STATUS_*`.
- `UpdateThrottle.INTERVAL_MS` (12 h) and `isDue(lastCheckEpochMs, nowEpochMs, notBeforeEpochMs)`.
- `AppUpdateController` — `checkAutomatically()` (the worker's trigger),
  `onInstallResult(outcome, sessionId)`, and everything on `AppUpdates`:
  `state: StateFlow<UpdateState>`, `autoUpdates`, `lastCheckEpochMs`, `lastError`,
  `checkNow()`, `userTappedUpdate()`, `onPermissionScreenClosed()`,
  `permissionDeclined()`, `setAutoUpdates(enabled)`; plus the read-only
  `failedTag` (the store's, for diagnostics).
- `UpdateState` — `Idle`, `Checking`, `Available(release)`, `Downloading`,
  `NeedsPermission(release)`, `Installing`, `Failed(reason)`, `UpToDate`.
- `UpdateEnvironment.canInstallPackages()` / `isAppInForeground()`
  (`AndroidUpdateEnvironment`: both answer the safe way when the system does
  not cooperate — no permission means not allowed, an unreadable process state
  counts as foreground).
- `AppUpdateStore` — `autoUpdates`, `lastCheckEpochMs`, `notBeforeEpochMs`,
  `pending`, `lastError`, `failedTag` (the tag of a release whose install the
  system refused for good; null clears); `SharedPreferencesUpdateStore` over
  the `"app-update"` preferences file.
- `UpdateWiring` — `isEnabled()` (= `BuildConfig.GITHUB_SELF_UPDATE`),
  `updates(context): AppUpdates?` (null in an off build), `controller(context)`
  and `installer(context)` (one per process), `manualTriggerScope`,
  `updatesDir(context)` (`cacheDir/app-update`), `installPermissionIntent(context)`.
- `UpdateNoticePolicy.shouldNotify(state, autoUpdates, lastNotifiedTag)` and
  `UpdateNotifier.announce(release)` — channel `"updates"`, notification id
  101, the `"app-update"` preferences' `announcedTag`; never requests
  `POST_NOTIFICATIONS`.

**Seams.** `UpdateHttp` (`OkHttpUpdateHttp`: no agent of its own, no
interceptor, `followSslRedirects(false)`, connect 20 s / read 60 s),
`UpdateInstaller`, `UpdateEnvironment`, `AppUpdateStore`, the injected `clock`
and `ioDispatcher`, the `onAnnounced` hook, `currentVersionName`
(`BuildConfig.VERSION_NAME` in production). `UpdateWiring` is the single
wiring point: the controller's mutex and the installer's open session are
instance state, so the UI, the worker and the receiver must share the pair.

**Flow.** `SyncWorker.checkForUpdate` → `checkAutomatically` (off build: returns
before the controller; switch off or throttle not due: nothing; `RateLimited`:
the retry time is stored and the notice stays; `UpToDate`: pending and files
cleared; `Available` whose tag is the remembered `failedTag`: skipped silently —
pending and files cleared, nothing announced, nothing downloaded (security
review of 3.5.0: the system refused that install for good); `Available`:
failedTag cleared, pending = release, then `automaticInstallRule` — installs
when permitted and in the background, else publishes `Available` and announces).
A terminal `InstallOutcome.Failed` records `failedTag = pending.tag`, clears
`pending`, keeps the reason as `lastError` and abandons the session; `Installed`
clears `failedTag`, `pending` and `lastError` alike. The manual paths are not
blocked: "Check for updates" still offers the refused tag, and a tap that finds
no pending release (the notice went stale) checks the feed and goes straight on.
The UI: `AppUpdateBlock` (Settings → About) and `AppUpdateLine` (Home) render
`updateStatusUi(state, autoUpdates)`; the one action goes to
`UpdateWiring.manualTriggerScope.runUpdateAction` → `checkNow` or
`userTappedUpdate`; `AppUpdatePermissionDialog` shows in `NeedsPermission`,
its "Open settings" launches `installPermissionIntent`, the launcher's result
calls `onPermissionScreenClosed`. `UpdateStatusReceiver` (explicit
`PendingIntent`, action `com.zamotkin.extrahealthgarmin.update.STATUS`)
starts the confirmation intent on `STATUS_PENDING_USER_ACTION` and hands the
outcome to `onInstallResult`.

**Distribution switch.** `ehg.selfUpdate` (default `true`): the code gate
`BuildConfig.GITHUB_SELF_UPDATE` and, when off, `StripSelfUpdateManifestTask`
removes `REQUEST_INSTALL_PACKAGES`, `UPDATE_PACKAGES_WITHOUT_USER_ACTION` and
the `update.*` receiver from the merged manifest and fails the build if any
survives. Every Google Play build passes `-Pehg.selfUpdate=false`
(`knowledge/play-submission-guide.md` §5).

**Tests.** `AppVersionTest`, `GitHubReleaseFeedTest`, `ApkDownloaderTest`,
`AppUpdateCheckerTest`, `AppUpdateControllerTest`, `UpdateThrottleTest`,
`UpdateStatusMapperTest`, `UpdateStatusReceiverTest`, `UpdateNoticePolicyTest`,
`OkHttpUpdateHttpTest`, `AppReleaseCodecTest`, `UpdateStatusUiTest`, and
`SyncWorkerTest`'s update-phase guard. The Android glue (the install session,
the notification, the permission dialog, the activity-result path) has no unit
tests and is verified on the emulator.
