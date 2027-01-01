---
type: entity
title: MainViewModel — shared weigh-in/account state
status: current
generated: 2026-10-26
tags: [ui, viewmodel]
---
**Responsibility.** The shared state machine BOTH Home and Settings render
(`ui/MainViewModel.kt` + `MainViewModelFactory`): `MainUiState` (HC status,
Garmin login state incl. `loginNeedsMfa`/`loginError`, upload status,
`UploadSummary`) and the weigh-in sync actions.

**Key API.** `syncNow()` — foreground pass via `HealthSyncFacade.sync()` so
the UI gets instant `MainUiState` updates; `startSync` then also runs
`syncBloodPressure()` and `syncHydration()` (the optional HC pipelines) and —
since 3.5.0 — `syncReverse()` best effort after them, its outcome to the log
only (`ReverseSyncResult.summary()`); a `LOGIN_REQUIRED` from the export
surfaces the Connect Garmin entry point and opens the login dialog for a
manual pass only (an automatic pass never does — the export's own Home line
tells the rest). `startGarminUpload()`/`performUpload()`/`handleUploadOutcome()`;
`loginToGarmin()`/`requestGarminLogin()`/`onLoginCancelled()` — the login
dialog in `AppRoot` binds to these; `signOut()`; `refreshHcStatus(Once)()`
(on screen resume too); `backfill(days)`; `permissionsToRequest()` /
`onHcPermissionsResult()`.

**Home's two quiet lines (3.5.0).** `MainUiState.reverseHome: ReverseHomeUi?`
is recomputed by `refreshReverseHome()` from `HealthSyncFacade.reverseOverview()`
through the pure `reverseHomeUi` mapping after every status refresh and every
sync pass — null while the export's master switch is off (no line), otherwise
the active metrics' labels, the last pass time, and a `ReverseHomeProblem`
(`NONE_CAN_SYNC` / `NEEDS_ATTENTION`) rendered loud. The updater's line is
not the ViewModel's: `HomeScreen` takes `AppUpdates?` from `AppRoot` and
renders `ui/updates/AppUpdateLine` only while a release waits for the user.

**Flow.** With no valid Garmin token, a pass surfaces `LoginRequired` and the
app-level `GarminLoginDialog` runs before the next attempt; token refresh is
automatic thereafter. `onScreenResume()` kicks a pass at most once per
`RESUME_SYNC_THROTTLE_MS` (5 min), throttled further by the persisted
last-sync instant — that resume pass is one of the reverse export's triggers.
`GarminUploadStatus`/`UploadSummary` carry outcome rendering for Home.

**Tests.** `MainViewModelSyncTest`, `MainViewModelUploadTest`,
`MainViewModelReverseTest` (the Home line's refresh, the pass order, the
manual-only login dialog on a rejected export session).
