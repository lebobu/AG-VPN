# Sicuro VPN для Android

Простое Android-приложение VPN на базе **Xray-core** (`libv2ray.aar` v26.12.22) и **hev-socks5-tunnel** (`2.21.0`).

## Возможности
- Простой тёмный интерфейс на русском языке
- Добавление ссылок `vless://` (в том числе вставка из буфера обмена с валидацией)
- Поддержка транспортов `ws`, `tcp`/`raw`, `grpc`, `httpupgrade`, `xhttp` и режимов безопасности `tls`, `reality`, `none`
- Одна кнопка «Подключить / Отключить» с индикацией статуса, таймером и счётчиком трафика
- Проверка задержки (ping) до сервера прямо из списка
- Уведомление со статусом подключения и кнопкой «Отключить»
- Исключение самого приложения из VPN (`addDisallowedApplication`) для защиты от петель маршрутизации и обход локальных подсетей на Android 13+

## Сборка
Требуются Android SDK (`minSdk 29` / Android 10+, `compileSdk 35`), JDK 17+ и Gradle 8.8+.

Положите нативные библиотеки в `app/libs/` (они не хранятся в git):
- `libv2ray.aar` — [2dust/AndroidLibXrayLite v26.12.22](https://github.com/2dust/AndroidLibXrayLite/releases/tag/v26.12.22)
- `hev-socks5-tunnel.aar` — [heiher/hev-socks5-tunnel 2.21.0](https://github.com/heiher/hev-socks5-tunnel/releases/tag/2.21.0)

```bash
gradle testDebugUnitTest assembleDebug
```

Готовый APK появится в `app/build/outputs/apk/debug/app-debug.apk`.

## Основные файлы
- `app/src/main/java/com/simplevpn/xray/VlessParser.kt` — разбор и валидация `vless://` ссылок
- `app/src/main/java/com/simplevpn/xray/XrayConfigBuilder.kt` — генерация конфигурации Xray-core v26.12+ (плоский формат `settings` для VLESS)
- `app/src/main/java/com/simplevpn/xray/XrayVpnService.kt` — системный `VpnService` с Xray-core и `hev-socks5-tunnel`
- `app/src/main/java/com/simplevpn/xray/MainActivity.kt` — главный экран приложения
- `app/libs/libv2ray.aar` и `app/libs/hev-socks5-tunnel.aar` — нативные библиотеки ядра и TUN-туннеля
