---
type: adr
title: ADR-13 Self-update from GitHub Releases
status: accepted
generated: 2027-01-02
tags: [update, package-installer, github, release]
---
## Context
Users installed the APK from GitHub Releases by hand — every release meant
finding the page, downloading and confirming an install. The owner asked for
the app to keep itself current («сделай автообновление приложения на основе
github», 2027-01-01) and chose the behaviour: automatic, after a one-time
permission («Само, после разрешения»). The app had no install-related
permission, provider or `PackageInstaller` use; the one-off notification
pattern was `SyncAlertNotifier`, and `SharedPreferences` was used in one
place only.

Research (2027-01-01). AOSP android-14.0.0_r2
`PackageInstallerSession.computeUserActionRequirement`: a session with
`USER_ACTION_NOT_REQUIRED` installs without user action when the installer
holds `UPDATE_PACKAGES_WITHOUT_USER_ACTION`, the installed app targets SDK
31+ (30 on Android 13), and the installer is the update owner, the installer
of record, **or is updating itself** — unless the user has not allowed the app
to install from this source; `SessionParams.setRequireUserAction`'s Javadoc
lists the same conditions and warns that owners must always handle
`STATUS_PENDING_USER_ACTION`; `setDontKillApp` is documented for split
additions in `MODE_INHERIT_EXISTING` sessions only, so a full self-update
kills the running app — hence the background-only rule. The GitHub REST API
(observed on this repository) answers
`GET /repos/zamotkin/extrahealthgarmin/releases/latest` without
authentication with `tag_name`, `name` and `assets[]` carrying `name`,
`size`, `browser_download_url` and `digest: "sha256:<hex>"`, under
`x-ratelimit-limit: 60` per hour; Gradle emits `app-release.apk` while the
published asset is hand-renamed `ExtraHealthGarmin-vX.Y.Z.apk`, so the asset
must be selected by extension. Google Play's Device and Network Abuse policy
forbids an app to update itself by any method other than Play's and requires
package installs to be user-initiated.

## Decision
- **One `PackageInstaller` session per update, requesting no user action**
  (`update/PackageInstallerUpdateInstaller` over the `UpdateInstaller` seam):
  a full-install session with `setRequireUserAction(USER_ACTION_NOT_REQUIRED)`
  from API 31, committed against a status `PendingIntent` that names the
  manifest receiver `update.UpdateStatusReceiver` explicitly (mutable from
  API 31 so the system can fill in the extras). One code path covers silent
  installs (Android 12+ once the install permission exists), confirmed
  installs (Android 8–11, or before the permission — `STATUS_PENDING_USER_ACTION`
  carries the confirmation intent, which the receiver starts) and failures
  (every `STATUS_FAILURE*` keeps its constant name as the reason; the session
  is abandoned and the file deleted; the release's tag is remembered as the
  store's `failedTag` and `pending` is cleared, so the automatic check —
  which would otherwise re-download and re-attempt the same APK every 12
  hours on every device holding the install permission — skips that tag
  silently until a newer release appears, while "Check for updates" and the
  tap on a stale notice still offer it and a successful install clears the
  memory; security review of 3.5.0). Every failure of the installer itself is
  `InstallRequest.Failed` with the exception's class name only.
- **Integrity before anything is installed.** `GitHubReleaseFeed` distils the
  `latest` release into an `AppRelease` only when its tag parses as a strict
  `vMAJOR.MINOR.PATCH` (`AppVersion.parse`; drafts, pre-releases and other
  tags → `NotOffered`, so they can never be offered), exactly one asset ends
  with `.apk`, its URL is https and it publishes a `sha256:<64 hex>` digest;
  `ApkDownloader` streams the asset to `cacheDir/app-update`, checks 2xx, the
  byte count against the published size and the SHA-256 against the published
  digest (`MessageDigest.isEqual`), and only then renames the temporary file
  into place — a missing digest, a mismatch or a transport failure deletes
  both files and reports a failed update without any install attempt. The
  platform's signature check stays the trust anchor of the install.
- **The owner's rule in the controller.** `AppUpdateController` is the state
  machine (`UpdateState`: Idle / Checking / Available / Downloading /
  NeedsPermission / Installing / Failed / UpToDate) behind one mutex. The
  automatic trigger (`checkAutomatically`, called only by `SyncWorker`) runs
  when the `autoUpdates` switch is on and `UpdateThrottle` says 12 hours have
  passed; a release it finds installs by itself **only when the user allowed
  the app to install packages and the app is in the background**
  (`UpdateEnvironment`), otherwise it is announced and waits. The tap path
  (`userTappedUpdate`) asks for the install permission once — a one-sentence
  dialog opens Android's "allow from this source" screen, and the launcher's
  return continues straight into the install — and "Check for updates" ignores
  the throttle but never installs without a tap. A committed session owns the
  state until the system reports on it; a status arriving during `commit()`
  is parked and drained after it; a status of a given-up session is ignored;
  a pending release not newer than the running version is dropped at start
  (a self-update kills the process before `Installed` can be processed).
- **Unauthenticated, throttled, gentle.** One `Accept: application/vnd.github+json`
  header, no credential and no identifier; 403/429 → `RateLimited` with the
  retry time from `x-ratelimit-reset` (one hour when absent); the transport
  is OkHttp with its default agent and no interceptor, `followSslRedirects(false)`
  so the download can never fall back to plain HTTP.
- **Interface.** `AppUpdates` is what the UI may call (state, the switch, two
  diagnostics values, the manual triggers); the automatic check is
  deliberately not on it. Settings → About gains the "App updates" block
  (`ui/updates/AppUpdateBlock`: switch on by default, hint, status line, one
  action); Home shows one line only while a release waits for the user
  (`AppUpdateLine`); the permission dialog is `AppUpdatePermissionDialog`,
  composed by `AppRoot` with its launcher registered for the whole app root.
  Diagnostics shows the last automatic check and the last error. The UI's taps
  run in `UpdateWiring.manualTriggerScope`, a process-wide scope, so a
  tap-started download survives the composable that started it. One
  notification per tag, only while automatic updates are on, never asking for
  `POST_NOTIFICATIONS` (`UpdateNotifier`, `UpdateNoticePolicy`).
- **Distribution switch (R8).** The Gradle property `ehg.selfUpdate` (default
  `true`) becomes `BuildConfig.GITHUB_SELF_UPDATE` — the code gate every entry
  point reads (`UpdateWiring.updates` answers null, the worker phase returns,
  the receiver drops the broadcast) — and, when off, `StripSelfUpdateManifestTask`
  removes `REQUEST_INSTALL_PACKAGES`, `UPDATE_PACKAGES_WITHOUT_USER_ACTION`
  and the receiver from the merged manifest, failing the build if any survives
  (a `tools:node` marker cannot carry the switch: the merger validates markers
  before substituting placeholders). **Every Google Play build passes
  `-Pehg.selfUpdate=false`** — documented in `knowledge/play-submission-guide.md`.
- **Never throws, never fails a sync pass (ADR-09).** `SyncWorker.checkForUpdate`
  is a best-effort phase in its own guard; every controller trigger returns a
  terminal state; a cancellation puts the state back to rest before it
  propagates. Logs carry version tags, HTTP codes, byte counts and constant or
  class names only — never a system exception's message, which may quote a
  path or a package.

## Rejected alternatives
- **`ACTION_VIEW` over a `FileProvider`** — hands the APK to the system
  installer like a file manager: always the full installer flow, cannot honour
  "install by itself". Do not revisit unless the owner withdraws automatic
  installation.
- **Check only, link to the release page** — the owner chose automatic
  installation over it on 2027-01-01.
- **A third-party updater library** — the logic is a few hundred lines behind
  two seams; a library would own a permission it should not.
- **An automatic check outside the 12-hour throttle** — GitHub allows 60
  unauthenticated requests per hour per IP; the throttle is what keeps the
  feed cheap for every user.
- **An install while the app is in the foreground** — a silent install kills
  the running app (`setDontKillApp` covers split additions only).
- **A GitHub token in the app** — a public feed needs none, and an embedded
  token would leak with every APK.
- **A `tools:node="remove"` marker for the Play build** — the manifest merger
  validates the marker before it substitutes placeholders, so the marker
  cannot be conditional; the merged-manifest transform is AGP's supported way.

## Evidence
- AOSP `services/core/java/com/android/server/pm/PackageInstallerSession.java`
  (android-14.0.0_r2, `computeUserActionRequirement`, 889–989) and the
  `SessionParams.setRequireUserAction` / `setDontKillApp` Javadoc (epic
  research, 2027-01-01).
- The GitHub REST API as observed on this repository on 2027-01-01: the
  `latest` release's `assets[]` with `digest: "sha256:<hex>"` equal to the
  recorded hash of the published 3.4.0 APK; `x-ratelimit-limit: 60`, resource
  `core`, with `x-ratelimit-reset`.
- Google Play policy: Device and Network Abuse (an app may not update itself
  by any method other than Play's; package installs must be user-initiated).
- The unit suite: `AppVersionTest` (tag parsing and comparison),
  `GitHubReleaseFeedTest` (feed parsing, asset selection by extension, the
  digest forms, draft/pre-release, rate limit against a MockWebServer feed),
  `ApkDownloaderTest` (digest match, mismatch, missing; size; clean-up),
  `UpdateThrottleTest` (the 12-hour rule, the clock moving backwards, the
  rate-limit not-before), `AppUpdateCheckerTest`, `AppUpdateControllerTest`
  (the state machine's transition on every installer outcome, the
  background-only rule, the tap path, parked statuses, cancellation),
  `UpdateStatusMapperTest`, `UpdateStatusReceiverTest` (`shouldHandle`),
  `UpdateNoticePolicyTest`, `OkHttpUpdateHttpTest`, `AppReleaseCodecTest`,
  `UpdateStatusUiTest`, and `SyncWorkerTest`'s reverse/update phase guards.
- Verified on 2027-01-01 for the debug variant: a build with
  `-Pehg.selfUpdate=false` compiles and its APK declares neither install
  permission; the release variant and the emulator end-to-end run are the
  release-candidate step's (`RELEASE-GATE: EMULATOR-E2E` in the 3.5.0 release
  notes).

## Consequences
- Sideloaded users stop downloading APKs by hand from 3.5.0 on — the first
  release that carries the updater is the one users still install by hand, and
  the owner's live check gates its publication.
- The updater's Android glue (the install session, the status receiver, the
  notification, the permission dialog) has no unit tests beyond its pure
  mappings; it is exercised on the emulator by the release-candidate step.
- Two new manifest permissions and one receiver exist only in the GitHub-Release
  build; every Play build must be made with `-Pehg.selfUpdate=false`, and
  `StripSelfUpdateManifestTask` fails the build if any element survives.
- Which Android 14+ builds grant the install permission smoothly for a
  session-installed sideload (restricted-settings rules) is observed on the
  emulator and the owner's phone, not assumed.
- A downloaded APK is deleted after a failed install (the epic's default);
  nothing is kept for diagnostics — only the release's tag is remembered, so
  the automatic check does not download it again until a newer release appears
  (the manual paths still offer it).
