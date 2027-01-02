# Play Console submission guide — Extra Health Garmin

Working document for the owner executing the Google Play submission of
`com.zamotkin.extrahealthgarmin`. `knowledge/` is NOT published on GitHub Pages (unlike `docs/`),
so this file may discuss reviewer strategy — but it still carries **zero credentials by contract**
(see Credential hygiene below).

Everything the console asks is answered here in paste-ready form. The two output files of this
task are this guide and the public tester invite `docs/play/tester-invite.md`.

Inputs this guide quotes verbatim (never paraphrased):

- `docs/privacy-policy.md` — policy URL and contact email
- `docs/play/listing.md` — titles, short/full descriptions, asset manifest
- Epic research findings (settled 2026-12-31; do not re-research)
- Task 2 census facts (evidence base for Data safety and Ads), updated for 3.5.0:
  - all user data is stored **on the device only** (app-private files, Room DB, Keystore-encrypted
    tokens);
  - every network endpoint a **Play build** talks to is a **Garmin HTTPS endpoint** (single
    sign-on, token service, Garmin Connect upload, and — the 3.5.0 reverse export — Garmin
    Connect wellness reads) — no developer server exists. The build published on GitHub Releases
    additionally talks to two GitHub endpoints for its self-update (`api.github.com` for the
    release feed, `github.com` for the APK download); both are unauthenticated and carry no
    personal data, and **neither exists in a Play build** (see the rule in §5);
  - the dependency list contains **zero advertising, analytics, crash-reporting and tracking SDKs**.

## How to use this guide

- Execute sections in order: 0 → 1 → 2 → 3 → 4 → 5 → 6 (6a or 6b per the date branch in §0) →
  7 (only if a rejection arrives) → 8.
- **Console UI drift rule**: Play Console relabels and moves sections. Every answer below is
  anchored to *what is being asked* (the "Console asks" column / reasoning), not to a guaranteed
  click-path. If a tab is renamed, find the question by its semantics.
- **`[PLACEHOLDER: …]` convention**: values the owner fills in the console (or in a GitHub post)
  at execution time. They are never committed to the repo. Inventory:
  - `[PLACEHOLDER: opt-in link]` — the closed-test opt-in URL the console generates (§6b)
  - `[PLACEHOLDER: test Garmin account email]` / `[PLACEHOLDER: test Garmin account password]` —
    App-access credentials (§2.10)
  - `[PLACEHOLDER: unlisted demo video URL]` — §2.10 / §4
  - `[PLACEHOLDER: PEPK parameters]` — the encryption key / IV values the console's own
    instructions page prints (§5)
  - `[PLACEHOLDER: Play store URL]` — known only after the first release (§8)
  - `[PLACEHOLDER: test feedback summary]` / `[PLACEHOLDER: changes made during testing]` — filled
    after the 14-day closed test (§6b)

## Credential hygiene (read first)

Exactly two real secrets appear anywhere in this flow, and both live **only in Play Console
forms, never in this repo**:

1. The test Garmin account password (App access instructions, §2.10).
2. The PEPK encryption parameters (key/IV printed by the console's key-export page, §5).

If a real credential ever lands in a committed file: rotate it (change the account password /
re-run the key export is NOT needed — PEPK params are per-invocation, but treat any leak as an
incident), purge the history, and note the incident in the epic tracker.

## Consistency contract (the tripwire reviewers cross-check)

Three artifacts must never diverge: **privacy policy**, **store listing**, **Data safety form**.
Google's health-app reviewers and the Data-safety label are cross-checked against the policy.
The shared strings, their canonical homes and their exact values:

| String | Canonical home | Also appears in | Exact value |
| --- | --- | --- | --- |
| Policy URL | `docs/privacy-policy.md` (header) | `docs/play/listing.md` (EN + RU PRIVACY bullet), this guide §2.1, tester invite | `https://zamotkin.github.io/extrahealthgarmin/privacy-policy` |
| Contact email | `docs/privacy-policy.md` §1 | Console Contact details (§2.4), this guide | `extrahealthgarmin@gmail.com` (the tester invite routes questions to GitHub issues instead — by design) |
| Non-affiliation line (EN) | `docs/play/listing.md` (EN full description) | This guide §3, tester invite | `This app is not affiliated with or endorsed by Garmin. "Garmin" and "Garmin Connect" are trademarks of Garmin Ltd.` (policy §1 carries the project-scoped equivalent "not affiliated with, endorsed by or sponsored by Garmin Ltd. or Google" — same substance, correct scope) |
| Medical disclaimer — three claims | `docs/play/listing.md` (EN + RU full) + `docs/privacy-policy.md` §8 | In-app Settings → About row (Task 4) | Claim map: (1) *not a medical device*, no diagnosing/treating/curing/preventing; (2) readings are informational only; (3) consult a healthcare professional. |

If any of these strings is ever edited, edit **all** homes in the same commit and re-run the
consistency gate (commands in [Consistency gate](#consistency-gate-commands) below); the gate
output is this task's evidence and the standing check for every future edit.

### Consistency gate commands

Run from the repo root after any edit to any of the three files:

```bash
grep -n "https://zamotkin.github.io/extrahealthgarmin/privacy-policy" \
  docs/play/listing.md docs/privacy-policy.md knowledge/play-submission-guide.md
grep -n "extrahealthgarmin@gmail.com" \
  docs/play/listing.md docs/privacy-policy.md knowledge/play-submission-guide.md
grep -n "not affiliated with or endorsed by Garmin" \
  docs/play/listing.md docs/privacy-policy.md knowledge/play-submission-guide.md
grep -in "not a medical device" \
  docs/play/listing.md docs/privacy-policy.md knowledge/play-submission-guide.md
grep -in "informational only\|consult a" \
  docs/play/listing.md docs/privacy-policy.md knowledge/play-submission-guide.md
```

Expected: every printed line carries the byte-identical string; the policy URL appears in all
three files (plus the tester invite); the email appears in the policy and this guide (the listing
has no contact-email field by design, so zero matches there is correct); the non-affiliation core
appears in the listing and this guide (the policy's broader project-scoped sentence is asserted by
reading, see below); the disclaimer greps show all three claims present in the listing and this
guide; in the policy the third claim matches through "consult a" and the second is asserted by
reading §8 (the policy words it as "Do not use it as a basis for medical decisions", so "informational
only" does not match there — a miss of that one grep in the policy is expected).

---

## 0. Account: verification, payment, creation-date branch

Order matters — verification takes days, so start here before any content work.

1. **Identity verification** (Settings → Account details / the verification banner). Use the
   truthful country set on the account (the owner knows it; it is supported for developer
   registration) and a government ID + address that match it. Do not "optimize" the country.
2. **One-time $25 registration payment** with a card that works in the account's country
   (a locally-issued or internationally-enabled card). For a pre-2014 account the fee was
   already paid at registration — confirm zero balance due on the payment screen.
3. **Capture the account creation date** (Settings → Account details shows it). This single date
   decides the release track in §6 — record it here when known:
   `[PLACEHOLDER: account creation date YYYY-MM-DD]`.

### Date-based branch table

| Account created | Track | Section |
| --- | --- | --- |
| on or before 2023-11-13 | Direct production (internal test → staged production rollout) | §6a |
| after 2023-11-13 | Closed test with ≥12 continuously opted-in testers for 14 full days, then "Apply for production" | §6b |

Every other step in this guide (§1–§5, §7, §8) is identical for both branches.

## 1. Create app

Console asks for the initial record (find "Create app" on the All apps page):

| Console asks | Answer | Reasoning |
| --- | --- | --- |
| App name | `Extra Health for Garmin` | Epic decision; the in-app label and GitHub stay "Extra Health Garmin" — only the Play listing title differs. |
| Default language | English (United States) — `en-US` | RU is added later as an additional translation (§3). |
| App or game | App | A sync tool, no game mechanics. |
| Free or paid | Free | No monetization; also keeps the app available to users in Russia (free apps remain available there — epic finding). |
| Distribution: countries | "All current and future countries and regions" | Epic decision: worldwide distribution including RF. |

## 2. App content declarations

The App-content / Policy section of the console walks through a list of declarations. Each is
answered below in paste-ready form. Sections not listed here (they vary by console generation)
default to No/None — the census rationale "no such feature exists in the app" applies.

### 2.1 Privacy policy

Console asks: a public URL of the privacy policy.

```text
https://zamotkin.github.io/extrahealthgarmin/privacy-policy
```

The page is live, served over SSL by GitHub Pages, worldwide-accessible, a plain rendered webpage
(not a PDF) — meets the policy-URL contract. Must stay byte-stable: the same URL is printed in
both store listings and inside the app's privacy dialog.

### 2.2 Ads

Console asks: does the app contain ads?

**No.** Basis: Task 2 census — the dependency list contains zero advertising (and zero
analytics / crash-reporting / tracking) SDKs; the privacy policy §5 states the same ("no
advertising, no analytics, no crash reporters and no tracking SDKs of any kind").

### 2.3 Categories

Console asks: app category.

**Health & Fitness.** (If the console offers sub-categories/tags, the closest truthful pick is
health/fitness tracking or similar; do not pick Medical — the app is explicitly not a medical
device.)

### 2.4 Contact details

Console asks: contact email (and optionally phone/website).

```text
extrahealthgarmin@gmail.com
```

Website (optional field, if offered): `https://github.com/zamotkin/extrahealthgarmin`.

### 2.5 Content rating questionnaire — full walkthrough

Console asks (IARC questionnaire): a series of content questions. The app displays only the
user's own numeric measurements and static UI text — every content question is a "none/no".
Answer by topic (find each topic by meaning, order varies):

| Topic the questionnaire asks about | Answer | Why |
| --- | --- | --- |
| Violence (cartoon / fantasy / realistic) | None | No media content exists in the app. |
| Sexual content / nudity | None | Same. |
| Profanity / crude humor / offensive language | None | UI strings (EN/RU) contain none. |
| Drugs, alcohol, tobacco references | None | Not referenced anywhere in the app. |
| Gambling (real or simulated, incl. loot-box-like chance items) | No | No games, no purchases, no chance mechanics. |
| User interaction: can users interact with each other, chat, or share content? | No | Single-user tool; no social features, no user-generated content, no chat. |
| Sharing user's current location or personal info with other users | No | No social surface exists; location is never collected. |
| Horror / fear / shock content | None | Same as violence row. |
| In-app purchases / digital goods | No | Free app, nothing is sold. |
| If any question asks whether the app collects users' personal data | Truthful "collects, does not share": health measurements + email, transmitted only to the user's own Garmin account (see §2.8) | Keep consistent with the Data safety form — never answer "no collection" here. |

Expected rating: **Everyone** (not age-gated). Note: blood-pressure/body-composition *data
categories do not affect the rating* — the questionnaire asks about content shown to users, not
about data types the app processes.

### 2.6 Target audience

Console asks: which age groups the app targets, and whether it is directed at children.

- Age groups: select the **teen groups (13–15, 16–17) and 18+** — i.e. 13 and up.
- Do **NOT** select any under-13 / children group.
- "Is the app directed primarily at children?" → **No.**

Reasoning to keep at hand: this is a health-data sync tool with no child-directed content or
appeal, and apps handling sensitive health information cannot be designed for children under the
Google Play **Families policy** — the app deliberately does not target children and does not
participate in the Families program. The store listing (task/fitness language, no cartoon
child-directed assets) matches this answer.

### 2.7 Health apps declaration

Console asks (required for all tracks since 2024-08-31): declare health features and justify
every Health Connect data type the app requests.

**Features — pick the minimal truthful set:**

- `Nutrition and weight management` — **selected** (weigh-in/body-composition sync is the core
  feature).
- `Activity and fitness` — **not selected** (the app tracks no workouts, steps or activity of its
  own; the 3.5.0 recovery-metrics export moves physiology records the user's Garmin watch already
  measured, it does not track anything). If a reviewer question ever makes this bucket feel
  required because BP readings or VO2 max are "fitness", the defensible alternative is to add it —
  but start minimal.

**Per-data-type justifications.** The console shows one justification box per requested
permission. Paste the matching block verbatim. Every text below follows the framing rule:
user-initiated export into the user's own account, signed into inside the app; nothing sold,
shared or analyzed; the Health Connect permission-usage rationale opens the in-app privacy
dialog. Every transfer runs on the user's explicit action or on a sync the user has enabled —
including, for a Bluetooth monitor on Android 12+, the opt-in read the system itself triggers
right after a measurement. The five **write** permissions added in 3.5.0 follow the same
framing from the other side: an opt-in export the user turns on per metric, moving the user's
own data from their own Garmin account into Health Connect on the device — nothing leaves the
device for them. (Never write "needed for app functionality" — that is an officially listed
rejection reason.)

**READ_WEIGHT**

```text
Extra Health reads weight records solely to export them into the user's own Garmin Connect account, which the user signs into inside the app. Every transfer runs on the user's explicit action (the in-app "Sync now" button) or on the periodic sync the user has enabled; this export is the only use of the data. Nothing is sold, shared with any third party, or analyzed — the sole destination is the user's own Garmin Connect account over HTTPS. Health Connect's permission-usage screen opens the app's in-app privacy dialog, which explains exactly this use. Weight is the anchor measurement of the weigh-in sync: each weight record becomes one weigh-in entry in the user's Garmin Connect account, and measurements taken at the same moment are attached to it.
```

**READ_BODY_FAT**

```text
Extra Health reads body fat records solely to export them into the user's own Garmin Connect account, which the user signs into inside the app. Every transfer runs on the user's explicit action (the in-app "Sync now" button) or on the periodic sync the user has enabled; this export is the only use of the data. Nothing is sold, shared with any third party, or analyzed — the sole destination is the user's own Garmin Connect account over HTTPS. Health Connect's permission-usage screen opens the app's in-app privacy dialog, which explains exactly this use. A body fat measurement taken at the same moment as a weigh-in is attached to that weigh-in entry, so the value the user already sees in Health Connect arrives unchanged in the user's own Garmin Connect weight-scale entry.
```

**READ_BONE_MASS**

```text
Extra Health reads bone mass records solely to export them into the user's own Garmin Connect account, which the user signs into inside the app. Every transfer runs on the user's explicit action (the in-app "Sync now" button) or on the periodic sync the user has enabled; this export is the only use of the data. Nothing is sold, shared with any third party, or analyzed — the sole destination is the user's own Garmin Connect account over HTTPS. Health Connect's permission-usage screen opens the app's in-app privacy dialog, which explains exactly this use. A bone mass measurement taken at the same moment as a weigh-in is attached to that weigh-in entry as a body-composition metric in the user's own Garmin Connect account.
```

**READ_LEAN_BODY_MASS**

```text
Extra Health reads lean body mass records solely to export them into the user's own Garmin Connect account, which the user signs into inside the app. Every transfer runs on the user's explicit action (the in-app "Sync now" button) or on the periodic sync the user has enabled; this export is the only use of the data. Nothing is sold, shared with any third party, or analyzed — the sole destination is the user's own Garmin Connect account over HTTPS. Health Connect's permission-usage screen opens the app's in-app privacy dialog, which explains exactly this use. A lean body mass measurement taken at the same moment as a weigh-in is attached to that weigh-in entry as a body-composition metric in the user's own Garmin Connect account.
```

**READ_BODY_WATER_MASS**

```text
Extra Health reads body water records solely to export them into the user's own Garmin Connect account, which the user signs into inside the app. Every transfer runs on the user's explicit action (the in-app "Sync now" button) or on the periodic sync the user has enabled; this export is the only use of the data. Nothing is sold, shared with any third party, or analyzed — the sole destination is the user's own Garmin Connect account over HTTPS. Health Connect's permission-usage screen opens the app's in-app privacy dialog, which explains exactly this use. A body water percentage taken at the same moment as a weigh-in is attached to that weigh-in entry as a body-composition metric in the user's own Garmin Connect account.
```

**READ_BASAL_METABOLIC_RATE**

```text
Extra Health reads basal metabolic rate records solely to export them into the user's own Garmin Connect account, which the user signs into inside the app. Every transfer runs on the user's explicit action (the in-app "Sync now" button) or on the periodic sync the user has enabled; this export is the only use of the data. Nothing is sold, shared with any third party, or analyzed — the sole destination is the user's own Garmin Connect account over HTTPS. Health Connect's permission-usage screen opens the app's in-app privacy dialog, which explains exactly this use. A basal metabolic rate measurement taken at the same moment as a weigh-in is attached to that weigh-in entry as a body-composition metric in the user's own Garmin Connect account.
```

**READ_HEIGHT**

```text
Extra Health reads height records solely to compute the BMI that accompanies each weigh-in it exports into the user's own Garmin Connect account, which the user signs into inside the app. Every transfer runs on the user's explicit action (the in-app "Sync now" button) or on the periodic sync the user has enabled; this export is the only use of the data. Nothing is sold, shared with any third party, or analyzed — the sole destination is the user's own Garmin Connect account over HTTPS. Health Connect's permission-usage screen opens the app's in-app privacy dialog, which explains exactly this use. The most recent height value is used only for that BMI computation; height itself is not exported as a separate entry.
```

**READ_BLOOD_PRESSURE**

```text
Extra Health reads blood pressure records solely to export them into the user's own Garmin Connect account, which the user signs into inside the app. This is an optional source the user enables explicitly; until then nothing is read. Every transfer runs on the user's explicit action (the in-app "Sync now" control, or "Read now" for a Bluetooth monitor) or on the automatic sync the user has enabled — which, on Android 12+, includes the per-monitor opt-in "Read right after each measurement", where the system itself wakes the app right after a measurement and the app runs the same read-and-upload pass; this export is the only use of the data. Nothing is sold, shared with any third party, or analyzed — the sole destination is the user's own Garmin Connect account over HTTPS. Health Connect's permission-usage screen opens the app's in-app privacy dialog, which explains exactly this use. Readings are uploaded as standard blood pressure entries; records already uploaded are journaled on the device so nothing is ever sent twice.
```

**READ_HYDRATION**

```text
Extra Health reads hydration records solely to add them to the daily hydration log in the user's own Garmin Connect account, which the user signs into inside the app. This is an optional source the user enables explicitly; until then nothing is read. Every transfer runs on the user's explicit action (the in-app "Sync now" button) or on the periodic sync the user has enabled; this export is the only use of the data. Nothing is sold, shared with any third party, or analyzed — the sole destination is the user's own Garmin Connect account over HTTPS. Health Connect's permission-usage screen opens the app's in-app privacy dialog, which explains exactly this use. New entries are added to the day's total, and corrections or deletions are mirrored with compensating entries; each entry is uploaded once.
```

**READ_HEALTH_DATA_IN_BACKGROUND**

```text
This permission changes only WHEN the reads above happen, not WHAT is read: with it, the periodic sync (approximately every 3 hours) can bring new measurements into the user's own Garmin Connect account without opening the app. The user enables this sync explicitly in the app and can disable it at any time; the sole destination is the user's own Garmin Connect account, which the user signs into inside the app, over HTTPS. Nothing is sold, shared with any third party, or analyzed. If the background permission is denied, the app degrades gracefully: the identical sync runs on the user's explicit "Sync now" tap. Health Connect's permission-usage screen opens the app's in-app privacy dialog, which explains exactly this use.
```

Supporting facts if the form asks for a prominent-disclosure or video-URL field: the app shows
its privacy dialog in-app before permission flows, and the manifest exports a permission-usage
rationale activity (VIEW_PERMISSION_USAGE) that opens the same dialog from Health Connect's own
screen — the demo video (§4) shows the full flow.

**Write permissions (3.5.0 — the optional recovery-metrics export).** Garmin Connect shares only
steps, pulse, sleep, weight and workouts with Health Connect; these five permissions let the app
write the nightly recovery metrics a Garmin watch records into Health Connect, so the apps that
read Health Connect can show them. The export is **off until the user turns a metric on**, and
each permission is requested **at that moment and only for the metric being turned on** — the
export's master switch, which merely reveals the metric switches, requests none. Every
record is attributed to the user's Garmin watch and written on the device; nothing is transmitted
anywhere for these permissions — the data arrives from the user's own Garmin account, which the
user signed into inside the app. The console shows one justification box per write permission;
paste the matching block verbatim.

**WRITE_HEART_RATE_VARIABILITY**

```text
Extra Health writes heart-rate variability into the user's own Health Connect on their device — the nightly average RMSSD their own Garmin watch already recorded, read from the user's own Garmin Connect account, which the user signs into inside the app. This is an optional feature the user enables explicitly, metric by metric: the permission is requested only when the user turns this metric on, and nothing is written until then. The written record is attributed to the user's Garmin watch and carries an identifier built from the metric and the date, so the same night is never written twice. Nothing is sold, shared with any third party, or analyzed, and nothing leaves the device for this feature; its sole purpose is that the apps the user already uses can read the metric from Health Connect. Health Connect's permission-usage screen opens the app's in-app privacy dialog, which explains exactly this use.
```

**WRITE_OXYGEN_SATURATION**

```text
Extra Health writes blood oxygen (SpO2) into the user's own Health Connect on their device — the nightly sleep average their own Garmin watch already recorded, read from the user's own Garmin Connect account, which the user signs into inside the app. This is an optional feature the user enables explicitly, metric by metric: the permission is requested only when the user turns this metric on, and nothing is written until then. The written record is attributed to the user's Garmin watch and carries an identifier built from the metric and the date, so the same night is never written twice. Nothing is sold, shared with any third party, or analyzed, and nothing leaves the device for this feature; its sole purpose is that the apps the user already uses can read the metric from Health Connect. Health Connect's permission-usage screen opens the app's in-app privacy dialog, which explains exactly this use.
```

**WRITE_RESPIRATORY_RATE**

```text
Extra Health writes respiratory rate into the user's own Health Connect on their device — the nightly sleep average their own Garmin watch already recorded, read from the user's own Garmin Connect account, which the user signs into inside the app. This is an optional feature the user enables explicitly, metric by metric: the permission is requested only when the user turns this metric on, and nothing is written until then. The written record is attributed to the user's Garmin watch and carries an identifier built from the metric and the date, so the same night is never written twice. Nothing is sold, shared with any third party, or analyzed, and nothing leaves the device for this feature; its sole purpose is that the apps the user already uses can read the metric from Health Connect. Health Connect's permission-usage screen opens the app's in-app privacy dialog, which explains exactly this use.
```

**WRITE_VO2_MAX**

```text
Extra Health writes VO2 max estimates into the user's own Health Connect on their device — the running and cycling estimates their own Garmin watch already produced, read from the user's own Garmin Connect account, which the user signs into inside the app. This is an optional feature the user enables explicitly, metric by metric: the permission is requested only when the user turns this metric on, and nothing is written until then. Each written record is attributed to the user's Garmin watch and carries an identifier built from the metric, the sport and the date, so the same day is never written twice. Nothing is sold, shared with any third party, or analyzed, and nothing leaves the device for this feature; its sole purpose is that the apps the user already uses can read the metric from Health Connect. Health Connect's permission-usage screen opens the app's in-app privacy dialog, which explains exactly this use.
```

**WRITE_SKIN_TEMPERATURE**

```text
Extra Health writes skin temperature into the user's own Health Connect on their device — the nightly deviation from the user's own baseline that their own Garmin watch already recorded, read from the user's own Garmin Connect account, which the user signs into inside the app. This is an optional feature the user enables explicitly, metric by metric: the permission is requested only when the user turns this metric on, and nothing is written until then. No absolute temperature is written — only the deviation Garmin reports — and the record is attributed to the user's Garmin watch with an identifier built from the metric and the date, so the same night is never written twice. Nothing is sold, shared with any third party, or analyzed, and nothing leaves the device for this feature; its sole purpose is that the apps the user already uses can read the metric from Health Connect. Health Connect's permission-usage screen opens the app's in-app privacy dialog, which explains exactly this use.
```

Android (manifest) permissions added in 3.4.0 for the same opt-in read, for whoever asks about
the APK's permission list: `REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE` and
`RECEIVE_BOOT_COMPLETED` — both **normal** install-time permissions granted with no prompt. The
first lets the app register the user-associated monitor with the system's companion-device
presence watch (Android 12+ only; the feature stays hidden where the system does not provide
it); the second re-registers that watch after a device reboot or an app update. Neither reads
any data — they change only when the system may wake the app. The permissions the app itself
declares for a **Play** build of 3.5.0 are therefore: the ten Health Connect permissions above
(seven body-composition reads, blood pressure, hydration and the background read), the five
Health Connect write permissions above, `REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE`,
`RECEIVE_BOOT_COMPLETED`, `INTERNET`, `POST_NOTIFICATIONS`, `BLUETOOTH_SCAN` (neverForLocation),
`BLUETOOTH_CONNECT`, and the legacy `BLUETOOTH`/`BLUETOOTH_ADMIN`/`ACCESS_FINE_LOCATION` capped
at API 30 (the merged APK may additionally carry permissions AndroidX libraries declare on their
own behalf). It contains **no** `REQUEST_INSTALL_PACKAGES` and **no**
`UPDATE_PACKAGES_WITHOUT_USER_ACTION`: the GitHub-Release build's self-update and its two
permissions are removed from every Play build by the rule in §5.

### 2.8 Data safety — full toggle table

Console semantics (anchor, labels drift): **"Collected"** = transmitted off the device (regardless
of whether the developer sees it). **"Shared"** = disclosed to a third party. A user-initiated,
specific-action transfer to a service acting on the user's own account fits Google's exception;
the conservative declaration below still names Garmin openly in the privacy policy. Every row
carries its reasoning so the answer survives UI drift and any reviewer cross-check.

Top-level question — "Does your app collect or share any of the required user data types?" →
**Yes** (health measurements and the login email are transmitted off the device, to Garmin only;
a Play build has no other endpoint — the GitHub endpoints of the GitHub-Release build's
self-update do not exist in a Play build, and they carry no data in either case).

| # | Console asks (semantic) | Data type | Answer | Reasoning |
| --- | --- | --- | --- | --- |
| 1 | Collected? | Health and fitness → Health info | **Yes** | Weigh-ins (weight, body fat, bone mass, lean body mass, body water, BMR, height/BMI), blood pressure and hydration are transmitted off device — uploaded into the user's own Garmin Connect account (Task 2 census: in a Play build Garmin HTTPS endpoints are the only network calls). The 3.5.0 reverse export adds no collection: its requests to Garmin carry a date, never a measurement — the data flows *into* the device. |
| 2 | Shared? | Health info | **No** | No third party receives the data. The only transfer is user-initiated (or user-enabled periodic) export into the user's own Garmin account — the specific-action exception; the privacy policy names Garmin as the sole recipient, so nothing is hidden from users. |
| 3 | Purposes | Health info | **App functionality** | The upload-to-the-user's-own-account sync IS the app's purpose; no analytics/advertising/personalization purpose exists (zero such SDKs). |
| 4 | Encrypted in transit? | Health info | **Yes** | All traffic is HTTPS/TLS to Garmin endpoints; no plaintext endpoint exists in the codebase (the GitHub-Release build's GitHub calls are HTTPS too, and not part of a Play build). |
| 5 | Deletion mechanism? | Health info | **Yes** | In-app paths (policy §7): Settings → Garmin Connect → Sign out deletes tokens; Settings → Connections → source → "Stored readings" deletes BP readings; uninstall removes every local file/DB/key. Data already in Garmin Connect is governed by Garmin's own tools (stated in the policy). |
| 6 | Optional or required? | Health info | Required (the sync is the app) | If the console asks whether collection is optional: the weigh-in sync cannot run without reading weigh-ins — mark as required rather than claiming optionality. BP and hydration sub-sources are optional in-app toggles, but keep the single Health-info row "required" to stay conservative. |
| 7 | Collected? | Personal info → Email address | **Yes** | The user's Garmin account email is entered in-app for the login exchange with Garmin's single sign-on and transmitted to Garmin (login request, token refresh). It is not stored beyond the encrypted OAuth tokens Garmin returns. |
| 8 | Shared? | Email address | **No** | Only Garmin's own sign-in services receive it, acting on the user's own account request; no other recipient exists. |
| 9 | Purposes | Email address | **App functionality** (if the form splits it out: Authentication / Account management) | Login identification for the user's own Garmin account. |
| 10 | Encrypted in transit? | Email address | **Yes** | HTTPS/TLS to Garmin SSO. The password and one-time MFA code travel the same TLS channel and are never persisted (policy §2). |
| 11 | Deletion mechanism? | Email address | **Yes** | Sign out deletes the stored tokens; uninstall removes everything; the login form holds nothing persistent. |
| 12 | Collected? | Location (approximate + precise) | **No** | Bluetooth scan is declared `neverForLocation` on Android 12+; on Android ≤11 the system location permission is used solely to receive BT scan results and nothing location-like leaves the device. |
| 13 | Collected? | Personal info — every subtype except Email (name, address, phone, user IDs, other) | **No** | No field of the app asks for or transmits any of these. |
| 14 | Collected? | Photos and videos / Audio / Files and documents | **No** | The app touches only its own private storage; it has no storage permission and no document UI. |
| 15 | Collected? | Calendar / Contacts / SMS / Phone call logs | **No** | No such permissions, no such features. |
| 16 | Collected? | Health and fitness → Fitness info | **No** | No workout, steps or exercise data is read (only the Health info types above). |
| 17 | Collected? | App activity (page views, app interactions, installed apps, search history) | **No** | Zero analytics SDKs (Task 2 census); no usage signals leave the device. |
| 18 | Collected? | User-generated content / Web browsing history | **No** | No social features, no web views. |
| 19 | Collected? | App info and performance (crash logs, diagnostics) | **No** | No crash reporters; WorkManager diagnostics stay on the device. |
| 20 | Collected? | Device or other IDs (advertising IDs) | **No** | No advertising/analytics SDKs → no ID collection. |
| 21 | Collected? | Financial info (purchase history, other) | **No** | Free app, no billing, no monetization. |

Cross-check before submitting the form: every YES above must be traceable to a sentence in
`docs/privacy-policy.md` (§2 data read, §3 purposes, §4 transit encryption, §7 deletion) and to
the listing's PRIVACY block. If any answer changes, change all three in one commit and re-run the
consistency gate.

3.4.0 note — the presence watch changes **no** answer above: the opt-in system-triggered read
(Android 12+, per-monitor setting, no notification, no app-side scanning) alters only WHEN
blood-pressure readings are read and uploaded, into the same user's own Garmin Connect account
over the same HTTPS endpoints. **No new data type is collected, no new recipient exists**, and
the two new manifest permissions (`REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE`,
`RECEIVE_BOOT_COMPLETED`) are normal install-time permissions that collect nothing.

3.5.0 note — the reverse export and the self-update change **no** answer above. The reverse
export is opt-in and off by default; it reads the user's own recovery metrics from the user's
own Garmin Connect account and writes them into Health Connect **on the device** — the data
flows into the device, its requests carry only dates and the session token Garmin already
issued, and nothing is uploaded or shared for it. The self-update is **not in a Play build**
(every Play build passes `-Pehg.selfUpdate=false`, see §5): its two GitHub endpoints
(`api.github.com`, `github.com`) are therefore not part of a Play build's traffic — and even in
the GitHub-Release build they are unauthenticated and send no user data of any type, so they
would change no row here. **No new data type is collected, no new recipient exists** in a Play
build; the five new Health Connect write permissions are requested only when the user turns a
metric on and collect nothing.

### 2.9 Other App-content declarations — all "No"

| Declaration | Answer | One-line rationale |
| --- | --- | --- |
| News apps | No | The app is not a news app and displays no news content. |
| COVID-19 apps | No | No COVID-19 functionality (no tracing, no stats). |
| Government apps | No | Not published by or affiliated with any government. |
| Financial features | No | No purchases, loans, banking or crypto features; the app is free. |
| User programs | No | The app offers no loyalty/reward/user-benefit program; it does not participate in any Play user program. |

### 2.10 App access

Console asks: whether all functionality is available without restriction, and instructions for
the reviewer.

- "All functionality is available" — **Yes**, no restrictions exist in the app itself.
- Special instructions / credentials block (paste, then fill the two placeholders **in the console
  only**):

```text
All app functionality is available without restriction.

To test the sync flow, sign in with this test Garmin account:
email: [PLACEHOLDER: test Garmin account email]
password: [PLACEHOLDER: test Garmin account password]

Note on Health Connect data: a reviewer device normally has no Health Connect data of its own.
To see data flow without hardware: open the app, grant the Health Connect permissions, add a few
sample weigh-ins with any Health Connect-compatible app (or install the Health Connect
"Health Connect Toolbox"/sample-data app), then tap "Sync now". The full data-dependent flow is
also demonstrated in this unlisted demo video: [PLACEHOLDER: unlisted demo video URL]
```

- Owner prep (private, never committed): create a dedicated throwaway Garmin account for review,
  preferably with MFA disabled; if Garmin forces MFA on it, either disable it or note in the
  instructions how the reviewer gets codes — decide before submitting.
- The demo video referenced above is scripted in §4.

## 3. Store listing

Every text field maps to a fenced block of `docs/play/listing.md` — copy the block verbatim
(character counts already verified there; the console preserves `<b>`/`<br>`, the only HTML Play
allows in descriptions).

| Console field | Source block | Status |
| --- | --- | --- |
| App name (en-US) | `docs/play/listing.md` → EN Title — `Extra Health for Garmin` | READY (23/30) |
| Short description (en-US) | → EN Short description | READY (71/80) |
| Full description (en-US) | → EN Full description | READY (3748/4000) |
| App icon 512×512 | `docs/images/play-icon-512.png` | READY (32-bit PNG, 19.5 KB) |
| Feature graphic 1024×500 | `docs/images/play-feature-graphic.png` | READY (24-bit no-alpha, 73.3 KB) |
| Phone screenshots (en-US) | `docs/screenshots/home.png`, `docs/screenshots/settings.png`, `docs/screenshots/measurements.png`, `docs/screenshots/source-detail.png`, `docs/screenshots/addsource-typepicker-en.png`, `docs/screenshots/addsource-blescan-en.png` | 6 of 4+ READY — all six committed (the 3.3.0 refresh added Measurements and source detail); the Russian screenshot set is still missing (see the ru-RU row below) |
| App name (ru-RU) | → RU Название (identical Latin brand title) | READY (23/30) |
| Short description (ru-RU) | → RU Краткое описание | READY (64/80) |
| Full description (ru-RU) | → RU Полное описание | READY (3880/4000) |
| Phone screenshots (ru-RU) | RU set (Home/Settings/Measurements/add-source) | NOT READY — 0 committed (session captures pending the owner's personal-data decision); OPTIONAL at launch: Play falls back to EN graphics — add the RU set in a later release |

Adding the RU translation (after the device-session screenshots exist): Main store listing →
Languages and translations → "Add your own translation text" → ru-RU → paste the three RU blocks
from `docs/play/listing.md`. The title stays `Extra Health for Garmin` in both locales (locked
brand decision, documented in the listing file).

The full description's closing blocks (non-affiliation line and the three-claim medical
disclaimer) are part of the consistency contract — never trim or reword them when pasting.

## 4. Demo video script (60–90 s, shot on the real device)

Purpose: reviewer evidence for the App-access note (reviewer devices have no Health Connect
data) and the Health declaration. Unlisted YouTube upload; URL goes only into the console
App-access field.

Storyboard (each beat 6–12 s):

| # | Beat | What is on screen | Say/show |
| --- | --- | --- | --- |
| 1 | Fresh install | Launcher → app opened, Home empty state | "Extra Health syncs your Health Connect data into your own Garmin Connect account — and can bring your Garmin watch's recovery metrics back into Health Connect." |
| 2 | Health Connect grant | In-app Settings → Health Connect → permission screen with the app's permission list | Show granting the read permissions; show the in-app privacy dialog that precedes it. |
| 3 | Garmin login | App-level login dialog (email + password, MFA field visible) | Use the TEST account; type a dummy-looking password (never the real one on camera — pause recording while typing or use a throwaway value, then resume). |
| 4 | Sync now | Home screen, "Sync now" tap | Sample weigh-ins exist (added before recording via a HC sample-data app). |
| 5 | Upload outcome | Home status line turns OK; last-weigh-in hero shows the value | "Weigh-ins become standard weight-scale entries in Garmin Connect." |
| 6 | Proof in Garmin Connect | Garmin Connect (web or app) → weight/glance or blood-pressure view | Show the just-uploaded entries visible in the account. |
| 7 | Omron "Read now" | Measurements tab → source card → "Read now" → reading lands in the list | Quick clip; an automatic read also runs on every app open when the monitor is awake (automatic upload on) — no tap needed; if no monitor at hand, show the add-source scan flow instead and say hardware is optional. |
| 8 | Recovery metrics (optional export) | Settings → Health Connect → turn the block's master switch on (no permission screen — the five metric switches appear, all off) → turn one metric on → the Android permission screen shows exactly that one write permission → Health Connect's data view lists the record under Extra Health Garmin | "Off until you turn a metric on — the master switch asks for nothing, and then only that metric's write permission is asked for." Needs a test Garmin account whose watch records the metric; if none, show the switch staying off and say the feature is opt-in. |
| 9 | Disclaimer | Settings → About → the not-a-medical-device row visible | End on it: "A data-synchronization tool — not a medical device." |

Recording tips:

- Device UI locale set to **English** for the whole video.
- **No personal data visible**: test Garmin account only, no real notifications (enable Do Not
  Disturb), no personal photos/live wallpaper on the lock screen if the launcher appears.
- **Portrait (vertical) only**, 1080p or higher, stable framing; screen recorder of the device
  itself is fine.
- Keep total length 60–90 s; one continuous take per beat, cuts between beats.
- Upload unlisted; never public (it contains the app UI and a Garmin account email — the test
  one).

## 5. AAB upload and Play App Signing (existing-key transfer)

1. **Build the bundle — always with the self-update switched off.** Every Google Play build MUST
   pass `-Pehg.selfUpdate=false` (since 3.5.0). Reason: the GitHub-Release APK can update itself
   from the project's GitHub Releases (`update/`, two install permissions, a status receiver),
   and Play's **Device and Network Abuse** policy forbids an app to update itself by any method
   other than Play's, and requires package installs to be user-initiated. The switch is on by
   default (`app/build.gradle`), so a plain `bundleRelease` would ship the updater. With the
   switch off, `StripSelfUpdateManifestTask` removes `REQUEST_INSTALL_PACKAGES`,
   `UPDATE_PACKAGES_WITHOUT_USER_ACTION` and the `update.UpdateStatusReceiver` component from the
   merged manifest — and fails the build if any of them survives — while `BuildConfig.GITHUB_SELF_UPDATE=false`
   turns every updater entry point off (no "App updates" block, no Home line, no worker phase).

   ```bash
   ./gradlew bundleRelease -Pehg.selfUpdate=false
   # → app/build/outputs/bundle/release/app-release.aab
   ```

   Signing passwords come from Gradle properties `RELEASE_STORE_PASSWORD` /
   `RELEASE_KEY_PASSWORD` (local `gradle.properties` or `-P` flags; the in-repo fallback is the
   development default `android` — the real release keystore uses the owner's private values,
   which never enter the repo).

   Verify the artifact before uploading (an on-disk bundle can be stale from an earlier build —
   a v3.1.0-era bundle was caught this way):

   ```bash
   java -jar bundletool.jar dump manifest --bundle=app/build/outputs/bundle/release/app-release.aab \
     | grep -E 'versionCode|versionName|REQUEST_INSTALL_PACKAGES|UPDATE_PACKAGES_WITHOUT_USER_ACTION|UpdateStatusReceiver'
   # expect versionCode="12" versionName="3.5.0" (bump the expectations on future releases)
   # and NO line mentioning either install permission or the status receiver — a hit means the
   # build forgot -Pehg.selfUpdate=false: rebuild, never upload it
   ```

2. Upload the AAB to the first track (§6a: internal testing; §6b: the closed test you create
   first). On this first upload the console enrolls the app in **Play App Signing** — choose
   **"Export and upload existing key (using Java keystore)"** so the Play build keeps the SAME
   certificate as the GitHub-release APK (signature continuity is an epic requirement: migrating
   users must update over the GitHub APK without uninstall/data loss).

3. PEPK export. Download `pepk.jar` from the console's own instructions page, then run the
   command **exactly as the console page prints it** — the flag set varies by console generation.
   The two known forms (placeholders stand where the console inserts its values):

   Form A — file-based key (download the `.pem` from the same page):

   ```bash
   java -jar pepk.jar \
     --keystore=app/release.keystore \
     --alias=release \
     --output=encryption_key.zip \
     --include-cert \
     --rsa-aes-encryption \
     --encryption-key-path=[PLACEHOLDER: encryption_public_key.pem downloaded from the console page]
   ```

   Form B — inline key + IV values (older console generation):

   ```bash
   java -jar pepk.jar \
     --keystore=app/release.keystore \
     --alias=release \
     --output=encryption_key.zip \
     --include-cert \
     --encryption-key=[PLACEHOLDER: value printed by the console page] \
     --iv=[PLACEHOLDER: value printed by the console page]
   ```

   The tool prompts for the keystore/key passwords interactively (the same values as the Gradle
   properties). Upload the resulting `encryption_key.zip` where the page asks. The zip and the
   console parameters are single-use — nothing reusable is ever stored.

4. **Verification (do not skip).** After the first AAB is uploaded and App Signing is enrolled,
   open the app's signing/integrity page in the console and check the **app signing certificate
   SHA-256** (also called the upload-encrypted key's app signature) equals, character for
   character (lowercase hex, no colons):

   ```text
   46902c52bd3d48b45346ad57e90872545abf7c50768c2e8427058af975cb82fa
   ```

   Local counterpart to compare against (prints the certificate fingerprints of the release
   keystore):

   ```bash
   keytool -list -v -keystore app/release.keystore -alias release | grep -i sha256
   ```

   If the console shows a different fingerprint, STOP — a Google-generated key was enrolled;
   that breaks signature continuity (epic anti-pattern). Contact Play support to reset App
   Signing before proceeding; do not ship.

5. While the first upload processes, also check the console for the 16 KB page-size warning
   (requirement for new apps targeting 35+; the pure-Kotlin app + Java FIT SDK is expected
   clean — a warning would need investigation, not bypass).

## 6. Release track — branch by account creation date (see §0)

### 6a. Production branch (account created on or before 2023-11-13)

1. **Internal testing first**: upload the AAB (§5) to the Internal testing track, roll out.
   Wait for the **pre-launch report** (runs automatically on real devices), then review it —
   at minimum the **Crashes** and **Accessibility** tabs; fix or consciously accept every finding
   before moving on.
2. **Production staged rollout**: create a Production release with the same AAB, staged:
   - Stage 1: **20%** of users. Hold ≥24 h; watch Android Vitals (crash rate, ANRs) and any user
     feedback.
   - Stage 2: **50%**. Hold ≥24 h, same watch.
   - Stage 3: **100%**.
   - Halt (halt rollout button) on any vitals spike; fix, new versionCode, restart the ladder.

### 6b. Closed-test branch (account created after 2023-11-13)

Prerequisite semantics (exact, do not improvise): production access requires **at least 12
testers continuously opted-in for 14 full days**. "Continuously" is the tripwire — a day counts
only if ≥12 testers are opted in for that whole day; churn (testers leaving) resets the count and
effectively restarts the clock. Recruit 15–20 testers to have margin over 12.

1. **Create the closed track**: Testing → Closed testing → create track (e.g. "Closed test 1").
2. **Recruit**: publish the invite `docs/play/tester-invite.md` (EN+RU) as a GitHub issue or
   discussion in the project repo (owner replaces the opt-in `[PLACEHOLDER]` when posting).
3. **Add testers**: add the collected email list in the track's testers tab (email list method;
   Google emails opted-in testers the opt-in page). Testers opt in via the generated link:
   `[PLACEHOLDER: opt-in link]`.
4. **Upload and roll out** the AAB (§5) to the closed track. Opted-in testers install from Play;
   the Play build installs over the GitHub APK — same signature, no uninstall, data preserved.
5. **Engagement watch** (the churn tripwire): at least weekly, open the console's tester/
   engagement metrics for the track and confirm ≥12 testers remain opted-in; if the count drops,
   recruit replacements immediately (each new tester extends the 14-day window by their own
   tenure — the goal is one continuous 14-day span with ≥12).
6. **After 14 full days** with ≥12 continuously opted-in: complete the **"Apply for
   production"** questionnaire in the console. Draft answers (fill the placeholders from the
   actual test):

   - *What does your app do?* —
     ```text
     Extra Health syncs the user's own health data — weigh-ins and body composition from Health Connect, blood pressure from the user's Bluetooth monitor or Health Connect, and hydration totals — into the user's own Garmin Connect account; when the user turns it on, it also brings the user's own Garmin watch recovery metrics (heart-rate variability, blood oxygen, respiration, VO2 max, skin temperature) into Health Connect on the device. Every transfer is user-initiated or runs on the user-enabled periodic sync; the app stores everything on the device, has no server, no ads and no analytics.
     ```
   - *How was the test run / who were the testers?* —
     ```text
     The test was run with volunteer testers from the app's open-source community on GitHub (github.com/zamotkin/extrahealthgarmin), invited via a public issue. [PLACEHOLDER: number] testers opted in and used the app continuously for 14 days.
     ```
   - *What feedback did you receive and what did you change?* —
     ```text
     [PLACEHOLDER: test feedback summary — list the concrete issues raised]
     Changes made during testing: [PLACEHOLDER: changes made during testing — list fixes/versions]
     ```
   - Review of the production application: typically up to 7 days (a range, not a promise).
7. On approval, roll out production — staged as in §6a step 2 (the staged ladder applies here
   too).

## 7. Rejection handling (playbook)

Every rejection: log it in the epic tracker (beads comment: reason + fix + resubmission date)
before doing anything else. Never resubmit unchanged. Typical cycles are days — ranges, not
promises.

| Rejection | Action |
| --- | --- |
| Health apps declaration — "lack of clear justification" | Reword the flagged data type's text strictly per the framing rule in §2.7 (user-initiated export + user's own account signed into in-app + nothing sold/shared/analyzed + in-app rationale dialog). Ensure no text says "needed for app functionality". Resubmit; typically days. |
| Metadata / title — impersonation or branding complaint | Switch the listing title to a fallback, in order: `Extra Health Sync`, then `Health Sync for Garmin`. Update the listing file + console in one go; keep the non-affiliation line high in the full description (first or last block). |
| Data safety mismatch (vs policy or behavior) | Align the form to `docs/privacy-policy.md` (the census: on-device storage, Garmin-only recipients, no analytics). Never align by weakening the policy. Re-run the consistency gate after any text change. |
| Privacy policy URL issue | The URL must be a public SSL non-editable webpage — verify `https://zamotkin.github.io/extrahealthgarmin/privacy-policy` renders logged-out, worldwide (VPN check), over HTTPS. Fix the Pages deployment, not the URL (the URL is printed in the app and listings). |
| Target audience / Families concerns | Confirm the §2.6 answers (13+, not child-directed); check nothing in the listing graphics reads as child-directed. |
| "Sync between incompatible platforms" clause question (bridge-app adjacent risk) | Point the reviewer response at the §2.7 framing: each transfer is user-initiated export into the user's own account that the user signed into inside the app; the app is a user tool, not a platform-integration service acting on its own behalf. |

## 8. After approval

1. **README Play link.** Add the badge/link next to the GitHub Releases install instructions
   (one-liner, filled once the store URL exists):

   ```markdown
   [![Get it on Google Play](https://play.google.com/intl/en_us/badges/static/images/badges/en_badge_web_generic.png)]([PLACEHOLDER: Play store URL])
   ```

   Suggested accompanying line: `Prefer Google Play? Install it here (same app, same data —
   updates arrive a bit later than GitHub releases).`

2. **versionCode discipline.** Every Play upload bumps `versionCode` monotonically — the Play
   submission version being prepared is **12** (versionName 3.5.0; handled together with the
   3.5.0 release notes; this guide only pins the rule). Never reuse or regress a versionCode
   already shipped to Play.
3. Keep both channels alive: GitHub Releases continue publishing with the SAME certificate
   (§5 key transfer is what makes users interchangeable between the two without data loss —
   epic Requirement 7). The two builds differ in one feature: the GitHub-Release APK updates
   itself from GitHub Releases, the Play build carries no updater (§5) and is updated by Play.
4. First post-approval housekeeping: re-run the consistency gate; capture the pre-launch report
   and vitals baselines in the epic; only then close the epic.

---

## Revision log

- 2026-12-31 — initial version (Task 6). Sources: epic research findings 2026-12-31,
  docs/privacy-policy.md, docs/play/listing.md, Task 2 census.
- 2027-01-01 — updated for the 3.4.0 submission: the 3.3.0 automatic reads (a BLE source with
  automatic upload on is read once per app open and by the ~3-hourly pass, while the monitor
  is awake) are reflected in the READ_BLOOD_PRESSURE justification, the demo-video script and
  the store-listing table; the description counts corrected to the listing's fresh recount
  (EN 2707, RU 2773 after the RU block gained the 3.3.0 sentences); the release
  expectation moved to versionCode 11 / versionName 3.4.0; the committed EN screenshots
  (Measurements and source detail added) are reflected.
- 2027-01-01 — presence watch (owner decision: part of 3.4.0) reflected: the §2.7 framing rule
  and the READ_BLOOD_PRESSURE justification name the opt-in system-triggered read (Android 12+,
  per-monitor setting, woken by the system, no notification, no app-side scanning); the
  manifest-permission note covers the two new normal permissions; the §2.8 note states that no
  data-safety answer changes (no new data collection); the listing recount after both full
  descriptions gained the watch sentences (EN 2707 → 3054, RU 2773 → 3097) is carried into §3.
- 2027-01-02 — updated for the 3.5.0 submission: the reverse export (Garmin Connect → Health
  Connect, opt-in) is declared in §2.7 with five write-permission justifications
  (WRITE_HEART_RATE_VARIABILITY, WRITE_OXYGEN_SATURATION, WRITE_RESPIRATORY_RATE, WRITE_VO2_MAX,
  WRITE_SKIN_TEMPERATURE) and the Play build's permission list; the §2.8 note states that the
  export and the self-update change no data-safety answer; the census input names the two GitHub
  endpoints of the GitHub-Release build and the rule that every Play build passes
  `-Pehg.selfUpdate=false` (§5, with the manifest check in the verify step — Play's Device and
  Network Abuse policy); the demo-video script gains a recovery-metrics beat; the listing recount
  after both full descriptions gained the export sentences (EN 3054 → 3748, RU 3097 → 3880) is
  carried into §3; the release expectation moved to versionCode 12 / versionName 3.5.0.
