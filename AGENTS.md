# UniHome Public — Workspace Rules

Этот проект — **публичная универсальная версия** Android-приложения **UniHome** для распространения на GitHub и RuStore.

## Основные параметры проекта
- **Папка проекта:** `C:\Antigravity\UniHomePublic`
- **Application ID:** `com.unihome.app` (может устанавливаться параллельно с приватной семейной версией `com.antigravity.unihome`)
- **Публичный репозиторий GitHub:** `https://github.com/Sh1lka/UniHome-Public` (`private = false`)
- **Мастер первоначальной настройки:** `app/src/main/java/com/antigravity/unihome/ui/screens/OnboardingScreen.kt` (4 шага: приветствие → подключение экосистем → настройка домов → запуск)

## Строгие правила безопасности и синхронизации
1. **Синхронизировать функциональные изменения с семейной версией** `C:\Antigravity\UniHome` (коннекторы, модели, UI-улучшения), но **никогда не переносить личные данные из семейной версии в публичную** и не публиковать `UniHomePublic` в приватный репозиторий `Sh1lka/UniHome`.
2. **НИКОГДА не коммитить** личные токены, пароли, `local.properties`, личные IP/MAC/ID устройств или имена членов семьи.
3. Все дома (`HomeLocation`), комнаты и устройства в этой версии — полностью динамические и подтягиваются из аккаунтов пользователя.

## Сборка и выпуск релиза
1. Обновить `versionCode` и `versionName` в `app/build.gradle.kts`.
2. Проверить юнит-тесты и собрать APK:
   ```powershell
   $env:JAVA_HOME = (Get-ChildItem "C:\Program Files\Microsoft\jdk-17*" | Select-Object -First 1).FullName
   $env:ANDROID_HOME = "C:\Android\Sdk"
   .\gradlew.bat testDebugUnitTest assembleDebug --no-daemon
   ```
3. Скопировать APK в `Release\UniHome-Public-vX.Y.Z.apk` и опубликовать релиз:
   ```powershell
   .\scripts\publish_github_release.ps1 -Version "X.Y.Z" -ApkPath ".\Release\UniHome-Public-vX.Y.Z.apk"
   ```
