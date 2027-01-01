---
type: adr
title: ADR-11 Presence watch via CompanionDeviceManager
status: accepted
generated: 2027-01-01
tags: [devices, presence, companion, background]
---
## Context
Epic tefal2garmin-w48 needs the system to wake the app when a watched BLE
monitor becomes visible (RB1) with no foreground service and no notification
(RB2), per-source opt-in through one system dialog (RB3) and re-arming at
app start, reboot and app update (RB5). The only platform facility that
does this is `CompanionDeviceManager` presence observation: an association
per device, `startObservingDevicePresence`, and a manifest-declared
`CompanionDeviceService` callback. This ADR covers the adapter decisions
(task w48.2); the trigger path (policy, availability, service, scheduler)
was task w48.1.

## Decision
- **One seam, two shapes.** All CompanionDeviceManager access goes through
  `devices/presence/CompanionPresenceApi` (`SystemCompanionPresenceApi`
  implements it). API levels are mapped inside one class plus two
  level-locked helper types: 31–32 use the
  String observation APIs and `getAssociations()` (addresses), 33–35 add
  `getMyAssociations()`/`disassociate(int)` (ids), 36+ replace the String
  observation pair with `ObservingDevicePresenceRequest` built from the
  association id. String calls below 36 pass the SYSTEM's own spelling of
  the address — String addresses are case-sensitive below API 33
  (CompanionDeviceManager reference), so our stored copy is matched
  case-insensitively against the system's list and the system's string is
  handed back. The level checks read the internal `apiLevel` seam
  (defaulting to `Build.VERSION.SDK_INT`; task w48.6 forced the no-manager
  tests past the level gate) through `@ChecksSdkIntAtLeast` predicates,
  and the API-33/36-only payload types are isolated in
  `@RequiresApi`-annotated types the guarded branches alone load — the
  Android-16 observation overloads do not exist in the android-35 runtime,
  and referencing them from the level-31-loaded class logged
  "blocked, linking, denied" hidden-API warnings on API 35.
- **Every framework exception stops at the seam**, mapped onto the sealed
  `PresenceOperationResult` (Success / NotAssociated / Failed - Failed
carries no text; the framework's messages contain the address).
  The framework's exception and callback texts are discarded unread: AOSP's
  `DeviceNotAssociatedException` message and the associate callback's
  `CharSequence` carry the device address, which no surfaced reason or log
  may contain (epic tefal2garmin-gar).
- **`PresenceWatchController` owns the lifecycle**: `sync(watched)` makes
  the observed set equal the watched set and reports unobservable source
  ids (association revoked in system settings, unresolvable id); `stop`
  and `forget` honour the shared-address twin guard (two stored rows may
  share one address; the observation and association survive while either
  wants them). Idempotent per process against a remembered observed set —
  framework-side a repeat is a no-op anyway ("already being observed.
  No-op.", AOSP DevicePresenceProcessor).
- **`AssociationFlow` is the app's only `associate()` caller**: a
  MAC-filter, `setSingleDevice(true)` request (bonded devices are searched
  too, so the monitor need not be advertising), the system dialog launched
  through the UI's `StartIntentSenderForResult` launcher, and the outcome
  sealed as Associated/Cancelled/Failed with stable markers. A custom
  `ActivityResultContract` cannot drive the dialog: the androidx registry
  routes only its own `StartIntentSenderForResult` contract through
  `startIntentSenderForResult` and pushes everything else through
  `startActivity`, which the CDM dialog does not support — hence a
  coordinator plus a launch lambda. The outcome is delivered exactly once
  across the two channels AOSP uses (the `onAssociationCreated` callback,
  API 33+, and the activity result every level delivers); after the dialog
  is out, the activity result is the authority (a user rejection also
  fires `onFailure` around `RESULT_CANCELED`).
- **Re-arm**: `PresenceWatchRearm` runs the same never-throwing
  availability→store→policy→`sync` chain from
  `ExtraHealthApplication.onCreate` and from the manifest-declared
  `PresenceWatchRearmReceiver` (BOOT_COMPLETED + MY_PACKAGE_REPLACED,
  `RECEIVE_BOOT_COMPLETED`, unexported — both actions are protected system
  broadcasts). The chain runs on `Dispatchers.IO` through an injected
  dispatcher seam and is serialized by an internal mutex, so `onCreate`
  returns at once and two quick triggers take turns (task w48.6, fix 4);
  the receiver holds `goAsync()` and finishes its pending result exactly
  once when the work reports completion, success or failure alike.
  Removal (`SourcesViewModel.remove`) forgets the watch next
  to the bond removal; autosync toggles re-sync the observed set.
- **Manifest additions** (beyond w48.1's): the receiver above, and
  `<uses-feature android:name="android.software.companion_device_setup"
  android:required="false"/>`.

## Rejected alternatives
- **PendingIntent scan / app-side BLE scanning for presence** — the epic's
  anti-pattern list forbids it: it needs a foreground service or
  batch-scan windows, costs battery, and duplicates what the system
  already provides.
- **Foreground service holding the observation** — violates RB2 outright
  (no service, no notification of any kind); also unnecessary, since the
  system binds `CompanionDeviceService` without the app running.
- **`BluetoothGatt.connect(autoConnect=true)`** as a presence signal —
  keeps a link open per monitor, fires on connection rather than
  advertisement, and is not deliverable while the app is dead.
- **Silent (re-)association** — forbidden (RB3/anti-patterns): the
  association must come from the user's system dialog; the app only
  re-arms the OBSERVATION of an existing association.
- **A pure `ActivityResultContract` for the dialog** — not workable (see
  Decision); the escape hatch the task spec allowed is used and documented.
- **Relying on app start alone for re-arm** — insufficient: after a reboot
  or an app update nothing starts the app; see the reboot evidence below.

## Evidence
- **Reboot persistence (why the boot receiver exists)** — AOSP
  `services/companion/java/com/android/server/companion/`:
  - android-12-release `CompanionDeviceManagerService.java`:
    `registerDevicePresenceListenerActive` (lines 619–652) stores the
    observation in the association; `persistAssociations` (988–1022)
    writes `notify_device_nearby` ONLY inside the
    `if (getDeviceProfile() != null)` guard (1004–1007) — a profile-less
    MAC-filter association like ours loses its observation across a
    reboot; `getBleScanFilters` (1454–1466) rebuilds the boot-time scan
    from that persisted flag.
  - android-13/14-release `PersistentDataStore.java` (`writeAssociation`,
    497–511) writes `notify_device_nearby` unconditionally;
    android-15/16-release `association/AssociationDiskStore.java` reads
    and writes the same attribute — observers survive a reboot there, and
    the receiver's sync is an idempotent no-op the framework absorbs.
- **Permission protection level** — `REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE`
  is `protectionLevel="normal"` in `core/res/AndroidManifest.xml` on ALL
  checked branches: android-12, android-13, android-14, android-15,
  android-16 (each fetched from
  `android.googlesource.com/platform/frameworks/base/+/refs/heads/<branch>`).
  The runtime gate in `PresenceWatchAvailability` still hides the feature
  where a build does not hand the permission out.
- **uses-feature enforcement** — android-12-release
  `CompanionDeviceManagerService.checkUsesFeature` (680–696) throws
  `IllegalStateException` from `associate()`, `getAssociations()` and
  `disassociate(String)` when the manifest does not declare the feature;
  android-13+ dropped the check. Hence the `required="false"` declaration
  (false so Play filtering keeps tablets installable — RB2's "no change
  where the feature is absent" is enforced by the runtime gate, not by
  distribution).
- **API shapes** — verified with `javap` against the local SDK jars
  (`$SDK/platforms/android-{31,34,35,36}/android.jar`) and the
  developer.android.com reference; recorded in the task report.

## Consequences
- Adding a source type never touches this path; only the per-source
  `watchPresence` flag (settings task w48.3) turns a row into a watched
  row, and the flag stays inert until that task wires the toggle and the
  `AssociationFlow` launcher into the source-detail screen.
- The controller's shared-address guard consults the last synced watched
  set; any store change outside `sync` is reconciled by the next re-arm
  (app start, boot, autosync toggle) — a stale guard costs at most one
  unnecessary framework no-op.
- On Android 8–11 nothing changes (RB2): the availability gate answers
  false, no observation is ever requested, and the receiver's sync returns
  at the same gate.
- Covered by `PresenceWatchControllerTest`, `SystemCompanionPresenceApiTest`,
  `AssociationFlowTest`, `PresenceWatchRearmTest`,
  `ExtraHealthApplicationTest` and the `SourcesViewModelTest` hook cases.
