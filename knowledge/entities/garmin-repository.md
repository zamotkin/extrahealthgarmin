---
type: entity
title: GarminRepository — the UI-facing Garmin gateway
status: current
generated: 2026-10-26
tags: [garmin, data]
---
**Responsibility.** `data/GarminRepository.kt` implements
`GarminUploadOrchestrator`: dedups against journals, uploads as one batch,
reports `UploadOutcome`; never throws. Collaborators: `GarminTokenStore`,
`HttpGarminRemote` (the `GarminRemote` seam), `UploadJournal` (weigh-ins,
timestamp key) and `BpUploadJournal` (composite key). Since 3.5.0 it is also
the reverse export's single read door (ADR-12): `wellnessGet(path)`.

**`uploadBloodPressure(records)`.** Single-flight `Mutex` serializes
filterNew → upload → journal so concurrent callers cannot double-upload
(cross-instance concurrency is defused by the journal's merge-on-save).
Journals ONLY confirmed records (`Partial` → the provably imported subset;
everything else stays retriable). `GarminAuthError` clears tokens and answers
`LoginRequired`; `GarminTooManyRequestsError`/connection errors → `Retryable`.

**`wellnessGet(path): WellnessReply`.** The reply table: no stored token →
`LoginRequired`; a 2xx → `Ok(body)` (an empty 204 body included — the
parsers tell); `GarminNotFoundError` (404) → `NoData` (nothing recorded is not
an error); `GarminAuthError` → the stored tokens are cleared and
`LoginRequired` answered, exactly like the weigh-in upload path;
`GarminTooManyRequestsError` → `RateLimited`; anything else →
`Unavailable(failureDetail(e))` — a constant name or an HTTP status, never a
message that could quote a path or a body. Rotated tokens are persisted after
the call, and once more only if the rotation callback reported a pair the
result does not carry — so a read that answers 404 or 429 after a refresh
still keeps its rotated pair, under the same sign-out suppression as the
uploads. `data/GarminWellnessRemote` is the one-line `WellnessRemote` adapter
over it (built only by `HealthSyncWiring.reverseSync`), so the reverse-export
engine depends on the `garmin/wellness` contract and never on the repository
type. The remote's `wellnessGet` is the `GarminRemote` seam's second read
method next to the upload/POST calls.

**`signOut` gate semantics.** `signOut()` clears ONLY the tokens (journals and
sync state are not this repository's to touch) and drops any half-finished
MFA state. `persistRotatedTokens` (internal since the 3.5.0 security review)
is suppressed while signed out: a pass that loaded its tokens before the
sign-out must not write them back, or the session resurrects itself (the
xlg.7 review race) — the reverse export's reads inherit the same gate, and so
do the blood-pressure and hydration gateways: `GarminBloodPressureRepository`
and `GarminHydrationRepository` take a `persistTokens: (GarminTokens) -> Unit`
parameter (default: their own token store, which keeps the fakes untouched),
and `RealHealthSyncFacade` hands them the shared repository's gate through
`rotatedTokenPersister(uploaderProvider())` — a null answer (a test fake)
leaves the gateway its own store. Before that they saved rotated tokens
through their own store, outside the gate, and a pass running during a
sign-out restored the session (`HealthSyncFacadeTokenGateTest`). Every token
save of a pass that runs on the stored session belongs behind this gate.

**`uploadNewRecords`** is the weigh-in path (dedup + profile-BMI enrichment +
FIT weight_scale upload). **Tests.** `GarminRepositoryTest`,
`GarminRepositoryBpTest`, `GarminRepositoryRecordsTest`,
`GarminWellnessRemoteTest` (the adapter over a fake repository, including the
rotated-token cases).
