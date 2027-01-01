---
title: Privacy Policy
canonical_url: https://zamotkin.github.io/extrahealthgarmin/privacy-policy
---

# Privacy Policy — Extra Health Garmin

**Effective date:** 2027-01-01
**Canonical URL:** <https://zamotkin.github.io/extrahealthgarmin/privacy-policy>

This policy describes what the Android app **Extra Health Garmin** ("the app") reads, stores and
transmits, and how you can delete your data. It applies to the app as distributed on Google Play
and from the project's source repository.

## 1. Who is responsible

Extra Health Garmin is an independent open-source project by **Dmitry Zamotkin**. Contact for any
privacy question or request: **extrahealthgarmin@gmail.com**.

The project is not affiliated with, endorsed by or sponsored by Garmin Ltd. or Google. "Garmin",
"Garmin Connect" and "Health Connect" are trademarks of their respective owners, referenced here
only to describe interoperability with their services.

## 2. Data the app reads

**From Health Connect** (only after you grant the permissions; read-only — the app never adds,
changes or deletes anything in Health Connect):

- weight, body fat, bone mass, lean body mass, body water, basal metabolic rate and height — the
  basis of the weigh-in sync;
- blood pressure and hydration — only if you enable those optional sources.

Reads happen when you tap "Sync now", once each time you open the app, and periodically in the
background (approximately every 3 hours) while the sync is enabled, so new measurements reach
your Garmin Connect account without manual action.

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

Everything the app reads is used for exactly two things:

1. syncing your measurements **into your own Garmin Connect account** (weigh-ins as
   weight-scale entries, blood-pressure readings, daily hydration totals) — initiated by you or
   by the automatic reads described above;
2. keeping small amounts of local bookkeeping (record identifiers, sync timestamps, upload
   journals) so the same measurement is never read twice or uploaded twice.

The system-triggered read after a measurement (when you have enabled that setting) changes only
when a blood-pressure read happens — never what is read or where it goes.

There is no other use. The app has no user profiles, no accounts of its own and no server
operated by the developer.

## 4. Storage and security

All data is stored **on your device only**:

- Weigh-in bookkeeping (record identifiers, sync anchors, cached height, upload journal) — small
  JSON files and identifiers in the app's private storage.
- Blood-pressure readings from your monitors — a local database inside the app's private storage.
- Connected-source settings (device name/address, user slot, sync mode, automatic-upload flag) —
  a local JSON file.
- Garmin OAuth tokens and the Bluetooth pairing key — encrypted at rest with AES keys that live
  in the Android Keystore and never leave the device in usable form.

Blood-pressure records and their upload journal are additionally **excluded from Android's cloud
backup and device-to-device transfer** (`res/xml/backup_rules.xml`, `res/xml/data_extraction_rules.xml`).
Other local files contain no credentials and no readings — record identifiers, sync timestamps
and the most recent height value (used to compute BMI) — and may be included in Android's
standard device backup as ciphertext or non-sensitive bookkeeping.

The blood-pressure category shown next to each reading in the app (AHA/ACC 2017 thresholds) is
computed on your device from that reading, for display only — it is neither stored nor
transmitted.

Everything the app transmits goes to Garmin over HTTPS (TLS): the sign-in exchange with Garmin's
single sign-on and token services, and the measurement uploads to Garmin Connect — always into
your own account. The developer operates **no server** and has no access to your account or your
measurements.

## 5. Third parties

The only third party involved is **Garmin** (Garmin Connect), acting under your own account and
Garmin's own privacy policy. The app contains **no advertising, no analytics, no crash reporters
and no tracking SDKs of any kind** — the dependency list of the build contains none.

## 6. Permissions the app requests and why

- **Health Connect read permissions** (weight, body fat, bone mass, lean body mass, body water,
  basal metabolic rate, height, and — optionally — blood pressure and hydration): to read the
  measurements you asked to sync. The app requests no Health Connect write permissions.
- **Health Connect background read**: for the approximately 3-hourly periodic sync, so new data
  reaches Garmin Connect without opening the app.
- **Bluetooth (scan/connect)**: to find and read your blood-pressure monitor. On Android 12+ the
  scan is declared `neverForLocation`; on Android 11 and older the system requires the location
  permission to scan for Bluetooth devices — it is used solely for that scan result and capped to
  those Android versions.
- **Notifications**: only to alert you when the background sync needs your attention (for
  example, the Garmin sign-in expired or Health Connect access was revoked).
- **Companion-device presence (Android 12+)**: the `REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE`
  permission — a normal permission, granted at install with no prompt — lets the app tell the
  system which associated monitor to watch for the optional "Read right after each measurement"
  setting; the monitor is noticed by the system, not by the app scanning.
- **Boot completion**: the `RECEIVE_BOOT_COMPLETED` permission (also normal, no prompt) lets the
  app re-register that watch after a device restart or an app update, so the setting keeps
  working.
- **Internet**: to reach Garmin's services described above.

## 7. Your data and how to delete it

- **Garmin login:** Settings → Garmin Connect → Sign out — deletes the stored tokens
  immediately.
- **Blood-pressure readings:** Settings → Connections → open a source → "Stored readings" →
  delete (per user slot or all stored readings); removing the source deletes its settings and,
  for a Bluetooth monitor, its Android pairing bond.
- **Everything:** uninstalling the app removes every file, database and key the app keeps on the
  device. Clearing the app's data via Android Settings (Settings → Apps → Extra Health Garmin →
  Clear data) has the same effect. Nothing remains on any server of the developer, because
  there is no such server.
- **Health Connect access:** you can revoke the app's Health Connect permissions at any time in
  the Health Connect settings; from that moment the app can no longer read that data.

Measurements already uploaded to Garmin Connect live in your Garmin account and are governed by
Garmin's own tools and policy; deleting data inside the app does not delete it from Garmin
Connect.

## 8. Not a medical device

Extra Health Garmin is a data-synchronization tool. It is **not a medical device** and provides no
medical functions, diagnoses or advice. Do not use it as a basis for medical decisions; consult a
qualified healthcare professional instead.

## 9. Changes to this policy

If this policy changes, the new version replaces this page at the same URL with a new effective
date. Material changes are highlighted in the project's release notes.

---

# Политика конфиденциальности — Extra Health Garmin

**Дата вступления в силу:** 2027-01-01
**Канонический URL:** <https://zamotkin.github.io/extrahealthgarmin/privacy-policy>

Эта политика описывает, какие данные читает, хранит и передаёт Android-приложение **Extra Health
Garmin** («приложение») и как вы можете их удалить. Она действует для приложения, распространяемого
в Google Play и из исходного репозитория проекта.

## 1. Кто отвечает

Extra Health Garmin — независимый проект с открытым кодом автора **Дмитрия Замоткина**. Контакт
для любых вопросов и запросов о приватности: **extrahealthgarmin@gmail.com**.

Проект не связан с Garmin Ltd. и Google, не поддержан и не спонсирован ими. «Garmin», «Garmin
Connect» и «Health Connect» — товарные знаки их владельцев, упомянутые здесь только для описания
совместимости с их сервисами.

## 2. Данные, которые читает приложение

**Из Health Connect** (только после выдачи вами разрешений; только чтение — приложение никогда не
добавляет, не изменяет и не удаляет ничего в Health Connect):

- вес, процент жира, массу костей, мышечную массу, воду в организме, базальный метаболизм и рост —
  основа синхронизации взвешиваний;
- артериальное давление и потребление жидкости — только если вы включили эти необязательные
  источники.

Чтение происходит по нажатию «Синхронизировать», при каждом открытии приложения и периодически
в фоне (примерно раз в 3 часа), пока включена синхронизация, чтобы новые измерения попадали в
ваш аккаунт Garmin Connect без ручных действий.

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

Всё прочитанное используется ровно для двух вещей:

1. синхронизации ваших измерений **в ваш собственный аккаунт Garmin Connect** (взвешивания как
   записи весов, показания давления, дневные объёмы жидкости) — по вашей команде или
   описанными выше автоматическими чтениями;
2. небольшой локальной бухгалтерии (идентификаторы записей, метки времени синхронизации, журналы
   загрузок), чтобы одно и то же измерение не читалось и не загружалось дважды.

Вызванное системой чтение сразу после измерения (если вы включили эту настройку) меняет лишь
момент, когда читается давление, — но не то, что читается, и не то, куда уходят данные.

Иного использования нет. В приложении нет профилей пользователей, собственных аккаунтов и сервера
разработчика.

## 4. Хранение и безопасность

Все данные хранятся **только на вашем устройстве**:

- Бухгалтерия взвешиваний (идентификаторы записей, метки синхронизации, кэшированный рост, журнал
  загрузок) — небольшие JSON-файлы и идентификаторы в приватном хранилище приложения.
- Показания давления с ваших тонометров — локальная база данных в приватном хранилище приложения.
- Настройки подключённых источников (имя/адрес прибора, слот пользователя, режим
  синхронизации, признак автоматической загрузки) — локальный JSON-файл.
- OAuth-токены Garmin и ключ сопряжения Bluetooth — зашифрованы AES-ключами, которые живут в
  Android Keystore и никогда не покидают устройство в пригодном для использования виде.

Записи давления и их журнал загрузок дополнительно **исключены из облачного резервного
копирования Android и переноса между устройствами** (`res/xml/backup_rules.xml`,
`res/xml/data_extraction_rules.xml`). Остальные локальные файлы не содержат ни учётных данных, ни
показаний — только идентификаторы записей, метки синхронизации и последнее значение роста
(для расчёта ИМТ) — и могут попадать в стандартный бэкап Android как шифротекст или незначащая
бухгалтерия.

Категория давления, показываемая в приложении у каждого измерения (пороги AHA/ACC 2017),
вычисляется на устройстве из самого измерения и только для отображения — она не сохраняется и
не передаётся.

Всё, что приложение передаёт, уходит в Garmin по HTTPS (TLS): обмен входа с сервисами единого
входа и токенов Garmin и загрузка измерений в Garmin Connect — всегда в ваш собственный аккаунт.
Разработчик **не имеет сервера** и не имеет доступа к вашему аккаунту и вашим измерениям.

## 5. Третьи лица

Единственная задействованная сторона — **Garmin** (Garmin Connect), действующий в рамках вашего
собственного аккаунта и собственной политики конфиденциальности Garmin. В приложении **нет
рекламы, аналитики, отчётов о сбоях и каких-либо трекинговых SDK** — их нет в списке зависимостей
сборки.

## 6. Запрашиваемые разрешения и их причины

- **Разрешения на чтение Health Connect** (вес, жир, масса костей, мышечная масса, вода,
  базальный метаболизм, рост и — необязательно — давление и потребление жидкости): чтобы читать
  измерения, которые вы попросили синхронизировать. Приложение не запрашивает прав на запись в
  Health Connect.
- **Фоновое чтение Health Connect**: для периодической синхронизации примерно раз в 3 часа, чтобы
  новые данные попадали в Garmin Connect без открытия приложения.
- **Bluetooth (поиск/подключение)**: чтобы находить и читать ваш тонометр. На Android 12+ поиск
  объявлен как `neverForLocation`; на Android 11 и старше система требует разрешение
  местоположения для поиска Bluetooth-устройств — оно используется только для результата этого
  поиска и ограничено этими версиями Android.
- **Уведомления**: только чтобы сообщить, когда фоновой синхронизации нужно ваше внимание
  (например, истёк вход в Garmin или отозван доступ к Health Connect).
- **Наблюдение за сопутствующим устройством (Android 12+)**: разрешение
  `REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE` — обычное разрешение, выдаётся при установке без
  запроса — позволяет приложению указать системе, за каким связанным тонометром наблюдать для
  необязательной настройки «Читать сразу после измерения»; тонометр замечает система, а не само
  приложение, ведущее поиск.
- **Запуск при загрузке устройства**: разрешение `RECEIVE_BOOT_COMPLETED` (тоже обычное, без
  запроса) позволяет приложению заново зарегистрировать это наблюдение после перезагрузки
  устройства или обновления приложения, чтобы настройка продолжала работать.
- **Интернет**: для доступа к описанным сервисам Garmin.

## 7. Ваши данные и способы их удаления

- **Вход в Garmin:** Настройки → Garmin Connect → Выйти — сохранённые токены удаляются немедленно.
- **Показания давления:** Настройки → Подключения → открыть источник → «Сохранённые показания» →
  удалить (по слоту пользователя или все сохранённые); удаление источника удаляет его настройки
  и, для Bluetooth-тонометра, его связь Bluetooth Android.
- **Всё:** удаление приложения стирает все файлы, базы данных и ключи, которые приложение хранит
  на устройстве. Очистка данных приложения в настройках Android (Настройки → Приложения →
  Extra Health Garmin → Очистить данные) даёт тот же результат. На серверах разработчика ничего
  не остаётся, потому что такого сервера нет.
- **Доступ к Health Connect:** вы можете отозвать разрешения приложения в настройках Health
  Connect в любой момент; после этого приложение больше не может читать эти данные.

Измерения, уже загруженные в Garmin Connect, находятся в вашем аккаунте Garmin и управляются
средствами и политикой самого Garmin; удаление данных внутри приложения не удаляет их из Garmin
Connect.

## 8. Не медицинский прибор

Extra Health Garmin — инструмент синхронизации данных. Это **не медицинский прибор**: он не
выполняет медицинских функций, диагностики и консультаций. Не используйте его как основу для
медицинских решений — обращайтесь к квалифицированному врачу.

## 9. Изменения этой политики

Если политика меняется, новая версия заменяет эту страницу по тому же URL с новой датой
вступления в силу. Существенные изменения отмечаются в примечаниях к релизам проекта.
