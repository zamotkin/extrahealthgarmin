# Extra Health Garmin — Release Notes

## Version 3.4.0 — Read Right After Each Measurement, Private Logs, Guided-Only Pairing

### Overview

A cleanup release with one new capability. Logs no longer contain the
monitor's Bluetooth address or any measurement value, the manual pairing-key
entry is gone — the guided pairing is the only way to set up an Omron
monitor — and the Russian Play listing, the Play Console declarations, the
knowledge base and the README describe the automatic reads exactly as they
happen. The read protocol and the upload paths are unchanged; the one
addition is a new trigger for the blood-pressure pass: on Android 12+ an
opt-in per monitor lets the system itself wake the app right after a
measurement (the unit suite grew from 775 to 882 tests and stays green).

### What changed

- **Read right after each measurement (opt-in, Android 12+)**: a Bluetooth
  source with automatic upload on can now be set to be read the moment a
  measurement is taken — one system dialog associates the monitor with the
  app, and from then on Android itself notices when the monitor starts
  broadcasting after a measurement and wakes the app, which reads and
  uploads exactly as the background pass does; no notification, and the app
  does not scan by itself. Removing the source removes the association;
  turning automatic upload off turns the setting off. Limits: nothing on
  Android 8–11, and after a force-stop or with Bluetooth off, readings ride
  with the next regular pass (every app open and the ~3-hourly background
  sync) — that part is unchanged. Verified so far: the system dialog, the
  association and the registration of the observation on a Pixel 11 Pro XL
  (Android 17) with a real Omron M7 Intelli IT, and the setting row, the
  dialog launch and the failure handling on an Android 15 emulator; the
  complete chain with a real measurement is still being checked on the real
  monitor — if a reading does not arrive right after a measurement, please
  report it in [GitHub
  issues](https://github.com/zamotkin/extrahealthgarmin/issues)
- **No device address or measurement values in logs** — in debug and release
  builds alike. Every successful background upload used to print the readings
  it confirmed, and three Bluetooth error messages carried the monitor's
  address. Readings are logged as counts, and a source-scanning guard test
  fails the build if a log line regresses
- **Guided pairing only**: "Enter pairing key manually" is removed — it
  skipped the guided pairing and worked unreliably with the Omron M7 Intelli
  IT. A source that was set up with a typed key keeps working; nothing is
  migrated or regenerated
- **Truthful documentation**: the Russian Play listing and the Play Console
  declarations now describe the automatic reads (once per app open and by the
  ~3-hourly background pass, while the monitor is awake); the README opens
  with a plain list of what the app does for you and keeps the details after
  it; its download instruction no longer points at a file name that does not
  exist; the knowledge base matches the code again
- **Clean lint**: the two long-standing lint errors in the debug-only receiver
  are fixed; `./gradlew lintDebug` passes

### Upgrade notes

Installs directly over 3.1.0 to 3.3.0 (same application id, same signing key);
no data migrations. One permission is new for the user —
`REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE`, a normal permission granted at
install with no prompt (it backs the opt-in read-right-after-each-measurement
setting); the `RECEIVE_BOOT_COMPLETED` permission the app already had now also
re-registers that setting after a restart. A monitor that was set up with a
typed pairing key keeps working; to pair it anew, use the guided pairing with
the monitor in transfer mode.

## Version 3.3.0 — Automatic Blood-Pressure Sync

### Overview

The release that takes the blood-pressure monitor out of the sync loop: the
Omron M7 Intelli IT is now read automatically when a sync pass finds it
awake, and pairing a new monitor walks the full protocol dance by itself. The
761-test unit suite stays green; the sync engine and Garmin upload paths are
unchanged.

### What changed

- **Automatic BP reads (no "Read now" needed)**: the monitor self-advertises
  right after each measurement — the periodic ~3-hourly background pass and a
  one-time pass on every app open now run the same read+upload pipeline for
  every BLE source with autosync on. A monitor that is asleep costs one quiet
  skip; a rejected pairing key is never auto-retried: the Measurements tab
  points to the repair, and the pairing screen says to restart the monitor
- **Guided pairing**: adding an Omron source now bonds, confirms the system
  pairing request and programs the app's key into the monitor before the
  source is saved — the first read just works, with honest instructions when
  the monitor is not in transfer mode
- **Reliable unlock**: the unlock now retries through the Bluetooth
  encryption window (a fresh connection's first unlock used to fail with a
  misleading "pairing not completed" message)
- **Measurements list redesign**: every reading carries an AHA/ACC 2017
  category dot (green/yellow/amber/red, spoken for accessibility), rows are
  one quiet line, and the latest blood pressure also shows on the Home
  screen
- **Clearer source naming**: "Omron M7 Intelli IT" leads everywhere, the raw
  BLE identifier is small service text; removing a source also drops the
  Bluetooth bond so re-adding always starts clean
- **Privacy policy describes the automatic reads**: the bilingual policy and
  the in-app privacy dialog now state that monitors with automatic upload on
  are read without any tap (once per app open, plus the ~3-hourly background
  pass); the policy document also covers the Bluetooth bond that pairing
  creates and that removing the source drops

## Version 3.2.0 — Google Play Release

### Overview

The release that takes Extra Health Garmin to Google Play. The app moves to the
API level Play requires of new apps, gains the health-content disclosures a
store listing needs, and ships through Google Play alongside the existing
GitHub Releases under the same signing key — the sync engine, blood-pressure
sources and upload behavior are unchanged (the 708-test unit suite stays
green).

### What changed

- **Target Android version: API 36**: Google Play's API-level floor for new-app
  submissions since 2026-08-31; the sync engine and UI logic are untouched by
  the bump
- **"Not a medical device" disclaimer**: always visible in Settings → About —
  the app diagnoses, treats, cures and prevents nothing, its readings are
  informational only, and a healthcare professional is the place for medical
  questions
- **Expanded bilingual privacy policy**: the full English and Russian policy is
  published at https://zamotkin.github.io/extrahealthgarmin/privacy-policy,
  and the in-app privacy dialog now carries the same current text instead of
  the stale summary
- **Distribution via Google Play**: Google Play distribution is added with
  this version alongside GitHub Releases, signed with the same key —
  existing installs migrate to the Play build without data loss

### Upgrade notes

Installs directly over 3.1.0 (same application id, same signing key); no data
migrations and no new permissions — the API 36 target changes nothing the app
asks of the system.

## Version 3.1.0 — Minimalist UI Restructure: Data-First Screens

### Overview

The interface is reorganized around what you actually look at. Home becomes a
data dashboard, Settings gets progressive disclosure, and every screen renders
from one shared component layer. The sync engine, blood-pressure sources and
upload behavior are untouched — this is a render-layer redesign with zero
logic changes (the unit-test suite grew from 678 to 708 tests and stays green).

### What changed

- **Home is a data dashboard**: the last weigh-in renders as a hero metric —
  large tabular weight with body fat, BMI and the weigh-in time as quiet
  secondary lines, straight on the background. Service status compresses to
  one nearly invisible line when everything is fine and one clearly visible
  error line per problem. The sync outcome appears with a pass and fades away
  instead of living on the screen; "Sync now" stays the single action
- **One entry to source management**: the separate sources-list screen is
  gone. Settings → Connections lists the connected sources and "Add source";
  everything per-source lives in its detail screen
- **Source detail owns its settings**: the autosync toggle moved here from
  the Measurements card, next to sync mode and user slot. A separate
  "Stored readings" card holds the destructive management (delete one
  monitor user's readings, delete all) behind confirmation dialogs — moved
  off the Settings top level
- **Progressive disclosure in Settings**: exactly four groups (Connections,
  Garmin Connect, Health Connect, About). Diagnostics collapsed behind an
  expandable "Diagnostics" section; the long blood-pressure/hydration
  permission notes collapse too — while a permission is missing its
  "tap to allow" action stays visible without expanding
- **Slimmer Measurements**: each source card is the name, the last reading
  as a hero (120/80 with pulse when present) and "Read now"; reading rows
  are compact with text-labeled badges
- **One shared rendering layer**: status mappings, source naming and
  date/time formatting exist once (Home and Settings render the same
  mappings), new kit components (HeroMetric, InfoNote, DestructiveRow,
  error-styled destructive button)

### Upgrade notes

No data migrations; settings only moved. Where to find things now:
source management — Settings → Connections; autosync and readings deletion —
the source's detail screen; diagnostics — Settings → About → Diagnostics.

## Version 3.0.0 — Unified App Redesign: Compose UI, Blood-Pressure Sources

### Overview

Extra Health Garmin becomes one app with one interface. The whole UI is rebuilt in
Jetpack Compose (Material 3, dynamic color, full dark theme) around three tabs —
Home, Measurements, Settings — and blood-pressure collection turns from an
Omron-only feature into **pluggable sources**: the Omron M7 Intelli IT over its
proprietary BLE protocol, **any standard BLE Blood Pressure Service (0x1810)
monitor**, and **Health Connect** itself. The weigh-in sync engine and upload
behavior are unchanged; Garmin sign-in picks up the login-flow fix below.

### What changed

New features:

- **Unified Material 3 interface**: single activity, bottom navigation
  Home / Measurements / Settings, dynamic color on Android 12+ with a
  health-brand fallback palette, complete dark theme, English and Russian
- **Three blood-pressure source types**: Omron M7 Intelli IT (proprietary BLE
  readout), standard BLE Blood Pressure Service 0x1810 monitors (system
  Bluetooth bonding), and Health Connect (permission grant) — all equal
  citizens added through Settings → Connections → Add source
- **Selected user only**: the Omron source asks once, at pairing, which monitor
  user slot (USER1 / USER2) is yours; the other user's readings never enter the
  app. Sources without user attribution assign readings to the app owner
- **No manual pairing key**: the Omron add-source flow is instructions-only —
  the app generates and remembers the 16-byte pairing key (manual entry
  remains an advanced fallback)
- **History / Current sync modes** per source: History re-reads the full device
  memory (idempotent), Current reads only new measurements since the last
  successful read — a failed read never advances the anchor, so no reading is
  lost
- **One Measurements page**: day-grouped readings (systolic/diastolic/pulse,
  upload status, source tag), a per-source **Read now** button and an
  automatic-upload toggle; the tab appears only while at least one source is
  connected
- **Grouped Settings**: Connections (blood-pressure sources), Garmin Connect
  (sign in/out and status), Health Connect (permissions, backfill) and About
  (version, diagnostics) — Home slims down to status plus **Sync now**

### Fixes

- **Garmin sign-in no longer fails with HTTP 429 on the first attempt**: the
  login now loads the mobile sign-in page before submitting credentials —
  carrying the page's Cloudflare/SSO cookies, a Referer header and a short
  randomized pause — mirroring the python-garminconnect 0.3.20 fix; Garmin's
  WAF otherwise classifies the bare credential POST as a bot even when nothing
  is rate limited. HTTP 427 is now treated as blocked, exactly like 429 (#10)

### Breaking changes

- **Blood-pressure data starts fresh**: the local blood-pressure database moves
  to a new schema (per-source records), applied as a **destructive migration** —
  previously stored readings are dropped. Connect your monitor as a source and
  read it again: the History sync mode re-imports everything the device still
  holds, and nothing already uploaded to Garmin Connect is duplicated (the
  upload journal is preserved)
- The legacy Omron pairing preferences are not migrated — the monitor is
  re-added once through the new Add source flow; no key entry is needed (the
  app generates and remembers the pairing key; a manual field remains an
  advanced option)

### Upgrade notes

- Installs directly over 2.x (same application id, same Android 8.0+ floor)
- **Garmin sign-in survives the upgrade** — encrypted tokens and the weigh-in
  history/dedup journal are untouched; weigh-in sync continues without
  re-login
- After upgrading, add your blood-pressure monitor (or Health Connect) as a
  source in Settings → Connections to re-enable blood-pressure syncing

### Technical

- **Minimum Android version**: API 26 (Android 8.0)
- **Target Android version**: API 34
- **Compile SDK**: 36
- **Architecture**: MVVM, single-activity Jetpack Compose app (no XML layouts);
  new `devices/` package holds the vendor-neutral blood-pressure source seam
  (registry + atomic JSON store + the three drivers); `health/`, `garmin/`,
  `omron/` and `data/` keep their logic
- **Tests**: 673 unit tests (JUnit4 + Mockito + coroutines-test + Health
  Connect fakes + MockWebServer)

---

## Version 2.1.1 — Main Screen Fix

### Overview

One focused fix: on the main screen, the optional blood-pressure and hydration notes
could draw on top of each other once the content grew beyond the screen height — most
visible with Russian text, large system fonts, or when the Garmin connection controls
appeared.

### What changed

Fixes:

- **No more overlapping elements on the main screen**: the screen is now a scrollable
  column, so content of any height (long locales, accessibility font scaling, small
  screens) stacks cleanly and never overlaps
- The "Connect Garmin" button keeps its position right below the Backfill button, with
  both notes below it

### Upgrade notes

- Installs directly over 2.1.0; no permissions, settings or data change

## Version 2.1.0 — Smarter Sync, Blood Pressure and Hydration

### Overview

The sync engine gets sharper about duplicates and gaps, and grows two new data types:
blood pressure and hydration now travel from Health Connect into Garmin Connect
alongside the weigh-ins.

### What changed

New features:

- **Skip what Garmin already has**: weigh-ins already present in Garmin Connect are no
  longer re-uploaded (#2)
- **On-demand backfill**: trigger a manual re-read of the last 24 hours, 7 days or 30
  days from Health Connect (#3)
- **BMI without a height record**: when Health Connect holds no height, the Garmin
  profile height is used so BMI keeps working (#5)
- **Background sync alerts**: the app now notifies once per episode about background
  problems the user must fix — Garmin sign-in gone, Health Connect access revoked,
  records rejected, a full day of failures, Android pausing the unused app, or battery
  optimization throttling the worker (#6)
- **Blood pressure sync** (optional): Health Connect blood pressure readings upload as
  a FIT blood-pressure file; Garmin needs a pulse, so each reading waits for the
  watch's heart rate at that minute (up to 24 hours) before it is sent (#7)
- **Hydration sync** (optional): new Health Connect hydration entries are pushed into
  Garmin's daily water log; Garmin keeps only a daily total, so sent entries are
  remembered (35 days) and deletions or edits are taken back with negative logs (#8)

Fixes:

- **No more sync loops**: records that Garmin Connect itself writes back into Health
  Connect are never re-imported and re-uploaded (#1)
- **Zero means not measured**: body-composition readings of exactly 0 (body fat, body
  water, bone mass and so on) are treated as absent instead of being uploaded (#4)

### Upgrade notes

- Blood pressure and hydration sync are **opt-in**: each needs its own Health Connect
  permission (READ_BLOOD_PRESSURE / READ_HYDRATION); nothing changes until enabled
- Hydration sync starts from now — no backfill, because Garmin cannot tell what is
  already counted in its daily total
- Installs directly over 2.0.0 (same application id, same Android 8.0+ floor)

### Technical

- **Minimum Android version**: API 26 (Android 8.0)
- **Target Android version**: API 34
- **Compile SDK**: 36
- **Architecture**: unchanged MVVM core; blood pressure and hydration each keep their
  own changes token and state file next to `hc-sync-state.json`
- **Tests**: 235 unit tests (JUnit4 + Mockito + coroutines-test + Health Connect
  fakes + MockWebServer)

---

## Version 2.0.0 — The Health Connect Pivot

### Overview

**Extra Health Garmin** (formerly a scale-CSV converter — see the 1.0.0 notes below) is now a
Health Connect → Garmin Connect sync app. Instead of converting manually-exported CSV files,
it reads body-composition measurements straight from Health Connect and uploads the weigh-ins
into Garmin Connect automatically.

### What changed

- **Health Connect as the source**: reads weight, body fat, bone mass, lean body mass, body
  water, basal metabolic rate and height records (7 types), with an initial 30-day backfill and
  incremental changes-token syncs afterwards
- **Smart weigh-in aggregation**: measurements taken at the same moment are merged into one
  weigh-in; the newest height record is cached so BMI keeps working
- **Automatic upload to Garmin Connect**: weigh-ins are encoded as a FIT file (official Garmin
  FIT SDK) and pushed via the DI OAuth2 upload endpoint — the CSV import flow is gone entirely
- **Garmin login with MFA**: one-time sign-in (email + password + verification code); only
  Keystore-encrypted session tokens persist, credentials never touch disk
- **Background sync**: a WorkManager job runs the same sync pass roughly every 3 hours
  (network-constrained, exponential backoff) alongside the manual **Sync now** button
- **Dedup journal + offline retry**: uploaded record ids are journaled on-device so nothing is
  ever uploaded twice; failed records stay retriable for the next pass
- **Rebrand**: new name, package `com.zamotkin.extrahealthgarmin`, new vector adaptive launcher
  icon (heart + ECG pulse on navy)
- **Platform floor raised**: minSdk moves from 21 to 26 (Android 8.0) — required by the Health
  Connect client library

### Upgrade notes

- The new app installs **alongside** version 1.x (different application id); the old app must be
  uninstalled manually if no longer wanted
- The old CSV state (dedup journal entries from CSV uploads) is not migrated — Health Connect
  becomes the single source of truth
- Garmin login must be performed once after upgrading (the encrypted token store starts clean)

### Technical

- **Minimum Android version**: API 26 (Android 8.0)
- **Target Android version**: API 34
- **Compile SDK**: 36
- **Architecture**: MVVM (single activity), `health/` + `garmin/` + `data/` + `ui/` packages,
  sync state in one JSON file in `filesDir`
- **Tests**: 152 unit tests (JUnit4 + Mockito + coroutines-test + Health Connect fakes +
  MockWebServer)

---

## Version 1.0.0 — Original CSV Converter Release

The original MVP: an Android utility that accepted Goodvibes scale CSV exports via the Android
share system, validated and converted them into the Garmin Connect Fitbit-CSV import format,
saved them to Downloads and opened the Garmin web import. Multilingual (EN/RU) UI, minSdk 21.
Later 1.x iterations added direct upload to Garmin Connect via the DI OAuth2 API with a
converted-CSV fallback and a dedup journal. Fully superseded by 2.0.0.

**Release date**: October 2025
