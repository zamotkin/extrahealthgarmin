---
type: adr
title: ADR-12 Reverse export — Garmin Connect recovery metrics into Health Connect
status: accepted
generated: 2027-01-02
tags: [health-connect, garmin, reverse-export, sync]
---
## Context
Garmin Connect shares only steps, pulse, sleep, weight and workouts with
Health Connect; the nightly recovery and physiology metrics a Garmin watch
records — heart-rate variability, blood oxygen, respiration, VO2 max and skin
temperature — never reach the apps that read Health Connect. The owner asked
for a reverse export of exactly those five (2027-01-01). Nothing in the app
wrote to Health Connect before; the forward pipelines were read-only, and
Garmin Connect — with its own Health Connect sharing enabled — echoes what the
app uploads back into Health Connect, which the weigh-in aggregator already
excluded by origin.

Research (2027-01-01, over the garth 0.8.0 sdist and its recorded cassettes,
cyberjunky/python-garminconnect, florianpasteur/garmin-connect and
tcgoertz/GarminDB) settled the sources: the host is `connectapi.garmin.com`
with a Bearer session — the one `GarminAuthClient.apiGet` already used. The
HRV range body is `{"hrvSummaries":[{calendarDate, lastNightAvg, …}]}` (no
5-minute series on the range endpoint; no data is HTTP 204). The sleep call
`/sleep-service/sleep/dailySleepData?date=…` carries `dailySleepDTO` with
`sleepStartTimestampGMT`/`sleepEndTimestampGMT` (epoch ms),
`averageSpO2Value`, `averageRespirationValue`, and at the top level
`skinTempDataExists`/`avgSkinTempDeviationC` — no data is `dailySleepDTO.id ==
null`. VO2 max `/metrics-service/metrics/maxmet/daily/{start}/{end}` is inferred
to be a top-level array whose elements carry `generic` (running) and `cycling`
objects with `vo2MaxPreciseValue`/`vo2MaxValue` — no cassette records that
endpoint, so the parser accepts three roots (that array, an object holding a
`metrics` array, a single element object), and the live check on the owner's
phone settles which one Garmin serves. `{start}/{end}` ranges are
inclusive; 28 days per request is a convention of three independent clients;
`*Local` fields are local wall-clock encoded as UTC and never instants. On
the Health Connect side, connect-client 1.1.0 carries all five record
classes (`SkinTemperatureRecord` behind `FEATURE_SKIN_TEMPERATURE`), inserts
are idempotent per `clientRecordId` with the higher `clientRecordVersion`
winning, batches are transactional and at most 1000 records, and reads'
`dataOriginFilter` is an include-only allowlist.

## Decision
- **Five metrics, one switch each, off by default.** `ReverseMetric` is the
  table: HRV (nightly RMSSD, `hrvSummaries[].lastNightAvg`), SpO2 and
  respiration (the sleep call's nightly averages), VO2 max (running and
  cycling, the precise estimate over the rounded one) and skin temperature
  (the nightly deviation only — Garmin reports no absolute value and no
  baseline is invented). A metric is fetched and written only while the master
  switch is on, its own switch is on, its `WRITE_*` permission is granted and
  Health Connect supports the record on the device — the gates run in that
  order and a gated-out metric costs no request. The master switch only
  reveals the metric switches and asks for no permission while no metric is
  selected (the facade probes nothing while the export is off, so there is
  nothing to filter by); turning a metric on requests
  exactly its own write permission (`ReverseMetricTest` pins the set against
  the manifest and the connect-client strings, and that no forward permission
  set contains one).
- **Parsers next to the existing pure-JVM Garmin parsers** (`garmin/wellness/`):
  one file per source, `org.json`, tolerant of unknown keys, each returning
  `WellnessParseResult` — `Parsed`, `NoData` (204, an empty or `null` body,
  404, a night without `id`) or `UnexpectedShape(digest)` where the digest
  names keys and JSON types only (≤ 300 chars). An HTML body (Cloudflare) or
  malformed JSON is not a parse result: it throws `GarminConnectionError` and
  stays retryable, like the weigh-in parsers. Only `*GMT` fields and epoch
  milliseconds are read as instants.
- **The sync core in `health/`, the shape of `BloodPressureSync`/`HydrationSync`:**
  `ReverseSync` runs one isolated pass per metric over that metric's own anchor
  and journal in `reverse-sync-state.json` (atomic temp+rename, read-modify-write
  `update` so the settings and the pass never clobber each other's fields). A
  date or chunk is journaled and the anchor moves only once its request
  completed; a failure of one metric never fails or delays another or moves
  its anchor; only a rejected session or HTTP 429 ends the whole pass, and a
  429 is reported for the metrics of the refused request alone — the metrics
  not requested yet are `SKIPPED` and keep their anchor, journal and figures.
  An exception thrown while a request's result is handled for a metric
  (parsing, mapping, inserting) ends that metric alone as `RETRYABLE` with
  the exception's class as detail, its anchor and journal where the last
  completed request left them (the live check of 2027-01-02: a record the
  platform refused failed every selected metric before this rule).
  Range reads come in inclusive 28-day chunks; the three sleep-derived metrics
  share one request per date with a 1 s pause between requests (≤ 60 night
  requests per pass). First pass backfills 30 days; yesterday and today are
  re-read through a 2-day overlap and never journaled; `backfill(window)`
  resets the selected metrics' anchors (≤ 365 days).
- **Idempotent writes.** `ReverseRecordMapper` builds every record with a
  `clientRecordId` derived from the metric and the source date alone (for
  VO2 max the sport too — running or cycling:
  `garmin-hrv-<yyyyMMdd>`, `garmin-vo2max-<running|cycling>-<yyyyMMdd>`, …),
  `clientRecordVersion` = the epoch day, the zone offset in force at the
  instant (date-only values stamped at the start of their calendar date, the
  zone's first valid instant of that day), and
  `Metadata.autoRecorded(Device.TYPE_WATCH, "Garmin", …)` — Health Connect's
  own rule that a later write with the same id and a higher version replaces
  the earlier record makes re-reads and backfills free of duplicates. Values
  outside the record type's range are skipped, never thrown (the constructors
  throw), and so is a record whose time would lie in the future: Health
  Connect refuses one (API 34+ throws from the record constructor), so every
  mapper takes the pass's `now` and returns null for a record it would stamp
  after it — the start or the end of an interval alike. The start-of-day
  stamp keeps the day's own values behind the clock; what is still ahead
  (today's skin temperature without a sleep window spans a day that ends
  tomorrow at midnight) is written by a later pass, since the two trailing
  days are re-read every pass and never journaled. Skin temperature is one
  interval record per night — the `*GMT` sleep window, else the calendar
  day — with one delta at the midpoint, `baseline` null, wrist.
- **A write seam, not a second client wrapper.** `HealthRecordSink`
  (`grantedWritePermissions`, `isMetricAvailable`, `insert` in ≤ 1000-record
  chunks) is faked in engine tests; `HealthConnectRecordSink` is the adapter
  over `HealthConnectSource`'s client; `HealthSyncWiring.reverseRecordSink`
  is the process-wide memo so the engine's gates and the UI's `ReverseOverview`
  ask the same sink. The order is the contract: a permission is never probed
  by writing and catching `SecurityException`.
- **Garmin is read through the stored session, never a second login.**
  `GarminRepository.wellnessGet(path)` is the one door (no token →
  `LoginRequired`; 404 → `NoData`; a rejected token → tokens cleared,
  `LoginRequired`, exactly like the upload path; 429 → `RateLimited`; else
  `Unavailable`); `data/GarminWellnessRemote` is its one-line `WellnessRemote`
  adapter, so the engine never sees a token, the sign-out gate or the
  repository type. Rotated tokens are saved unless already reported — a read
  that answers 404 or 429 after a refresh keeps its rotated pair.
- **Triggers.** The pass runs from "Sync now" (`MainViewModel.startSync`, after
  the hydration phase), the resume-throttled foreground pass, the periodic
  `SyncWorker` and the app-open pass — in the worker after the BLE phase, so a
  self-advertising monitor never waits behind a first backfill — and only when
  at least one metric passes its gates. `CancellationException` is rethrown
  (ADR-09); nothing else escapes to the worker or the UI.
- **Loop prevention, pinned.** `HcOriginPolicy.isReadable(origin, own)` is the
  guard the blood-pressure and hydration mappers apply; the weigh-in aggregator
  applies the same two-origin rule to its raw records. A record written by this
  app's own package or by Garmin Connect's never enters a forward sync
  (`HcOriginPolicyTest` for all three readers, `BodyMeasurementAggregatorTest`).
  The export writes only record types no forward pipeline reads.
- **Logs and status.** `ReverseSyncResult.summary()` is the only thing logged —
  `HRV=OK(3), SPO2=SCHEMA_MISMATCH`, status names and counts; the per-metric
  stats in the state file (`writtenTotal`, `lastSuccessEpochMs`, `lastError`,
  `lastDigest`) feed Diagnostics. `NoSensitiveDataInLogsTest` covers the
  parsers' and the mapper's field names.

## Rejected alternatives
- **The spec's endpoints verbatim** (`/hrv-service/hrv/{date}`,
  `/wellness-service/wellness/daily/spo2/{date}`, `/wellness-service/wellness/daily/respiration/{date}`,
  skin temperature from `/wellness-service/wellness/dailySleepData/{displayName}`) —
  unverified or obsolete shapes: the recorded sleep body has no
  skin-temperature key, `spo2List`, `onDemand` and `respirationValuesMap`
  appear in no source. Do not revisit unless the live check shows the chosen
  sources are empty on the owner's account.
- **Per-sample series for every metric** (5-minute HRV, epoch respiration,
  single SpO2 readings) — one request per night for HRV, an inferred
  respiration shape, SpO2 singles that may be always null, hundreds of
  records per night: out of proportion for v1. Single SpO2 readings stay an
  optional later tier behind the same idempotent writer.
- **A `BodyTemperatureRecord` fallback where `SkinTemperatureRecord` is
  unavailable** (owner, 2027-01-01) — readers would mistake skin for body
  temperature; the metric is shown as unavailable instead.
- **The alpha `connect-client` 1.2.0 for Android 13 skin temperature** — an
  alpha library in a release for one metric on a shrinking Android version;
  1.1.0 already carries all five classes, and on Android 13 and below the
  metric is simply unavailable.
- **A second `HealthConnectClient` wrapper for writes** — one client wrapper
  (`HealthConnectSource`) with a record sink keeps the permission and feature
  reads in one place; the seam exists for the engine's tests, not for a
  second client.

## Evidence
- Garmin Connect web API shapes: garth 0.8.0 cassettes
  (`test_daily_hrv.yaml`, `test_daily_hrv_no_results.yaml`,
  `test_daily_sleep_data_get.yaml`) and the three independent clients, spot-checked
  by the orchestrator in the local evidence files (epic research, 2027-01-01).
- Health Connect client 1.1.0: the Maven sources jar and developer.android.com
  — the five record classes, `FEATURE_SKIN_TEMPERATURE` (Android 14 with SDK
  extension ≥ 13, never on 13 and below with 1.1.0), the insert-precedence rule
  ("whichever record with the higher clientRecordVersion takes precedence"),
  the 1000-record transactional batches, `Metadata.autoRecorded`, and the
  guidance that imported data is attributed with recording method and device
  and that data read from Health Connect is not written back.
- The unit suite: `GarminHrvDailyTest`, `GarminSleepNightTest`,
  `GarminVo2MaxDailyTest`, `GarminWellnessPathsTest`, `WellnessJsonTest`
  (normal data, each empty form, unknown keys, chunking); `ReverseRecordMapperTest`
  (stable ids, versions, offsets, the DST zone and its midnight gap, the
  start-of-day stamp, no record after the clock, out-of-range values skipped);
  `ReverseSyncTest` (per-metric isolation, an anchor unchanged after a failed
  metric or a refused record, a night ahead of the clock written by the next
  pass, the 30-day first backfill, an overlap re-read writing no duplicate,
  the pause between day requests, 429 ending the pass); `ReverseSyncStateTest`,
  `ReverseMetricTest`, `HcOriginPolicyTest`, `HealthConnectRecordSinkTest`,
  `HealthSyncFacadeReverseTest`, `GarminWellnessRemoteTest`, `MainViewModelReverseTest`,
  `ReverseStatusUiTest`.

## Consequences
- The app writes to Health Connect for the first time: the manifest declares
  five optional `WRITE_*` permissions, the privacy policy, the in-app rationale,
  the Play declaration and the README describe the writes, and the "only reads"
  claim is gone everywhere (`DocumentationConsistencyTest` pins the policy).
- Adding a metric is one `ReverseMetric` entry, one parser, one mapper
  function and one permission in the manifest (`ReverseMetricTest` fails until
  all four agree).
- On Android 13 and below skin temperature shows as unavailable; the other
  four metrics work from Android 8.
- A pass costs a handful of requests once the backfill is done (the two
  trailing days per metric); a first backfill is about 34 Garmin reads with
  one-second pauses, which is why the worker reads the BLE monitors first.
- The live check on the owner's phone with a real Garmin account is the
  release gate for the export (the `RELEASE-GATE: LIVE-CHECK` line of the
  3.5.0 release notes); the unit tests prove the shapes recorded in the
  cassettes, not what a given account populates.
