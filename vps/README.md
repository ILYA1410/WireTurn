# WireTurn для своего VPS

Комплект для Ubuntu 24.04 с systemd. На телефон ставится официальный WireTurn v9.15.4. OpenFlux v0.17.1 и qWDTT v1.4.5 работают на одном VPS в отдельных службах. Профили импортируются в WireTurn из одного приватного файла.

## 1. Скачайте APK

Для большинства современных телефонов подходит `arm64-v8a`. SHA‑256 этой сборки — `9bfc8bcb70522bc1c9ea834616252c8b7e472ffe7aecdefb4f00fe53e5079500`. Если архитектура неизвестна, в том же релизе есть универсальный APK. [Официальный APK ARM64](https://github.com/spkprsnts/WireTurn/releases/download/v9.15.4/WireTurn_v9.15.4_arm64-v8a.apk) · [Все сборки](https://github.com/spkprsnts/WireTurn/releases/tag/v9.15.4)

## 2. Настройте VPS

На VPS потребуются Python 3, curl, Git и права sudo. Для qWDTT также нужны iproute2, iptables, `/dev/net/tun` и уже включённый IPv4 forwarding. Скопируйте каталог `vps` из этого репозитория на сервер и откройте его в SSH-сеансе.

```bash
sudo install -d -m 0755 /opt/wireturn-stack
sudo install -m 0755 deploy.py /opt/wireturn-stack/deploy.py
install -m 0600 config.example.json config.local.json
```

Откройте `config.local.json` в редакторе на VPS и заполните нужные строки.

| Поле | Значение |
| --- | --- |
| `avito` | `true` для создания комнат штатным OpenFlux. `false` пропускает канал |
| `vps_ipv4` | Публичный IPv4 VPS для профиля VK |
| `yandex_document_url` | Ссылка на отдельный Яндекс Документ с правом редактирования |
| `telemost_url` | Ссылка на свою встречу Телемоста |
| `vk_call_link_or_hash` | Ссылка на свой звонок VK вида `https://vk.com/call/join/…` или хеш |

Пустая строка пропускает соответствующий канал. Установщик генерирует ключи сам и хранит их на VPS. Повторный запуск использует те же ключи и комнаты. Храните заполненный файл локально.

Если нужен VK, сначала соберите сервер qWDTT обычным пользователем. Скрипт напечатает SHA‑256 результата.

```bash
bash build-qwdtt.sh "$PWD/wdtt-server"
sudo python3 /opt/wireturn-stack/deploy.py configure config.local.json \
  --qwdtt-binary "$PWD/wdtt-server" \
  --qwdtt-sha256 "$(sha256sum "$PWD/wdtt-server" | cut -d ' ' -f 1)"
```

Для OpenFlux или повторного запуска с уже установленным qWDTT достаточно:

```bash
sudo python3 /opt/wireturn-stack/deploy.py configure config.local.json
```

OpenFlux L4 использует исходящие подключения. Профилю VK нужен UDP 56003 на VPS. DTLS 56000 привязан к loopback, а внутренний WireGuard фильтрует источники по loopback на 56001. Перед запуском qWDTT проверяет конфликты портов, интерфейсов и маршрутов.

## 3. Импортируйте профили

В команде оставьте только настроенные каналы.

```bash
umask 077
sudo python3 /opt/wireturn-stack/deploy.py bundle avito yandex telemost vk > profiles-private.txt
```

Перенесите APK и приватный файл на Android. Установите APK, откройте файл и скопируйте строку `wireturn://` целиком. В WireTurn выберите **Добавить профиль → Вставить из буфера**. Включите нужный профиль и подтвердите системный запрос VPN. Сравните IPv4 на `https://api.ipify.org` с адресом своего VPS. Повторите проверку на Wi‑Fi и через SIM.

## Состояние и откат

```bash
sudo python3 /opt/wireturn-stack/deploy.py status avito
sudo python3 /opt/wireturn-stack/deploy.py stop avito
```

Вместо `avito` можно указать `yandex`, `telemost` или `vk`. Остановка отключает автозапуск выбранной службы. Серверные данные сохраняются в `/etc/wireturn-stack` и `/var/lib/wireturn-stack`.

На исходном VPS проверены запуск служб и сохранение состояния после перезапуска. Сквозной тест Авито получил тайм-аут рукопожатия. Доступность зависит от транспорта, сети и времени проверки. Android и мобильная сеть пока не проверены.
