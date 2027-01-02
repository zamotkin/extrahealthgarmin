---
type: entity
title: Reverse export — Garmin Connect recovery metrics into Health Connect
status: current
generated: 2027-01-02
tags: [health-connect, garmin, reverse-export, sync]
---
**Responsibility.** The opt-in second direction (ADR-12): reads five
nightly metrics the user's Garmin watch recorded — HRV, SpO2, respiration,
VO2 max, skin temperature — from the user's own Garmin Connect account
through the stored DI OAuth2 session and writes them into Health Connect
without duplicates and without ever feeding the forward syncs. Off until the
user turns a metric on. Files: `health/{ReverseMetric,ReverseSync,
ReverseSyncState,ReverseRecordMapper,HcOriginPolicy,HealthRecordSink,
HealthConnectRecordSink}.kt`, `garmin/wellness/*.kt`,
`data/GarminWellnessRemote.kt`; the read door is `GarminRepository.wellnessGet`.

**Key API.**
- `ReverseMetric` — the table: `writePermission`, `idPrefix`, `needsFeature`
  (skin temperature only); `ALL_WRITE_PERMISSIONS` = the manifest's five.
- `ReverseSync` — `sync()`, `backfill(window)`, `setEnabled`, `setMetric`,
  `status()`; one pass = `ReverseSyncResult(outcomes: Map<ReverseMetric,
  ReverseMetricOutcome>, passEpochMs)` with `isActive` and `summary()`
  (status names + counts, the only logged form). Constants:
  `DEFAULT_BACKFILL_DAYS = 30`, `OVERLAP_DAYS = 2`, `PAUSE_BETWEEN_DAY_REQUESTS_MS = 1000`,
  `MAX_DAY_REQUESTS_PER_PASS = 60`, `BACKFILL_MAX_DAYS = 365`.
- `ReverseMetricStatus` — OK, NO_DATA, NOT_ENABLED, PERMISSION_MISSING,
  UNAVAILABLE, LOGIN_REQUIRED, RATE_LIMITED, SKIPPED, RETRYABLE, SCHEMA_MISMATCH,
  WRITE_FAILED; `ReverseMetricOutcome(status, written, detail)`;
  `ReverseMetricStats(writtenTotal, lastSuccessEpochMs, lastError, lastDigest)`.
- `ReverseSyncState(enabled, metrics, anchors, journal, stats, lastPassEpochMs)`
  with `withMetric` (turning a metric on also turns the master switch on),
  `withEnabled`, `withJournaled` (`JOURNAL_LIMIT = 400` newest dates),
  `withAnchor`, `withWritten`; `ReverseSyncStateStore` (`load`/`save`/`update`)
  and `FileReverseSyncStateStore` over `reverse-sync-state.json`
  (`HealthSyncWiring.REVERSE_SYNC_STATE_FILE_NAME`) — atomic temp+rename under
  a lock; a missing, corrupted or older-layout file loads the default state
  (the client ids keep a fresh backfill from duplicating anything).
- `ReverseRecordMapper` — `hrv`, `spo2`, `respiration`, `vo2Max`,
  `skinTemperature` (each takes the pass's `now` and returns null for a value
  it cannot write, or for a record its time would lie after `now` — Health
  Connect refuses a record time in the future; the start and the end of the
  skin-temperature interval alike), `clientId`/`vo2ClientId`, `recordVersion`
  (the epoch day), `dayStart` (date-only values are stamped at the start of
  their calendar date, the zone's first valid instant of that day), `offsetAt`,
  `forInsert` (`MAX_INSERT_BATCH = 1000`), the range constants
  (`HRV_RANGE_MILLIS 1..200`, `SPO2_RANGE_PERCENT 0..100`,
  `RESPIRATION_RANGE_PER_MINUTE 0..1000`, `VO2_MAX_RANGE 0..100`,
  `SKIN_DELTA_RANGE_CELSIUS -30..30`; zero is no measurement where the range
  starts at zero), `GARMIN_WATCH = Device(TYPE_WATCH, "Garmin")`.
- `HealthRecordSink` — `grantedWritePermissions()`, `isMetricAvailable(metric)`,
  `insert(records): Boolean` (false = a chunk was refused; the caller must not
  advance its anchor). `HealthConnectRecordSink(client)` the production
  adapter; `UnavailableRecordSink`/`ResolvingRecordSink` in `HealthSyncFacade.kt`.
- `HealthSyncFacade` — `syncReverse()`, `reverseBackfill(window)`,
  `reverseOverview(): ReverseOverview?`, `setReverseEnabled`, `setReverseMetric`
  (inert defaults on the interface; production bodies in `RealHealthSyncFacade`).
  `ReverseOverview(state, access)` exposes `activeMetrics`, `blockedMetrics`,
  `needsAttention`; `reverseOverviewOf(state, sink)` computes `access` through
  the engine's own sink so the UI and a pass agree on "active".
- `HcOriginPolicy.isReadable(originPackage, ownPackage)` — false for this
  app's own package and for `GARMIN_CONNECT_PACKAGE`; applied in
  `toHcBloodPressure`, `toHcHydration` and (as the same two-origin rule on the
  raw records) in `BodyMeasurementAggregator`.
- `garmin/wellness/` — `GarminWellnessPaths.hrvRange/vo2MaxRange/sleepNight/chunks`
  (`RANGE_CHUNK_DAYS = 28`); `GarminHrvDaily.parse`, `GarminSleepNight.parse`,
  `GarminVo2MaxDaily.parse` → `WellnessParseResult.Parsed/NoData/UnexpectedShape(digest)`;
  `WellnessJson.parseJson` (HTML/malformed → `GarminConnectionError`),
  `isEmptyBody`, `digestOf` (keys and JSON types only), `parseCalendarDate`;
  `WellnessRemote.get(path): WellnessReply` (`Ok(body)`, `NoData`, `LoginRequired`,
  `RateLimited`, `Unavailable(reason)`).

**Seams.** `WellnessRemote` (production: `data/GarminWellnessRemote` over the
memoized `GarminRepository`), `HealthRecordSink`, `ReverseSyncStateStore`,
the injected `Clock` and `pause` lambda, `Dispatchers` inside the repository.
Process-wide memos in `HealthSyncWiring`: `reverseSync` (the engine's pass
mutex is instance state — the foreground pass and the worker must share one
engine) and `reverseRecordSink`. The pass never sees a token, an HTTP code or
an exception: every transport outcome is a `WellnessReply` variant.

**Flow.** Triggers: `MainViewModel.startSync` (after the hydration phase),
the resume-throttled pass, `SyncWorker.syncReverseExport` (after the BLE
phase). `Pass.run()`: master switch and selection → `gate()` per selected
metric (permission, then record support) → range metrics (HRV, then VO2 max)
in 28-day chunks → the shared sleep-night walk (SpO2, respiration, skin
temperature; one request per due date, ≤ 60 per pass) → `finish()` stamps the
stats and the pass time. A date or chunk is journaled and its anchor moves
only once its request completed; yesterday and today are never journaled (the
2-day overlap re-reads them — which is what writes a value the clock was still
ahead of); one metric's failure ends only that metric — an exception thrown
while a reply is handled for it (parsing, mapping, inserting) too, as
`RETRYABLE` with the exception's class as detail and its anchor and journal
untouched (`isolated`); `LOGIN_REQUIRED` and `RATE_LIMITED` end the whole pass
where they happen — every
date or chunk whose request completed before that keeps its anchor and journal
(`persist()` after each), and the next pass resumes from there. A 429 is
reported for the metrics of the refused request alone; the metrics not requested
yet end `SKIPPED` and keep their anchor, journal and statistics.

**Tests.** `ReverseSyncTest`, `ReverseSyncStateTest`, `ReverseMetricTest`,
`ReverseRecordMapperTest`, `HcOriginPolicyTest`, `HealthConnectRecordSinkTest`,
`HealthSyncFacadeReverseTest`, `GarminWellnessRemoteTest`, `MainViewModelReverseTest`,
`ReverseStatusUiTest`, `GarminHrvDailyTest`, `GarminSleepNightTest`,
`GarminVo2MaxDailyTest`, `GarminWellnessPathsTest`, `WellnessJsonTest`,
and `NoSensitiveDataInLogsTest`'s field-name coverage of the parsers and
the mapper.
