<h1 align="center">TG WS Proxy для Android</h1>

<p align="center">
  <strong><a href="https://github.com/royalowners/tg-ws-proxy-android/releases/latest/download/TGWS.apk">Скачать APK</a></strong>
  &nbsp; · &nbsp; Android 7.0+
  &nbsp; · &nbsp; <a href="https://github.com/royalowners/tg-ws-proxy-android/releases">Все версии</a>
</p>

Фулл ИИ-слоп, который я навайбкодил на Астре за 2–3 часа чистого времени.

Сделал этот форк, чтобы не приходилось включать VPN ради одного Telegram. За основу взял [tg-ws-proxy от Flowseal](https://github.com/Flowseal/tg-ws-proxy) и переписал ядро на Kotlin.

С версии 1.0.1 при открытии приложение проверяет стабильные релизы на GitHub. После успешной проверки следующая автоматическая проверка пройдёт не раньше чем через 6 часов. Новый TGWS.apk скачивается автоматически, в том числе через мобильную сеть. Приложение проверяет SHA-256 и подпись APK, затем открывает установщик Android. Подтвердите установку и при необходимости разрешите установку из этого источника. Проверить обновления вручную можно в разделе «О проекте».

Приложение запускает MTProto-прокси прямо на телефоне. Telegram подключается к нему по адресу `127.0.0.1:1443`, а прокси передаёт трафик в дата-центры Telegram через WebSocket. Свой сервер не нужен. Остальные приложения продолжают работать как обычно.

<p align="center">
  <a href="docs/screenshots/proxy.png"><img src="docs/screenshots/proxy.png" width="24%" alt="Прокси и графики трафика"></a>
  <a href="docs/screenshots/settings.png"><img src="docs/screenshots/settings.png" width="24%" alt="Настройки прокси"></a>
  <a href="docs/screenshots/journal.png"><img src="docs/screenshots/journal.png" width="24%" alt="Журнал подключений"></a>
  <a href="docs/screenshots/about.png"><img src="docs/screenshots/about.png" width="24%" alt="Проверка обновлений"></a>
</p>

## Как подключить

1. Установите [TGWS.apk](https://github.com/royalowners/tg-ws-proxy-android/releases/latest/download/TGWS.apk) на телефон, где стоит Telegram.
2. В TG WS Proxy нажмите **«Запустить»**, затем **«Открыть Telegram»**.
3. Подтвердите подключение в Telegram.

Теперь TG WS Proxy можно свернуть. Остановить или перезапустить прокси можно прямо из уведомления.

## Если Telegram не подключается

В настройках TG WS Proxy выберите **EE** вместо **DD**. Затем вернитесь на главный экран, **ещё раз нажмите «Открыть Telegram»** и подтвердите подключение. Если пропустить этот шаг, Telegram продолжит использовать старую ссылку.

Если не помогло, нажмите на адрес под надписью «Прокси включён». Там видно, дошёл ли до прокси запрос из Telegram и пришёл ли ответ. В журнале можно посмотреть, через какой маршрут прошло соединение.

Если одновременно установлено несколько клиентов Telegram и открывается не тот, скопируйте ссылку кнопкой справа от «Открыть Telegram» и добавьте её в нужном клиенте. Не выкладывайте ссылку в открытый доступ — в ней есть секрет прокси.

## Куда идёт трафик

Сначала прокси пробует подключиться к Telegram напрямую по WebSocket. Если соединение не удалось, по умолчанию доступны резервные узлы CFProxy и прямой TCP.

Оператор резервного узла может видеть ваш IP-адрес, время и объём передачи. При тайм-ауте TLS возможен переход на WebSocket без внешнего TLS. Шифрование MTProto при этом сохраняется.

[Подробнее о маршрутах и настройках ядра](docs/advanced.md) · [Сборка из исходников](docs/build.md) · [Лицензия Flowseal](LICENSE-Flowseal)
