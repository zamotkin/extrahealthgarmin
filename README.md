# Extra Health Garmin — Health Connect & blood-pressure monitor to Garmin Connect sync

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
- **🔐 Private by design**: readings never leave the phone except for the Garmin upload — the BLE pairing key is AES-encrypted in the Android Keystore, and the local database is excluded from cloud backups and device transfers

**Pairing an Omron** — pick the monitor in the add-source flow and choose your monitor user, then press and hold the monitor's Bluetooth button until `-P-` appears on the display and tap **Save**: confirm the pairing request on the phone, and behind a "Setting up the monitor" screen the app bonds with the monitor and programs its own key into it — the monitor confirms with `[OK]`, and the first read just works. No key is typed. The M7 Intelli IT pairs with **one app at a time**: if it is currently paired to Omron Connect, unpair it there first.

### 🎨 Unified Material 3 interface

One activity, one design system: the whole app is Jetpack Compose with Material 3 — **dynamic color** that follows your wallpaper on Android 12+ (a health-brand palette elsewhere), a full **dark theme**, and a three-tab layout:

- **Home** — a data-first dashboard: the last weigh-in as a large hero metric (weight, fat, BMI, time), the latest blood pressure as a quieter second metric (category dot included) when a reading exists, one quiet status line that only gets loud when something needs fixing, a transient sync outcome, and the single **Sync now** action
- **Measurements** — the single blood-pressure page (appears once a BP source is connected): a slim card per source with its latest reading and **Read now**, over day-grouped one-line readings with a colored AHA/ACC 2017 category dot and the time beside each value
- **Settings** — exactly four groups: **Connections** (blood-pressure sources listed inline by type name — "Omron M7 Intelli IT" over the raw BLE name as small service text — + **Add source**; everything per-source lives in its detail screen), **Garmin Connect** (sign in/out, status), **Health Connect** (permissions, backfill) and **About** (version, diagnostics tucked behind a disclosure)

### 📸 Screenshots

| Home | Settings |
| :---: | :---: |
| <img src="docs/screenshots/home.png" width="260" alt="Extra Health Garmin home — the last weigh-in as a large hero metric with fat and BMI when present, the latest blood pressure as a quieter second metric under it, one quiet status line and the Sync now button"> | <img src="docs/screenshots/settings.png" width="260" alt="Extra Health Garmin settings — the Connections group with the connected Omron M7 Intelli IT source and Add source, followed by the Garmin Connect and Health Connect groups"> |
| <img src="docs/screenshots/measurements.png" width="260" alt="Extra Health Garmin measurements — a card per connected blood-pressure source with its latest reading and Read now, over day-grouped one-line readings with colored AHA/ACC 2017 category dots and times"> | <img src="docs/screenshots/source-detail.png" width="260" alt="Extra Health Garmin source detail — Omron M7 Intelli IT title over the raw BLE name, device user, the automatic upload toggle, the read-right-after-each-measurement toggle with its explanation, sync mode and stored readings"> |

*Home — the data-first dashboard: last weigh-in hero, latest blood pressure, one quiet status line, one Sync now action.*

*Settings — exactly four groups; each connected source opens its own detail screen (sync mode, automatic upload, stored readings).*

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

On first sync the app backfills weigh-ins from the last 30 days; after that it picks up only new Health Connect records.

#### Usage

1. **Grant permissions** — in Settings → Health Connect, grant the read permissions for weigh-ins (and optionally blood pressure / hydration)
2. **Connect Garmin** — sign in once with your Garmin email, password and (if enabled) MFA code; tokens are refreshed automatically afterwards
3. **Add a blood-pressure source** — Settings → Connections → **Add source**: pick Omron M7 Intelli IT, a standard BLE monitor or Health Connect, and follow the pairing or grant steps
4. **Sync** — tap **Sync now** on Home (or let the ~3-hourly background sync or the pass on each app open do it); blood pressure syncs by itself once a source's automatic upload is on (in its detail screen) — the monitor is read on every app open and by each background pass while it is awake — and **Read now** on the Measurements tab stays for on-demand reads

### ⚠️ Limitations

- **Unofficial API** — the upload uses Garmin's DI endpoint (the wire contract of [garth](https://github.com/matin/garth) / python-garminconnect). Garmin can change or block it at any time.
- **garmin.com only** — Garmin Connect China (garmin.cn) accounts are not supported.
- **Background reads** — on some providers the Health Connect background-read permission cannot be granted; the periodic sync then quietly does nothing and manual foreground sync keeps working.
- **Omron support is model-specific** — the proprietary BLE readout is implemented for the Omron M7 Intelli IT (HEM-7361T); other Omron monitors are untested (standard-BLE Omron models work through the 0x1810 source).
- **Standard BLE monitors** — the 0x1810 source uses only the standard Blood Pressure Service profile; vendor-specific extensions are not decoded.
- **Right-after-measurement reads need Android 12+** — on Android 8–11, after a force-stop, or with Bluetooth off, readings wait for the next regular pass (every app open and the ~3-hourly background sync).

### 🔒 Privacy & Security

- The app **only reads** Health Connect data — it never adds, changes or deletes anything there.
- **Nothing is sent anywhere except Garmin Connect.** No analytics, no telemetry, no third parties.
- The weight-sync pipeline stores no measurement values — only record identifiers (for dedup) and sync bookkeeping (a changes token and a timestamp), in app-private storage. Blood-pressure readings are the one deliberate exception: they live in an app-private on-device database until uploaded, are excluded from cloud backups and device transfers, and are sent nowhere except Garmin Connect.
- The Garmin email and password exist only in memory during the login dialog and are never written to disk. The only persisted credentials are DI OAuth2 tokens, AES-encrypted with an Android Keystore key; the BLE pairing key is protected the same way.
- **Logs stay clean** — no log statement in any build variant prints a Bluetooth device address or a measurement value; a guard test enforces it.
- **Debug builds** log the HTTP exchanges of the Garmin traffic with every secret redacted (`Authorization` headers, password, MFA code, tokens → `<redacted>`); **release builds** log none of it.

<details>
<summary><b>🛠️ For developers</b></summary>

### 🏗️ Architecture

```
MVVM, single activity, Jetpack Compose (Material 3, dynamic color + dark theme)
├── ui/                          — the whole UI: Home / Measurements / Settings
│   ├── kit/                     — EhgTheme + shared components (HeroMetric, InfoNote…)
│   ├── common/                  — shared status/date/source-name mappers (StatusTone)
│   ├── navigation/AppRoot       — bottom nav + app-level Garmin login dialog
│   ├── screens/home             — last-weigh-in hero + latest-BP dashboard + Sync now
│   ├── screens/measurements     — BP page: source cards + one-line category-dot readings
│   ├── screens/settings         — Connections / Garmin Connect / Health Connect / About
│   └── screens/devices          — add-source flow (guided pairing) + source detail
├── devices/                     — pluggable blood-pressure sources
│   ├── api/ + SourceRegistry    — vendor-neutral BpSource seam
│   ├── store/                   — connected-sources state (atomic JSON)
│   ├── omron/ · ble1810/ · healthconnect/  — the three source drivers
├── health/                      — Health Connect weigh-in sync core
│   ├── HealthConnectSource      — record reads + changes tokens
│   ├── BodyMeasurementAggregator— correlates measurements into weigh-ins
│   ├── SyncEngine + SyncWorker  — one sync pass: foreground, ~3-hourly background, app open
│   └── SyncAlerts · BloodPressureSync · HydrationSync · BleBpBackgroundSync
├── omron/                       — Omron M7 wire protocol, BLE transport, Room store
├── garmin/                      — DI OAuth2 auth (Keystore tokens), FIT builders,
│                                  upload client, dedup journals, redacting logger
└── data/GarminRepository        — upload orchestration gateway (never throws)
```

Sync state is deliberately plain JSON in `filesDir` (no DataStore): weigh-in bookkeeping in `hc-sync-state.json`, connected sources in `bp-sources.json`. The only Room database in the app is the blood-pressure store, uniquely keyed by (timestamp, user slot, source) so device re-reads stay idempotent. See [CLAUDE.md](CLAUDE.md) for the full architecture notes.

### 🧰 Tech Stack

- **Kotlin** on Android (minSdk 26 / targetSdk 36, compileSdk 36), single-module Gradle build
- **Jetpack Compose + Material 3** — the entire UI, with dynamic color on Android 12+ and a full dark scheme
- **Health Connect API** — reads seven body-composition record types via changes tokens
- **Bluetooth LE (GATT)** — the Omron M7 Intelli IT over its proprietary channel ([docs/omron-protocol.md](docs/omron-protocol.md)) and standard Blood Pressure Service monitors ([docs/ble-1810-protocol.md](docs/ble-1810-protocol.md))
- **Official Garmin FIT SDK** — encodes weigh-ins into a `weight_scale` FIT file and blood-pressure readings into a `blood_pressure` FIT file
- **Room** — on-device blood-pressure history with a unique (timestamp, user-slot, source) index
- **WorkManager** — network-constrained ~3-hourly periodic sync with exponential backoff
- **Android Keystore (AES)** — DI OAuth2 tokens and BLE pairing keys encrypted at rest
- MVVM + LiveData, manual wiring, no DI framework — see [CLAUDE.md](CLAUDE.md) for the full architecture notes

### 🔧 Development

#### Prerequisites
- Android Studio with AGP 9 support (a current version)
- JDK 26 (project toolchain: Gradle 9.6.0 / AGP 9.4.1)
- Android SDK API 36

#### Build Commands
```bash
# Debug build
./gradlew assembleDebug

# Release build (needs local app/release.keystore — gitignored)
./gradlew assembleRelease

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

- [Release Notes](RELEASE_NOTES.md) — version history
- [docs/omron-protocol.md](docs/omron-protocol.md) — reverse-engineered BLE/EEPROM protocol of the Omron M7 Intelli IT
- [docs/ble-1810-protocol.md](docs/ble-1810-protocol.md) — the standard BLE Blood Pressure Service (0x1810) as implemented by the second monitor source
- [docs/](docs/) — historical design and setup notes

### 🤝 Contributing

Contributions are welcome — see [CONTRIBUTING.md](CONTRIBUTING.md) for build, test and pull-request conventions.

### 📄 License

This project is licensed under the [MIT License](LICENSE) — free to use, modify and redistribute.

</details>
