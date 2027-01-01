---
type: overview
title: Extra Health Garmin — project overview
status: current
generated: 2026-10-26
tags: [android, health-connect, garmin, kotlin]
---
Extra Health Garmin (v3.5.0 — bump this line with each release) is a single-module Android app (Kotlin, minSdk 26,
targetSdk 36, compileSdk 36) that moves personal health data between Health Connect and the user's own
Garmin Connect account in both directions, and keeps itself current from GitHub Releases.

**Pipelines:**
1. **Weigh-ins (Health Connect → Garmin).** `health/` reads seven HC record
   types (weight, body fat, bone mass, lean body mass, body water, BMR,
   height), correlates same-time measurements into one weigh-in
   (`BodyMeasurementAggregator`), dedups and uploads as a FIT weight_scale
   file. Foreground "Sync now" via `HealthSyncFacade`; background via the
   WorkManager `SyncWorker` (~3 h, network-constrained).
2. **Blood pressure (pluggable sources → Room → Garmin).** `devices/` defines
   the vendor-neutral `BpSource` seam; three sources ship: the Omron M7
   Intelli IT proprietary BLE stack, the standard BLE Blood Pressure Service
   0x1810, and Health Connect (singleton). `SourceReadUseCase` reads into the
   Room store in `omron/data/` (idempotent by a unique
   (timestamp, userSlot, sourceId) index); `BpSyncCoordinator` uploads a
   user slot as one `blood_pressure.fit` batch. BLE sources with automatic
   upload on are also read unattended — by the ~3-hourly `SyncWorker` pass
   and a pass on every app open (`BleBpBackgroundSync`), whenever the
   monitor is awake; on Android 12+, a per-source opt-in ("Read right after
   each measurement") has the system itself wake the app (`devices/presence/`)
   when the monitor starts broadcasting after a measurement, running the same
   pass.
3. **Hydration (Health Connect → Garmin).** `HydrationSync` PUTs new HC
   hydration entries to Garmin's daily log, remembering sent entries (35 d)
   and compensating deletions/edits with negative logs; no backfill.
4. **Recovery metrics (Garmin Connect → Health Connect, opt-in; ADR-12).**
   `health/ReverseSync` reads five nightly metrics the user's Garmin watch
   recorded — HRV, SpO2, respiration, VO2 max, skin temperature — through the
   stored Garmin session (`garmin/wellness` parsers over
   `GarminRepository.wellnessGet`) and writes them into Health Connect via the
   `HealthRecordSink`, one isolated run per metric over its own anchor and
   journal, with deterministic client record ids so nothing is written twice.
   Off until the user turns a metric on; runs from "Sync now", the resume pass
   and the worker's passes. Every forward reader excludes records this app or
   Garmin Connect wrote (`HcOriginPolicy`), so nothing loops back.
5. **Self-update (GitHub Releases → the installed app; ADR-13).** `update/`
   checks `api.github.com` for the latest release at most once per 12 hours
   (app open, background pass), verifies the `.apk` asset's SHA-256 against
   the digest GitHub publishes and installs it through a `PackageInstaller`
   session — by itself, from the background only, once the user allowed the
   app to install apps; before that it announces and waits for a tap. Stripped
   from every Google Play build by `-Pehg.selfUpdate=false`.

**App shape.** Single activity, no fragments, no XML layouts: the whole UI is
Jetpack Compose under the shared `EhgTheme` — `MainActivity.setContent` →
`ui/navigation/AppRoot` (Scaffold + bottom nav Home / Measurements / Settings;
Measurements renders only while at least one BP source is connected, epic R8).
MVVM: ViewModels own logic (LiveData bridged via observeAsState), Composables
render and forward taps. Manual wiring, no DI framework
(`HealthSyncWiring`, `UpdateWiring`, `*ViewModelFactory`).

**Key state.** Weigh-in sync state is one JSON file (`hc-sync-state.json`);
connected BP sources live in `bp-sources.json`; the reverse export's
per-metric anchors, journal and stats in `reverse-sync-state.json`; BP rows in
the only Room database (`blood_pressure.db`); the updater's small bookkeeping
in the `app-update` SharedPreferences file. Garmin DI OAuth2 tokens and the
Omron pairing key are AES-encrypted in the Android Keystore. The updater holds
no credential at all.

Deeper detail: ADRs in `adr/`, entities in `entities/`, and the repo map in
`CLAUDE.md` at the project root.
