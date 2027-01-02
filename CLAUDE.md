# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Commands

Single-module Android app (Kotlin, Gradle wrapper). minSdk 26 / targetSdk 36 / compileSdk 36.

```bash
./gradlew assembleDebug                # debug APK
./gradlew assembleRelease              # release APK (needs local app/release.keystore — gitignored)
./gradlew assembleRelease -Pehg.selfUpdate=false   # Google Play build: no updater, no install permissions
./gradlew testDebugUnitTest            # all unit tests (JUnit4 + Mockito + coroutines-test + HC fakes + MockWebServer)
# Single class / single method:
./gradlew testDebugUnitTest --tests "com.zamotkin.extrahealthgarmin.health.SyncEngineTest"
./gradlew testDebugUnitTest --tests "com.zamotkin.extrahealthgarmin.garmin.UploadJournalTest.*"
./gradlew lintDebug
./debug_setup.sh                       # build + install + launch debug APK on the connected device
adb logcat -s MainActivity MainViewModel SyncWorker   # runtime logs (per-class TAGs)
```

App version: `versionCode`/`versionName` in `app/build.gradle`.

## Architecture

Extra Health Garmin syncs body-composition weigh-ins from **Health Connect** into **Garmin Connect**,
collects blood-pressure readings from pluggable sources (Omron M7 Intelli IT over BLE, the
standard BLE Blood Pressure Service 0x1810, Health Connect) into a Room database, uploading them to
Garmin Connect as one `blood_pressure.fit` batch, and — since 3.5.0 — runs a **reverse export**
(opt-in) that reads five nightly recovery metrics (HRV, SpO2, respiration, VO2 max, skin
temperature) from Garmin Connect and writes them into Health Connect without duplicates (ADR-12),
plus an in-app **self-update from GitHub Releases** behind the `ehg.selfUpdate` Gradle switch that
a Google Play build turns off (ADR-13). Single activity, no fragments, no XML layouts —
the whole UI is Jetpack Compose under the shared `EhgTheme`: `MainActivity.setContent` →
`ui/navigation/AppRoot`. MVVM: ViewModels own the logic (LiveData bridged via `observeAsState`),
Composables render and forward taps. No DI framework — wiring is manual in `HealthSyncWiring.facade` /
`*ViewModelFactory`. The stateful collaborators whose guards are instance- or class-scoped are shared
process-wide through memoized accessors and must never be constructed directly: the Room database
(`BloodPressureDatabase.get`), the connected-source store and the `GarminRepository`
(`HealthSyncWiring.connectedSourceStore` / `HealthSyncWiring.garminRepository`) — a second instance
of any of them silently disables its lock (bug tefal2garmin-szf).

Packages under `app/src/main/java/com/zamotkin/extrahealthgarmin/`:

- `ui/` — the Compose UI (epics tefal2garmin-app-redesign-v3 + minimalist-ui-restructure; `ui/omron`
  and `res/layout` are gone). `ui/kit/theme/EhgTheme` is the single design-token source (dynamic
  color on Android 12+, a health-brand fallback palette, full dark scheme); `ui/kit/components` the
  shared widgets (EhgButton with `destructive=`, HeroMetric, CategoryDot, InfoNote, DestructiveRow,
  SectionCard, SectionHeader with `subtle=`, StatusRow, EmptyState…). `ui/common/` is the shared
  mapper layer (`hcStatusLineUi`/`garminStatusLineUi` returning `StatusLineUi` with a `StatusTone`,
  `BloodPressureCategory.classify` — the AHA/ACC 2017 category behind every dot, `sourceNameUi`
  returning `SourceNameUi` (the type's human name over the raw BLE identity via
  `sourceServiceIdentity`), `reverseHomeUi` mapping the facade's `ReverseOverview` onto Home's
  one reverse-export line (`ReverseHomeUi`; null while the export's master switch is off),
  `updateStatusUi` mapping every `UpdateState` onto one status line + one action
  (`UpdateStatusUi`), DateTimeFormat's date/time formatters) that Home, Measurements and
  Settings render alike.
  `ui/navigation/AppRoot` owns the Scaffold + bottom nav (Home / Measurements / Settings —
  Measurements renders only while at least one BP source is connected, epic R8), the app-level
  Garmin login dialog (`GarminLoginDialog` + `LoginDialogVisibility`), opened over whichever tab is
  active from the Settings sign-in entry or a LoginRequired pass, and — when `UpdateWiring.updates`
  answers non-null — the updater's one-time permission dialog (`ui/updates/AppUpdatePermissionDialog`,
  shown while the state is `NeedsPermission`; its launcher stays registered for the whole app
  root so the answer arrives after a process rebuild, and the continuation runs in
  `UpdateWiring.manualTriggerScope`). `ui/screens/home` — the data-first
  dashboard: the last weigh-in as a bare `HeroMetric` (tabular figures, the read-only
  `MainUiState.lastWeighIn` projection of `HealthSyncFacade.lastWeighIn`), the latest blood
  pressure as a quiet second metric under it (leading `CategoryDot`, rendered only while a
  reading exists — `MainUiState.lastBloodPressure`), one quiet status line
  (ok nearly invisible, problems loud, via the shared mappers), a transient ~9 s upload outcome
  (pure UI state) and "Sync now" (backed by `MainViewModel` at `ui/`), plus two more quiet lines
  that render only when they have something to say: `AppUpdateLine` while an update waits for the
  user (`Available`/`NeedsPermission`; it opens Settings and its action is the notice's tap) and
  the reverse export's line while the export is on (`ReverseHomeLine`: quiet — the metrics that
  can sync and when the export last ran; the status area's loud problem presentation for
  `NONE_CAN_SYNC` and `NEEDS_ATTENTION`); `ui/screens/measurements` —
  the single BP page: one slim card per connected source (two-level name, last-reading hero,
  "Read now", transient read status) over the day-grouped readings list of one-line rows
  (leading `CategoryDot`, time, sys/dia + pulse, MOV/IHB badges — no per-row source name or sync
  state); `ui/screens/settings` —
  exactly four groups: Connections (source rows inline + "Add source"), Garmin Connect,
  Health Connect (permission launchers, backfill picker, the reverse-export block
  "From Garmin to Health Connect" — a master switch (the only row while the export is off; turning
  it on reveals the metric rows and asks for nothing while no metric is selected), one
  switch per metric with its hint (`ui/common/ReverseSettingsUi`: `reverseBlockUi` →
  `ReverseBlockUi`/`ReverseMetricRowUi`, ok / needs permission / denied / unsupported / failed;
  an unselected metric without its permission shows "needs permission" too, so a fresh user sees
  on every row what its tap will ask for),
  **Backfill from Garmin** reusing the weigh-in picker's 1/7/30-day
  windows under its own title; turning a metric on requests exactly its own write permission —
  and bp/hydration notes as collapsible
  InfoNotes whose tap-to-allow stays visible while ungranted) and About (version, the
  **App updates** block — `ui/updates/AppUpdateBlock`: automatic-updates switch, hint, status
  line, one action button; absent in an off build — diagnostics
  behind a collapsed InfoNote: journal sizes, last sync, per-metric reverse-export rows
  (`reverseDiagnosticRows` → `ReverseDiagnosticRow`: written, last success, last error, plus
  the keys-only digest as a small line after a schema mismatch) and the updater's two rows —
  last automatic check, last error); `ui/screens/devices` — the add-source flow (type picker → BLE
  scan/pair or HC grant → **Save**; for an auto-key type Save first runs the "Setting up the
  monitor" guided-pairing pass — the app bonds with the monitor and programs its key via
  `OmronPairingSession` — and the row is persisted only when that pass succeeds) and the source
  detail (sync mode, user slot, autosync toggle,
  "Stored readings" deletes, remove) — the separate source-list screen is gone.
- `devices/` — the vendor-neutral BP-source seam (epic R2: adding a source type = driver/adapter +
  one registration, no core surgery). `api/` holds the contracts (`BpSource` — never-throwing
  `read`, `BpSourceType` with Ble/Singleton shapes, `SourceCapabilities`, `SourceReadResult`
  variants incl. the terminal `KeyRejected`, and `BleSourceScanner` — the add-source scan seam);
  `SourceRegistry` is a plain map (no reflection); `store/ConnectedSourceStore`
  persists `bp-sources.json` (one row per source: type, name/address, pairing-key ref, user slot,
  sync mode, autosync, watch-presence flag, last-read anchor, full-read-fallback flag) with
  row-atomic `update` under a class-level file lock;
  `omron/OmronBleSource`, `ble1810/` (standard 0x1810 driver + fingerprint journal for clock-less
  records) and `healthconnect/HcBpSource` (wraps the existing `BloodPressureSync` pass) are the
  three registered types. `SourceReadUseCase.read` is the production caller: a process-wide
  per-source mutex (the lock map lives in the companion, so the tab's and the background pass's use
  case instances still serve one monitor one session at a time),
  plan from the stored row, the epic-R4 user-slot ingestion filter, idempotent store via
  `OmronBpRepository` (insert-ignore). Stabilized read protocol: a Current plan is flagged
  `fullReadFallbackPending` BEFORE it runs (a pass killed by cancellation or process death gets
  its window re-read as History next time); the anchor advance and the flag clear happen only
  after `StoreResult.success` confirmed Room holds the rows; a `DeferredCommitSource` (the 0x1810
  fingerprint journal) commits its dedup state only after the same confirmation.
  `presence/` is the device-presence trigger path (epic tefal2garmin-w48): `PresenceWatchPolicy`
  picks the watched rows (BLE sources with autosync and the per-source `watchPresence` flag on,
  nothing when the system cannot observe presence), `PresenceWatchAvailability.isSupported` gates
  the feature on API 31+, the `android.software.companion_device_setup` system feature and the
  presence permission, and `MonitorPresenceService` (the manifest-declared
  `CompanionDeviceService`) turns every system "appeared" callback — the String (31–32),
  AssociationInfo (33–35) and DevicePresenceEvent (36+) shapes, exactly once per event — into one
  scheduled pass and returns at once. `CompanionPresenceApi` is the app's seam over
  `CompanionDeviceManager` (task w48.2): `SystemCompanionPresenceApi` maps the API levels (31–32
  String observation APIs + `getAssociations`, 33–35 `getMyAssociations`/id disassociate, 36+
  `ObservingDevicePresenceRequest` by association id; String calls below 36 pass the system's own
  address spelling because String addresses are case-sensitive below 33) and turns every framework
  exception into the sealed `PresenceOperationResult` — the address-carrying exception texts are
  discarded. `PresenceWatchController` reconciles the observed set with the watched
  rows (`sync` idempotent, reports unobservable source ids; `stop`/`forget` honour the
  shared-address twin guard; forget also revokes the association), `AssociationFlow` is the only
  caller of `associate()` (MAC-filter, single-device request → system dialog through the UI's
  IntentSender launcher; outcome sealed as Associated/Cancelled/Failed with markers, delivered
  exactly once across the callback and activity-result channels), and `PresenceWatchRearm`
  (app start via `ExtraHealthApplication.onCreate`, reboot/app-update via the manifest-declared
  `PresenceWatchRearmReceiver` — Android 12 loses profile-less observations across a reboot, so
  the BOOT_COMPLETED re-ask is evidence-backed, see ADR-11) re-runs the same never-throwing
  sync; `SourcesViewModel` forgets the watch on source removal and re-syncs on autosync changes.
  No foreground service, no notification, no app-side scanning; the source-detail screen's watch
  row (`source_detail_watch_*`) is the only UI that reads and writes the flag — a turn-on runs
  the system association dialog through `AssociationFlow` and only an approval saves the flag,
  and turning automatic upload off clears the flag in the same row update.
- `health/` — the sync core. `HealthConnectSource` reads the seven record types (weight, body fat,
  bone mass, lean body mass, body water, BMR, height) and manages changes tokens (first run = 30-day
  backfill; expired token = range re-read since the last sync anchor). `BodyMeasurementAggregator`
  correlates same-time measurements into one weigh-in (anchor + companions; the newest height record
  is cached so BMI survives). `SyncEngine` runs one pass: fetch → cache height → aggregate → dedup
  (against `SyncState.processedRecordIds`) → upload, mapping onto `SyncResult`
  (Idle/Uploaded/PartialUploaded/Retryable/LoginRequired). `SyncWorker` is the WorkManager ~3-hourly
  periodic pass over the same engine plus the BP/hydration phases, the BLE autosync phase
  (`BleBpBackgroundSync`, network-constrained, exponential backoff; only Retryable asks
  WorkManager to retry) and — since 3.5.0 — two more best-effort phases, each in its own try/catch
  so neither can fail the worker: the reverse-export pass (`syncReverseExport`, logged as
  `ReverseSyncResult.summary()` — status names and counts only) and the automatic app-update check
  (`checkForUpdate`, a no-op in an off build; it goes to `UpdateWiring.controller` directly, not
  through `AppUpdates` — the automatic check is the background pass's trigger, never the
  interface's); the same worker also runs one extra one-time pass per app open
  (`enqueueAppOpenSync`). The weigh-in pass sits in its own guard (`runWeighInPhase`, bug
  tefal2garmin-9i9l): a `SecurityException` from its read — permissions never granted, revoked
  mid-run, or background reads unsupported — is logged, reported by the `ACCESS_LOST` rule
  (`!facade.status().permissionsGranted`) and answered with `null`, so the later phases still run
  and the pass still ends with success; any other exception keeps the retry + FAILED-alert ladder. The BLE phase runs before the reverse export on purpose: a monitor
  self-advertises for a short window right after a measurement and must not wait behind a first
  backfill.
  `BleBpSyncScheduler`/`BleBpSyncWorker` (epic tefal2garmin-w48) are the presence-triggered
  counterpart of that BLE phase: the scheduler enqueues one expedited one-time pass under the
  unique name `bp-presence-read` with KEEP and no constraints (never below API 31, where expedited
  work would need a notification), and the worker runs exactly the same `BleBpBackgroundSync`
  pass, always reporting success — a quiet skip or a key-rejected monitor is not retried.
  `SyncAlerts` turns background problems the user must fix (Garmin
  sign-in gone, Health Connect access revoked, records rejected, a day of failures, Android's
  unused-app pause, battery optimization) into once-per-episode notifications. `BloodPressureSync`
  (optional READ_BLOOD_PRESSURE, own changes token + `blood-pressure-sync.json`) uploads Health Connect
  blood pressure as a FIT blood_pressure file via `GarminBloodPressureRepository`; Garmin needs a
  pulse, so readings wait for the watch's heart rate at that minute (`dailyHeartRate`), max 24 h. `HydrationSync`
  (optional READ_HYDRATION, own changes token + `hydration-sync.json`) PUTs each new Health Connect
  hydration entry to Garmin's daily hydration log via `GarminHydrationRepository`; Garmin keeps only a
  daily total, so sent entries are remembered (35 d) and deletions/edits are taken back with negative
  logs; no backfill (Garmin cannot tell what is already counted). `HealthPermissions` pins the permission set mirrored in the manifest.
  **Reverse export (ADR-12):** `ReverseMetric` is the table of the five metrics — each with its
  Health Connect write permission (`WRITE_HEART_RATE_VARIABILITY`, `WRITE_OXYGEN_SATURATION`,
  `WRITE_RESPIRATORY_RATE`, `WRITE_VO2_MAX`, `WRITE_SKIN_TEMPERATURE`; `ALL_WRITE_PERMISSIONS`
  = exactly the manifest's five, each optional and requested only when its metric is turned on;
  the forward sync never requests any), its client-record-id prefix and `needsFeature` (skin
  temperature only). `ReverseSync` runs one isolated pass per metric over that metric's own anchor
  and journal: gates (write permission granted, then record support — a gated-out metric costs no
  request), range reads (HRV, then VO2 max) in inclusive 28-day chunks, then the shared
  sleep-night walk (one request per date for SpO2, respiration and skin temperature, at most 60
  per pass) with a 1 s pause between requests; a date or chunk is journaled and its anchor moves
  only once its request completed (the two trailing days are never journaled — the 2-day overlap
  re-reads them), `DEFAULT_BACKFILL_DAYS` = 30 on a metric's first pass, `backfill(window)` resets
  the selected metrics' anchors (≤ 365 days). One metric's failure never fails or delays another —
  an exception thrown while a reply is handled for it included, which ends that metric alone as
  `RETRYABLE` (the exception's class as detail, anchor and journal untouched); only a rejected
  session (HTTP 401 → tokens cleared, `LOGIN_REQUIRED`) or HTTP 429
  (`RATE_LIMITED`) ends the whole pass. Empty answers — 204, an empty or `null` body, 404,
  `dailySleepDTO.id == null` — are `NO_DATA`, never an error. `ReverseRecordMapper` builds the
  records: date-only values stamped at the start of their calendar date in the device zone with the
  offset in force, ids `garmin-<metric>-<yyyyMMdd>` (`garmin-vo2max-<running|cycling>-…`),
  `clientRecordVersion` = the epoch day, `Metadata.autoRecorded(Device.TYPE_WATCH, "Garmin", …)`,
  skin temperature as one interval record (the `*TimestampGMT` sleep window, else the calendar
  day; one delta at the midpoint, `baseline` null, wrist) and values outside the record type's
  range skipped, never thrown; no record is stamped after the pass's `now` (Health Connect refuses
  a record time in the future — the interval's end alike; a value still ahead is written by a
  later pass's re-read of the trailing days); `*Local` timestamp fields are never read (local wall-clock encoded
  as UTC). `ReverseSyncState`/`FileReverseSyncStateStore` keep `reverse-sync-state.json`
  (master switch, selected metrics, per-metric anchors/journal/stats, last pass) with atomic
  temp+rename writes under a lock; `update` is a read-modify-write so the settings (which do not
  take the pass mutex) and the pass never overwrite each other's fields. `HealthRecordSink` is
  the write seam (`grantedWritePermissions`, `isMetricAvailable` via
  `FEATURE_SKIN_TEMPERATURE`, `insert` in chunks of ≤ 1000) — `HealthConnectRecordSink`
  (built by `HealthConnectSource.recordSink()`) the production adapter over the client,
  `UnavailableRecordSink`/`ResolvingRecordSink` (in `HealthSyncFacade.kt`) the pre-Health-Connect
  stand-in, `HealthSyncWiring.reverseRecordSink` the process-wide memo (the engine's gates and
  the UI's `ReverseOverview` must ask the same sink). The loop guard: `HcOriginPolicy.isReadable(origin, own)`
  is what the blood-pressure and hydration mappers call (`toHcBloodPressure`, `toHcHydration`), and
  `BodyMeasurementAggregator` applies the same two-origin rule to the weigh-in's raw records — a
  record written by this app's own package or by Garmin Connect's
  (`GARMIN_CONNECT_PACKAGE`, `com.garmin.android.apps.connectmobile`) never enters a forward sync.
- `omron/protocol/` — pure-JVM wire protocol for the Omron M7 Intelli IT monitor
  (`docs/omron-protocol.md` is the spec). `SessionFrameCodec` builds/parses the XOR-CRC session
  frames; `RecordDecoder` unpacks bit-packed 16-byte EEPROM records (systolic = raw bits + 25);
  `UnlockCodec` frames the 17-byte unlock payloads; `ReadPlanCalculator` turns the ring-buffer
  counters into read commands; `OmronSession` orchestrates the readout over the `OmronTransport`
  seam (the §3.3 unlock retries through the Bluetooth encryption window,
  `UNLOCK_MAX_ATTEMPTS` × `UNLOCK_RETRY_DELAY_MS`); `OmronPairingSession` drives the §3.2 guided
  pairing (program-mode retry loop → key programming → verify-unlock) behind the add-source
  flow's setup step; every constant lives in `OmronProtocol`.
- `omron/ble/` — the Android BLE side. `GattChannelTransport` implements `OmronTransport` with
  16-byte channel chunking over the `GattChannelConnection` seam; `RetryCommandRunner` retries
  each command 5x under a 1s timeout; `OmronGattConnection` is the only file touching
  `android.bluetooth` (connect/GATT glue; `gatt.close()` on every exit path); `OmronBleClient`
  folds the readout into `OmronBleResult`. The 16-byte pairing key lives in `OmronKeyStore`,
  AES-encrypted by `KeystoreAesPairingKeyCrypto` (Android Keystore, alias
  `extrahealthgarmin_omron_pairing_key` — the `TokenCrypto` counterpart).
- `omron/data/` — the only Room in the app (vendor-scoped, but its DAO/repository are shared by
  every BP source; `BloodPressureDatabase.get(context)` is the process-wide memoized instance that
  the UI, the ViewModels and the background worker all go through). `BloodPressureRecordEntity` carries the unique (timestamp, userSlot, sourceId)
  index that makes device re-reads idempotent (schema v2 — destructive migration by product-owner
  decision, BP data is re-read from sources); `BloodPressureDao` is the interface seam unit tests
  fake; `OmronBpRepository` is the never-throws gateway; `BpSyncCoordinator` marks records synced
  only after the upload confirmed them.
- `garmin/` — the Garmin side. `GarminAuthClient` implements DI OAuth2 login with MFA resume
  (garth/python-garminconnect wire contract); tokens live in `GarminTokenStore`, AES-encrypted by
  `TokenCrypto` (Android Keystore, alias `extrahealthgarmin_di_tokens`). `FitWeightFileBuilder`
  encodes weigh-ins into a FIT weight_scale file (official Garmin FIT SDK); `GarminUploadClient`
  uploads it; `UploadJournal` is the dedup journal of uploaded weigh-ins (time and weight; excluded from backup); `FitBloodPressureFileBuilder`
  encodes blood-pressure readings into a FIT blood_pressure file; `BpUploadJournal` is the
  composite-key (timestamp, userSlot) dedup journal with merge-on-save; `RedactingHttpLogger`
  keeps secrets out of debug logs (inactive in release). `garmin/wellness/` (ADR-12) holds the
  pure-JVM parsers of Garmin Connect's wellness responses — one file per source, `org.json`,
  tolerant of unknown keys: `GarminHrvDaily` (`hrvSummaries[].lastNightAvg`; also the single-night
  `hrvSummary` shape), `GarminSleepNight` (`dailySleepDTO` → SpO2, respiration, the
  `*TimestampGMT` sleep window, and the top-level `skinTempDataExists`/`avgSkinTempDeviationC`;
  a missing/blank/zero `id` is "no data"), `GarminVo2MaxDaily` (a top-level array, a `metrics`
  array or a single element; `generic` = running, `cycling`; the precise estimate wins over the
  rounded one), `GarminWellnessPaths` (the three paths relative to `connectapi.garmin.com` and
  the 28-day `chunks` splitter), `WellnessJson` (the Cloudflare/HTML guard — an HTML body or
  malformed JSON throws `GarminConnectionError`, retryable — and `digestOf`: a digest of key
  names and JSON types only, ≤ 300 chars, never a value), `WellnessParseResult`
  (`Parsed`/`NoData`/`UnexpectedShape(digest)`) and the `WellnessRemote`/`WellnessReply` seam
  (`Ok(body)` for any 2xx incl. 204, `NoData` for 404, `LoginRequired`, `RateLimited` for 429,
  `Unavailable(reason)` — the engine never sees an HTTP code, a token or an exception).
- `data/` — `GarminRepository` (`GarminUploadOrchestrator`): the UI-facing gateway that dedups
  against the journal, uploads new records as one batch and reports `UploadOutcome`; never throws.
  `uploadBloodPressure` is the BP-sources entry point — a single-flight `Mutex` serializes
  filter → upload → journal so concurrent callers cannot double-upload; that mutex and the sign-out
  gate are instance state, so every production caller (MainViewModel, the Measurements tab, the
  background BLE phase, the reverse export) shares the one memoized `HealthSyncWiring.garminRepository`
  instance. `wellnessGet(path)` is the reverse export's read door (ADR-12): no stored token →
  `LoginRequired`; `GarminNotFoundError` (404) → `NoData`; `GarminAuthError` → the stored tokens
  are cleared and `LoginRequired` answered, exactly like the weigh-in upload path;
  `GarminTooManyRequestsError` → `RateLimited`; anything else → `Unavailable`; rotated tokens
  are persisted unless they were already reported (a read that answers 404 or 429 after a
  refresh still keeps its rotated pair), under the same sign-out suppression as the uploads.
  `data/GarminWellnessRemote` is the one-line `WellnessRemote` over that door — the engine depends
  on the `garmin/wellness` contract, never on the repository type.
  `signOut` clears only the
  tokens; token saves of in-flight upload passes are suppressed until the next successful login.
- `update/` — the self-update from GitHub Releases (ADR-13), one `PackageInstaller` session per
  verified APK, no third-party library. `GitHubReleaseFeed` reads
  `GET https://api.github.com/repos/zamotkin/extrahealthgarmin/releases/latest`
  unauthenticated (one `Accept: application/vnd.github+json` header; drafts, pre-releases and
  unparseable tags → `NotOffered`; 403/429 → `RateLimited(retryAt)` from `x-ratelimit-reset`)
  into an `AppRelease` (tag, `AppVersion`, title, the single `.apk` asset's https URL — selected
  by extension, the published name is hand-made — size and `sha256:<hex>` digest; no digest or
  several APKs → `Failed`, nothing is offered). `ApkDownloader` streams the asset to
  `cacheDir/app-update/<tag>.apk` and verifies size then SHA-256 against the published digest
  (`MessageDigest.isEqual`); only a verified file keeps its name, every failure deletes it.
  `AppUpdateController` is the state machine (`UpdateState`: Idle/Checking/Available/Downloading/
  NeedsPermission/Installing/Failed/UpToDate; starts from the persisted pending release and drops
  one not newer than the running version) behind one mutex: `checkAutomatically` (the worker's
  trigger — `UpdateThrottle` 12 h, the `autoUpdates` switch, silent unless it installs),
  `checkNow` (ignores the throttle, never installs without a tap), `userTappedUpdate` (asks for
  the install permission once, then installs), `onPermissionScreenClosed`, `permissionDeclined`;
  the owner's rule: once `canInstallPackages()` holds, a found update installs by itself — only
  when `isAppInForeground()` is false — otherwise it is announced once (`UpdateNotifier`: one
  low-importance notification per tag, only while automatic updates are on; it never requests
  `POST_NOTIFICATIONS` — without it the release is announced silently and still counts as
  announced). A committed session owns the state until `UpdateStatusReceiver` (the manifest
  receiver, no intent filter — named explicitly by the status `PendingIntent`) delivers
  `InstallOutcome` (Installed / AwaitingUserConfirmation — the system's confirmation intent is
  started, expected on Android 8–11 / Failed with a `STATUS_FAILURE*` name); statuses arriving
  during `commit()` are parked and drained after it, a status of a given-up session is ignored.
  `AppUpdateStore`/`SharedPreferencesUpdateStore` keep the `app-update` preferences file
  (autoUpdates, last check, not-before, pending release as `AppReleaseCodec` JSON, last error).
  `UpdateWiring` is the manual wiring: one controller + one installer per process (a second would
  download twice), `updates(context)` answers null in an off build, `manualTriggerScope` is the
  process-wide `MainScope` the UI's taps run in (a tap-started download must survive the
  composable that started it), `installPermissionIntent` is Android's
  "allow from this source" screen. The distribution switch (R8): the Gradle property
  `ehg.selfUpdate` (default `true`) becomes `BuildConfig.GITHUB_SELF_UPDATE` — the code gate —
  and, when off, `StripSelfUpdateManifestTask` (in `app/build.gradle`) removes
  `REQUEST_INSTALL_PACKAGES`, `UPDATE_PACKAGES_WITHOUT_USER_ACTION` and the `update.*` receiver
  from the merged manifest, failing the build if any survives. **Every Google Play build passes
  `-Pehg.selfUpdate=false`** (Play's Device and Network Abuse policy). Logs carry version tags,
  HTTP codes, byte counts and constant/class names only — never a system exception's message.
- `ui/MainViewModel` (+ factory) — the shared weigh-in/account state machine both Home and
  Settings render. Since 3.5.0 its foreground pass (`startSync`) runs the weigh-in pass, then
  `syncBloodPressure()`, `syncHydration()` and — best effort, outcome to the log only —
  `syncReverse()`; a `LOGIN_REQUIRED` from the export surfaces the Connect Garmin entry point and
  opens the login dialog for a manual pass only (an automatic pass never does). Since 3.5.1
  (bug tefal2garmin-9i9l) the weigh-in read permissions gate ONLY the weigh-in pass: when Health
  Connect is available but they are not granted, `startSync` skips the weigh-in pass (and the
  weigh-in backfill; not the export's own backfill) and still runs the blood-pressure, hydration
  and reverse phases under their own gates, leaving Home in no uploading state — the status
  line's "Health Connect needs permissions" explains the skipped pass; Health Connect unavailable
  still gates everything. Home's "Sync now" button is enabled by the pure `MainUiState.canSyncNow()`
  (next to `uploadSummary` in `ui/`): without the weigh-in permissions it is pressable exactly while
  the export's Home line shows (`reverseHome != null` — the export is on); the resume pass keeps its
  own weigh-in-permissions gate on purpose (the app-open worker pass already covers app opens
  without them). `MainUiState.reverseHome`
  (`ReverseHomeUi?`) is recomputed from `HealthSyncFacade.reverseOverview()` after every status
  refresh and every pass; `onScreenResume` throttles the resume-triggered pass to one per 5 min.

State is deliberately one JSON file in `filesDir` (`hc-sync-state.json`, see `SyncStateStore`):
changes token, last-sync instant, processed-record-id dedup set, cached height. Atomic writes
(temp file + rename). The reverse export keeps `reverse-sync-state.json` the same way
(`HealthSyncWiring.REVERSE_SYNC_STATE_FILE_NAME`: master switch, selected metrics, per-metric
anchors/journal/stats, last pass — dates and counts, no values); `blood-pressure-sync.json` and
`hydration-sync.json` carry waiting readings and hydration entries, the standard-BLE fingerprint
journals live in `filesDir/ble1810-fingerprints/` (`Ble1810FingerprintJournal`; a journal an
earlier version wrote directly under `filesDir` is moved into that folder and, when the move
fails, used in place — never dropped), `upload_journal.json` carries every uploaded weigh-in as
time and weight and `hc-sync-state.json` the cached height, so together with the
blood-pressure database and its upload journal they are all excluded from cloud backup and device
transfer (`res/xml/backup_rules.xml`, `res/xml/data_extraction_rules.xml`; `BackupRulesTest` pins
every section — backup rules take no wildcards, which is why the fingerprint journals share one
excluded folder); the updater keeps its small
bookkeeping in the `app-update` SharedPreferences file and downloads in `cacheDir/app-update`. No
DataStore — the only Room in the app is the Omron blood-pressure database in `omron/data/`.

### Main flow

1. `MainActivity.onCreate` calls `enableEdgeToEdge()`, enqueues the periodic `SyncWorker`
   (idempotent) plus one one-time app-open pass of it (epic tefal2garmin-rgu — the Omron
   monitor self-advertises right after a measurement) and renders `AppRoot` (bottom nav:
   Home / Measurements / Settings). The Health
   Connect permission screen, the Play Store fallback and the Health Connect settings deep link
   are launched from the Settings tab's Compose UI via Activity-Result contracts; the
   permission-usage rationale deep link opens the app-level privacy dialog. `AppRoot` resolves
   `UpdateWiring.updates(application)` once (null in an off build) and hands it to Home, Settings
   and the permission dialog — no screen shows any updater UI when it is null.
2. Weigh-ins: "Sync now" (Home) runs `HealthSyncFacade.sync()` directly so the UI gets instant
   `MainUiState` updates; the background worker runs the identical pass without touching UI state.
   Home's hero is the read-only `HealthSyncFacade.lastWeighIn()` projection
   (`MainUiState.lastWeighIn`), refreshed after every status refresh and sync pass. The backfill
   picker lives in Settings → Health Connect.
3. Garmin auth: with no valid token the flow surfaces `LoginRequired` and the app-level login
   dialog (`GarminAuthClient`, email + password + MFA — `ui/navigation`) runs before the next
   attempt; token refresh is automatic thereafter. Sign-out (Settings → Garmin Connect) clears
   only the tokens — a concurrently finishing upload pass cannot resurrect the session.
4. Blood pressure: Settings → Connections lists the connected sources inline (each row opens its
   detail — sync mode, user slot, autosync, the opt-in read-right-after-each-measurement toggle
   (Android 12+, `source_detail_watch_*`), "Stored readings" deletes, remove — dropping the row
   also removes the OS bond and the presence association) and "Add source" runs the guided flow
   (scan → pair — connect, SMP
   consent, key programming — → save, or the Health Connect grant). The Measurements tab
   reads each source via `SourceReadUseCase.read` ("Read now") and, when that source's autosync is
   on, uploads its slot right after a successful read (`BpSyncCoordinator`). Background BP
   (epic `tefal2garmin-rgu`): the periodic `SyncWorker` pass and a one-time app-open pass run the
   same read+upload pipeline for every BLE source with autosync on (`BleBpBackgroundSync`) — and,
   on Android 12+ with the per-source watch setting on, the system's presence event triggers one
   expedited run of the same pipeline right after a measurement (`devices/presence/` →
   `BleBpSyncScheduler`/`BleBpSyncWorker`); the
   monitor self-advertises right after a measurement, `Timeout`/`Disconnected` are silent, and a
   background `KeyRejected` is terminal (sticky device state until power-cycle).
5. Reverse export (ADR-12): off until the user turns a metric on (Settings → Health Connect). The
   master switch only reveals the metric rows and asks for nothing while no metric is selected —
   with a selection it asks for the selected metrics' missing permissions only; turning a metric
   on hands exactly that metric's `WRITE_*` permission to the screen. The pass runs from
   "Sync now", the
   resume-throttled foreground pass, the periodic `SyncWorker` and the app-open pass — in the
   worker after the BLE phase — and only a metric that passes both gates is requested. Garmin is
   read through the stored session via `HealthSyncWiring.reverseSync` → `GarminWellnessRemote` →
   `GarminRepository.wellnessGet` (no second login; a pass in flight during sign-out cannot save
   its rotated tokens), Health Connect is written through the shared `reverseRecordSink`. Home's
   line and the Settings block read `reverseOverview()`; Diagnostics reads the stats.
6. Self-update (ADR-13): `SyncWorker.checkForUpdate` runs the throttled automatic check (both the
   periodic and the app-open pass); the UI's "Check for updates"/tap/permission return go through
   `AppUpdates` into the same controller. A found update installs by itself only with the install
   permission and only from the background; otherwise it is announced and waits for the user's
   tap, which asks for the permission once and continues into the install. Every outcome is
   handled; nothing ever fails the sync pass.
7. Failed records are never journaled — they stay retriable and ride with the next sync pass;
   a failed BP read advances no anchor; a failed reverse-export metric advances no anchor.

## Conventions

- All UI strings via `R.string` — English in `res/values/strings.xml`, Russian in
  `res/values-ru/strings.xml`; keep both in sync (the app name "Extra Health Garmin" is the
  identical brand string in both locales — it is not translated). The in-app Health Connect
  permission rationale (`hc_privacy_policy_body`) must describe what the app does with Health
  Connect, reads and the opt-in recovery-metrics writes alike — it is the Play declaration's
  "permission-usage rationale" and must never contradict `docs/privacy-policy.md`.
- Logging: `android.util.Log` with a per-class `TAG` in the `companion object`. Never log a
  Bluetooth device address or a measurement value — blood pressure, body composition (weight,
  body height and the other weigh-in fields), and the reverse export's fields (HRV
  `lastNightAvg`, `averageSpo2Percent`, `averageRespirationRate`, VO2 max, skin-temperature
  deviation) — in any build variant: log counts instead and correlate devices by source
  name/id; a changed Garmin response is reported as a digest of key names and JSON types only,
  and a system exception's message (which may quote a path, an address or a record value) is
  never logged — its class name is. The updater logs version tags, HTTP codes and byte counts
  only. `NoSensitiveDataInLogsTest` scans the sources and fails the build on a violation.
- No DI framework — wiring stays manual and explicit.
- The toolchain is Gradle 9.9.4 on the JDK at `JAVA_HOME` (nothing in the build files fixes a minimum; the project is built and tested on JDK 25 locally and on Temurin 26 in CI) with a single AGP version (9.5.3) declared only in the
  root `build.gradle` `plugins {}` block — no `buildscript {}` classpath. AGP 9 compiles Kotlin via
  its built-in Kotlin support, so `org.jetbrains.kotlin.android` is not applied anywhere and
  Kotlin's `jvmTarget` defaults to `compileOptions.targetCompatibility` (Java 11, required by
  work-runtime 2.12.0's inline functions). Room's compiler runs via KSP (`com.google.devtools.ksp`
  2.3.16 — 2.3.10+ carries the AGP built-in-Kotlin support; kapt is not an option without
  `org.jetbrains.kotlin.android`). Compose rides `org.jetbrains.kotlin.plugin.compose` 2.5.0,
  which must equal AGP's embedded KGP version, on `compose-bom` 2026.06.01 (newer BOMs already
  require compileSdk 37); kotlinx-coroutines 1.11.0 and mockito-core 5.25.0 (the three
  Dependabot updates that need compileSdk 37 are not part of the 3.5.0 release). `gradle.properties` keeps only `android.useAndroidX`,
  `org.gradle.jvmargs` and `android.enableResourceOptimizations=false` (the latter keeps the
  adaptive launcher icon rendering on API 37). The self-update's distribution switch is the
  Gradle property `ehg.selfUpdate` (default `true`; every Google Play build passes
  `-Pehg.selfUpdate=false`, see `update/`).
- JSpecify-era API notes: AndroidX dependencies are migrating to JSpecify nullness annotations —
  expect new/changed nullness warnings when bumping them; fix Kotlin call sites rather than
  suppressing.
- Changes to sync logic, aggregation, FIT encoding or auth must come with a unit test — the suite
  mirrors the packages, one test class per production class in
  `app/src/test/java/com/zamotkin/extrahealthgarmin/` (`health/`, `garmin/`, `data/`, `devices/`,
  `ui/`, `omron/`, `update/`). The updater's Android glue (the install session, the status
  receiver, the notification, the permission dialog) has no unit tests beyond its pure mappings
  (`UpdateStatusMapper`, `UpdateNoticePolicy`, `UpdateStatusReceiver.shouldHandle`) and is
  verified on the emulator. `DocumentationConsistencyTest` (root package) reads the README,
  this file, the privacy policy, the Play texts and the release notes as text and pins the facts
  that go stale (both sync directions, the GitHub endpoints, the five write permissions, the
  toolchain versions, the two `RELEASE-GATE:` lines) — when one of those facts changes, change
  the documents and the test together.

## Tools: when to use what

- **fetch** — live content of a specific URL: web docs, changelogs, raw HTML, localhost. Not for library docs (that's context7) and not for "where to read" lookups (web search).
- **context7** — BEFORE writing code against a library/framework (AndroidX, Lifecycle, Coroutines, WorkManager, Health Connect, Gradle): exact signatures, configuration, migrations. Even if you "remember the API" — the model's data may be stale. Order: `resolve-library-id`, then `query-docs`; one query — one concept. Not for business logic or general Kotlin concepts.
- **claude-mem** — memory across sessions. Before design/debugging/review — `mem_search`: don't re-solve what's solved. Durable lessons — `save_memory` (after a duplicate search); current to-do lists — `work_state_write`.
- **knowledge/** — Open Knowledge Format v0.2 knowledge base; read before design work

## Process

- **Task tracker: `br`** (beads, DB in `.beads/`) — all epics, tasks, issues and dependencies live there, not in markdown files. Create: `br create --type epic|task|bug`; link: `br dep add <child> <parent> --type parent-child`; check: `br epic status`, `br list --status open`, `br ready`. Keep statuses current as work progresses.
- **USE PARALLEL AGENTS WHEREVER POSSIBLE**: launch independent tasks/investigations/reviews as a single message with multiple Agent calls. Only in parallel where there are no shared files or state. EXCEPTION: when the session runs on the Kimi API (`kimi-for-coding` model), the provider gateway rate-limits subagent traffic hard (429s) — work WITHOUT subagents in that case: do investigations/reviews/implementations directly in the main session.
- Commits, code, and identifiers — in English. Commit attribution: `Co-Authored-By: Claude Code <noreply@anthropic.com>`.
- Principles: SOLID + KISS; code style — match the surroundings.
