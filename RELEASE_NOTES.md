# Extra Health Garmin — Release Notes

## Version 3.5.1 — The Reverse Export No Longer Waits for the Weigh-In Permissions

### Overview

One fix. Since 3.5.0 every phase of the app's sync passes — the weigh-in
upload, the blood-pressure and hydration syncs, the recovery-metrics export
from Garmin Connect and the check for app updates — sat behind the app's
seven weigh-in read permissions, so a user who installed the app for the
export alone and granted only the export's write permissions never got an
export: not by "Sync now", not by the export's own backfill, and not in the
background, where a pass refused by Health Connect for the missing read was
dropped whole — before its update check too. 3.5.1 lifts that: the export
and the other phases now run without the weigh-in read permissions, the
"Sync now" button is enabled while the export is on, and a background pass
refused for the missing read keeps going instead of stopping. The unit
suite grew to 1363 tests and stays green. Checked on an Android 15 emulator
as a fresh install that grants only the export's write permission: "Sync
now" is enabled once a metric is switched on and runs the export, "Backfill
from Garmin" starts from Settings, and the background pass logs the refused
weigh-in read and still runs its export; with the weigh-in permissions
granted, the passes run in the same order as before.

### What changed

- **The export and the other sync phases no longer need the weigh-in read
  permissions.** "Sync now" is enabled while the export is switched on even
  without them, the export's own backfill works, and the background passes
  run their blood-pressure, hydration and export phases — each of these
  passes skips only the weigh-in pass itself, so nothing is asked for that
  the pass does not need. (The automatic pass on screen resume still waits
  for the weigh-in permissions; the background pass on every app open
  covers that case.) With the weigh-in permissions granted nothing changes,
  and while Health Connect itself is unavailable nothing runs, as before.
  Home's status line "Health Connect needs permissions" stays as the
  explanation for the skipped weigh-in pass
- **A refused background pass no longer stops before the update check.**
  When Health Connect refuses the weigh-in read of a background pass —
  permissions revoked mid-run or background reads unsupported — the pass is
  no longer dropped whole: the refusal is logged and reported exactly as
  before, and the blood-pressure, hydration, BLE, export and update-check
  phases still run afterwards; the pass still ends without asking
  WorkManager to retry. Any other failure of the weigh-in pass keeps the
  old behaviour: retry and a failed-pass alert
- 3.5.0's release notes describe both defects as known limitations found
  after publication; this version fixes them

### Upgrade notes

Installs directly over 3.4.0 and 3.5.0 (same application id, same signing
key); no data migrations, no new permissions — the app asks for exactly
what it asked for in 3.5.0. Users who granted only the export's write
permissions get the export with this update without changing anything.

## Version 3.5.0 — Recovery Metrics Back Into Health Connect, In-App Updates

### Overview

Two new capabilities. The **reverse export** brings the nightly recovery and
physiology metrics Garmin Connect keeps to itself — heart-rate variability,
blood oxygen, respiration, VO2 max and skin temperature — into Health
Connect, so the apps that read Health Connect can see them; it is opt-in,
off until you turn a metric on, and writes without duplicates. The **in-app
updater** lets the APK published on GitHub Releases keep itself current: it
checks for a new release, verifies the APK against the digest GitHub
publishes and installs it by itself once you have allowed it to install
apps. The toolchain moved with seven dependency updates (Gradle 9.9.4,
AGP 9.5.3, KSP 2.3.16, Compose plugin 2.5.0, coroutines 1.11.0,
mockito-core 5.25.0); the unit suite grew from 886 to 1356 tests and
stays green.

### What changed

- **Recovery metrics from Garmin Connect into Health Connect (opt-in)**:
  Garmin Connect shares steps, pulse, sleep, weight and workouts with Health
  Connect by itself but keeps five metrics to itself. Under Settings →
  Health Connect, one switch per metric under a master switch turns on the
  export of the night's HRV (average RMSSD), blood oxygen and respiration
  (nightly sleep averages), VO2 max (the running and the cycling estimate)
  and skin temperature (the night's deviation from your baseline — no
  absolute value is invented). Nothing is read or written until you turn a
  metric on: the master switch only reveals the metric switches and asks for
  no permission, and turning a metric on asks for exactly its own Health
  Connect write permission. In this version the export runs inside the
  app's sync passes, and those start only when the app's weigh-in read
  permissions are granted (a known limitation, recorded below). The first
  pass backfills the last 30 days; every
  record carries an id built from the metric and the date (for VO2 max the
  sport too — running or cycling), so a repeated pass, an
  overlap re-read or a backfill never creates a second record. A value
  whose time is still ahead of the clock is written by a later pass,
  because Health Connect refuses records dated in the future. Each metric
  keeps its own anchor, so a failure of one never holds back another;
  range reads come in 28-day chunks, the sleep-derived metrics share one
  request per night with a one-second pause, and a rate-limit answer ends
  the pass without retrying. Records are attributed to your Garmin watch,
  and the app's own weigh-in, blood-pressure and hydration syncs never read
  back what the export (or Garmin Connect itself) wrote into Health
  Connect. Home shows one line about the export only while it is on;
  Settings → About → Diagnostics shows per metric how many records were
  written, the last success and the last error. Skin temperature needs
  Android 14 or newer and a watch that measures it; on older versions it
  shows as unavailable and nothing else is written in its place
- **In-app updates from GitHub Releases**: on every app open and in every
  background sync pass — at most one request per 12 hours across both — the
  app reads the project's latest release from `api.github.com`
  (unauthenticated: no credentials, nothing about you). A release is offered
  only when its tag is a strict `vMAJOR.MINOR.PATCH` newer than the running
  version; drafts and pre-releases can never be, because only the `latest`
  endpoint is read. The release's single `.apk` asset is downloaded from
  `github.com` over HTTPS and its SHA-256 must equal the digest GitHub
  publishes for it — a missing digest or a mismatch deletes the file and
  reports a failed update without any install attempt; Android's own
  signature check stays the trust anchor of the install. Before you have
  allowed the app to install apps, an update is only announced (one line on
  Home, one notification when notifications are allowed) and your tap opens
  Android's "allow from this source" screen after a one-sentence
  explanation, continuing straight into the install on return — although
  Google Play Protect, where it is active, can add a gate of its own before
  an update installs (recorded below). Once that
  permission exists, a found update is downloaded and installed without
  further input — from the background only, never while the app is in the
  foreground; on Android 8–11 the system always asks you to confirm there —
  if its dialog cannot be shown while the app is in the background, open the
  app and tap the update line. Settings → About gains an "App updates" block
  (automatic-updates switch on by default, "Check for updates", a status line), and
  Diagnostics shows the last automatic check and the last error. A failed
  check, download or install never crashes the app and never fails a sync
  pass. The check uses GitHub's API without an account — at most 60
requests per hour per network address, a limit shared by everyone behind
it: when it is used up, the app reports a failed check and tries again
once the limit resets. While Health Connect access is missing or revoked,
the background sync pass is dropped before its update check; "Check for
updates" still works. A Google Play build carries none of it (see the
upgrade notes)
- **Loop prevention**: every existing Health Connect reader — weigh-ins,
  blood pressure, hydration — now excludes records whose origin is this
  app's own package as well as Garmin Connect's, so nothing the export
  writes can be uploaded to Garmin again; the exclusion is pinned by unit
  tests for all three readers, and a test pins that no forward permission
  set contains any of the export's write permissions — the export writes
  only record types no forward pipeline reads
- **Documentation and the project site**: the README describes both sync
  directions and the updater; the privacy policy (English and Russian)
  covers the Garmin reads, the Health Connect writes and the two GitHub
  endpoints; the in-app Health Connect permission rationale describes the
  new writes; the Google Play texts and the Play Console declarations gain
  the reverse export (never the updater — a Play build has none); the
  knowledge base carries ADR-12 and ADR-13; a showcase site is published at
  <https://zamotkin.github.io/extrahealthgarmin/> (English and Russian,
  no analytics or third-party trackers). A guard test,
  `DocumentationConsistencyTest`, pins the facts that go stale — both
  directions, the GitHub endpoints, the five write permissions, the
  toolchain versions — so the documents cannot drift back
- **Hardening of older code found by the release's security review**: every
  file that holds a measurement value is excluded from Android's cloud
  backup and device transfer — the weigh-in upload journal (the time and
  the weight of every uploaded weigh-in), the weigh-in sync state (its
  cached height) and the fingerprint journals of standard-Bluetooth monitors
  (moved into a folder of their own, since backup rules take no wildcards)
  now join the blood-pressure database and its state files, and the privacy
  policy says so in both languages. The blood-pressure and hydration passes
  now respect Sign out (a session could be restored by a pass that was
  running during the sign-out). An update that the system refuses to install
  is not downloaded again by itself until a newer release appears
  ("Check for updates" still offers it). A corrupted state file is logged by
  exception class only
- **Toolchain**: Gradle wrapper 9.9.4, AGP 9.5.3, KSP 2.3.16, Compose plugin
  2.5.0, kotlinx-coroutines 1.11.0, mockito-core 5.25.0 (seven Dependabot
  updates merged); the three updates that need compileSdk 37 are not part of
  this release

**Verification status.** Verified: the whole unit suite (1356 tests) is
green and `./gradlew lintDebug` reports 0 errors; a build with
`-Pehg.selfUpdate=false` was verified on the debug and the release
variant — it compiles, its APK declares neither install permission nor the
updater's status receiver and shows no updater; on an Android 15 emulator
the final release build was exercised — the export's settings block with
its Health Connect permissions, a sync pass without a Garmin account (it
ends in the sign-in prompt, no crash), a real check against GitHub ("You're
up to date") — and its updater was proven end to end against the published
v3.4.0 (recorded below). Not exercised locally: the confirmation dialog of
Android 8–11, because no system image of those versions was available. The
live check of the reverse export against a real Garmin account ran on the
author's phone after the emulator work and found two defects in the first
candidate — the export itself failed, and the Settings block did not
refresh while a pass ran — both fixed and re-verified there (recorded
below).

**Live check (the author's phone: Pixel 11 Pro XL, Android 17, Garmin
signed in, Omron monitor paired; the final build installed over 3.4.0 with
its data kept).** The update kept the Garmin session, the Health Connect
grants and the paired monitor. Health Connect granted the five write
permissions one per metric, skin temperature included. With all five
metrics on, a 30-day backfill and the passes after it wrote nightly
heart-rate variability, blood oxygen, respiration and VO2 max into Health
Connect from the real Garmin account — no schema mismatch, no retry, no
crash — and repeated passes ("Sync now", app open, a second 30-day run)
added nothing new; the watch provides no skin temperature, and that metric
reports no data. The first live check, on the build before the fixes, had
failed: Health Connect refuses a record dated in the future, and that
build stamped the current day's values at noon. After the first fix the
same phone exported normally. The second fixed the Settings block, which
had reloaded its numbers only when the screen was opened and so kept
saying that nothing was exported yet while a pass was already writing;
it now shows the count and the last result per metric and refreshes by
itself when a pass ends. The updater checked
GitHub once on the phone: "You have the latest version". The written
counters count every record handed to Health Connect, so a night read
again by the overlap window counts again.
**Self-update, end to end (emulator, Android 15, final build).** A
release-signed build of the release code carrying version 3.3.9 found the
published v3.4.0 through GitHub's API, downloaded the published APK
(4,280,053 bytes), verified its SHA-256 against the digest GitHub
publishes and installed it over itself — twice. By the tap path: the
update line, the app's one-sentence permission explanation, Android's
"Allow from this source" screen, then a silent install with no system
confirmation. By the automatic path: with the install permission granted
and the app in the background, the background pass downloaded and installed
it with no dialog, no tap and no notification. In both runs the device
reported version 3.4.0 afterwards and no crash was logged. Before the
permission, the app showed the notice and downloaded nothing.
**The same check against this release, after publication (emulator, Android
15, with Google Play services).** The probe installed the published v3.5.0
on both paths and the device reported 3.5.0 afterwards, with no crash: by
the tap path the update was announced and nothing was downloaded before the
permission; by the automatic path it was downloaded, verified (4,343,465
bytes) and installed in 13 seconds from the background, with no tap and no
notification. This run differed from the one against v3.4.0 in one point:
on the tap path Google Play Protect showed a dialog of its own first —
"App scan recommended … Play Protect hasn't seen this app before" — and
the install completed after "Scan app" and "Install". That is Google's
check, not Android's confirmation, and the app cannot switch it off; the
dialog did not appear on the automatic path, which ran after the same APK
had been scanned on the same device. Whether Play Protect stays silent on
the automatic path for an update it has not seen was not determined.
**Known limitations found after publication.** The reverse export runs
inside the app's sync passes, and in this version those need the app's
weigh-in read permissions: until they are granted, "Sync now", the export's
own backfill and every background pass leave the export untouched. Grant
the app's Health Connect read permissions first (Settings → Health
Connect), then turn the metrics on; users of an earlier version have them
already, and the live check above ran with them granted. Fixed in 3.5.1.
Separately, a background sync pass that Health Connect refuses for missing
read access is dropped before its update check, so only "Check for updates"
reaches GitHub then. Fixed in 3.5.1.

### Upgrade notes

Installs directly over 3.4.0 (same application id, same signing key); no
data migrations. The reverse export is off until you turn a metric on, so
nothing changes for existing users until they do.

New permissions:

- **Five Health Connect write permissions** —
  `android.permission.health.WRITE_HEART_RATE_VARIABILITY`,
  `android.permission.health.WRITE_OXYGEN_SATURATION`,
  `android.permission.health.WRITE_RESPIRATORY_RATE`,
  `android.permission.health.WRITE_VO2_MAX` and
  `android.permission.health.WRITE_SKIN_TEMPERATURE`. Each is granted by you
  when you turn its metric on, and only then; none is asked for at install
  or by the forward syncs. They exist in every build of 3.5.0, the Google
  Play build included, and stay inert until you use the export
- **`android.permission.REQUEST_INSTALL_PACKAGES`** — the "install unknown
  apps" permission you approve once on Android's own screen when you first
  tap an update announcement; until then the app only announces updates
- **`android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION`** — a normal
  permission granted at install with no prompt; it lets the update session
  install without a confirmation dialog once the permission above exists

Both install permissions exist only in the APK published on GitHub Releases.
Every Google Play build is compiled with `-Pehg.selfUpdate=false`, which
strips them and the updater's status receiver from the APK and turns every
updater entry point off — Play forbids an app to update itself outside
Play's mechanism — so a Play build has no updater and is updated by Play.

New network endpoints, GitHub Releases build only: `api.github.com` (the
release feed, one unauthenticated request at most every 12 hours) and
`github.com` (the APK download). Neither receives credentials or personal
data. The reverse export adds no endpoint: it reads Garmin Connect through
the session you already signed into.

## Version 3.4.0 — Read Right After Each Measurement, Private Logs, Guided-Only Pairing

### Overview

A cleanup release with one new capability. Logs no longer contain the
monitor's Bluetooth address or any measurement value, the manual pairing-key
entry is gone — the guided pairing is the only way to set up an Omron
monitor — and the Russian Play listing, the Play Console declarations, the
knowledge base and the README describe the automatic reads exactly as they
happen. The read protocol and the upload paths are unchanged; the one
addition is a new trigger for the blood-pressure pass: on Android 12+ an
opt-in per monitor lets the system itself wake the app right after a
measurement (the unit suite grew from 761 to 886 tests and stays green).

### What changed

- **Read right after each measurement (opt-in, Android 12+)**: a Bluetooth
  source with automatic upload on can now be set to be read the moment a
  measurement is taken — one system dialog associates the monitor with the
  app, and from then on Android itself notices when the monitor starts
  broadcasting after a measurement and wakes the app, which reads and
  uploads exactly as the background pass does; no notification, and the app
  does not scan by itself. Removing the source removes the association;
  turning automatic upload off turns the setting off. Limits: nothing on
  Android 8–11, and after a force-stop or with Bluetooth off, readings ride
  with the next regular pass (every app open and the ~3-hourly background
  sync) — that part is unchanged. Verified so far: the system dialog, the
  association and the registration of the observation on a Pixel 11 Pro XL
  (Android 17) with a real Omron M7 Intelli IT, and the setting row, the
  dialog launch and the failure handling on an Android 15 emulator; the
  complete chain with a real measurement is still being checked on the real
  monitor — if a reading does not arrive right after a measurement, please
  report it in [GitHub
  issues](https://github.com/zamotkin/extrahealthgarmin/issues)
- **No device address or measurement values in logs** — in debug and release
  builds alike. Every successful background upload used to print the readings
  it confirmed, and three Bluetooth error messages carried the monitor's
  address. Readings are logged as counts, and a source-scanning guard test
  fails the build if a log line regresses
- **Guided pairing only**: "Enter pairing key manually" is removed — it
  skipped the guided pairing and worked unreliably with the Omron M7 Intelli
  IT. A source that was set up with a typed key keeps working; nothing is
  migrated or regenerated
- **Truthful documentation**: the Russian Play listing and the Play Console
  declarations now describe the automatic reads (once per app open and by the
  ~3-hourly background pass, while the monitor is awake); the README opens
  with a plain list of what the app does for you and keeps the details after
  it; its download instruction no longer points at a file name that does not
  exist; the knowledge base matches the code again
- **Clean lint**: the two long-standing lint errors in the debug-only receiver
  are fixed; `./gradlew lintDebug` passes

### Upgrade notes

Installs directly over 3.1.0 to 3.3.0 (same application id, same signing key);
no data migrations. One permission is new for the user —
`REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE`, a normal permission granted at
install with no prompt (it backs the opt-in read-right-after-each-measurement
setting); the `RECEIVE_BOOT_COMPLETED` permission the app already had now also
re-registers that setting after a restart. A monitor that was set up with a
typed pairing key keeps working; to pair it anew, use the guided pairing with
the monitor in transfer mode.

## Version 3.3.0 — Automatic Blood-Pressure Sync

### Overview

The release that takes the blood-pressure monitor out of the sync loop: the
Omron M7 Intelli IT is now read automatically when a sync pass finds it
awake, and pairing a new monitor walks the full protocol dance by itself. The
761-test unit suite stays green; the sync engine and Garmin upload paths are
unchanged.

### What changed

- **Automatic BP reads (no "Read now" needed)**: the monitor self-advertises
  right after each measurement — the periodic ~3-hourly background pass and a
  one-time pass on every app open now run the same read+upload pipeline for
  every BLE source with autosync on. A monitor that is asleep costs one quiet
  skip; a rejected pairing key is never auto-retried: the Measurements tab
  points to the repair, and the pairing screen says to restart the monitor
- **Guided pairing**: adding an Omron source now bonds, confirms the system
  pairing request and programs the app's key into the monitor before the
  source is saved — the first read just works, with honest instructions when
  the monitor is not in transfer mode
- **Reliable unlock**: the unlock now retries through the Bluetooth
  encryption window (a fresh connection's first unlock used to fail with a
  misleading "pairing not completed" message)
- **Measurements list redesign**: every reading carries an AHA/ACC 2017
  category dot (green/yellow/amber/red, spoken for accessibility), rows are
  one quiet line, and the latest blood pressure also shows on the Home
  screen
- **Clearer source naming**: "Omron M7 Intelli IT" leads everywhere, the raw
  BLE identifier is small service text; removing a source also drops the
  Bluetooth bond so re-adding always starts clean
- **Privacy policy describes the automatic reads**: the bilingual policy and
  the in-app privacy dialog now state that monitors with automatic upload on
  are read without any tap (once per app open, plus the ~3-hourly background
  pass); the policy document also covers the Bluetooth bond that pairing
  creates and that removing the source drops

## Version 3.2.0 — Google Play Release

### Overview

The release that takes Extra Health Garmin to Google Play. The app moves to the
API level Play requires of new apps, gains the health-content disclosures a
store listing needs, and ships through Google Play alongside the existing
GitHub Releases under the same signing key — the sync engine, blood-pressure
sources and upload behavior are unchanged (the 708-test unit suite stays
green).

### What changed

- **Target Android version: API 36**: Google Play's API-level floor for new-app
  submissions since 2026-08-31; the sync engine and UI logic are untouched by
  the bump
- **"Not a medical device" disclaimer**: always visible in Settings → About —
  the app diagnoses, treats, cures and prevents nothing, its readings are
  informational only, and a healthcare professional is the place for medical
  questions
- **Expanded bilingual privacy policy**: the full English and Russian policy is
  published at https://zamotkin.github.io/extrahealthgarmin/privacy-policy,
  and the in-app privacy dialog now carries the same current text instead of
  the stale summary
- **Distribution via Google Play**: Google Play distribution is added with
  this version alongside GitHub Releases, signed with the same key —
  existing installs migrate to the Play build without data loss

### Upgrade notes

Installs directly over 3.1.0 (same application id, same signing key); no data
migrations and no new permissions — the API 36 target changes nothing the app
asks of the system.

## Version 3.1.0 — Minimalist UI Restructure: Data-First Screens

### Overview

The interface is reorganized around what you actually look at. Home becomes a
data dashboard, Settings gets progressive disclosure, and every screen renders
from one shared component layer. The sync engine, blood-pressure sources and
upload behavior are untouched — this is a render-layer redesign with zero
logic changes (the unit-test suite grew from 678 to 708 tests and stays green).

### What changed

- **Home is a data dashboard**: the last weigh-in renders as a hero metric —
  large tabular weight with body fat, BMI and the weigh-in time as quiet
  secondary lines, straight on the background. Service status compresses to
  one nearly invisible line when everything is fine and one clearly visible
  error line per problem. The sync outcome appears with a pass and fades away
  instead of living on the screen; "Sync now" stays the single action
- **One entry to source management**: the separate sources-list screen is
  gone. Settings → Connections lists the connected sources and "Add source";
  everything per-source lives in its detail screen
- **Source detail owns its settings**: the autosync toggle moved here from
  the Measurements card, next to sync mode and user slot. A separate
  "Stored readings" card holds the destructive management (delete one
  monitor user's readings, delete all) behind confirmation dialogs — moved
  off the Settings top level
- **Progressive disclosure in Settings**: exactly four groups (Connections,
  Garmin Connect, Health Connect, About). Diagnostics collapsed behind an
  expandable "Diagnostics" section; the long blood-pressure/hydration
  permission notes collapse too — while a permission is missing its
  "tap to allow" action stays visible without expanding
- **Slimmer Measurements**: each source card is the name, the last reading
  as a hero (120/80 with pulse when present) and "Read now"; reading rows
  are compact with text-labeled badges
- **One shared rendering layer**: status mappings, source naming and
  date/time formatting exist once (Home and Settings render the same
  mappings), new kit components (HeroMetric, InfoNote, DestructiveRow,
  error-styled destructive button)

### Upgrade notes

No data migrations; settings only moved. Where to find things now:
source management — Settings → Connections; autosync and readings deletion —
the source's detail screen; diagnostics — Settings → About → Diagnostics.

## Version 3.0.0 — Unified App Redesign: Compose UI, Blood-Pressure Sources

### Overview

Extra Health Garmin becomes one app with one interface. The whole UI is rebuilt in
Jetpack Compose (Material 3, dynamic color, full dark theme) around three tabs —
Home, Measurements, Settings — and blood-pressure collection turns from an
Omron-only feature into **pluggable sources**: the Omron M7 Intelli IT over its
proprietary BLE protocol, **any standard BLE Blood Pressure Service (0x1810)
monitor**, and **Health Connect** itself. The weigh-in sync engine and upload
behavior are unchanged; Garmin sign-in picks up the login-flow fix below.

### What changed

New features:

- **Unified Material 3 interface**: single activity, bottom navigation
  Home / Measurements / Settings, dynamic color on Android 12+ with a
  health-brand fallback palette, complete dark theme, English and Russian
- **Three blood-pressure source types**: Omron M7 Intelli IT (proprietary BLE
  readout), standard BLE Blood Pressure Service 0x1810 monitors (system
  Bluetooth bonding), and Health Connect (permission grant) — all equal
  citizens added through Settings → Connections → Add source
- **Selected user only**: the Omron source asks once, at pairing, which monitor
  user slot (USER1 / USER2) is yours; the other user's readings never enter the
  app. Sources without user attribution assign readings to the app owner
- **No manual pairing key**: the Omron add-source flow is instructions-only —
  the app generates and remembers the 16-byte pairing key (manual entry
  remains an advanced fallback)
- **History / Current sync modes** per source: History re-reads the full device
  memory (idempotent), Current reads only new measurements since the last
  successful read — a failed read never advances the anchor, so no reading is
  lost
- **One Measurements page**: day-grouped readings (systolic/diastolic/pulse,
  upload status, source tag), a per-source **Read now** button and an
  automatic-upload toggle; the tab appears only while at least one source is
  connected
- **Grouped Settings**: Connections (blood-pressure sources), Garmin Connect
  (sign in/out and status), Health Connect (permissions, backfill) and About
  (version, diagnostics) — Home slims down to status plus **Sync now**

### Fixes

- **Garmin sign-in no longer fails with HTTP 429 on the first attempt**: the
  login now loads the mobile sign-in page before submitting credentials —
  carrying the page's Cloudflare/SSO cookies, a Referer header and a short
  randomized pause — mirroring the python-garminconnect 0.3.20 fix; Garmin's
  WAF otherwise classifies the bare credential POST as a bot even when nothing
  is rate limited. HTTP 427 is now treated as blocked, exactly like 429 (#10)

### Breaking changes

- **Blood-pressure data starts fresh**: the local blood-pressure database moves
  to a new schema (per-source records), applied as a **destructive migration** —
  previously stored readings are dropped. Connect your monitor as a source and
  read it again: the History sync mode re-imports everything the device still
  holds, and nothing already uploaded to Garmin Connect is duplicated (the
  upload journal is preserved)
- The legacy Omron pairing preferences are not migrated — the monitor is
  re-added once through the new Add source flow; no key entry is needed (the
  app generates and remembers the pairing key; a manual field remains an
  advanced option)

### Upgrade notes

- Installs directly over 2.x (same application id, same Android 8.0+ floor)
- **Garmin sign-in survives the upgrade** — encrypted tokens and the weigh-in
  history/dedup journal are untouched; weigh-in sync continues without
  re-login
- After upgrading, add your blood-pressure monitor (or Health Connect) as a
  source in Settings → Connections to re-enable blood-pressure syncing

### Technical

- **Minimum Android version**: API 26 (Android 8.0)
- **Target Android version**: API 34
- **Compile SDK**: 36
- **Architecture**: MVVM, single-activity Jetpack Compose app (no XML layouts);
  new `devices/` package holds the vendor-neutral blood-pressure source seam
  (registry + atomic JSON store + the three drivers); `health/`, `garmin/`,
  `omron/` and `data/` keep their logic
- **Tests**: 673 unit tests (JUnit4 + Mockito + coroutines-test + Health
  Connect fakes + MockWebServer)

---

## Version 2.1.1 — Main Screen Fix

### Overview

One focused fix: on the main screen, the optional blood-pressure and hydration notes
could draw on top of each other once the content grew beyond the screen height — most
visible with Russian text, large system fonts, or when the Garmin connection controls
appeared.

### What changed

Fixes:

- **No more overlapping elements on the main screen**: the screen is now a scrollable
  column, so content of any height (long locales, accessibility font scaling, small
  screens) stacks cleanly and never overlaps
- The "Connect Garmin" button keeps its position right below the Backfill button, with
  both notes below it

### Upgrade notes

- Installs directly over 2.1.0; no permissions, settings or data change

## Version 2.1.0 — Smarter Sync, Blood Pressure and Hydration

### Overview

The sync engine gets sharper about duplicates and gaps, and grows two new data types:
blood pressure and hydration now travel from Health Connect into Garmin Connect
alongside the weigh-ins.

### What changed

New features:

- **Skip what Garmin already has**: weigh-ins already present in Garmin Connect are no
  longer re-uploaded (#2)
- **On-demand backfill**: trigger a manual re-read of the last 24 hours, 7 days or 30
  days from Health Connect (#3)
- **BMI without a height record**: when Health Connect holds no height, the Garmin
  profile height is used so BMI keeps working (#5)
- **Background sync alerts**: the app now notifies once per episode about background
  problems the user must fix — Garmin sign-in gone, Health Connect access revoked,
  records rejected, a full day of failures, Android pausing the unused app, or battery
  optimization throttling the worker (#6)
- **Blood pressure sync** (optional): Health Connect blood pressure readings upload as
  a FIT blood-pressure file; Garmin needs a pulse, so each reading waits for the
  watch's heart rate at that minute (up to 24 hours) before it is sent (#7)
- **Hydration sync** (optional): new Health Connect hydration entries are pushed into
  Garmin's daily water log; Garmin keeps only a daily total, so sent entries are
  remembered (35 days) and deletions or edits are taken back with negative logs (#8)

Fixes:

- **No more sync loops**: records that Garmin Connect itself writes back into Health
  Connect are never re-imported and re-uploaded (#1)
- **Zero means not measured**: body-composition readings of exactly 0 (body fat, body
  water, bone mass and so on) are treated as absent instead of being uploaded (#4)

### Upgrade notes

- Blood pressure and hydration sync are **opt-in**: each needs its own Health Connect
  permission (READ_BLOOD_PRESSURE / READ_HYDRATION); nothing changes until enabled
- Hydration sync starts from now — no backfill, because Garmin cannot tell what is
  already counted in its daily total
- Installs directly over 2.0.0 (same application id, same Android 8.0+ floor)

### Technical

- **Minimum Android version**: API 26 (Android 8.0)
- **Target Android version**: API 34
- **Compile SDK**: 36
- **Architecture**: unchanged MVVM core; blood pressure and hydration each keep their
  own changes token and state file next to `hc-sync-state.json`
- **Tests**: 235 unit tests (JUnit4 + Mockito + coroutines-test + Health Connect
  fakes + MockWebServer)

---

## Version 2.0.0 — The Health Connect Pivot

### Overview

**Extra Health Garmin** (formerly a scale-CSV converter — see the 1.0.0 notes below) is now a
Health Connect → Garmin Connect sync app. Instead of converting manually-exported CSV files,
it reads body-composition measurements straight from Health Connect and uploads the weigh-ins
into Garmin Connect automatically.

### What changed

- **Health Connect as the source**: reads weight, body fat, bone mass, lean body mass, body
  water, basal metabolic rate and height records (7 types), with an initial 30-day backfill and
  incremental changes-token syncs afterwards
- **Smart weigh-in aggregation**: measurements taken at the same moment are merged into one
  weigh-in; the newest height record is cached so BMI keeps working
- **Automatic upload to Garmin Connect**: weigh-ins are encoded as a FIT file (official Garmin
  FIT SDK) and pushed via the DI OAuth2 upload endpoint — the CSV import flow is gone entirely
- **Garmin login with MFA**: one-time sign-in (email + password + verification code); only
  Keystore-encrypted session tokens persist, credentials never touch disk
- **Background sync**: a WorkManager job runs the same sync pass roughly every 3 hours
  (network-constrained, exponential backoff) alongside the manual **Sync now** button
- **Dedup journal + offline retry**: uploaded record ids are journaled on-device so nothing is
  ever uploaded twice; failed records stay retriable for the next pass
- **Rebrand**: new name, package `com.zamotkin.extrahealthgarmin`, new vector adaptive launcher
  icon (heart + ECG pulse on navy)
- **Platform floor raised**: minSdk moves from 21 to 26 (Android 8.0) — required by the Health
  Connect client library

### Upgrade notes

- The new app installs **alongside** version 1.x (different application id); the old app must be
  uninstalled manually if no longer wanted
- The old CSV state (dedup journal entries from CSV uploads) is not migrated — Health Connect
  becomes the single source of truth
- Garmin login must be performed once after upgrading (the encrypted token store starts clean)

### Technical

- **Minimum Android version**: API 26 (Android 8.0)
- **Target Android version**: API 34
- **Compile SDK**: 36
- **Architecture**: MVVM (single activity), `health/` + `garmin/` + `data/` + `ui/` packages,
  sync state in one JSON file in `filesDir`
- **Tests**: 152 unit tests (JUnit4 + Mockito + coroutines-test + Health Connect fakes +
  MockWebServer)

---

## Version 1.0.0 — Original CSV Converter Release

The original MVP: an Android utility that accepted Goodvibes scale CSV exports via the Android
share system, validated and converted them into the Garmin Connect Fitbit-CSV import format,
saved them to Downloads and opened the Garmin web import. Multilingual (EN/RU) UI, minSdk 21.
Later 1.x iterations added direct upload to Garmin Connect via the DI OAuth2 API with a
converted-CSV fallback and a dedup journal. Fully superseded by 2.0.0.

**Release date**: October 2025
