# UniHome — Open Smart Home Super-App (Android)



[![Telegram](https://img.shields.io/badge/Telegram-Sh1lka%20Projects-26A5E4?logo=telegram&logoColor=white)](https://t.me/sh1lka_projects)

**UniHome** — единое нативное Android-приложение (Kotlin + Jetpack Compose + Material 3), объединяющее ваши устройства умного дома из разных экосистем в одном интерфейсе с мастером первоначальной настройки.

## Интерфейс

<table>
  <tr>
    <td align="center"><b>Главный экран («Дом»)</b></td>
    <td align="center"><b>Камеры и PTZ</b></td>
    <td align="center"><b>Мастер подключения</b></td>
  </tr>
  <tr>
    <td align="center"><img src="media/preview_dashboard.svg" width="240" alt="Главный экран UniHome" /></td>
    <td align="center"><img src="media/preview_cameras.svg" width="240" alt="Экран камер и PTZ UniHome" /></td>
    <td align="center"><img src="media/preview_ecosystems.svg" width="240" alt="Мастер подключения экосистем UniHome" /></td>
  </tr>
</table>

## Поддерживаемые экосистемы
- **Дом с Алисой (Яндекс IoT + локальный Glagol LAN):** свет, розетки, кондиционеры (режимы/скорость/поток), ИК-пульты ДУ, живой плеер колонок (обложка, трек, исполнитель, Play/Pause/Prev/Next, громкость, таймер сна).
- **Mi Home (Xiaomi — одновременно RU / CN / DE):** камеры (встроенный `go2rtc` P2P + PTZ), умные замки (BLE + история входов), роботы-пылесосы, шлюзы, кнопки звонка, датчики.
- **Tuya Smart / Smart Life:** вход по QR-коду (Device Sharing) или OpenAPI, живое потребление кВт/В/А, защита от случайного отключения автоматов, графики температуры и мощности.
- **SmartHome (Midea):** водонагреватели, кондиционеры и бытовая техника.
- **SAURES:** умные счётчики воды, электричества и газа.
- **Google Home:** автопоиск колонок Google Nest, Nest Hub, Chromecast и Google TV в локальной Wi-Fi сети (mDNS/Cast) + опционально Google SDM Cloud.
- **Honor и Honor Choice:** автопоиск и добавление устройств по Wi-Fi (HiLink / Matter) и Bluetooth LE (лампы, очистители, пылесосы, датчики, роутеры).
- **Home Assistant:** автопоиск сервера в локальной Wi-Fi сети (`_home-assistant._tcp.`) и прямое управление устройствами (свет, розетки, климат, пылесосы, замки, датчики) через Long-Lived Access Token.
- **IP-камеры (RTSP / ONVIF PTZ)** и **Android TV / Ugoos (ADB по Wi-Fi):** автопоиск в домашней сети, заряд Bluetooth-пульта (UR02) и D-Pad навигация.

## Приватность и безопасность
- Никаких сторонних серверов — все токены, пароли и ключи хранятся локально в зашифрованном хранилище Android (`EncryptedSharedPreferences`, AES-256).
- Публичная сборка (`com.unihome.app`) не содержит личных данных, зашитых домов или приватных токенов.

## Сборка
```bash
./gradlew testDebugUnitTest assembleDebug
```
