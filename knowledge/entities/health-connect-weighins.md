---
type: entity
title: health/ — the Health Connect sync core
status: current
generated: 2026-10-26
tags: [health-connect, sync]
---
**Responsibility.** Package `health/`: the weigh-in pipeline (HC → Garmin),
its state, background pass, alerts, the optional HC blood-pressure and
hydration pipelines, and — since 3.5.0 — the reverse export (Garmin Connect →
Health Connect, ADR-12; its own entity is `reverse-export.md`).

**Core classes.**
- `HealthConnectSource` — reads the seven record types; manages changes
  tokens (first run = 30-day backfill; expired token = range re-read since
  the last sync anchor). `HealthPermissions` pins the permission set. Since
  3.5.0 its flattening functions apply the loop guard: `toHcBloodPressure`
  and `toHcHydration` return null for a record this app wrote itself or
  Garmin Connect echoed back (`HcOriginPolicy`), and `recordSink()` hands out
  the `HealthConnectRecordSink` the reverse export writes through.
- `BodyMeasurementAggregator` — correlates same-time measurements into one
  weigh-in (anchor + companions; newest height cached so BMI survives); drops
  records whose `dataOriginPackage` is this app's own or Garmin Connect's
  (the same two-origin rule as `HcOriginPolicy`).
- `SyncEngine` — one pass: fetch → cache height → aggregate → dedup (against
  `SyncState.processedRecordIds`) → upload, mapping onto `SyncResult`
  (Idle/Uploaded/PartialUploaded/Retryable/LoginRequired).
- `SyncStateStore` — one JSON file `filesDir/hc-sync-state.json` (changes
  token, last-sync instant, processed-record-id set, cached height); atomic
  temp+rename writes. No DataStore anywhere in the app.
- `SyncWorker` — WorkManager ~3-hourly periodic pass over the same engine
  (network-constrained, exponential backoff; only Retryable asks for a retry)
  — the only background job in the app (ADR-07). Since 3.3.0 the same job
  also carries the BLE autosync phase (`BleBpBackgroundSync`, together with
  the pass on every app open); since 3.5.0 two more best-effort phases close
  the pass, each in its own guard so neither can fail the worker:
  `syncReverseExport(facade)` (after the BLE phase — a self-advertising
  monitor must not wait behind a first backfill; the outcome reaches only the
  log as `ReverseSyncResult.summary()`) and `checkForUpdate()` (a no-op in an
  off build; `runUpdatePhase` wraps the controller's automatic check). Both
  guards are in the companion, JVM-unit-testable like `mapSyncResult`.
- `SyncAlerts` — once-per-episode notifications for problems the user must
  fix (sign-in gone, HC revoked, records rejected, a day of failures,
  unused-app pause, battery optimization).
- `BloodPressureSync` — optional READ_BLOOD_PRESSURE, own changes token +
  `blood-pressure-sync.json`; uploads HC blood pressure as a FIT
  blood_pressure file (`GarminBloodPressureRepository`,
  `FitBloodPressureFileBuilder`); Garmin needs a pulse, so readings wait for
  the watch's heart rate at that minute (`dailyHeartRate`), max 24 h. Wrapped
  as a source by `HcBpSource` (CURRENT-only).
- `HydrationSync` — optional READ_HYDRATION, `hydration-sync.json` +
  `GarminHydrationRepository`; PUTs new entries to Garmin's daily log,
  remembers sent entries (35 d), compensates deletions/edits with negative
  logs; no backfill (Garmin cannot tell what is already counted).
- `HealthSyncFacade` / `RealHealthSyncFacade` / `HealthSyncWiring` — the UI
  seam (status, one pass, backfill, the optional passes, `lastWeighIn`) and
  the wiring point for every shared instance: `STATE_FILE_NAME`
  (`hc-sync-state.json`), `LOCK_FILE_NAME`, `BLOOD_PRESSURE_STATE_FILE_NAME`,
  `HYDRATION_STATE_FILE_NAME`, `BP_SOURCES_FILE_NAME`, and since 3.5.0
  `REVERSE_SYNC_STATE_FILE_NAME` (`reverse-sync-state.json`) with the
  process-wide memos `reverseSync` and `reverseRecordSink` (the engine's pass
  mutex is instance state, so the foreground pass and the worker share one
  engine; the gates and the UI's `ReverseOverview` ask one sink). The
  facade's reverse members — `syncReverse()`, `reverseBackfill(window)`,
  `reverseOverview()`, `setReverseEnabled`, `setReverseMetric` — carry inert
  defaults so existing fakes stay untouched; `ResolvingRecordSink` answers
  `UnavailableRecordSink` until Health Connect is installed, then keeps the
  real sink.

**Tests.** `SyncEngineTest`, `SyncStateStoreTest`, `SyncWorkerTest`,
`BodyMeasurementAggregatorTest`, `BloodPressureSyncTest`, `HydrationSyncTest`,
`SyncAlertsTest`, `HealthPermissionsTest`, and for the reverse members
`HealthSyncFacadeReverseTest`, `HcOriginPolicyTest`, `HealthConnectRecordSinkTest`
(the rest under `reverse-export.md`).
