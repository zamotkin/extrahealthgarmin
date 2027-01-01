# 🔍 Отладка Extra Health Garmin в Android Studio

> Актуально для v3 (единый Compose-интерфейс, источники кровяного давления) и с 3.5.0 —
> обратный экспорт метрик восстановления и обновление из GitHub Releases.
> Предыдущая версия руководства относилась к CSV-конвертеру v1 и удалена вместе с этим потоком.

## 📋 Предварительные требования

### 1. Android Studio
- Установите актуальную Android Studio с поддержкой AGP 9
- Убедитесь, что SDK установлен (API 36)

### 2. Эмулятор или устройство
- Создайте AVD (Android Virtual Device) в Android Studio
- Или подключите физическое Android-устройство с включенной отладкой
  (для Bluetooth-источников нужен реальный телефон — у эмулятора нет BLE)

### 3. Debug APK
```bash
./gradlew assembleDebug
# app/build/outputs/apk/debug/app-debug.apk
```

## 🚀 Настройка отладки

### Шаг 1: Открыть проект в Android Studio
```bash
# File → Open → выберите папку проекта
```

### Шаг 2: Собрать и запустить
```bash
# Сборка + установка + запуск на подключенном устройстве
./debug_setup.sh

# Или вручную
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.zamotkin.extrahealthgarmin/.MainActivity
```

### Шаг 3: Мониторинг логов

#### В Android Studio (Logcat)
1. Откройте вкладку **Logcat**
2. Фильтр: `package:com.zamotkin.extrahealthgarmin`
3. Каждому классу соответствует свой TAG (см. `companion object`)

#### В терминале
```bash
# Основные TAGи синхронизации взвешиваний
adb logcat -s MainActivity MainViewModel SyncWorker

# Garmin-аутентификация и HTTP
adb logcat -s MainActivity GarminAuth GarminHttp

# Чтение сразу после измерения (наблюдение присутствия, Android 12+):
# перерегистрация наблюдения, запуск прохода по событию системы
adb logcat -s PresenceWatchRearm BleBpSyncScheduler BleBpSyncWorker

# Обратный экспорт (Garmin Connect → Health Connect): итог прохода — только имена
# статусов и количества записей, например "HRV=OK(3), SPO2=SCHEMA_MISMATCH"
adb logcat -s ReverseSync FileReverseSyncStateStore HealthConnectRecordSink GarminRepository

# Обновление приложения из GitHub Releases: тег версии, код HTTP, байты, классы
adb logcat -s AppUpdateController PackageInstallerUpdateInstaller UpdateStatusReceiver UpdateNotifier
```

## 🗺️ Где что искать в приложении

Приложение — одно activity на Jetpack Compose с нижней навигацией
(Home / Measurements / Settings):

| Экран / поток | Путь в UI | Код |
| :--- | :--- | :--- |
| Синхронизация взвешиваний | Home → **Sync now** | `ui/screens/home`, `health/SyncEngine` |
| Фоновая синхронизация (~3 ч) | автоматическая | `health/SyncWorker` |
| Вход в Garmin (email + MFA) | Settings → Garmin Connect | `garmin/GarminAuthClient`, `ui/navigation` |
| Разрешения Health Connect | Settings → Health Connect | `health/HealthPermissions` |
| Обратный экспорт метрик восстановления (опционально) | Settings → Health Connect → «Из Garmin в Health Connect»; строка на Home, пока экспорт включён | `health/ReverseSync`, `garmin/wellness`, `ui/common/ReverseSettingsUi`, `ui/common/ReverseStatusUi` |
| Диагностика (журналы, экспорт, обновление) | Settings → About → Diagnostics | `ui/screens/settings/SettingsViewModel` |
| Обновление приложения (сборка с GitHub Releases) | Settings → About → **Обновления приложения**; строка на Home, пока обновление ждёт | `update/`, `ui/updates/AppUpdateUi` |
| Добавление источника АД | Settings → Connections → **Add source** | `ui/screens/devices`, `devices/` |
| Чтение показаний | Measurements → **Read now** | `devices/SourceReadUseCase`, `omron/ble` |
| Настройки источника (режим, пользователь, удаление) | Settings → Connections → источник | `devices/store/ConnectedSourceStore` |

## 🔍 Возможные проблемы и решения

### Проблема 1: Источник Omron не читается
**Решение:**
- Монитор должен быть разбужен: сделайте измерение или нажмите кнопку на корпусе
- M7 Intelli IT сопрягается с одним приложением: отвяжите его от Omron Connect
- Смотрите логи BLE: `adb logcat -s OmronGattConnection OmronBleClient`
- Протокол обмена описан в [omron-protocol.md](omron-protocol.md)

### Проблема 2: Стандартный BLE-монитор (0x1810) не находится
**Решение:**
- Первый read проходит через системное Bluetooth-окно Android (bonding) — подтвердите его
- Профиль и проверенные семейства устройств: [ble-1810-protocol.md](ble-1810-protocol.md)

### Проблема 3: Загрузка в Garmin не проходит
**Решение:**
- Settings → Garmin Connect: проверьте статус аккаунта; при необходимости войдите заново
- Debug-сборки логируют HTTP с вырезанными секретами (`RedactingHttpLogger`) — смотрите `GarminHttp`; в любом логе не должно быть ни Bluetooth-адреса устройства, ни значений измерений — за этим следит тест `NoSensitiveDataInLogsTest`
- Неудачные записи остаются в приложении и повторяются при следующем проходе

### Проблема 4: Health Connect не отдает данные
**Решение:**
- Settings → Health Connect → **Manage access**: проверьте разрешения чтения
- Фоновое чтение на некоторых провайдерах недоступно — синхронизируйте вручную
- Первый запуск делает backfill за 30 дней; дальше — только новые записи

### Проблема 5: Метрики восстановления не появляются в Health Connect
Обратный экспорт (Garmin Connect → Health Connect) выключен, пока вы не включите
метрику в Settings → Health Connect → «Из Garmin в Health Connect». Если включили,
а записей нет:

- Строка на Home: пока всё в порядке — тихая «Записано в Health Connect: … · N мин назад»;
  громкая «Экспорт в Health Connect включён, но ничего не синхронизируется — проверьте
  его разрешения в настройках» или «Последний экспорт в Health Connect не удался — подробности
  в диагностике раздела «О приложении»».
- Подсказка под переключателем метрики в самом блоке: «Актуально · …»,
  «Нужно разрешение Health Connect», «Доступ не предоставлен — включите ещё раз,
  чтобы разрешить», «Не поддерживается Health Connect на этом устройстве» или
  «Последний экспорт не удался».
- Settings → About → **Diagnostics**: для каждой выбранной метрики — сколько
  записей записано, когда последний проход прошёл успешно и последняя ошибка.
  Ошибка — это имя статуса последнего прохода, без значений:
  - `PERMISSION_MISSING` — разрешение на запись этой метрики не выдано или
    отозвано; включите метрику заново — приложение запросит только её разрешение
  - `UNAVAILABLE` — Health Connect на этом устройстве не хранит такой тип записи
    (температура кожи — только Android 14+); метрика остаётся выключенной,
    вместо неё ничего не пишется
  - `LOGIN_REQUIRED` — сессия Garmin отвергнута, токены очищены; войдите заново
    (Settings → Garmin Connect)
  - `RATE_LIMITED` — Garmin ответил 429; проход остановлен до следующего запуска,
    повтора внутри прохода нет — просто дождитесь следующего прохода
  - `RETRYABLE` — сеть, 5xx или ответ, который не разобрался (HTML-страница вместо
    JSON); якорь не сдвинулся, следующий проход продолжит с того же места
  - `SCHEMA_MISMATCH` — Garmin поменял форму ответа. Под строкой метрики в
    Diagnostics идёт дайджест: только имена ключей и JSON-типы, например
    `object{dailySleepDTO:object, skinTempDataExists:boolean}` — никогда значения.
    Сверьте дайджест с ключами парсера в `garmin/wellness/` — это и есть отчёт об ошибке
  - `WRITE_FAILED` — Health Connect отклонил запись; якорь не сдвинулся
  - `NO_DATA` — ошибки нет: за эти ночи Garmin ничего не записал
- Первое включение подтягивает 30 дней одним проходом (около 34 запросов с
  паузой в секунду; на проход — не более 60 «ночных» запросов) — дайте ему время;
  «Загрузить историю из Garmin» в блоке перезапускает окно в 1, 7 или 30 дней
- Логи: `adb logcat -s ReverseSync HealthConnectRecordSink GarminRepository` —
  только имена статусов и количества
- Записи в Health Connect появляются под именем приложения, с атрибуцией
  «Garmin», часы; ищите их в Health Connect → Data and access

### Проблема 6: Обновление приложения не устанавливается
Относится только к сборке с GitHub Releases — в сборке для Google Play
обновления ставит сам Play, блока «Обновления приложения» там нет.

- Settings → About → **Diagnostics**: «Последняя автоматическая проверка
  обновлений» и «Последняя ошибка обновления» (константа или код HTTP, без
  текстов исключений)
- Автоматическая проверка идёт не чаще раза в 12 часов (при открытии приложения
  и фоновым проходом); кнопка **Проверить обновления** игнорирует этот интервал,
  но ничего не ставит без вашего нажатия
- Пока приложение не имеет разрешения на установку (экран Android «Разрешить из
  этого источника»), обновление только анонсируется — строка на Home и одно
  уведомление; нажатие открывает экран разрешения, возврат с него продолжает
  установку. После разрешения обновление ставится само, но только из фона —
  пока приложение на экране, установка откладывается
- Скачанный APK сверяется по размеру и SHA-256 с дайджестом, который публикует
  GitHub; при расхождении файл удаляется и установка не начинается. Файл лежит в
  `cacheDir/app-update` и удаляется после любой неудачи — для диагностики
  он не сохраняется
- На Android 8–11 системное окно подтверждения появляется всегда — это нормально
- Логи: `adb logcat -s AppUpdateController PackageInstallerUpdateInstaller
  UpdateStatusReceiver UpdateNotifier`

## 🧪 Отладка Garmin-аутентификации (только debug-сборки)

Debug-сборки содержат скрытый триггер «спайка» — один живой вход DI OAuth2 с отчетом в logcat:
положите `GARMINSPIKE_EMAIL` / `GARMINSPIKE_PASSWORD` / `GARMINSPIKE_MFA_CODE` в
`~/.gradle/gradle.properties`, соберите debug-APK и сделайте **долгое нажатие на строку статуса
Garmin Connect** в Settings. Наблюдайте `adb logcat -s MainActivity GarminAuth GarminHttp`.
В release-сборках триггера нет.

## 📞 Полезные команды

```bash
# Переустановить приложение
adb install -r app/build/outputs/apk/debug/app-debug.apk

# Очистить данные приложения
adb shell pm clear com.zamotkin.extrahealthgarmin

# Перезапустить приложение
adb shell am force-stop com.zamotkin.extrahealthgarmin
adb shell am start -n com.zamotkin.extrahealthgarmin/.MainActivity

# Получить информацию о приложении
adb shell dumpsys package com.zamotkin.extrahealthgarmin

# Запустить тесты
./gradlew testDebugUnitTest

# Проверка lint
./gradlew lintDebug
```
