---
type: context
title: Tooling and conventions (summary)
status: current
generated: 2026-10-26
tags: [process, tooling]
---
Pointers into `CLAUDE.md` (the authoritative version) — summarized, not
duplicated.

**Task tracker: `br` (beads, DB in `.beads/`).** All epics, tasks, issues and
dependencies live there, not in markdown; keep statuses current; the v3 epic
is `tefal2garmin-app-redesign-v3-xlg` (see `epic-history.md`).

**Wiring.** No DI framework — manual, explicit wiring in
`HealthSyncWiring` (inside `health/HealthSyncFacade.kt`), `UpdateWiring`
(`update/`) and the `*ViewModelFactory` classes. Logging via `android.util.Log`
with a per-class TAG in the companion object (pure-JVM classes take an
injected `onError` hook instead). SOLID + KISS; match surrounding style;
commits/identifiers in English; `Co-Authored-By: Claude Code <noreply@anthropic.com>`.

**Tests.** One test class per production class under
`app/src/test/java/com/zamotkin/extrahealthgarmin/`, mirroring packages
(health/, garmin/, data/, devices/, ui/, omron/, update/). JUnit4 + Mockito +
coroutines-test + Health Connect fakes + MockWebServer; gateways tested
through fake seams, not mocks of the system under test. Changes to sync
logic, aggregation, FIT encoding or auth require a unit test (epic R10;
1356 tests at the release of 3.5.0, 1361 at the release of 3.5.1, all green — the
release-candidate step re-measures the count). The updater's Android glue has
no unit tests beyond its pure mappings. Two source-scanning guards read the
tree as text: `NoSensitiveDataInLogsTest` (no address or measurement value in
any log call, incl. the reverse export's fields) and
`DocumentationConsistencyTest` (the README, CLAUDE.md, the privacy policy,
the Play texts and the release notes keep telling the truth — change the
documents and the test together).

**Build/debug (from CLAUDE.md).** `./gradlew assembleDebug`,
`assembleRelease` (local `app/release.keystore`, gitignored),
`assembleRelease -Pehg.selfUpdate=false` (the Google Play build — no updater),
`testDebugUnitTest [--tests ...]`, `lintDebug`; `./debug_setup.sh` builds,
installs and launches the debug APK; `adb logcat -s MainActivity
MainViewModel SyncWorker` for runtime logs (plus `ReverseSync`,
`AppUpdateController`, `UpdateStatusReceiver` for the new phases). Toolchain:
Gradle 9.9.4 on the JDK at `JAVA_HOME` (nothing in the build files fixes a minimum; built and tested on JDK 25 locally and on Temurin 26 in CI) / AGP 9.5.3 (built-in Kotlin, no
`org.jetbrains.kotlin.android`), KSP 2.3.16 for Room, compose plugin 2.5.0 =
AGP's embedded KGP, compose-bom 2026.06.01, material3 1.4.0 stable,
kotlinx-coroutines 1.11.0, mockito-core 5.25.0.

**Tool routing** (CLAUDE.md "Tools"): fetch for live URLs, context7 for
library docs, serena for symbol navigation/edits, claude-mem for cross-session
memory, this `knowledge/` base before design work.
