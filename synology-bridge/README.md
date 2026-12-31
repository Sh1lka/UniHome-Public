# UniHome Synology 24/7 Server (порт 8788)

Позволяет запускать сервер управления умным домом `UniHome` (Яндекс / Алиса, Tuya Sharing и сценарии) круглосуточно на вашем **Synology NAS**, чтобы голосовой ассистент **Gemini (AuraDesk)** работал всегда — даже когда смартфон выключен или вне дома.

## Запуск на Synology (через Container Manager / Docker)
1. Скопируйте папку `synology-bridge` на Synology (например, в `/volume1/docker/unihome-bridge`).
2. Запустите по SSH:
   ```bash
   cd /volume1/docker/unihome-bridge
   sudo docker compose up -d --build
   ```
3. Откройте `http://<IP_Synology>:8788/` (например `http://192.168.1.X:8788/`).
4. В приложении **UniHome** на смартфоне откройте **«Связи» → «Мост для Gemini / AuraDesk»** и нажмите **«☁ На Synology»** — токены Яндекса и Tuya автоматически загрузятся на Synology.
5. В настройках **AuraDesk** укажите адрес моста `http://192.168.1.X:8788`.
