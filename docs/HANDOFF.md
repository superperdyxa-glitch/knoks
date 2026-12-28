# МОСТ ДЛЯ ПРОДОЛЖЕНИЯ — «Приватный сейф»

Документ для того, кто продолжит работу после сброса контекста.
Всё, что здесь, проверено фактами, а не воспоминаниями. Непроверенное помечено.

Дата среза: 2026-12-09.

---

## 1. Что это вообще

Android-приложение «Приватный сейф» (`com.securevault.app`) — репликация принципа
Samsung Knox / Secure Folder для **нерутированных** Android-телефонов, не Samsung.

Исходный разбор и план репликации по трём уровням (A/B/C) — в файле `knox-prompt.md`
в корне рабочей папки. Реализован **уровень A** (программная репликация).
Уровень B/C — «настоящая папка Кнокс» на форке AOSP и на собственном secure element.

---

## 2. Текущее состояние

**Срез проекта: v0.6.0 (2026-12-28).** Актуальный журнал — `SecureVault/CHANGELOG.md`.
Сборка и релизы: GitHub `superperdyxa-glitch/knoks` (Actions собирает тесты+APK,
релизы с debug+release APK — обновление с телефона без ПК).

**Что работает:**
- Замок приложения: PIN (PBKDF2, 200 000 итераций) + биометрия/блокировка экрана
  (ключ `AndroidKeyStore` с `setUserAuthenticationRequired`). Два независимых
  протектора одного мастер-ключа.
- Шифрованное хранилище файлов: AES-256-GCM, блочная схема (1 МиБ), AAD включает
  fileId + счётчик + флаг последнего блока → обнаруживаются усечение и подмена блоков.
- Шифрованный индекс хранилища (имена не видны без замка).
- Автоблокировка, маскировка иконки («Калькулятор»).
- Защищённая папка: отдельные копии приложений со своими аккаунтами и данными.

**Что чинилось и почему** (важно, чтобы не сломать):
1. `no_install_unknown_sources` — прошивка при создании папки вешает это ограничение,
   Android отвечает «Заблокировано правилами организации». Снимается **только**
   администратором папки: `dpm.clearUserRestriction(admin, DISALLOW_INSTALL_UNKNOWN_SOURCES)`.
   Сейчас это делает `AppCloner.registerCrossProfileFilters()`.
2. Межпрофильный фильтр пересылки регистрируется тем же методом. Без него неявный
   intent не разрешается в папку и «+» падает с «Не удалось добавить приложение».
3. Криптографическая ошибка: хэш PIN и KEK шифрования совпадали (один PBKDF2) —
   чтение SharedPreferences раскрывало бы мастер-ключ. Разведены метками
   `|sv:verify` / `|sv:wrap`.
4. **[2026-12-09] Корневая причина неработающего «+» (найдена и исправлена):**
   cross-profile `IntentFilter` регистрировался БЕЗ `CATEGORY_DEFAULT`, а
   разрешение implicit intent для `startActivity` идёт с `MATCH_DEFAULT_ONLY` —
   система игнорировала фильтр, итог — `ActivityNotFoundException`, хотя
   `addCrossProfileIntentFilter` отвечал успехом, а `mCrossProfilePackages`
   сиял зелёным (это видимость пакетов, НЕ пересылка). Исправлено в
   `AppCloner.registerCrossProfileFilters()`: `CATEGORY_DEFAULT` + флаги в обе
   стороны + `clearCrossProfileIntentFilters` перед добавлением (иначе копии
   копились при каждом обновлении APK).
5. **[2026-12-09] Установка висла на подтверждении:** `PackageInstaller` шлёт
   `STATUS_PENDING_USER_ACTION` через `statusReceiver` (`InstallResultReceiver`),
   и показ системного диалога подтверждения — задача ПРИЁМНИКА (extra
   `Intent.EXTRA_INTENT`). Приёмник статус игнорировал → диалог не появлялся
   никогда, сессия висла. Исправлено в `ProfileInstallActivity.kt`.
   Проверено сквозным тестом: Max (`ru.oneme.app`) установлен в user 10
   2026-12-09 13:24, процесс работает (`u10_a814`).

---

## 2.1. ДИАГНОСТИКА ПОСЛЕДНЕГО СБОЯ — читать в первую очередь

**СТАТУС 2026-12-09: сбой РАСКРЫТ и ИСПРАВЛЕН.** Две корневые причины (без
`CATEGORY_DEFAULT` в фильтре; игнор `STATUS_PENDING_USER_ACTION` в приёмнике
установки) — см. пункты 4–5 в разделе «что чинилось». Текст ниже сохранён
как исторический след диагностики.

Снято с устройства 2026-12-09, ~12:25. Пользователь сообщил: «добавление приложения
не работает». Логи показывают следующее.

**Что уже работает (не ломать):**
```
mCrossProfilePackages=[com.securevault.app]
```
Регистрация пересылки через `AppCloner.registerCrossProfileFilters()` **срабатывает**.
`MY_PACKAGE_REPLACED, insideContainer=true` в логе — тоже есть. Механизм доставки
обновлений в папку жив.

**Что реально сломано — три независимые вещи:**

1. **Наш UI утекает внутрь папки.**
```
START u10 {cmp=com.securevault.app/.vault.VaultActivity}
START u10 {cmp=com.securevault.app/.folder.FolderActivity}
START u10 {cmp=com.securevault.app/.lock.LockActivity}  (BAL_BLOCK)
callerApp: com.securevault.app/u10a261
```
Все экраны приложения запускаются в user 10. Виноват `FolderManager.primeContainer()`:
он вызывает `launcherApps.startMainActivity()`, а тот открывает `MainActivity`
в папке → `refreshGate()` уводит на `LockActivity`/`SetupActivity`. То есть
«самовосстановление» вместо тихой регистрации показывает пользователю экран
блокировки прямо в рабочем профиле. **Убрать `primeContainer()` или заменить
на вызов, который не поднимает UI** (например, BroadcastReceiver).

2. **Добавление не доходит до установщика вообще.**
В логах **нет ни одного** запуска `INSTALL_IN_CONTAINER` / `ProfileInstallActivity`.
То есть `AppCloner.sendToContainer()` либо не находит разрешение неявного intent,
либо падает раньше. Точная причина не установлена — **первая задача преемника:
добавить логирование сюда**:
```kotlin
// AppCloner.sendToContainer — сейчас runCatching глотает исключение
// без вывода. Заменить на Log.w(TAG, "...", it).
```
Вероятная причина: неявный intent с кастомным action не разрешается через
cross-profile границу, хотя `mCrossProfilePackages` установлен. Отдельная
проверка — зарегистрирован ли именно `CrossProfileIntentFilter` (см. дамп ниже).

3. **Код внутри папки не имеет доступа к user 0.**
```
SecurityException: UID 1010261 requires android.permission.INTERACT_ACROSS_USERS_FULL
or android.permission.INTERACT_ACROSS_USERS to access user 0
```
`u10a261` = user 10. Любая логика, предполагающая что копия приложения внутри
папки может читать состояние основного профиля, — обречена. Проверять перед
каждым обращением.

**Вывод для преемника.** Механизм доставки жив, но тонкая часть — разрешение
неявного intent на межпрофильной границе — не подтверждена. Прежде чем переделывать
архитектуру, стоит выяснить, почему intent не резолвится. Если причина найдена
и она локальная — фикс маленький. Если межпрофильная пересылка в принципе
ненадёжна на этой прошивке — переходить к плану Б (раздел 7).

**Дамп для проверки фильтра:**
```powershell
& $adb shell dumpsys device_policy | Select-String "CrossProfileIntentFilter|IntentFilter"
& $adb logcat -d | Select-String "SecureVaultClone"
```

---

## 3. Жёсткие ограничения — НЕ переоткрывать заново

Это выяснено опытным путём на устройстве, экономить на этом не надо.

**TECNO LH7n (Android 14, API 34), adb id `10630373AD003401`:**

- **Паузой папки из приложения управлять НЕЛЬЗЯ.** Нет разрешения
  `REQUEST_QUIET_MODE_ENABLED` (в `pm list permissions` его не существует),
  нет команды `cmd user quiet-mode`. `UserManager.requestQuietModeEnabled`
  принимает вызов, но не выполняет. Включить/выключить папку можно только
  через *Настройки → Пароли и аккаунты → Рабочий профиль*.
- **adb не имеет доступа к user 10.** Любая команда с `--user 10` даёт
  `SecurityException: Shell does not have permission to access user 10`.
  Поэтому `pm install-existing --user 10`, `am start --user 10` и т.п. не работают.
- **`cmd user`** содержит только чтение (`list`, `is-user-visible`, `get-main-user`).
- **Путь проекта содержит кириллицу и пробелы** — `aapt2` падает на ресурсах.
  Сборка идёт в `%TEMP%\opencode\build\SecureVault` (ASCII-путь), APK копируется назад.
- **PowerShell 5.1 читает `.ps1` без BOM как ANSI.** Любая кириллица в скрипте
  ломает разбор. Все скрипты — чистый ASCII.

**Ограничение ОС (любой Android, не только TECNO):**
- Одно приложение не может отключить другое в основном профиле без системной
  подписи или root. Поэтому «просто спрятать» установленные приложения нельзя —
  прячутся только копии внутри папки.
- Отдельная копия приложения со своими данными **требует** отдельного
  пользовательского пространства. Это делает и сама Samsung: Secure Folder
  внутри — это `android.os.usertype.profile.MANAGED` (проверено по AOSP).

---

## 4. Как собрать

**Тулчейн установлен:**
| Компонент | Путь |
|---|---|
| JDK 17 (Temurin 17.0.21.1) | `%LOCALAPPDATA%\Java\jdk-17.0.21.1+2` |
| Android SDK (build-tools 35, платформа 35, platform-tools) | `%LOCALAPPDATA%\Android\Sdk` |
| Gradle 8.10.2 | `%LOCALAPPDATA%\Gradle\gradle-8.10.2` |

**Скрипты:** `%TEMP%\opencode\`
- `install-toolchain.ps1` — полная установка (идемпотентна)
- `install-sdk.ps1` — только пакеты SDK
- `build-apk.ps1` — сборка + копирование APK в проект + генерация gradle wrapper

**Сборка:**
```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "C:\Users\User\AppData\Local\Temp\opencode\build-apk.ps1"
```
Займёт ~40 с при тёплом кэше. Результат: `SecureVault\PrivateSafe-debug.apk`.

**Важно:** запускать `build-apk.ps1` из рабочей папки — он берёт путь проекта
из `Get-Location`. В `gradle.properties` подняты HTTP-таймауты до 300 с:
Google Maven на этой линии отваливается по socket timeout.

---

## 5. Как проверять на телефоне

```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
& $adb devices
& $adb install -r "$env:TEMP\opencode\apkcheck\app.apk"   # APK туда копировать заранее
```

**Что смотреть при проблемах:**
```powershell
# Логи самодиагностики приложения
& $adb logcat -d | Select-String "SecureVaultClone"

# Состояние папки: нужен State: RUNNING_UNLOCKED, Effective restrictions: none
& $adb shell dumpsys user | Select-String "UserInfo\{10" -Context 0,20

# Регистрация пересылки
& $adb shell dumpsys device_policy | Select-String "mCrossProfilePackages"
```

**Ожидаемый здоровый вид:**
```
SecureVaultClone: MY_PACKAGE_REPLACED, insideContainer=true
SecureVaultClone: cross-profile filters: intent=true packages=true installAllowed=true
```

Если `insideContainer=false` — папка остановлена, обновление до неё не дошло.
Если `installAllowed=false` — ограничение не снялось, смотреть ошибку в логе.

**Запуск приложения:**
```powershell
& $adb shell monkey -p com.securevault.app -c android.intent.category.LAUNCHER 1
```

---

## 6. Архитектура

```
com.securevault.app
├── SecureVaultApp.kt      Application, автоблокировка, отключение ProfileInstallActivity
│                          в основном профиле (чтобы intent шёл только в папку)
├── MainActivity.kt        хаб: статус, переходы, регистрация фильтров внутри папки
├── crypto/
│   ├── VaultCrypto.kt     блочное AES-256-GCM, wrap/unwrap ключей
│   ├── MasterKeyStore.kt  два протектора мастер-ключа (PIN / KeyStore)
│   └── VaultSession.kt    мастер-ключ только в памяти процесса
├── lock/                  SetupActivity, LockActivity
├── vault/                 хранилище файлов
├── folder/
│   ├── FolderActivity.kt  ОДНО окно папки: сетка, «+», «Запереть»
│   ├── FolderManager.kt   вся механика за кулисами
│   ├── FolderAppAdapter.kt
│   └── FolderModels.kt    FolderApp, FolderState
├── profile/
│   ├── AdminReceiver.kt   Profile Owner папки (DPC)
│   ├── AppCloner.kt       ← КЛЮЧЕВОЙ ФАЙЛ: регистрация пересылки, снятие
│   │                      ограничений, список приложений, отправка в папку
│   ├── ProfileInstallActivity.kt  установка APK ВНУТРИ папки
│   └── WorkProfileManager.kt
├── settings/              IconMasking, SettingsActivity
└── util/                  AppSettings, Biometrics, Formats
```

**Ключевой механизм пересылки приложений.** APK передаётся в папку списком
файловых путей (`ApplicationInfo.publicSourceDir` указывает на world-readable
файл в `/data/app`), поэтому не нужны ни FileProvider, ни межпрофильные гранты
на URI. Неявный intent `com.securevault.app.action.INSTALL_IN_CONTAINER`
разрешается в папку через cross-profile intent filter, зарегистрированный
администратором папки.

**Самовосстановление.** `PackageReplacedReceiver` ловит `MY_PACKAGE_REPLACED`
(система рассылает его всем пользователям, где стоит приложение) и вызывает
`AppCloner.registerCrossProfileFilters()` внутри папки. Работает, только если
папка в этот момент запущена.

---

## 7. План Б — «настоящая папка Кнокс»

**Статус на 2026-12-09: проект уровня B ЗАПУЩЕН — материалы в `level-b/`
(README, архитектура, требования к железу, roadmap, артефакты для дерева AOSP).**

Если уровень A не устраивает, это уровень B/C из `knox-prompt.md`:

**Уровень B (форк AOSP, месяцы):** системное приложение с platform-подписью,
свой тип пользователя (`UserTypeFactory` / `config_user_types.xml`), свой
SELinux-домен, per-user ключи fscrypt через Keymaster/KeyMint, Gatekeeper/Weaver
для замка контейнера, AVB 2.0 + dm-verity со своими ключами, anti-rollback через
RP-fuse. **Блокер:** нужен подписываемый или разблокируемый загрузчик и
сотрудничество с вендором SoC.

**Уровень C (годы, отдельный бюджет):** собственный secure element
(аналоги — Google Titan M2, NXP SE050, Infineon OPTIGA, Apple Secure Enclave),
TEE-ОС с KeyMint/Weaver/Gatekeeper, сертификация Google для StrongBox и корня
аттестации, фабричный provisioning PKI, анти-взломовая обвязка (датчики
напряжения/температуры/лазера/EMFI, авто-стирание), CC (BSI PP0084, EAL4+/AVA_VAN.5)
и FIPS 140-3.

**Юридически:** нельзя использовать названия «Knox» и «Secure Folder» (товарные
знаки Samsung). Форк ядра = GPL-2.0 → обязанность раскрывать исходный код ядра.
Для GMS нужна лицензия (MADA) и CTS/CTS Verifier.

---

## 8. Юридические заметки

- Названия «Knox», «Secure Folder», «Samsung» не используются.
- Реализация — на открытых API AOSP и AndroidX (Apache 2.0). Кода Samsung нет.
- Токен GitHub (`github_pat_...`) был выдан пользователем для публикации репозитория,
  но `git` на машине не установлен, публикация не выполнена. **Токен считать
  скомпрометированным и отозванным.**
- APK подписан отладочным ключом.

---

## 9. Чего НЕ проверено (честно)

- Не проводилось сквозное ручное тестирование на устройстве после каждого изменения.
  Часть правок проверена только сборкой и дампами `dumpsys`.
- Не проверено: поведение при удалении приложения из папки (с 2026-12-09
  реализовано настоящее удаление — `REMOVE_IN_CONTAINER`, см. CHANGELOG;
  сквозной тест на устройстве ещё нужен).
- Не проверено: устойчивость на других прошивках (Xiaomi, Pixel, Samsung) —
  ограничения TECNO могут не воспроизводиться или добавляться новые.
- Юнит-тесты `VaultCrypto` ЕСТЬ (13 тестов: round-trip, усечение, подмена и
  перестановка блоков, неверный ключ). Следующие кандидаты — `MasterKeyStore`.
- Режим «просто запереть и спрятать» реализован только как сейф файлов за PIN;
  запирание установленных приложений основного профиля невозможно без root.

---

## 10. Что делать первым делом после подхвата

1. Спросить у пользователя: **сработало ли добавление Max в папку.**
2. Если да — закрыть задачу, заняться тестами и режимом «сейф».
3. Если нет — снять дампы (`dumpsys user`, `dumpsys device_policy`, лог
   `SecureVaultClone`) и смотреть раздел 5. Только потом переходить к плану Б.
4. **Не лезть в телефон без явного разрешения пользователя** — он просил
   не превращать устройство в кирпич. Любые adb-действия — только после «да».
