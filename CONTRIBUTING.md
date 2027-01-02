# Contributing to Extra Health Garmin

Thanks for your interest in contributing! This document covers the essentials.

## Project setup

1. Fork and clone the repository
2. Open in a current Android Studio (AGP 9 support) — a JDK at `JAVA_HOME` (nothing in the build files fixes a minimum; the project is built and tested on JDK 25 locally and on Temurin 26 in CI) and Android SDK API 36 are expected (project toolchain: Gradle 9.9.4 / AGP 9.5.3, see [CLAUDE.md](CLAUDE.md))
3. Build a debug APK to verify the toolchain:

```bash
./gradlew assembleDebug
```

   A Google Play build is made with `-Pehg.selfUpdate=false` — it strips the in-app updater and its two permissions from the APK (Play forbids self-updates); never ship a Play artifact without that flag.

4. Run the full unit-test suite (JUnit4 + Mockito + coroutines-test + MockWebServer):

```bash
./gradlew testDebugUnitTest
```

5. To run on a device: `./debug_setup.sh` (build + install + launch), logs via `adb logcat -s MainActivity MainViewModel SyncWorker`

## Pull request conventions

- **Language**: code, identifiers, commits and PR descriptions in English.
- **Tests**: changes to sync logic, aggregation, FIT encoding or auth **must** come with a unit test — the suite mirrors the packages under `app/src/test/java/com/zamotkin/extrahealthgarmin/` (`health/`, `garmin/`, `data/`, `devices/`, `ui/`, `omron/`, `update/`).
- **Keep it small**: one logical change per PR; match the surrounding code style (per-class `TAG` logging, manual wiring, no DI framework).
- **No secrets ever**: never commit Garmin credentials, tokens, keystores or `local.properties`. Debug logging must stay redacted (`RedactingHttpLogger` pattern), and no log line may contain a Bluetooth device address or a measurement value either — in debug builds too; `NoSensitiveDataInLogsTest` scans the sources and fails the build on a violation.
- **Documents tell the truth**: the README, `CLAUDE.md`, the privacy policy, the Play texts and the release notes describe the app as it is; `DocumentationConsistencyTest` reads them as text and fails the build when a pinned fact (sync directions, endpoints, permissions, toolchain versions) drifts — update the documents and that test together.
- **Lint**: `./gradlew lintDebug` should pass.

## Architecture orientation

Read [CLAUDE.md](CLAUDE.md) first — it documents the MVVM flow
(`MainActivity` → `MainViewModel` → `HealthSyncFacade` → `SyncEngine` → `GarminRepository` → `GarminUploadClient`),
the reverse export (Garmin Connect → Health Connect, `health/ReverseSync`), the in-app updater (`update/`),
the Health Connect changes-token sync model and the Garmin DI OAuth2 wire contract.

## Reporting issues

Use the GitHub issue templates (bug report / feature request) and include:
Android version, device model, app version, and — for sync issues — a redacted logcat (`RedactingHttpLogger` already strips secrets from debug logs).
