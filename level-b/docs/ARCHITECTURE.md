# Архитектура ContainerOS (уровень B)

Дизайн контейнера на форке AOSP. Все пути — реальные файлы AOSP (ветка
android-14/15); детали, которые нужно сверить с выбранной веткой, помечены
**[сверить]**.

---

## 1. Цель и не-цель

**Цель:** изолированное пользовательское пространство «папки» с:
- собственным типом пользователя и SELinux-доменом,
- аппаратно-троттлингованным замком (Gatekeeper/Weaver),
- шифрованием данных per-user ключами fscrypt через KeyMint в TEE,
- собственным root of trust (AVB-ключи проекта, anti-rollback),
- «warranty bit» на базе key attestation (автоуничтожение при взломе).

**Не-цель:** собственный secure element (это уровень C), совместимость
с GMS/Play Integrity, работа на нерутированных потребительских прошивках.

## 2. Слои

### 2.1 Загрузка и root of trust

- **AVB 2.0 с СОБСТВЕННЫМИ ключами**: `vbmeta` подписывается ключами проекта
  (`tools/avb/`), bootloader доверяет им после `fastboot flashing unlock` и
  прошивки `vbmeta`/`vbmeta_system`.
- **Anti-rollback**: rollback-индексы AVB, аппаратная защита (RP-fuse) —
  доступна на Pixel; при откате прошивки bootloader отказывается грузиться.
- **dm-verity** для system/vendor: модификация разделов обнаруживается на
  загрузке.
- Проверка состояния загрузки (`ro.boot.verifiedbootstate`, `green/yellow/
  orange`) используется как сигнал «warranty bit» (см. 2.6).

### 2.2 Шифрование данных

- Per-user ключи **fscrypt** (CE/DE) — штатный механизм vold: создание
  пользователя запускает генерацию его ключей; ключи CE привязаны к
  учётным данным замка (synthetic password).
- Дополнительно (опционально): файлы самого сейфа шифруются приложением
  уровня A (AES-256-GCM) — defence in depth, как сейчас в `SecureVault/`.

### 2.3 Тип пользователя

- Собственный тип `com.securevault.os.usertype.profile.CONTAINER`,
  класс **profile** (как у managed profile), объявлен в
  `frameworks/base/core/res/res/xml/config_user_types.xml`
  (парсер — `UserTypeFactory`, официальная возможность OEM:
  source.android.com/docs/devices/admin/custom-user-types).
- Свой badge, `max-allowed=1`, default-restrictions: запрет factory reset,
  снятия пользователя, изменения аккаунтов, установки из неизвестных
  источников — до явного разрешения DPC.
- Создание: системное приложение с platform-подписью вызывает
  `UserManager.createProfileForUser(name, userType, flags, /*parent*/ 0)`
  (нужны `CREATE_USERS`/`MANAGE_USERS`, system-uid или signature-разрешение).

### 2.4 SELinux

- Отдельный домен приложений контейнера `container_app`, тип данных
  `container_app_data_file`.
- Механизм меток: `seapp_contexts` + MLS-категории per-user
  (`levelFrom=user`) — стандарт AOSP даёт каждому пользователю свои
  категории; свой домен добирается через `seinfo=`-привязку к типу
  пользователя **[сверить: поддержка usertype-селекторов в seapp_contexts
  конкретной ветки]**.
- Политика: контейнер-приложения не читают `/data/user/0`, shell и adb
  не имеют доступа к пользователю контейнера (как у user 150 у Samsung).

### 2.5 Замок контейнера

- Учётные данные контейнера заводятся в `LockSettingsService` отдельно от
  lock screen основного пользователя (spHandle per-user).
- **SyntheticPasswordManager** (`frameworks/base/services/core/java/
  com/android/server/locksettings/SyntheticPasswordManager.java`) хранит
  завёрнутый секрет; **Weaver HAL** (аппаратный, отдельные слоты с
  аппаратным троттлингом) — предпочтительный бэкенд; на железе без
  Weaver — Gatekeeper HAL.
- Следствие: PIN контейнера получает аппаратный rate-limiting (как у
  Knox-замка), а не хэш в памяти приложения — это ключевое отличие от
  уровня A.

### 2.6 Ключи, аттестация, «warranty bit»

- **KeyMint** (в TEE) — ключи Keystore с `setUserAuthenticationRequired`;
  при наличии StrongBox — аппаратный SE.
- **Key attestation**: сертификат ключа содержит `RootOfTrust`
  (`verifiedBootKey`, `verifiedBootState`, `deviceLocked`). Контейнер-система
  проверяет его при разблокировке:
  - `verifiedBootState != VERIFIED` или `deviceLocked == false` →
    признать устройство «подорванным» → автоуничтожение ключей контейнера
    (аналог Secure Lockdown on Tampering у Knox);
  - это легальный аналог warranty bit на базе открытых API.
- Provisioning собственного attestation-ключа — задача уровня C; на уровне B
  используется TEE-ключ устройства **[сверить: доступность OEM-аттестации
  на выбранном железе]**.

### 2.7 Политики (DPC-контур)

Системное приложение-администратор контейнера (бывший `AdminReceiver`
из уровня A, переиспользуется):
- `setScreenCaptureDisabled(true)`, `setClipboardDisabled(true)`,
  user restrictions `DISALLOW_INSTALL_UNKNOWN_SOURCES`, `DISALLOW_UNINSTALL_APPS`,
  `DISALLOW_ADD_USER`, `setUninstallBlocked`;
- скрытие контейнера (quiet mode / стоп-состояние пользователя) —
  на форке это работает штатно, в отличие от TECNO;
- пересылка intent/установки приложений — cross-profile intent filters
  (механика уровня A, но с platform-подписью и без компромиссов).

### 2.8 UX-оболочка

Системное приложение «ContainerLauncher» (platform-подпись):
- замок поверх лаунчера, сетка приложений контейнера, «+», «Запереть»;
- логика берётся из `SecureVault/folder/` и `profile/` без изменений.

## 3. Жизненный цикл контейнера

1. **Создание**: пользователь → замок (первый PIN) → `createProfileForUser`
   → vold генерирует fscrypt-ключи → DPC завязывает spHandle на Weaver-слот.
2. **Разблокировка**: PIN → Gatekeeper/Weaver (аппаратный троттлинг) →
   auth token → KeyMint unwrap ключей fscrypt → user RUNNING_UNLOCKED.
3. **Работа**: приложения в домене `container_app`, свои UID-категории.
4. **Запирание**: stop пользователя, CE-ключи выгружены; иконка скрыта.
5. **Уничтожение** (или «warranty bit»): `removeUser` → шифрование ключей
   стирается, данные невосстановимы.

## 4. Схема «открытие контейнера»

1. Пользователь тапает иконку ContainerLauncher.
2. UI замка (или биометрия, привязанная к учётным данным контейнера).
3. `LockSettingsService` → Weaver-слот контейнера: проверка PIN с
   аппаратным ростом таймаута после неудач.
4. Успех → auth token → проверка attestation-«warranty bit» (см. 2.6).
5. KeyMint unwrap → vold монтирует CE-хранилище контейнера.
6. UserManager: запуск пользователя контейнера (если остановлен).
7. ContainerLauncher показывает приложения; тап → `LauncherApps`.
8. Запирание/таймаут → остановка пользователя, данные снова зашифрованы.

## 5. Что уровень B покрывает и чего нет

| Свойство | Уровень A | Уровень B | Knox Vault (C) |
|---|---|---|---|
| Отдельное пространство/аккаунты | managed profile | свой usertype + домен | свой usertype |
| Замок с HW rate-limiting | нет (хэш приложения) | Weaver/Gatekeeper | Weaver в Knox Vault |
| Шифрование контейнера | Keystore приложения | fscrypt per-user + TEE | fscrypt + Vault-ключи |
| Root of trust | нет | свой AVB-ключ, anti-rollback | e-fuse + Vault RoT |
| «Warranty bit» | нет | key attestation | e-fuse, необратимо |
| Устойчивость к компрометации AP | нет | частично (TEE) | да (изолированный процессор) |

## 6. Открытые вопросы (честно)

- Селекторы usertype в `seapp_contexts` — сверить с веткой **[сверить]**.
- Наличие Weaver на выбранном железе (Pixel: да, поколения с Titan M;
  точный список — по HAL-докам устройства) **[сверить]**.
- OEM-attestation vs self-signed: на неподписанном ключе цепочка доверия
  заканчивается нашим vbmeta — приемлемо для уровня B, не для сертификации.
- Политика обновлений: OTA-канал проекта (update_engine с нашими ключами).
