# Play Console listing — Extra Health (paste-in source)

Single source for the Google Play "Main store listing" fields, English (en-US, default)
and Russian (ru-RU). Copy each fenced block verbatim into the console; character counts
are stated per block and verified programmatically with `len()` (see
[Verification](#verification)).

> This file publishes publicly via GitHub Pages together with the rest of `docs/`:
> it deliberately contains **no credentials, no reviewer strategy, no console-only
> material** (app-access test accounts, content-rating answers, data-safety form).

---

## English (en-US — default listing)

### Title (limit 30)

```text
Extra Health for Garmin
```

**CHARS: 23 (limit 30)** — locked by the epic decision; the in-app label and GitHub
stay "Extra Health Garmin".

### Short description (limit 80)

```text
Sync weigh-ins and blood pressure from Health Connect to Garmin Connect
```

**CHARS: 71 (limit 80)**

### Full description (limit 4000)

```text
Extra Health moves the health data you already have between Health Connect and the Garmin Connect account you already use — straight from your phone, with no middleman server.

<b>WHAT IT DOES</b>
<br>• Body composition from Health Connect: weight, body fat, bone mass, lean body mass, body water, basal metabolic rate and height, with BMI computed for you. Measurements taken at the same moment are merged into one weigh-in.
<br>• Blood pressure from the monitor you own: an Omron M7 Intelli IT over its own Bluetooth LE channel, any standard BLE Blood Pressure Service (0x1810) monitor, or Health Connect itself. Pairing is guided, and with automatic upload on the monitor is read — and its new readings sent — without any tap, while it is awake. On Android 12 or newer you can additionally turn on "Read right after each measurement": the system itself then notices when the monitor starts broadcasting after a measurement and wakes the app — with no notification.
<br>• Hydration (optional): new water entries from Health Connect are added to Garmin Connect's daily hydration log.
<br>• Recovery metrics back into Health Connect (optional, off by default): the nightly heart-rate variability, blood oxygen, respiration, VO2 max and skin temperature your Garmin watch records are read from your own Garmin Connect account and written into Health Connect — one switch and one permission per metric, no duplicates — so the apps that read Health Connect can see them. Skin temperature needs Android 14 or newer.

<b>HOW IT WORKS</b>
<br>1. Grant the Health Connect read permissions in the app.
<br>2. Sign in to your own Garmin account — email, password and MFA code. Only encrypted session tokens are stored on the device, never your password.
<br>3. Sync: tap "Sync now", or let the automatic sync run — about every 3 hours and once each time you open the app; with "Read right after each measurement" on (Android 12+), also right after a measurement — the app is woken by Android itself.
<br>4. Optionally turn on recovery metrics under Settings → Health Connect: each metric asks for its own Health Connect write permission and starts with the last 30 days.

Weigh-ins and blood-pressure readings are uploaded with the official Garmin FIT SDK as standard weight-scale and blood-pressure files. Uploaded records are journaled on your device, so nothing is ever sent twice.

<b>PRIVACY</b>
<br>• Everything is stored on your device. The only destination is Garmin Connect, and data leaves it only when a sync runs — tapped or automatic.
<br>• No ads, no analytics, no trackers, no developer server.
<br>• Garmin tokens and the Bluetooth pairing key are encrypted in the Android Keystore.
<br>• Privacy policy: https://zamotkin.github.io/extrahealthgarmin/privacy-policy

<b>REQUIREMENTS</b>
<br>• Android 8.0+ with Health Connect by Google, and a Garmin account (garmin.com; Garmin Connect China accounts are not supported).
<br>• Blood-pressure hardware is optional — without a monitor the app still syncs weigh-ins and hydration.
<br>• Recovery metrics appear only for what your Garmin device records.
<br>• Omron support is model-specific: the proprietary Bluetooth readout is implemented for the Omron M7 Intelli IT (HEM-7361T); other Omron models are untested. Standard-BLE Omron monitors work through the 0x1810 source.

Open source (MIT): https://github.com/zamotkin/extrahealthgarmin

This app is not affiliated with or endorsed by Garmin. "Garmin" and "Garmin Connect" are trademarks of Garmin Ltd.

Extra Health Garmin is not a medical device and does not diagnose, treat, cure, or prevent any medical condition. Blood pressure and body-composition readings are informational only — consult a healthcare professional for medical advice.
```

**CHARS: 3748 (limit 4000)** — plain text + the only HTML Play allows here (`<b>`, `<br>`).

---

## Русский (ru-RU)

### Название (лимит 30)

```text
Extra Health for Garmin
```

**CHARS: 23 (limit 30)** — the EN brand title is kept for RU too (common practice for
tool apps; the brand reads as Latin in both locales, and a transliteration would spend
the 30-char budget without adding meaning). The body text below is fully Russian.

### Краткое описание (лимит 80)

```text
Синхронизация веса и давления из Health Connect в Garmin Connect
```

**CHARS: 64 (limit 80)**

### Полное описание (лимит 4000)

```text
Extra Health перемещает уже собранные данные о здоровье между Health Connect и вашим аккаунтом Garmin Connect — прямо с телефона, без промежуточных серверов.

<b>ЧТО ДЕЛАЕТ ПРИЛОЖЕНИЕ</b>
<br>• Состав тела из Health Connect: вес, процент жира, костная и мышечная масса, вода, базальный метаболизм и рост; BMI вычисляется автоматически. Измерения, сделанные в один момент, объединяются в одно взвешивание.
<br>• Давление с вашего монитора: Omron M7 Intelli IT по собственному каналу Bluetooth LE, любой стандартный монитор BLE Blood Pressure Service (0x1810) или сам Health Connect. Сопряжение проходит в пошаговом режиме, а с включённой автозагрузкой тонометр читается — и новые показания отправляются — без нажатий, пока он не спит. На Android 12 и новее можно дополнительно включить «Читать сразу после измерения»: тогда сама система замечает, когда тонометр начинает вещать после измерения, и будит приложение — без уведомления.
<br>• Питьевая вода (опционально): новые записи из Health Connect добавляются в дневной журнал гидратации Garmin Connect.
<br>• Метрики восстановления обратно в Health Connect (опционально, выключено по умолчанию): ночная вариабельность сердечного ритма, кислород в крови, дыхание, VO2 max и температура кожи, которые записывают ваши часы Garmin, читаются из вашего собственного аккаунта Garmin Connect и записываются в Health Connect — по одному переключателю и одному разрешению на метрику, без дублей, — так что приложения, читающие Health Connect, их видят. Для температуры кожи нужен Android 14 или новее.

<b>КАК ЭТО РАБОТАЕТ</b>
<br>1. Выдайте приложению разрешения на чтение данных в Health Connect.
<br>2. Войдите в свой аккаунт Garmin — email, пароль и код MFA. На устройстве хранятся только зашифрованные токены сеанса, пароль — никогда.
<br>3. Синхронизируйте: кнопкой «Синхронизировать» или фоновой синхронизацией — примерно раз в 3 часа и при каждом открытии приложения; с включённой настройкой «Читать сразу после измерения» (Android 12+) — и сразу после измерения: приложение будит сам Android.
<br>4. При желании включите метрики восстановления в Настройки → Health Connect: каждая метрика запросит своё разрешение на запись в Health Connect и начнёт с последних 30 дней.

Взвешивания и измерения давления загружаются официальным Garmin FIT SDK стандартными файлами weight_scale и blood_pressure. Загруженные записи журналируются на устройстве, поэтому ничего не отправляется дважды.

<b>КОНФИДЕНЦИАЛЬНОСТЬ</b>
<br>• Все данные хранятся на вашем устройстве. Единственный получатель — Garmin Connect, и только при синхронизации — по нажатию или автоматической.
<br>• Без рекламы, аналитики и трекеров; сервера разработчика не существует.
<br>• Токены Garmin и ключ сопряжения Bluetooth шифруются в Android Keystore.
<br>• Политика конфиденциальности: https://zamotkin.github.io/extrahealthgarmin/privacy-policy

<b>ТРЕБОВАНИЯ</b>
<br>• Android 8.0+ с Health Connect от Google и аккаунт Garmin (garmin.com; аккаунты Garmin Connect China не поддерживаются).
<br>• Монитор давления не обязателен — без него приложение по-прежнему синхронизирует взвешивания и данные о воде.
<br>• Метрики восстановления появляются только для того, что записывает ваш гаджет Garmin.
<br>• Поддержка Omron зависит от модели: проприетарное чтение по Bluetooth реализовано для Omron M7 Intelli IT (HEM-7361T); другие модели Omron не тестировались. Мониторы Omron со стандартным BLE работают через источник 0x1810.

Открытый исходный код (MIT): https://github.com/zamotkin/extrahealthgarmin

Приложение не связано с Garmin Ltd., не поддержано и не спонсировано ею. «Garmin» и «Garmin Connect» — товарные знаки Garmin Ltd.

Extra Health Garmin — не медицинский прибор и не предназначен для диагностики, лечения или профилактики заболеваний. Показания давления и состава тела носят информационный характер — за медицинскими консультациями обращайтесь к врачу.
```

**CHARS: 3880 (limit 4000)**

---

## Asset manifest

Every Play Console graphics/text field mapped to its repo artifact or an explicit gap.

| Console field | Locale | Artifact / source | Status |
| --- | --- | --- | --- |
| App name (title) | en-US | `docs/play/listing.md` → EN Title | READY — 23/30 |
| App name (title) | ru-RU | `docs/play/listing.md` → RU Название | READY — 23/30 |
| Short description | en-US | `docs/play/listing.md` → EN Short | READY — 71/80 |
| Short description | ru-RU | `docs/play/listing.md` → RU Краткое | READY — 64/80 |
| Full description | en-US | `docs/play/listing.md` → EN Full | READY — 3748/4000 |
| Full description | ru-RU | `docs/play/listing.md` → RU Полное | READY — 3880/4000 |
| App icon — 512×512, 32-bit PNG, ≤1 MB | — | `docs/images/play-icon-512.png` | READY — rasterized from the launcher vector drawables (`ic_launcher_background` + `ic_launcher_foreground`) at native 512, no upscaling; generator `docs/images/play-icon-512.py` |
| Feature graphic — 1024×500, 24-bit PNG without alpha, ≤1 MB | — | `docs/images/play-feature-graphic.png` | READY — generator `docs/images/play-feature-graphic.py` (adapted from the social-preview banner); all text inside the 918×450 safe zone |
| Phone screenshots (2 min, 4+ recommended) | en-US | `docs/screenshots/home.png`, `docs/screenshots/settings.png`, `docs/screenshots/measurements.png`, `docs/screenshots/source-detail.png`, `docs/screenshots/addsource-typepicker-en.png`, `docs/screenshots/addsource-blescan-en.png` | 6 of 4+ READY — the Measurements and source-detail shots were captured on a real monitor and committed with 3.3.0 (`f0671ef`) |
| Phone screenshots | ru-RU | — (session captures `home-ru.png`/`settings-ru.png` sit in `/tmp/gpp-task3-shots/ru/` pending the owner's personal-data decision) | NOT READY — 0 committed RU shots. The two `docs/images/screenshot-add-source-*.png` are NOT valid RU seeds (the type-picker file actually shows an English Settings screen — likely a phantom-frame capture). Full RU set → follow-up device session; OPTIONAL at launch — Play falls back to EN graphics for locales without overrides |
| Feature video | — | — | NOT PLANNED — optional field, skipped for the first release |

Note: the console-only items (app-access test account, content-rating questionnaire,
Health-apps declaration, data-safety form) are intentionally not repo artifacts of this
task; they are entered directly in Play Console per epic Requirements 4–5.

## Gaps for the follow-up device session

1. **EN screenshots — closed 2027-01-01**: `measurements.png` and `source-detail.png`
   were captured on a real monitor and committed with 3.3.0 (`f0671ef`); all six
   English screenshots are committed. Re-shoot only a picture whose screen changed.
2. **RU screenshot set** — Home/Settings captured to the session's `/tmp` (owner-data
   decision pending); Measurements RU still uncaptured (same BP-source dependency);
   locale switch on this firmware:
   `adb shell cmd locale set-app-locales com.zamotkin.extrahealthgarmin --locales ru`
   (project screenshot pipeline: verify on-screen text via `uiautomator dump` first —
   `adb screencap` serves phantom frames on this beta firmware).
3. **Aspect-ratio trap** — the current captures are 1344×2992 = aspect 2.226 against
   Play's 2.30 cap. Any recapture on a different device must re-check all four
   constraints (min side ≥320, max side ≤3840, aspect ≤2.3, PNG ≤8 MB) and crop or
   pick differently if exceeded.
4. **RU seeds invalidated** — the two `docs/images/screenshot-add-source-*.png` files are not
   usable as RU seeds: the type-picker file actually shows an English Settings screen (probably
   a phantom frame at capture time). Capture the RU set fresh at the follow-up session, or
   launch with EN-only graphics and add the RU set later (Play falls back to EN).

## Verification

All counts and asset constraints below were produced programmatically (Python `len()`
over the fenced blocks of this very file, and Pillow over the produced assets) — the
output is the gate for this task; refresh it after any edit:

```text
CHARS 23/30 OK  (EN title)      CHARS 23/30 OK  (RU title)
CHARS 71/80 OK  (EN short)      CHARS 64/80 OK  (RU short)
CHARS 3748/4000 OK (EN full)    CHARS 3880/4000 OK (RU full)

docs/images/play-feature-graphic.png: 1024x500 mode=RGB 73.3 KB
  -> OK (need 1024x500 RGB no-alpha <1 MB)
docs/images/play-icon-512.png: 512x512 mode=RGBA 19.5 KB
  -> OK (need 512x512 32-bit <1 MB)

docs/screenshots/home.png:                       1344x2992 aspect=2.226 197 KB -> OK
docs/screenshots/settings.png:                   1344x2992 aspect=2.226 314 KB -> OK
docs/screenshots/measurements.png:               1344x2992 aspect=2.226 456 KB -> OK
docs/screenshots/source-detail.png:              1344x2992 aspect=2.226 185 KB -> OK
docs/screenshots/addsource-typepicker-en.png:     1344x2992 aspect=2.226 250 KB -> OK
docs/screenshots/addsource-blescan-en.png:        1344x2992 aspect=2.226 181 KB -> OK
  (screenshot constraints: min side >=320, max side <=3840, aspect <=2.3, PNG <8 MB;
   the invalidated docs/images seeds are not listing assets and are not checked here)

play-feature-graphic.py safe-zone report (text bboxes vs safe zone [53,25,971,475],
margins in px, all positive):
  pill    L27 T31 R607 B408   title   L11 T88  R580 B316
  tagline L11 T183 R492 B247  value   L11 T222 R400 B208
  bullet1 L33 T281 R510 B152  bullet2 L33 T319 R393 B114
```
