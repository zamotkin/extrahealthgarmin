---
type: entity
title: SourceCapabilities — what a source type can do
status: current
generated: 2026-10-26
tags: [devices, api]
---
**Responsibility.** Declares a source type's shape so the add-source flow and
the read orchestrator adapt without vendor imports. File:
`devices/api/BpSource.kt` (data class, lines 24-58).

**Fields.**
- `userAttribution: UserAttribution` — SLOTS (device user profiles, e.g.
  Omron 1|2) or NONE (phone owner).
- `supportedSyncModes: Set<SyncMode>` — modes `read` accepts (ADR-05).
- `requiresPairingKey: Boolean` — connecting needs an app-level key (Omron)
  vs system bonding (0x1810). The app supplies the key itself and the
  guided pairing programs it into the device before the row is saved
  (ADR-06, amended 2027-01-01: the pre-3.4.0 manual key entry and the
  `pairingKeyBytes`/`autoPairingKey` fields are gone).
- `userSlotCount: Int = 2` — device user slots for SLOTS sources (1-based);
  derived `userSlots: List<Int>` drives the one-time slot picker (epic R4).

**Consumers.** `SourceReadUseCase` (fallback eligibility, ingestion filter via
`filterByUserSlot`), add-source flow (`AddSourceViewModel`), source detail
(`SyncModeSection`).

**Tests.** `SourceRegistryTest` pins the three registered capability sets;
`AddSourceViewModelTest`, `SyncModeSectionTest` cover the UI consumption.
