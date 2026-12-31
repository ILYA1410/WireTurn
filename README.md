# Atlas VPN

Atlas VPN — экспериментальный Android-клиент на базе [WireTurn](https://github.com/spkprsnts/WireTurn) со встроенным AmneziaWG. В одном приложении можно хранить профили нескольких серверов, выбирать маршрут и проверять состояние VPN по журналу.

## Принцип работы

Atlas импортирует профиль AmneziaWG в формате `.conf`. В прямом режиме приложение отправляет UDP-пакеты на сервер из профиля. В режиме TLS пакеты идут через мост на вашей VDS, а мост передаёт их локальному AmneziaWG. К тому же мосту можно подключиться через встроенный WireTurn с выходом SOCKS5 или через локальный HTTP-прокси с поддержкой CONNECT.

В составе WireTurn есть движки Turnable, olcRTC, WebDAV, FreeTurn, qWDTT, OpenFlux, CSQTT, Xray и ByeDPI. В зависимости от выбранного профиля WireTurn использует свой транспорт, например WebRTC, TURN или WebDAV. Для маршрута Atlas через WireTurn нужен профиль, который даёт локальный SOCKS5 и позволяет достучаться до TLS-моста. Сторонние профили настраиваются отдельно.

## Быстрый старт

1. Установите `Atlas-VPN.apk` на Android 8 или новее с архитектурой ARM64.
2. Нажмите «Импорт локации из .conf», выберите свой профиль AmneziaWG и задайте название локации.
3. Выберите «AmneziaWG · UDP», нажмите «Подключить» и подтвердите системное разрешение VPN. Через меню локаций можно добавить другие серверы.
4. Для подключения через мост импортируйте файл доступа `.bridge` для нужной локации и выберите маршрут TLS или WireTurn → TLS. В разделе «Открыть журнал» можно просмотреть и сохранить диагностику подключения.

## Документация

- [Настройка Atlas на телефоне, установка моста, диагностика и сборка](atlas/README.md)
- [Скрипты Atlas](atlas/)
- [Инструменты VPS для WireTurn](vps/README.md)
- [Оригинальный WireTurn и документация транспортов](https://github.com/spkprsnts/WireTurn)

## Релизы

| Версия | Статус | Скачать |
| --- | --- | --- |
| [Atlas VPN 1.0](https://github.com/ILYA1410/WireTurn/releases/tag/atlas-v1.0-test) | Тестовая сборка для Android ARM64 | [Atlas-VPN.apk](https://github.com/ILYA1410/WireTurn/releases/download/atlas-v1.0-test/Atlas-VPN.apk) |

[Все релизы](https://github.com/ILYA1410/WireTurn/releases)

## Лицензия

Репозиторий распространяется под [GPL-3.0](LICENSE). У сторонних компонентов действуют собственные лицензии. [CSQTT-Rebirth](https://github.com/Afteroid/csqttr) распространяется под PolyForm Noncommercial 1.0.0.
