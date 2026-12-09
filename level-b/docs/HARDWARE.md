# Требования к железу (уровень B)

## Критерии

| Требование | Зачем | Минимум |
|---|---|---|
| Разблокируемый загрузчик | прошивка своего system/vbmeta | `fastboot flashing unlock` без сервера вендора |
| Опубликованные device-деревья | сборка AOSP под конкретное железо | дерево в AOSP или у вендора |
| TEE + KeyMint/Keymaster | ключи Keystore, аттестация | любой сертифицированный KeyMint |
| Weaver / Gatekeeper HAL | аппаратный rate-limiting замка | Gatekeeper обязателен, Weaver желателен |
| AVB 2.0 + rollback protection | собственный root of trust, anti-rollback | AVB обязательно, RP-индексы желательны |
| Доступ к HAL биометрии | замок по биометрии | стандартный `android.hardware.biometrics` |

## Целевые устройства

1. **Google Pixel (7/8/9) — основной кандидат.**
   Разблокировка загрузчика штатная, device-деревья в AOSP
   (`device/google/<codename>`), AVB с пользовательскими ключами поддержан,
   Titan M / Weaver есть. Минус: разблокировка необратимо отключает
   вендорные защиты (аналог подрыва warranty bit) и Play Integrity.
2. **Cuttlefish (виртуальное устройство) — этап разработки.**
   Полноценный AOSP-таргет без железа: `lunch aosp_cf_x86_64_only-userdebug`.
   Здесь проверяются usertype, SELinux, DPC-контур, жизненный цикл.
   Минус: нет настоящего TEE/Weaver (используются reference-реализации).
3. **Qualcomm/MTK dev-boards** — только при партнёрстве; закрытые
   TEE-компоненты (TrustZone TA) производятся вендором SoC.

## Почему НЕ TECNO LH7n (и любое потребительское устройство без unlock)

- Загрузчик заблокирован: свой `system`/`vbmeta` не прошить.
- Platform-подпись своя недоступна: системные разрешения
  (`CREATE_USERS`, `MANAGE_USERS`, signature-level) не получить.
- Итог: уровень B на таком железе невозможен в принципе — это не вопрос
  времени, а вопрос прав доступа к загрузчику.

## Стенд сборки

- Linux (нативный или CI; WSL2 — возможно, но больно): ~400 ГБ SSD,
  32–64 ГБ RAM, 8+ ядер. Windows-машина используется только для
  написания исходников (см. README).
- Инструменты: `repo`, AOSP tree, `avbtool` (из `external/avb`),
  `fastboot`, JDK 17 (в комплекте AOSP).
