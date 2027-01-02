---
title: Privacy Policy
canonical_url: https://zamotkin.github.io/extrahealthgarmin/privacy-policy
---

# Privacy Policy — Extra Health Garmin

**Effective date:** 2027-01-02
**Canonical URL:** <https://zamotkin.github.io/extrahealthgarmin/privacy-policy>

This policy describes what the Android app **Extra Health Garmin** ("the app") reads, stores and
transmits, and how you can delete your data. It applies to the app as distributed on Google Play
and in the APK published on the project's GitHub Releases. The two differ in one feature only — the
in-app updater, which a Google Play build does not contain — and the text below says so wherever it
matters.

## 1. Who is responsible

Extra Health Garmin is an independent open-source project by **Dmitry Zamotkin**. Contact for any
privacy question or request: **extrahealthgarmin@gmail.com**.

The project is not affiliated with, endorsed by or sponsored by Garmin Ltd. or Google. "Garmin",
"Garmin Connect" and "Health Connect" are trademarks of their respective owners, referenced here
only to describe interoperability with their services.

## 2. Data the app reads

**From Health Connect** (only after you grant the permissions — the app never changes or deletes
anything in Health Connect that it did not write itself; the one thing it writes there is the
optional recovery-metrics export described next, and one of its own records may be replaced when
Garmin revises a value):

- weight, body fat, bone mass, lean body mass, body water, basal metabolic rate and height — the
  basis of the weigh-in sync;
- blood pressure and hydration — only if you enable those optional sources.

Reads happen when you tap "Sync now", once each time you open the app, and periodically in the
background (approximately every 3 hours) while the sync is enabled, so new measurements reach
your Garmin Connect account without manual action.

**From Garmin Connect, into Health Connect** (only if you turn a metric of the optional
recovery-metrics export on; nothing is read until you do): the app reads five nightly metrics from
*your own* Garmin Connect account through the Garmin session you signed into — heart-rate
variability (the night's average), blood oxygen and respiration (the nightly sleep averages), VO2
max (the running and the cycling estimate) and skin temperature (the night's deviation from your
baseline) — and writes them as records into Health Connect on your device, attributed to your
Garmin watch. Each metric has its own switch and its own Health Connect write permission, which
the app asks for only when you turn that metric on; the export's master switch only reveals the
metric switches and asks for no permission. Every record carries an identifier built from the
metric and the date (for VO2 max the sport too — running or cycling), so a repeated sync never
creates a second copy, and the app's own weigh-in, blood-pressure and hydration syncs never read
back what the export wrote. The first pass reads the last 30 days; later passes read only new
dates plus a two-day overlap. Nothing is sent to Garmin in this direction.

**From Bluetooth blood-pressure monitors** (only if you connect one): the Omron M7 Intelli IT
(Omron's vendor-specific protocol) and monitors implementing the standard Bluetooth Blood
Pressure Service. The app reads stored measurements with their timestamps directly from the
device — when you tap "Read now" and, for a source with "Upload to Garmin automatically"
turned on, automatically without any tap: once each time you open the app and by the periodic
background pass (approximately every 3 hours), whenever the monitor is awake. On Android 12 or
newer, where the system provides it, such a source can additionally be set to "Read right after
each measurement": one system dialog associates the monitor with the app, and from then on Android
itself notices when the monitor starts broadcasting after a measurement and wakes the app, which
reads the monitor and uploads the readings exactly as the background pass does — with no
notification and without the app scanning by itself. Removing the source also removes that
association. On Android 8 to 11 the setting does not exist; if the app was force-stopped or
Bluetooth is off, readings wait for the next regular pass. Pairing an Omron
monitor creates the standard Android Bluetooth bond and programs the app's pairing key into
the monitor; standard-BLE monitors use the system's own bonding. Removing a source in the app
also removes its Bluetooth bond. Bluetooth scanning never derives or records your location.

**Your Garmin account credentials**: to sign in to *your own* Garmin Connect account the app asks
for your Garmin email, password and — when Garmin requires it — a one-time MFA code. These are
used only for the sign-in exchange with Garmin's own servers and are **never persisted**; the app
keeps only the OAuth tokens Garmin returns.

## 3. Purposes

Everything the app reads is used for exactly three things:

1. syncing your measurements **into your own Garmin Connect account** (weigh-ins as
   weight-scale entries, blood-pressure readings, daily hydration totals) — initiated by you or
   by the automatic reads described above;
2. bringing your Garmin watch's nightly recovery metrics **into Health Connect on your device**
   (the optional export described above) — initiated by you when you turn a metric on, then run
   by the same sync passes;
3. keeping small amounts of local bookkeeping (record identifiers, sync timestamps, upload
   journals) so the same measurement is never read twice or uploaded twice.

The system-triggered read after a measurement (when you have enabled that setting) changes only
when a blood-pressure read happens — never what is read or where it goes.

Separate from all of this, the build published on GitHub Releases checks for app updates: one
unauthenticated request to GitHub named in section 4. It carries no measurement, no identifier
and nothing about you.

There is no other use. The app has no user profiles, no accounts of its own and no server
operated by the developer.

## 4. Storage and security

All data is stored **on your device only**:

- `hc-sync-state.json` — the weigh-in bookkeeping: the record identifiers of the uploaded
  weigh-ins, the changes token, the time of the last sync and the most recent height value (kept
  to compute BMI); `upload_journal.json` — the time and the weight of every weigh-in already sent
  to Garmin, so it is never sent twice; `bp_upload_journal.json` — only the timestamp and the
  user slot of each blood-pressure reading already sent. Small JSON files in the app's
  private storage; the first two are excluded from backup and device transfer (below).
- `blood_pressure.db` — the blood-pressure readings from your monitors, a local database inside
  the app's private storage; `blood-pressure-sync.json` — the readings waiting for the heart
  rate Garmin requires before they can be uploaded; `hydration-sync.json` — the hydration entries
  awaiting upload and the ones already added (so a later deletion or edit can be taken back).
  The two state files carry readings and are excluded from backup and device transfer (below).
- `ble1810-fingerprints/` — one small file per standard-Bluetooth blood-pressure monitor: the
  dedup fingerprints of the readings it delivered without a timestamp (systolic, diastolic,
  mean arterial pressure, pulse, measurement status and user slot — no time), so a re-read of
  the monitor never imports the same reading twice. The folder is excluded from backup and
  device transfer (below).
- `reverse-sync-state.json` — recovery-metrics export bookkeeping (per metric: which dates were
  handled, when the last pass succeeded, how many records were written); a local JSON file; no
  values.
- `bp-sources.json` — connected-source settings (device name/address, user slot, sync mode,
  automatic-upload flag); a local JSON file; no readings.
- The updater's bookkeeping (GitHub Releases build: when it last checked, which release is
  waiting, the automatic-updates switch, and the release the system refused to install) — a small
  local preferences file; a downloaded update
  APK lives in the app's private cache until it is installed or deleted after a failed attempt.
- Garmin OAuth tokens and the Bluetooth pairing key — encrypted at rest with AES keys that live
  in the Android Keystore and never leave the device in usable form.

The blood-pressure database, its upload journal, the two state files that carry readings
(`blood-pressure-sync.json`, `hydration-sync.json`), the weigh-in upload journal
(`upload_journal.json`), the weigh-in sync state (`hc-sync-state.json`, excluded for the height
value it caches) and the standard-Bluetooth fingerprint journals (`ble1810-fingerprints/`) are
additionally **excluded from Android's cloud backup and device-to-device transfer**
(`res/xml/backup_rules.xml`, `res/xml/data_extraction_rules.xml`) — losing the two state files in
a restore costs only a fresh changes token, and losing the weigh-in journal or the weigh-in sync
state costs a fresh first-run read of the last 30 days, deduplicated against what Garmin Connect
already holds. The other local files — connected-source settings (a device name and address, no
readings) and the export's dates and counts — contain no credentials and no readings and may be
included in Android's standard device backup as ciphertext or non-sensitive bookkeeping.

The blood-pressure category shown next to each reading in the app (AHA/ACC 2017 thresholds) is
computed on your device from that reading, for display only — it is neither stored nor
transmitted.

Everything the app transmits goes over HTTPS (TLS). To Garmin: the sign-in exchange with Garmin's
single sign-on and token services, the measurement uploads to Garmin Connect — always into your
own account — and the reads of your recovery metrics from Garmin Connect. To GitHub, only in the
build published on GitHub Releases: the update check (`api.github.com`, at most one request every
12 hours, triggered when you open the app or a background sync pass runs, plus a manual "Check
for updates") and the download of a new version (a `github.com` URL that redirects to a GitHub-owned
asset host — over HTTPS only; a redirect to plain HTTP is not followed). Both requests are
unauthenticated — no credential, no account, no identifier, nothing about you or your
measurements is sent; the app does not hold a GitHub token at all, and the one header it adds
asks GitHub for JSON. A Google Play build makes no request to GitHub. The developer operates
**no server** and has no access to your account or your measurements.

## 5. Third parties

Two third parties are involved. **Garmin** (Garmin Connect), acting under your own account and
Garmin's own privacy policy, for everything described above. And **GitHub** (github.com), which
hosts the project's releases and serves the update check and download — only in the build published
on GitHub Releases, never in a Google Play build. The app contains **no advertising, no
analytics, no crash reporters and no tracking SDKs of any kind** — the dependency list of the
build contains none.

## 6. Permissions the app requests and why

- **Health Connect read permissions** (weight, body fat, bone mass, lean body mass, body water,
  basal metabolic rate, height, and — optionally — blood pressure and hydration): to read the
  measurements you asked to sync.
- **Health Connect write permissions** (heart rate variability, oxygen saturation, respiratory
  rate, VO2 max and skin temperature — optionally): only for the recovery-metrics export. Each is
  requested at the moment you turn its metric on, and only that one; the export's master switch,
  which only reveals the metric switches, requests nothing, and a metric you do not turn on is
  never asked for.
- **Health Connect background read**: for the approximately 3-hourly periodic sync, so new data
  reaches Garmin Connect without opening the app.
- **Bluetooth (scan/connect)**: to find and read your blood-pressure monitor. On Android 12+ the
  scan is declared `neverForLocation`; on Android 11 and older the system requires the location
  permission to scan for Bluetooth devices — it is used solely for that scan result and capped to
  those Android versions.
- **Notifications**: only to alert you when the background sync needs your attention (for
  example, the Garmin sign-in expired or Health Connect access was revoked), and — in the build
  published on GitHub Releases — once when an app update is waiting for you. The updater never
  asks for the notification permission itself.
- **Companion-device presence (Android 12+)**: the `REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE`
  permission — a normal permission, granted at install with no prompt — lets the app tell the
  system which associated monitor to watch for the optional "Read right after each measurement"
  setting; the monitor is noticed by the system, not by the app scanning.
- **Boot completion**: the `RECEIVE_BOOT_COMPLETED` permission (also normal, no prompt) lets the
  app re-register that watch after a device restart or an app update, so the setting keeps
  working.
- **Install packages** (`REQUEST_INSTALL_PACKAGES`, `UPDATE_PACKAGES_WITHOUT_USER_ACTION`) — only
  in the build published on GitHub Releases: the in-app updater needs them. The first becomes
  effective only when you approve the app as an install source on Android's own screen — a
  one-time approval you are asked for at the first update you tap, never at install; the second
  is a normal permission granted at install with no prompt and lets the update install without a
  confirmation dialog once the first exists. A Google Play build declares neither and is updated
  by Google Play itself.
- **Internet**: to reach Garmin's services described above and — in the build published on
  GitHub Releases — GitHub's release service.

## 7. Your data and how to delete it

- **Garmin login:** Settings → Garmin Connect → Sign out — deletes the stored tokens
  immediately.
- **Blood-pressure readings:** Settings → Connections → open a source → "Stored readings" →
  delete (per user slot or all stored readings); removing the source deletes its settings and,
  for a Bluetooth monitor, its Android pairing bond.
- **Recovery-metrics export:** turning a metric off (Settings → Health Connect) stops all further
  writes for it; the records already written into Health Connect can be deleted through Health
  Connect's own data management — the app itself never deletes anything in Health Connect.
- **Everything:** uninstalling the app removes every file, database and key the app keeps on the
  device. Clearing the app's data via Android Settings (Settings → Apps → Extra Health Garmin →
  Clear data) has the same effect. Nothing remains on any server of the developer, because
  there is no such server.
- **Health Connect access:** you can revoke the app's Health Connect permissions — read and
  write alike — at any time in the Health Connect settings; from that moment the app can no
  longer read that data, and a metric whose write permission is revoked is shown as off and
  written no more.

Measurements already uploaded to Garmin Connect live in your Garmin account and are governed by
Garmin's own tools and policy; deleting data inside the app does not delete it from Garmin
Connect. Records written into Health Connect by the recovery-metrics export live there under this
app's name and are governed by Health Connect's own tools; the app never deletes them.

## 8. Not a medical device

Extra Health Garmin is a data-synchronization tool. It is **not a medical device** and provides no
medical functions, diagnoses or advice. Do not use it as a basis for medical decisions; consult a
qualified healthcare professional instead.

## 9. Changes to this policy

If this policy changes, the new version replaces this page at the same URL with a new effective
date. Material changes are highlighted in the project's release notes.

---

# Политика конфиденциальности — Extra Health Garmin

**Дата вступления в силу:** 2027-01-02
**Канонический URL:** <https://zamotkin.github.io/extrahealthgarmin/privacy-policy>

Эта политика описывает, какие данные читает, хранит и передаёт Android-приложение **Extra Health
Garmin** («приложение») и как вы можете их удалить. Она действует для приложения, распространяемого
в Google Play и в APK, публикуемом на GitHub Releases проекта. Эти две сборки отличаются только
одной возможностью — встроенным обновлением, которого в сборке для Google Play нет, — и там, где
это важно, текст ниже об этом говорит.

## 1. Кто отвечает

Extra Health Garmin — независимый проект с открытым кодом автора **Дмитрия Замоткина**. Контакт
для любых вопросов и запросов о приватности: **extrahealthgarmin@gmail.com**.

Проект не связан с Garmin Ltd. и Google, не поддержан и не спонсирован ими. «Garmin», «Garmin
Connect» и «Health Connect» — товарные знаки их владельцев, упомянутые здесь только для описания
совместимости с их сервисами.

## 2. Данные, которые читает приложение

**Из Health Connect** (только после выдачи вами разрешений — приложение никогда не изменяет и не
удаляет ничего в Health Connect из того, что записано не им самим; единственное, что оно туда
записывает, — необязательный экспорт метрик восстановления, описанный ниже, и его собственная
запись может быть заменена, когда Garmin уточняет значение):

- вес, процент жира, массу костей, мышечную массу, воду в организме, базальный метаболизм и рост —
  основа синхронизации взвешиваний;
- артериальное давление и потребление жидкости — только если вы включили эти необязательные
  источники.

Чтение происходит по нажатию «Синхронизировать», при каждом открытии приложения и периодически
в фоне (примерно раз в 3 часа), пока включена синхронизация, чтобы новые измерения попадали в
ваш аккаунт Garmin Connect без ручных действий.

**Из Garmin Connect в Health Connect** (только если вы включите метрику необязательного экспорта
метрик восстановления; пока вы этого не сделаете, ничего не читается): приложение читает пять
ночных метрик из *вашего собственного* аккаунта Garmin Connect через сеанс Garmin, в который вы
уже вошли, — вариабельность сердечного ритма (среднее за ночь), кислород в крови и дыхание
(средние за ночной сон), VO2 max (оценка для бега и для велосипеда) и температуру кожи
(отклонение за ночь от вашей базовой линии) — и записывает их как записи в Health Connect на
вашем устройстве, атрибутируя их вашим часам Garmin. У каждой метрики свой переключатель и своё
разрешение Health Connect на запись, которое приложение запрашивает только тогда, когда вы
включаете эту метрику; общий переключатель экспорта только показывает переключатели метрик и
никаких разрешений не запрашивает. Каждая запись несёт идентификатор, построенный из метрики и
даты (для VO2 max — ещё и вида спорта, бега или велосипеда), поэтому повторная синхронизация
никогда не создаёт вторую копию, а собственные синхронизации взвешиваний, давления и жидкости в
приложение никогда не читают обратно то, что экспорт записал. Первый проход читает последние
30 дней; следующие — только новые даты плюс двухдневное перекрытие. В этом направлении в Garmin
ничего не отправляется.

**С Bluetooth-тонометров** (только если вы их подключили): Omron M7 Intelli IT (фирменный протокол
Omron) и приборы со стандартным Bluetooth-сервисом артериального давления. Приложение считывает
сохранённые измерения с отметками времени прямо с устройства — по нажатию «Прочитать сейчас» и,
для источника с включённой настройкой «Загружать в Garmin автоматически», автоматически, без
нажатий: при каждом открытии приложения и периодическим фоновым проходом (примерно раз в
3 часа), пока тонометр не спит. На Android 12 и новее — там, где система это поддерживает, —
такому источнику можно дополнительно включить «Читать сразу после измерения»: одно системное
окно связывает тонометр с приложением, и после этого уже сам Android замечает, когда тонометр
начинает вещать после измерения, и будит приложение, которое читает тонометр и загружает
показания точно так же, как фоновый проход, — без уведомления и без самостоятельного поиска
устройств приложением. Удаление источника удаляет и эту связь. На Android 8–11 такой настройки
нет; если приложение было остановлено принудительно или Bluetooth выключен, показания дождутся
следующего регулярного прохода. Подключение тонометра Omron создаёт стандартную связь
Bluetooth Android и записывает ключ сопряжения приложения в тонометр; стандартные BLE-приборы
используют обычное системное сопряжение. Удаление источника в приложении удаляет и его связь
Bluetooth. Поиск по Bluetooth никогда не используется для определения или записи вашего
местоположения.

**Данные входа в ваш аккаунт Garmin**: для входа в *ваш собственный* аккаунт Garmin Connect
приложение запрашивает email, пароль и — когда Garmin требует — одноразовый код MFA. Они
используются только для обмена входа с серверами Garmin и **никогда не сохраняются**; приложение
хранит лишь OAuth-токены, выданные Garmin.

## 3. Цели

Всё прочитанное используется ровно для трёх вещей:

1. синхронизации ваших измерений **в ваш собственный аккаунт Garmin Connect** (взвешивания как
   записи весов, показания давления, дневные объёмы жидкости) — по вашей команде или
   описанными выше автоматическими чтениями;
2. переноса ночных метрик восстановления с ваших часов Garmin **в Health Connect на вашем
   устройстве** (необязательный экспорт, описанный выше) — по вашему включению метрики, а далее
   теми же проходами синхронизации;
3. небольшой локальной бухгалтерии (идентификаторы записей, метки времени синхронизации, журналы
   загрузок), чтобы одно и то же измерение не читалось и не загружалось дважды.

Вызванное системой чтение сразу после измерения (если вы включили эту настройку) меняет лишь
момент, когда читается давление, — но не то, что читается, и не то, куда уходят данные.

Отдельно от всего этого сборка, публикуемая на GitHub Releases, проверяет обновления приложения:
один анонимный запрос к GitHub, названному в разделе 4. В нём нет ни измерений, ни идентификаторов,
ни чего-либо о вас.

Иного использования нет. В приложении нет профилей пользователей, собственных аккаунтов и сервера
разработчика.

## 4. Хранение и безопасность

Все данные хранятся **только на вашем устройстве**:

- `hc-sync-state.json` — бухгалтерия взвешиваний: идентификаторы загруженных взвешиваний, токен
  изменений, время последней синхронизации и последнее значение роста (оно нужно для расчёта
  ИМТ); `upload_journal.json` — время и вес каждого взвешивания, уже отправленного в Garmin,
  чтобы оно не отправилось дважды; `bp_upload_journal.json` — только время и слот пользователя
  каждого показания давления, уже отправленного. Небольшие JSON-файлы в приватном хранилище
  приложения; первые два исключены из резервного копирования и переноса (см. ниже).
- `blood_pressure.db` — показания давления с ваших тонометров, локальная база данных в приватном
  хранилище приложения; `blood-pressure-sync.json` — показания, которые ждут пульса, без которого
  Garmin их не принимает; `hydration-sync.json` — записи о жидкости, ожидающие загрузки, и уже
  добавленные (чтобы позднейшее удаление или правку можно было откатить). Эти два файла
  состояния содержат показания и исключены из резервного копирования и переноса (см. ниже).
- `ble1810-fingerprints/` — по одному небольшому файлу на каждый тонометр со стандартным
  Bluetooth-сервисом: отпечатки показаний, которые прибор отдал без отметки времени
  (систолическое и диастолическое давление, среднее артериальное давление, пульс, статус
  измерения и слот пользователя — без времени), чтобы повторное чтение тонометра никогда не
  импортировало одно и то же показание дважды. Папка исключена из резервного копирования и
  переноса (см. ниже).
- Бухгалтерия экспорта метрик восстановления (`reverse-sync-state.json`, по каждой метрике: какие
  даты обработаны, когда последний проход прошёл успешно, сколько записей сделано) — локальный
  JSON-файл; без значений.
- Настройки подключённых источников (`bp-sources.json`: имя/адрес прибора, слот пользователя,
  режим синхронизации, признак автоматической загрузки) — локальный JSON-файл; без показаний.
- Бухгалтерия обновления (сборка с GitHub Releases: когда была последняя проверка, какой релиз
  ждёт, переключатель автоматических обновлений и релиз, который система отказалась
  устанавливать) — небольшой локальный файл настроек; скачанный APK обновления лежит в приватном
  кэше приложения, пока не установится или не будет удалён после неудачной попытки.
- OAuth-токены Garmin и ключ сопряжения Bluetooth — зашифрованы AES-ключами, которые живут в
  Android Keystore и никогда не покидают устройство в пригодном для использования виде.

База данных давления, её журнал загрузок, два файла состояния с показаниями
(`blood-pressure-sync.json`, `hydration-sync.json`), журнал загрузок взвешиваний
(`upload_journal.json`), состояние синхронизации взвешиваний (`hc-sync-state.json` — исключено
из-за кэшируемого значения роста) и отпечатки показаний стандартных BLE-тонометров
(`ble1810-fingerprints/`) дополнительно **исключены из облачного резервного копирования Android и
переноса между устройствами** (`res/xml/backup_rules.xml`, `res/xml/data_extraction_rules.xml`) —
потеря двух файлов состояния при восстановлении стоит лишь нового токена изменений, а потеря
журнала или состояния взвешиваний — нового первого чтения за последние 30 дней со сверкой с тем,
что уже есть в Garmin Connect. Остальные локальные файлы — настройки подключённых источников
(имя и адрес прибора, без показаний) и даты с количеством записей экспорта — не содержат ни
учётных данных, ни показаний и могут попадать в стандартный бэкап Android как шифротекст или
незначащая бухгалтерия.

Категория давления, показываемая в приложении у каждого измерения (пороги AHA/ACC 2017),
вычисляется на устройстве из самого измерения и только для отображения — она не сохраняется и
не передаётся.

Всё, что приложение передаёт, уходит по HTTPS (TLS). В Garmin: обмен входа с сервисами единого
входа и токенов Garmin, загрузка измерений в Garmin Connect — всегда в ваш собственный аккаунт —
и чтение ваших метрик восстановления из Garmin Connect. В GitHub — только в сборке, публикуемой
на GitHub Releases: проверка обновлений (`api.github.com`, не чаще одного запроса в 12 часов —
при открытии приложения или фоновым проходом синхронизации, плюс ручная «Проверить обновления») и
загрузка новой версии (адрес на `github.com`, который перенаправляет на хост ассетов GitHub —
только по HTTPS; перенаправление на простой HTTP не выполняется). Оба запроса анонимны: ни
учётных данных, ни аккаунта, ни идентификаторов, ни чего-либо о вас и ваших измерениях не
отправляется; токена GitHub у приложения нет вовсе, а единственный добавляемый заголовок лишь
просит GitHub отдать JSON. Сборка для Google Play к GitHub не обращается. Разработчик **не имеет
сервера** и не имеет доступа к вашему аккаунту и вашим измерениям.

## 5. Третьи лица

Задействованы две стороны. **Garmin** (Garmin Connect) — для всего описанного выше, в рамках
вашего собственного аккаунта и собственной политики конфиденциальности Garmin. И **GitHub**
(github.com), который хостит релизы проекта и обслуживает проверку обновлений и загрузку — только
в сборке, публикуемой на GitHub Releases, и никогда в сборке для Google Play. В приложении **нет
рекламы, аналитики, отчётов о сбоях и каких-либо трекинговых SDK** — их нет в списке зависимостей
сборки.

## 6. Запрашиваемые разрешения и их причины

- **Разрешения на чтение Health Connect** (вес, жир, масса костей, мышечная масса, вода,
  базальный метаболизм, рост и — необязательно — давление и потребление жидкости): чтобы читать
  измерения, которые вы попросили синхронизировать.
- **Разрешения на запись в Health Connect** (вариабельность сердечного ритма, насыщение крови
  кислородом, частота дыхания, VO2 max и температура кожи — необязательно): только для экспорта
  метрик восстановления. Каждое запрашивается в момент включения его метрики, и только оно;
  общий переключатель экспорта, который лишь показывает переключатели метрик, ничего не
  запрашивает, а метрику, которую вы не включили, приложение не спросит никогда.
- **Фоновое чтение Health Connect**: для периодической синхронизации примерно раз в 3 часа, чтобы
  новые данные попадали в Garmin Connect без открытия приложения.
- **Bluetooth (поиск/подключение)**: чтобы находить и читать ваш тонометр. На Android 12+ поиск
  объявлен как `neverForLocation`; на Android 11 и старше система требует разрешение
  местоположения для поиска Bluetooth-устройств — оно используется только для результата этого
  поиска и ограничено этими версиями Android.
- **Уведомления**: только чтобы сообщить, когда фоновой синхронизации нужно ваше внимание
  (например, истёк вход в Garmin или отозван доступ к Health Connect), и — в сборке, публикуемой
  на GitHub Releases, — один раз, когда обновление приложения ждёт вас. Само обновление никогда
  не запрашивает разрешение на уведомления.
- **Наблюдение за сопутствующим устройством (Android 12+)**: разрешение
  `REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE` — обычное разрешение, выдаётся при установке без
  запроса — позволяет приложению указать системе, за каким связанным тонометром наблюдать для
  необязательной настройки «Читать сразу после измерения»; тонометр замечает система, а не само
  приложение, ведущее поиск.
- **Запуск при загрузке устройства**: разрешение `RECEIVE_BOOT_COMPLETED` (тоже обычное, без
  запроса) позволяет приложению заново зарегистрировать это наблюдение после перезагрузки
  устройства или обновления приложения, чтобы настройка продолжала работать.
- **Установка пакетов** (`REQUEST_INSTALL_PACKAGES`, `UPDATE_PACKAGES_WITHOUT_USER_ACTION`) —
  только в сборке, публикуемой на GitHub Releases: они нужны встроенному обновлению. Первое
  начинает действовать только после того, как вы на системном экране Android разрешите
  приложению установку — одно подтверждение, о котором вас спросят при первом обновлении, на
  которое вы нажмёте, и никогда при установке; второе — обычное разрешение, выдающееся при
  установке без запроса, оно позволяет установить обновление без диалога подтверждения, когда
  первое уже есть. В сборке для Google Play нет ни того, ни другого — её обновляет сам Google Play.
- **Интернет**: для доступа к описанным сервисам Garmin и — в сборке, публикуемой на GitHub
  Releases — к сервису релизов GitHub.

## 7. Ваши данные и способы их удаления

- **Вход в Garmin:** Настройки → Garmin Connect → Выйти — сохранённые токены удаляются немедленно.
- **Показания давления:** Настройки → Подключения → открыть источник → «Сохранённые показания» →
  удалить (по слоту пользователя или все сохранённые); удаление источника удаляет его настройки
  и, для Bluetooth-тонометра, его связь Bluetooth Android.
- **Экспорт метрик восстановления:** выключение метрики (Настройки → Health Connect) останавливает
  всю дальнейшую запись для неё; уже записанные в Health Connect записи можно удалить средствами
  самого Health Connect для управления данными — приложение никогда не удаляет ничего в Health
  Connect.
- **Всё:** удаление приложения стирает все файлы, базы данных и ключи, которые приложение хранит
  на устройстве. Очистка данных приложения в настройках Android (Настройки → Приложения →
  Extra Health Garmin → Очистить данные) даёт тот же результат. На серверах разработчика ничего
  не остаётся, потому что такого сервера нет.
- **Доступ к Health Connect:** вы можете отозвать разрешения приложения в настройках Health
  Connect в любой момент — и на чтение, и на запись; после этого приложение больше не может
  читать эти данные, а метрика с отозванным разрешением на запись показывается как выключенная и
  больше не записывается.

Измерения, уже загруженные в Garmin Connect, находятся в вашем аккаунте Garmin и управляются
средствами и политикой самого Garmin; удаление данных внутри приложения не удаляет их из Garmin
Connect. Записи, которые экспорт метрик восстановления записал в Health Connect, находятся там под
именем этого приложения и управляются средствами самого Health Connect; приложение их не удаляет.

## 8. Не медицинский прибор

Extra Health Garmin — инструмент синхронизации данных. Это **не медицинский прибор**: он не
выполняет медицинских функций, диагностики и консультаций. Не используйте его как основу для
медицинских решений — обращайтесь к квалифицированному врачу.

## 9. Изменения этой политики

Если политика меняется, новая версия заменяет эту страницу по тому же URL с новой датой
вступления в силу. Существенные изменения отмечаются в примечаниях к релизам проекта.
