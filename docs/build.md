# Сборка и проверки

[← К описанию приложения](../README.md)

## Отладочная сборка

Нужны JDK 17, Android SDK Platform 36 и Build Tools 35.0.0. Укажите путь к SDK в `ANDROID_HOME` или в свойстве `sdk.dir` файла `local.properties`. Для команд `adb` добавьте `platform-tools` в `PATH`.

Из корня проекта в PowerShell запустите Gradle Wrapper.

```powershell
.\gradlew.bat testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
```

В Linux и macOS используйте `bash gradlew` с теми же задачами. Отладочный APK появится в `app/build/outputs/apk/debug/app-debug.apk`. У него тестовая подпись. Для публичного выпуска нужна постоянная подпись.

## Сетевые тесты

Два сетевых теста JVM запускаются отдельно. Они отправляют запросы начала сеанса MTProto со случайным числом без учётной записи.

```powershell
$env:TGWS_LIVE = "1"
$env:TGWS_ROUTES = "1"
.\gradlew.bat testDebugUnitTest --rerun
Remove-Item Env:TGWS_LIVE, Env:TGWS_ROUTES
```

## Проверка на Android

Для проверки на отдельном тестовом эмуляторе установите обе сборки. Тест службы временно меняет порт и секрет, затем восстанавливает исходные значения.

```powershell
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e live 1 -e routes 1 org.ownersss.tgws.test/androidx.test.runner.AndroidJUnitRunner
```

## Подготовка выпуска

[Сценарий GitHub Actions](../.github/workflows/android.yml) запускает проверки и собирает отладочный APK. Для тегов вида `v*` предусмотрена отдельная задача, которая подписывает APK и создаёт **черновик** релиза.

1. В [app/build.gradle](../app/build.gradle) проверьте `versionName` и `versionCode`. Выпуску `1.0.0` соответствует код сборки `8`. С каждым обновлением увеличивайте `versionCode`.
2. По умолчанию подписывайте APK локально. Для автоматической подписи задайте секреты `TGWS_STORE_BASE64`, `TGWS_STORE_PASSWORD`, `TGWS_ALIAS` и `TGWS_KEY_PASSWORD` в окружении GitHub Actions `release` и включите переменную репозитория `TGWS_AUTO_RELEASE=true`. Храните резервную копию ключа отдельно от репозитория.
3. Для первого выпуска предусмотрен тег `v1.0.0`. После отправки тега с включённой автоматической подписью сценарий создаст черновик с файлами `TGWS.apk` и `SHA256SUMS`. При локальной подписи приложите оба файла вручную. Перед публикацией проверьте подпись, контрольную сумму и установку на тестовом устройстве.
4. В черновик можно перенести [описание первой версии](releases/v1.0.0.md). Проверка обновлений в приложении обращается к GitHub без авторизации. Она увидит стабильный релиз после его публикации в открытом репозитории.

Установки с разными подписями несовместимы. Если на устройстве осталась отладочная сборка с другим ключом, сохраните нужные настройки перед удалением. После переустановки заново подключите Telegram.
