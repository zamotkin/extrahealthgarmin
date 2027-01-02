---
type: entity
title: ConnectedSourceStore — persisted source rows
status: current
generated: 2026-10-26
tags: [devices, persistence]
---
**Responsibility.** Persists the connected BP sources as one JSON file
(`filesDir/bp-sources.json`) with atomic, row-atomic writes (ADR-10). Files:
`devices/store/ConnectedSourceStore.kt` (interface + `FileConnectedSourceStore`).

**Row fields (`ConnectedSource`).** `id` (UUID), `sourceTypeId` (registry
key), `name`, `address` (BLE), `pairingKeyRef`, `userSlot` (nullable),
`syncMode` (default HISTORY), `lastReadAnchor` (epoch sec of the newest
ingested reading; only the read orchestrator advances it), 
`fullReadFallbackPending` (ADR-03), `autoSync` (default true; ADR-07),
`createdAt`.

**API.** `load()`, `save(list)`, `update(id) { row -> row }`, `remove(id)`,
`add(row)` — all synchronized on one internal lock; `save` writes temp +
rename (copy-then-delete fallback). Corrupted file → empty list with a log of
the exception's class name only (on Android a `JSONException` message quotes
the file's text — here the devices' addresses; `NoSensitiveDataInLogsTest`
Rule 4).

**Backup.** `bp-sources.json` holds settings, no readings, and stays in
Android's backup. Every file that holds a measurement value is excluded from
cloud backup and device transfer (`res/xml/backup_rules.xml`,
`res/xml/data_extraction_rules.xml`; `BackupRulesTest`): the blood-pressure
database and its journals, `blood-pressure-sync.json`, `hydration-sync.json`,
`upload_journal.json`, `hc-sync-state.json` and the standard-BLE fingerprint
folder `ble1810-fingerprints/` (`ble1810-driver.md`).

**Seams.** The read orchestrator (`SourceReadUseCase`), the ViewModels
(Measurements/Settings/Sources/AddSource) and `HealthSyncWiring
.connectedSourceStore()` share ONE instance so writes compose.

**Tests.** `ConnectedSourceStoreTest`.
