# Extra Health Garmin — Health Connect ⇄ Garmin Connect: body metrics in, recovery metrics back

[Project site](https://zamotkin.github.io/extrahealthgarmin/)

Extra Health Garmin moves your health data between Health Connect and your own Garmin Connect account in both directions: weigh-ins, water intake and blood-pressure readings from Health Connect and your Bluetooth monitor go into Garmin Connect, and the nightly recovery metrics your Garmin watch records — heart-rate variability, blood oxygen, respiration, VO2 max and skin temperature — come back into Health Connect, where the apps you already use can read them.

<p align="center"><img src="docs/images/social-preview.png" alt="Extra Health Garmin" width="640"></p>

[![GitHub release](https://img.shields.io/github/v/release/zamotkin/extrahealthgarmin)](https://github.com/zamotkin/extrahealthgarmin/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/zamotkin/extrahealthgarmin/total)](https://github.com/zamotkin/extrahealthgarmin/releases)
[![License: MIT](https://img.shields.io/badge/license-MIT-yellow.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android-green.svg)](https://developer.android.com)
[![SDK](https://img.shields.io/badge/minSdk%2026%20%C2%B7%20targetSdk%2036-blue.svg)](app/build.gradle)
[![Kotlin](https://img.shields.io/badge/Language-Kotlin-blue.svg)](https://kotlinlang.org)

## ✨ What you get

- Weigh-ins from Health Connect land in Garmin Connect: weight, body fat, BMI and the other body-composition values — and your water intake, if you want it.
- Blood pressure from the monitor you own — an Omron M7 Intelli IT, any BLE monitor with the standard blood-pressure service, or Health Connect.
- Recovery metrics come back the other way: the nightly HRV, SpO2, respiration, VO2 max and skin temperature your Garmin watch records are written into Health Connect — opt-in, off until you turn a metric on, one switch per metric, and never twice.
- The GitHub Releases build keeps itself current: it checks for a new release, verifies the APK against the digest GitHub publishes and installs it by itself after a one-time Android permission. (A Google Play build has no updater; Play updates it.)
- Nothing to press — sync runs when you open the app and about every 3 hours in the background, and the app tells you when it needs your attention.
- On Android 12+, an opt-in setting lets Android itself wake the app right after each blood-pressure measurement — no tap, no notification.
- One-time Garmin sign-in — email, password and MFA code; the session refreshes itself afterwards.
- Pairing an Omron takes no typed key: the app bonds with the monitor and programs its own key into it.
- A shared Omron keeps its two users apart: you pick yours once, and the other user's readings never enter the app.
- Your data goes only to your own Garmin account — no server, no ads, no analytics; free and open source (MIT).
- Works offline: failed uploads wait and ride with the next sync pass.
- Every reading in the history list carries a colored dot for its AHA/ACC 2017 category — the latest one also on Home.
- English and Russian interface; Material 3 with dynamic color on Android 12+ and a full dark theme.

## 📖 In detail

### 📱 Weigh-ins — Health Connect → Garmin body-composition sync

- **🔄 Health Connect source**: reads weight, body fat, bone mass, lean body mass, body water, basal metabolic rate and height measurements from any scale or app that writes into Health Connect
- **🧩 Smart aggregation**: measurements taken at the same time are combined into one weigh-in (weight + fat + BMI, with the height record cached for BMI)
- **⬆️ Garmin auto-upload**: new weigh-ins are encoded into a FIT file (official Garmin FIT SDK) and uploaded straight into your Garmin Connect account — no manual import
- **🔐 One-time login**: Garmin sign-in (email + password + MFA verification code, garth-style DI OAuth2) — only Keystore-encrypted tokens are stored, never your credentials
- **⏱️ Background sync**: a WorkManager job re-syncs roughly every 3 hours when a network connection exists, plus one quick pass every time you open the app; a manual **Sync now** button is always available
- **✅ Dedup journal**: record ids of uploaded weigh-ins are journaled on-device, so the same weigh-in is never uploaded twice — even across reinstalls of the sync flow or re-reads after a token expiry
- **💧 Hydration (optional)**: new Health Connect water entries are added to Garmin Connect's daily hydration; deleting or editing an entry corrects Garmin's total
- **🔁 Offline retry**: failed uploads stay retriable and ride along with the next sync pass (exponential backoff on network problems)
- **🌍 Multilingual**: full English and Russian UI

### 🩸 Blood pressure — pluggable monitor sources into Garmin Connect

Blood-pressure readings are collected from **sources** you connect under Settings → Connections → **Add source**. Three source types ship today, and the architecture treats them as equals — pick whichever matches your monitor:

- **📡 Omron M7 Intelli IT (proprietary BLE)**: systolic, diastolic and pulse readings are read straight from the monitor's memory over its proprietary BLE channel — no Omron Connect app, no Omron cloud, no export files, and no pairing key to type: the app generates and remembers it automatically ([docs/omron-protocol.md](docs/omron-protocol.md))
- **🔵 Standard BLE Blood Pressure Service (0x1810)**: any monitor implementing the standard GATT Blood Pressure Service works out of the box — A&D, Beurer, Omron smart models, boso, Medisana and others ([docs/ble-1810-protocol.md](docs/ble-1810-protocol.md)); pairing goes through the Android system Bluetooth dialog
- **❤️ Health Connect**: readings written into Health Connect by any other app are picked up with a simple permission grant — no Bluetooth at all

Every connected source then behaves the same way:

- **🗂️ Local history**: readings are stored on-device in an app-private database — re-reading a device never creates duplicates (unique timestamp + user + source identity)
- **⬆️ Garmin upload**: new readings are encoded into a FIT blood-pressure file (official Garmin FIT SDK) and uploaded as one batch, deduplicated so nothing is ever sent twice
- **👥 Selected user only**: Omron monitors keep two separate users (USER1 / USER2) — you pick your slot once when adding the source, and the other user's medical data never enters the app; sources without user attribution assign all readings to you
- **🔁 History / Current sync modes** (per source): **History** re-reads everything the device holds (idempotent), **Current** reads only measurements taken since the last successful read — a failed read never advances the anchor, so nothing is lost
- **🤖 Automatic reads**: a BLE source with automatic upload on is read unattended — the ~3-hourly background pass and a pass on every app open read it whenever they find the monitor awake; no button press needed, and a rejected pairing key is never auto-retried
- **⏰ Right after each measurement (Android 12+, opt-in)**: the per-source setting "Read right after each measurement" (available only while automatic upload is on) has one system dialog associate the monitor with the app, after which Android itself wakes the app when the monitor starts broadcasting after a measurement — the same read-and-upload pass then runs, with no notification and no scanning by the app
- **📖 One Measurements page**: one slim card per source (its latest reading front and center, **Read now**) over day-grouped one-line readings — a colored AHA/ACC 2017 category dot, the time, systolic/diastolic/pulse; the tab appears as soon as a source is connected, and each source's automatic-upload toggle lives in its detail screen
- **🔐 Private by design**: readings never leave the phone except for the Garmin upload — the BLE pairing key is AES-encrypted in the Android Keystore, and the local database, the state files that hold readings waiting for upload and the folder of standard-BLE dedup fingerprints are excluded from cloud backups and device transfers

**Pairing an Omron** — pick the monitor in the add-source flow and choose your monitor user, then press and hold the monitor's Bluetooth button until `-P-` appears on the display and tap **Save**: confirm the pairing request on the phone, and behind a "Setting up the monitor" screen the app bonds with the monitor and programs its own key into it — the monitor confirms with `[OK]`, and the first read just works. No key is typed. The M7 Intelli IT pairs with **one app at a time**: if it is currently paired to Omron Connect, unpair it there first.

### 🔄 Recovery metrics — Garmin Connect → Health Connect (opt-in)

Garmin Connect shares steps, pulse, sleep, weight and workouts with Health Connect by itself — but keeps five recovery and physiology metrics to itself. This direction brings them into Health Connect, so every app that reads Health Connect can see them:

- **What syncs**: five nightly metrics, one record per night — heart-rate variability (the night's average RMSSD), blood oxygen (the nightly sleep average), respiration (the nightly sleep average), VO2 max (the running and the cycling estimate, one record each per day) and skin temperature (the night's deviation from your baseline — Garmin reports no absolute value, so none is invented)
- **Off until you turn it on**: Settings → Health Connect holds one switch per metric under a master switch, and nothing is read or written until you turn a metric on. The master switch only reveals the metric switches — it asks for no permission while no metric is selected; turning a metric on asks for exactly that metric's Health Connect write permission — nothing else; a metric whose permission is missing, or that your phone's Health Connect cannot store, shows as off with a one-line reason and is never asked for again by itself
- **Backfill and anchors**: the first pass backfills the last 30 days; from then on each metric reads only the dates beyond its own anchor plus a two-day overlap, so a night Garmin revises later is corrected. Settings offers the same window picker as the weigh-in backfill to re-run a shorter window
- **No duplicates, no loops**: every record carries an id built from the metric and the date alone (for VO2 max the sport too — running or cycling), so a repeated pass, an overlap re-read or a backfill lands on the same Health Connect record instead of a second one. Records are attributed to your Garmin watch as automatically recorded, and the app's own weigh-in, blood-pressure and hydration syncs never read back what this export (or Garmin Connect itself) wrote into Health Connect
- **Gentle on Garmin's API**: range reads come in chunks of at most 28 days, one request per night for the sleep-derived metrics with a one-second pause between requests (at most 60 night requests per pass — a longer backfill continues in the next pass). A failure of one metric never touches another or moves its anchor; only a rate-limit answer (HTTP 429) or a rejected Garmin session ends the whole pass — right where it happens: every date or chunk whose request completed before that keeps its anchor and journal, and the next pass resumes from there. A rate limit is reported for the metric whose request met it alone; the metrics not asked yet wait for the next pass unchanged
- **Same Garmin session**: the export reads through the Garmin account you already signed into — no second login — and honours sign-out exactly like the upload paths
- **Requirements**: skin temperature needs Android 14 or newer and a Garmin watch that measures it; on older Android versions that metric shows as unavailable and the other four keep working
- **No weigh-in permissions needed**: since 3.5.1 the export runs without the app's weigh-in read permissions — **Sync now** is enabled while the export is on even without them, **Backfill from Garmin** works, and the background passes run their blood-pressure, hydration and export phases; each of these passes skips only the weigh-in pass itself while those permissions are missing, and a background pass refused for them keeps going instead of stopping before its update check. Grant them in Settings → Health Connect (the permission rows above the export block) to sync weigh-ins too
- **Quiet status**: Home shows one line about the export only while it is on — which metrics can sync and when the export last ran — and turns loud when nothing can sync or the last export failed. Settings → Health Connect names the block **From Garmin to Health Connect** (master switch, one switch per metric with its reason when it cannot sync, **Backfill from Garmin**); Settings → About → Diagnostics lists per metric how many records were written, the last success, the last error and — after a schema change — the keys-only digest as a small line under it

### 🔄 In-app updates (the build from GitHub Releases)

The APK published on GitHub Releases keeps itself current — no third-party library, no Play in-app update path:

- **The check**: on every app open and in every background sync pass, at most one request per 12 hours across both, to `api.github.com` for the project's latest release — unauthenticated, no credentials, nothing about you; a "Check for updates" button bypasses the throttle. A release is offered only when its tag is a strict `vMAJOR.MINOR.PATCH` newer than the running version. Since 3.5.1 the check runs even when Health Connect refuses the pass's weigh-in read — the refused read no longer drops the pass
- **Integrity first**: the release's single `.apk` asset is downloaded from `github.com` over HTTPS into app-private storage and its SHA-256 must equal the digest GitHub publishes for that asset — a missing digest or a mismatch deletes the file and reports a failed update without any install attempt. Android's own signature check stays the trust anchor of the install
- **One-time permission, then by itself**: before you have allowed the app to install apps (Android's `REQUEST_INSTALL_PACKAGES` — the "allow from this source" screen), an update is only announced (one line on Home, one notification when notifications are allowed) and your tap opens that screen after a one-sentence explanation; returning from it continues straight into the install — on a phone with Google Play services, Play Protect may then offer to scan the app first ("Scan app", then "Install"): Google's check, not the app's. Once that permission exists, a found update is downloaded and installed without further input — from the background only, never while the app is in the foreground (a silent install would kill the running app). On Android 8–11 the system's confirmation always appears, which is expected
- **Where it lives**: Settings → About → **App updates** — the current version, an automatic-updates switch (on by default), **Check for updates** and a status line; Diagnostics shows when the last automatic check ran and the last error. A failed check, download or install never crashes the app and never fails a sync pass
- **Not in a Google Play build**: every Play build is compiled with `-Pehg.selfUpdate=false`, which strips the two install permissions and the status receiver from the APK's manifest and turns every updater entry point off — Play forbids an app to update itself outside Play's mechanism (see Limitations below)

### 🎨 Unified Material 3 interface

One activity, one design system: the whole app is Jetpack Compose with Material 3 — **dynamic color** that follows your wallpaper on Android 12+ (a health-brand palette elsewhere), a full **dark theme**, and a three-tab layout:

- **Home** — a data-first dashboard: the last weigh-in as a large hero metric (weight, fat, BMI, time), the latest blood pressure as a quieter second metric (category dot included) when a reading exists, one quiet status line that only gets loud when something needs fixing, a transient sync outcome, and the single **Sync now** action; two more quiet lines appear only when they have something to say — one about the recovery-metrics export while it is on, one "Update available" line while an update waits for you (GitHub Releases build)
- **Measurements** — the single blood-pressure page (appears once a BP source is connected): a slim card per source with its latest reading and **Read now**, over day-grouped one-line readings with a colored AHA/ACC 2017 category dot and the time beside each value
- **Settings** — exactly four groups: **Connections** (blood-pressure sources listed inline by type name — "Omron M7 Intelli IT" over the raw BLE name as small service text — + **Add source**; everything per-source lives in its detail screen), **Garmin Connect** (sign in/out, status), **Health Connect** (permissions, backfill, and the opt-in recovery-metrics export with its master switch and one switch per metric) and **About** (version, the **App updates** block — GitHub Releases build — and diagnostics tucked behind a disclosure)

### 📸 Screenshots

| Home | Settings |
| :---: | :---: |
| <img src="docs/screenshots/home.png" width="260" alt="Extra Health Garmin home — the last weigh-in as a large hero metric with fat and BMI when present, the latest blood pressure as a quieter second metric under it, one quiet status line and the Sync now button"> | <img src="docs/screenshots/settings.png" width="260" alt="Extra Health Garmin settings — the Connections group with the connected Omron M7 Intelli IT source and Add source, followed by the Garmin Connect and Health Connect groups"> |
| <img src="docs/screenshots/measurements.png" width="260" alt="Extra Health Garmin measurements — a card per connected blood-pressure source with its latest reading and Read now, over day-grouped one-line readings with colored AHA/ACC 2017 category dots and times"> | <img src="docs/screenshots/source-detail.png" width="260" alt="Extra Health Garmin source detail — Omron M7 Intelli IT title over the raw BLE name, device user, the automatic upload toggle, the read-right-after-each-measurement toggle with its explanation, sync mode and stored readings"> |

*Home — the data-first dashboard: last weigh-in hero, latest blood pressure, one quiet status line, one Sync now action.*

*Settings — exactly four groups; each connected source opens its own detail screen (sync mode, automatic upload, stored readings). The recovery-metrics export lives inside the Health Connect group and the updater inside About.*

*Measurements — one card per connected source over one-line readings with their AHA/ACC 2017 category dots.*

*Source detail — everything per-source: sync mode, device user, automatic upload, the read-right-after-each-measurement setting (Android 12+) and stored readings; removing the source also drops the Bluetooth bond.*

The add-source flow, captured on a real phone:

| Add source — type picker | Add source — BLE scanning |
| :---: | :---: |
| <img src="docs/images/screenshot-add-source-type-picker.png" width="260" alt="Add blood-pressure source — type picker with Omron M7 Intelli IT, standard BLE blood pressure monitor and Health Connect options"> | <img src="docs/images/screenshot-add-source-ble-scan.png" width="260" alt="Add blood-pressure source — Bluetooth LE scan that has found an Omron monitor (name, address, signal strength), with a stop control"> |

### 🚀 Quick Start — install, link Garmin Connect, connect a monitor, sync

#### Installation

1. Download the APK from the [releases page](https://github.com/zamotkin/extrahealthgarmin/releases/latest)
2. Enable "Install from unknown sources" in Android settings
3. Install the APK (Android 8.0+ / API 26+)

From 3.5.0 on, the app keeps itself current from GitHub Releases: when it announces an update, tap it once, allow the app to install apps on the Android screen that opens, and from then on updates install by themselves in the background. On first sync the app backfills weigh-ins from the last 30 days; after that it picks up only new Health Connect records.

#### Usage

1. **Grant permissions** — in Settings → Health Connect, grant the read permissions for weigh-ins (and optionally blood pressure / hydration)
2. **Connect Garmin** — sign in once with your Garmin email, password and (if enabled) MFA code; tokens are refreshed automatically afterwards
3. **Add a blood-pressure source** — Settings → Connections → **Add source**: pick Omron M7 Intelli IT, a standard BLE monitor or Health Connect, and follow the pairing or grant steps
4. **Sync** — tap **Sync now** on Home (or let the ~3-hourly background sync or the pass on each app open do it); blood pressure syncs by itself once a source's automatic upload is on (in its detail screen) — the monitor is read on every app open and by each background pass while it is awake — and **Read now** on the Measurements tab stays for on-demand reads
5. **Turn on recovery metrics (optional)** — Settings → Health Connect → **From Garmin to Health Connect**: switch the block on (it asks for no permission — it only reveals the metric switches), then switch on a metric and grant its write permission when Android asks; the first pass backfills the last 30 days, and Home then shows one line about the export
6. **Let the app update itself (GitHub Releases build)** — nothing to do until an update is found: the app announces it, and your first tap opens Android's "allow from this source" screen; after that one permission, updates install by themselves in the background. Settings → About → **App updates** has the switch, **Check for updates** and the status

### ⚠️ Limitations

- **Unofficial API** — both the upload and the recovery-metrics export use Garmin's unofficial endpoints (the wire contract of [garth](https://github.com/matin/garth) / python-garminconnect and the Garmin Connect web API). Garmin can change or block them at any time; a response whose shape changes is reported in Diagnostics as a digest of key names only, never as an error dialog.
- **garmin.com only** — Garmin Connect China (garmin.cn) accounts are not supported.
- **No updater in a Google Play build** — the self-update exists only in the APK published on GitHub Releases; a Play build carries no install permission and no update UI and is updated by Play itself.
- **Background reads** — on some providers the Health Connect background-read permission cannot be granted; the periodic sync then quietly does nothing and manual foreground sync keeps working.
- **Omron support is model-specific** — the proprietary BLE readout is implemented for the Omron M7 Intelli IT (HEM-7361T); other Omron monitors are untested (standard-BLE Omron models work through the 0x1810 source).
- **Standard BLE monitors** — the 0x1810 source uses only the standard Blood Pressure Service profile; vendor-specific extensions are not decoded.
- **Right-after-measurement reads need Android 12+** — on Android 8–11, after a force-stop, or with Bluetooth off, readings wait for the next regular pass (every app open and the ~3-hourly background sync).
- **Skin temperature needs Android 14+** — and a Garmin watch that measures it; on Android 13 and below the metric is shown as unavailable and is never substituted by another record type.

### 🔒 Privacy & Security

- The app reads Health Connect for the syncs you enable, and writes into it only for the recovery metrics you turn on — it never changes or deletes anything in Health Connect that it did not write itself (one of its own records may be replaced when Garmin revises a value). What it writes is attributed to your Garmin watch and is never read back into its own syncs.
- **Nothing is sent anywhere except Garmin Connect and, for the update check, GitHub.** The update check (GitHub Releases build) is one unauthenticated request to `api.github.com`, plus one APK download from `github.com` when an update is found — no credentials, no identifiers, nothing about you; GitHub sees an ordinary anonymous request. No analytics, no telemetry, no third parties.
- The weight-sync pipeline stores record identifiers (for dedup), the time and weight of each uploaded weigh-in, and sync bookkeeping (a changes token, a timestamp and the latest height, cached to compute BMI) in app-private storage; the recovery-metrics export keeps the same kind of bookkeeping per metric (handled dates, a last-success time, a written count). What the app holds back before uploading is the one deliberate exception: blood-pressure readings live in an app-private on-device database until uploaded, the readings waiting for a pulse and the hydration entries waiting for their upload sit in two state files, and a standard-Bluetooth monitor's clock-less readings keep their dedup fingerprints in a folder of their own — these, the weigh-in upload journal and the weigh-in sync state (its cached height) are all excluded from cloud backups and device transfers, and the readings go nowhere except Garmin Connect.
- The Garmin email and password exist only in memory during the login dialog and are never written to disk. The only persisted credentials are DI OAuth2 tokens, AES-encrypted with an Android Keystore key; the BLE pairing key is protected the same way. The updater stores no credential at all — its requests are anonymous.
- **Logs stay clean** — no log statement in any build variant prints a Bluetooth device address or a measurement value (blood pressure, body composition, heart-rate variability, blood oxygen, respiration, VO2 max, skin temperature); a guard test enforces it, and a changed Garmin response is logged as a digest of key names and JSON types only.
- **Debug builds** log the HTTP exchanges of the Garmin traffic with every secret redacted (`Authorization` headers, password, MFA code, tokens → `<redacted>`); **release builds** log none of it.

<details>
<summary><b>🛠️ For developers</b></summary>

### 🏗️ Architecture

```
MVVM, single activity, Jetpack Compose (Material 3, dynamic color + dark theme)
├── ui/                          — the whole UI: Home / Measurements / Settings
│   ├── kit/                     — EhgTheme + shared components (HeroMetric, InfoNote…)
│   ├── common/                  — shared status/date/source-name mappers (StatusTone)
│   ├── navigation/AppRoot       — bottom nav + app-level Garmin login dialog + update-permission dialog
│   ├── screens/home             — last-weigh-in hero + latest-BP dashboard + Sync now
│   ├── screens/measurements     — BP page: source cards + one-line category-dot readings
│   ├── screens/settings         — Connections / Garmin Connect / Health Connect / About
│   ├── screens/devices          — add-source flow (guided pairing) + source detail
│   └── updates/AppUpdateUi      — the About "App updates" block, Home's update line, the permission dialog
├── devices/                     — pluggable blood-pressure sources
│   ├── api/ + SourceRegistry    — vendor-neutral BpSource seam
│   ├── store/                   — connected-sources state (atomic JSON)
│   ├── omron/ · ble1810/ · healthconnect/  — the three source drivers
├── health/                      — Health Connect sync core, both directions
│   ├── HealthConnectSource      — record reads + changes tokens (+ its record sink for writes)
│   ├── BodyMeasurementAggregator— correlates measurements into weigh-ins
│   ├── SyncEngine + SyncWorker  — one sync pass: foreground, ~3-hourly background, app open
│   ├── ReverseSync · ReverseRecordMapper · ReverseMetric · HcOriginPolicy
│   │                            — Garmin Connect → Health Connect: per-metric anchors, idempotent writes, loop guard
│   └── SyncAlerts · BloodPressureSync · HydrationSync · BleBpBackgroundSync
├── omron/                       — Omron M7 wire protocol, BLE transport, Room store
├── garmin/                      — DI OAuth2 auth (Keystore tokens), FIT builders,
│   │                             upload client, dedup journals, redacting logger
│   └── wellness/                — parsers of Garmin's HRV / sleep / VO2-max responses (keys-only digests)
├── update/                      — self-update from GitHub Releases: feed, downloader (SHA-256),
│                                  PackageInstaller session, state machine, 12-hour throttle, notifier
└── data/GarminRepository        — upload orchestration gateway + the wellness read seam (never throws)
```

Sync state is deliberately plain JSON in `filesDir` (no DataStore): `hc-sync-state.json` holds the weigh-in bookkeeping (changes token, last sync, processed record ids, the cached height) and `upload_journal.json` the time and weight of every uploaded weigh-in, `bp-sources.json` the connected sources (no readings), `reverse-sync-state.json` the recovery-metrics export's per-metric anchors, journal and counts (no values), `blood-pressure-sync.json` / `hydration-sync.json` the blood-pressure and hydration entries awaiting upload, and `ble1810-fingerprints/` the dedup fingerprints of standard-BLE monitors — which is why all of those except `bp-sources.json` and the export's state are excluded from cloud backup and device transfer like the blood-pressure database. The updater keeps its small bookkeeping (last check, pending release, the automatic-updates switch, a release the system refused to install) in one SharedPreferences file and the downloaded APK in the app's cache until it is installed. The only Room database in the app is the blood-pressure store, uniquely keyed by (timestamp, user slot, source) so device re-reads stay idempotent. See [CLAUDE.md](CLAUDE.md) for the full architecture notes.

### 🧰 Tech Stack

- **Kotlin** on Android (minSdk 26 / targetSdk 36, compileSdk 36), single-module Gradle build — wrapper 9.9.4, AGP 9.5.3, KSP 2.3.16, Compose plugin 2.5.0, kotlinx-coroutines 1.11.0, mockito-core 5.25.0
- **Jetpack Compose + Material 3** — the entire UI, with dynamic color on Android 12+ and a full dark scheme
- **Health Connect API** — reads seven body-composition record types via changes tokens; writes five recovery-metric record types (HRV, oxygen saturation, respiratory rate, VO2 max, skin temperature) with deterministic client record ids
- **Bluetooth LE (GATT)** — the Omron M7 Intelli IT over its proprietary channel ([docs/omron-protocol.md](docs/omron-protocol.md)) and standard Blood Pressure Service monitors ([docs/ble-1810-protocol.md](docs/ble-1810-protocol.md))
- **Official Garmin FIT SDK** — encodes weigh-ins into a `weight_scale` FIT file and blood-pressure readings into a `blood_pressure` FIT file
- **Room** — on-device blood-pressure history with a unique (timestamp, user-slot, source) index
- **WorkManager** — network-constrained ~3-hourly periodic sync with exponential backoff
- **Android Keystore (AES)** — DI OAuth2 tokens and BLE pairing keys encrypted at rest
- **PackageInstaller** — the in-app update from GitHub Releases behind the `ehg.selfUpdate` Gradle switch (`-Pehg.selfUpdate=false` strips it from a Google Play build)
- MVVM + LiveData, manual wiring, no DI framework — see [CLAUDE.md](CLAUDE.md) for the full architecture notes

### 🔧 Development

#### Prerequisites
- Android Studio with AGP 9 support (a current version)
- A JDK at `JAVA_HOME` — nothing in the build files fixes a minimum; the project is built and tested on JDK 25 locally and on Temurin 26 in CI (project toolchain: Gradle 9.9.4 / AGP 9.5.3)
- Android SDK API 36

#### Build Commands
```bash
# Debug build
./gradlew assembleDebug

# Release build (needs local app/release.keystore — gitignored)
./gradlew assembleRelease

# Google Play build: no updater, no install permissions (-Pehg.selfUpdate=false)
./gradlew assembleRelease -Pehg.selfUpdate=false

# Run the unit tests
./gradlew testDebugUnitTest

# Lint check
./gradlew lintDebug

# Build + install + launch on a connected device
./debug_setup.sh

# Runtime logs
adb logcat -s MainActivity MainViewModel SyncWorker
```

#### Debug Garmin Auth Spike (debug builds only)

Debug builds contain a hidden trigger that runs one live Garmin DI OAuth2 login and reports the result to logcat (release builds have no such trigger). Put `GARMINSPIKE_EMAIL` / `GARMINSPIKE_PASSWORD` / `GARMINSPIKE_MFA_CODE` into `~/.gradle/gradle.properties`, build, then **long-press the Garmin Connect status row** in Settings and watch `adb logcat -s MainActivity GarminAuth GarminHttp`. Remove the properties when done.

### 📚 Documentation

- [Project site](https://zamotkin.github.io/extrahealthgarmin/) — the showcase page (English and Russian)
- [Release Notes](RELEASE_NOTES.md) — version history
- [Privacy policy](docs/privacy-policy.md) — what the app reads, stores and transmits; published at <https://zamotkin.github.io/extrahealthgarmin/privacy-policy>
- [Debugging guide](docs/DEBUGGING_GUIDE.md) — logs, where to look, and how to read the Diagnostics rows
- [Google Play listing texts](docs/play/listing.md) — the store description in English and Russian
- [docs/omron-protocol.md](docs/omron-protocol.md) — reverse-engineered BLE/EEPROM protocol of the Omron M7 Intelli IT
- [docs/ble-1810-protocol.md](docs/ble-1810-protocol.md) — the standard BLE Blood Pressure Service (0x1810) as implemented by the second monitor source
- [docs/](docs/) — historical design and setup notes

### 🤝 Contributing

Contributions are welcome — see [CONTRIBUTING.md](CONTRIBUTING.md) for build, test and pull-request conventions.

### 📄 License

This project is licensed under the [MIT License](LICENSE) — free to use, modify and redistribute.

</details>
