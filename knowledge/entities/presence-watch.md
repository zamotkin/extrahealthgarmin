---
type: entity
title: Presence watch — CompanionDeviceManager adapter and lifecycle
status: current
generated: 2027-01-01
tags: [devices, presence, companion]
---
**Responsibility.** Keeps the set of system-observed companion devices
equal to the set of stored sources whose `watchPresence` flag is on (epic
tefal2garmin-w48; decisions in ADR-11). Files:
`devices/presence/{CompanionPresenceApi,PresenceWatchController,
AssociationFlow,PresenceWatchRearm,PresenceWatchRearmReceiver}.kt`.

**Components.**
- `CompanionPresenceApi` (interface) + `SystemCompanionPresenceApi` — the
  only place talking to `CompanionDeviceManager`. Queries:
  `hasAssociation(address)`, `associationId(address)` (null below API 33,
  where ids are not exposed). Mutations return the sealed
  `PresenceOperationResult`: `Success`, `NotAssociated`,
  `Failed` (no text on purpose — AOSP messages carry the address). Level
  mapping: 31–32 String
  observation APIs + `getAssociations()`; 33–35 `getMyAssociations()` +
  `disassociate(int)`; 36+ `ObservingDevicePresenceRequest` via
  `setAssociationId`. String calls below 36 pass the system's own address
  spelling (case-sensitive below 33). Level checks read the internal
  `apiLevel` seam (defaulting to `Build.VERSION.SDK_INT`, the tests force
  31/36) through `@ChecksSdkIntAtLeast`-annotated predicates, and the
  API-33/36-only payload types live in separate `@RequiresApi` types
  (`Api33AssociationPayload`, `Api36ObservationCalls`) that older levels
  never load — no API-33/36-only type appears in a signature of the class
  every level from 31 loads (task w48.6, fix 5).
- `PresenceWatchController(api)` — `sync(watched): SyncResult` (idempotent
  reconcile; `SyncResult.unobservable` lists source ids that could not be
  observed), `stop(source)`, `forget(source)` (stop + revoke), both
  guarded against shared-address twins. Tracks its observed set in memory;
  a repeat ask is a framework no-op anyway.
- `AssociationFlow(managerProvider)` — the only `associate()` caller:
  `begin(address, displayName, launchDialog, onOutcome)` builds the
  MAC-filter single-device request, hands the system dialog's
  IntentSender to `launchDialog` exactly once, and delivers one
  `AssociationOutcome` (`Associated(address)` / `Cancelled` /
  `Failed(Reason)`); `onDialogResult(resultCode)` feeds the activity
  result back. Internal `AssociationSession` is the testable
  `CompanionDeviceManager.Callback` with the exactly-once bookkeeping.
- `PresenceWatchRearm` — memoized `controller(context)` plus
  `rearm(context, availability, watched, controller, dispatcher,
  onFinished)` (all defaults injectable, never throws): the chain runs on
  `Dispatchers.IO` (the `workDispatcher` seam), serialized by an internal
  mutex — availability gate → watched rows from
  `HealthSyncWiring.connectedSourceStore` → `sync`, logging a COUNT of
  unobservable sources at most — and `onFinished` fires exactly once when
  it is over, success or failure (task w48.6, fix 4).
- `PresenceWatchRearmReceiver` — BOOT_COMPLETED / MY_PACKAGE_REPLACED →
  `goAsync()` + `rearm(onFinished = finish)`: the pending result is
  finished exactly once when the work completes; `handlesAction(action)`
  is the pinned decision table.

**Wiring.** `ExtraHealthApplication.onCreate` calls
`PresenceWatchRearm.rearm(this)`; the manifest declares the receiver
(unexported, `RECEIVE_BOOT_COMPLETED`) and
`<uses-feature android:name="android.software.companion_device_setup"
android:required="false"/>`. `SourcesViewModel` takes two hook lambdas
(`forgetPresenceWatch`, `resyncPresenceWatch`) wired in its factory to the
memoized controller and `rearm`; removal forgets, autosync changes re-sync.
The settings task (w48.3) will call `AssociationFlow.begin` from the
source-detail toggle and turn the flag on only on `Associated`.

**Lifecycle (RB5).** Re-armed at app start and after reboot/update (the
boot receiver exists because Android 12 loses profile-less observations
across a reboot — AOSP evidence in ADR-11); removing a source stops the
watch and revokes the association; turning autosync off drops the row from
the watched set on the next sync.

**Tests.** `PresenceWatchControllerTest` (reconcile, idempotency,
unobservable reporting, stop/forget, shared-address edges),
`SystemCompanionPresenceApiTest` (normalisation, matching, exception
mapping, no-manager behaviour), `AssociationFlowTest` (result mapping,
exactly-once channels, failure markers), `PresenceWatchRearmTest`
(policy chain, never-throws, receiver action table),
`ExtraHealthApplicationTest`, and the hook cases in `SourcesViewModelTest`.
