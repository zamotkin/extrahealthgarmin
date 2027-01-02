---
type: entity
title: SettingsViewModel — Settings tab groups
status: current
generated: 2026-10-26
tags: [ui, viewmodel]
---
**Responsibility.** Renders and drives the Settings tab (task xlg.7):
`ConnectionsGroupState` (connected sources with their
`SourceReadAnchor`/mode/autosync), `GarminGroupState` (sign-in state, sign-out,
login entry), `HcGroupState` (permission status, backfill picker), and
`AboutGroupState` (version, diagnostics). File:
`ui/screens/settings/SettingsViewModel.kt` (+ Screen, Factory). The tab keeps
exactly four groups; since 3.5.0 two of them carry the new capabilities
inside them — the reverse-export block in Health Connect and the updater's
block in About.

**Key API.** `refresh()`; `requestGarminSignIn()` / `signOutGarmin()`
(delegate to the shared `MainViewModel` / repository signOut gate);
`hcPermissionsToRequest()` / `onHcPermissionsResult()` (Activity-Result
launchers live in the Compose UI, incl. the Play Store fallback and the HC
settings deep link); `backfill(days)`; destructive read management —
`deleteReadingsForUser(slot)` and `deleteAllReadings()` with
`DeleteReadingsResult` feedback (`setDeleteResult`). `typeOf(sourceTypeId)`
resolves display info through the registry.

**Reverse export in the Health Connect group (3.5.0, ADR-12, epic R9).** The
block "From Garmin to Health Connect" shows a master switch (the only row
while the export is off) and, once on, one switch per `ReverseMetric`, each
row with its hint — ok ("Up to date · time ago"), needs permission, denied
("turn it on again to allow"), unsupported on this device, or failed (see
Diagnostics) — and **Backfill from Garmin**, the weigh-in picker's 1/7/30-day
windows under their own title. The master switch requests nothing while no
metric is selected: `prepareReverseMasterToggle()` only turns the export on
(the facade probes nothing while the export is off, so there is nothing to
filter by), revealing the rows with every metric off; with a selection it asks
only for the selected metrics' missing permissions. Turning a metric on
requests exactly its own
`WRITE_*` permission through the HC permission launcher — never another
metric's — and a denied, revoked or unsupported metric is shown as off with
its reason and never re-requested automatically; an unselected metric without
its permission shows "needs permission" too, so a fresh user sees on every row
what its tap will ask for. The state comes from
`HealthSyncFacade.reverseOverview()` (`ReverseOverview.state` + `access`,
the same two gates a pass applies), rendered through the pure mappers of
`ui/common/ReverseSettingsUi.kt` (`reverseBlockUi` → `ReverseBlockUi` /
`ReverseMetricRowUi`; `ReverseTexts` resolves the strings) with relative
times from `DateTimeFormat.timeAgoRes`; the switches go through
`setReverseEnabled` / `setReverseMetric`, the re-run through
`reverseBackfill(window)` (which leaves no upload outcome on Home).

**Updater in the About group (3.5.0, ADR-13, epic R6).** `AboutGroupState`
gained `lastUpdateCheckEpochMs` and `lastError` (both null, and the rows
hidden, in a build without the updater) and `reverseDiagnostics:
List<ReverseDiagnosticRow>` (one row per selected metric — written, last
success, last error, plus the keys-only digest after a schema mismatch; built
by `reverseDiagnosticRows`); the Factory resolves
`UpdateWiring.updates(application)` once — null in an off build — and feeds
the two updater values from the `AppUpdates` controller. `SettingsScreen` takes the
same `AppUpdates?` and renders `ui/updates/AppUpdateBlock` right under the
version row only when it is non-null; the Diagnostics disclosure lists, after
the journal sizes and the last weigh-in sync, the updater's two rows ("never"
/ "none" when null) and the reverse export's per-metric rows.

**Seams.** `HealthSyncFacade`/`HealthSyncWiring`, `ConnectedSourceStore`,
`OmronBpRepository`, `SourceRegistry` — all constructor-injected by the
Factory; `AppUpdates?` for the About group; never throws to the UI.

**Tests.** `SettingsViewModelTest`, `SettingsViewModelReverseTest` (the block's
state, the master switch asking for nothing while nothing is selected, the
per-metric permission requests, the backfill), and
`ReverseSettingsUiTest` / `DateTimeFormatTest` for the pure mappers.
