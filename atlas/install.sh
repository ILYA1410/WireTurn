#!/bin/sh
# Run as root from the directory containing relay.py and awg-bridge.service.
set -eu
umask 077
cd "$(dirname "$0")"
port=${1:-}
case "$port" in ''|*[!0-9]*) echo 'Usage: sudo sh install.sh AWG_UDP_PORT'; exit 2;; esac
[ "$port" -ge 1 ] && [ "$port" -le 65535 ] || exit 2
[ "$(id -u)" = 0 ] || exit 1
for cmd in python3 openssl systemctl ss useradd; do command -v "$cmd" >/dev/null; done
python3 -c 'import sys; assert sys.version_info >= (3,11)'
root=/opt/awg-bridge
unit=/etc/systemd/system/awg-bridge.service
if [ -e "$root" ] || [ -e "$unit" ] || getent passwd awg-bridge >/dev/null || systemctl cat awg-bridge.service >/dev/null 2>&1 || [ -n "$(ss -Hlt 'sport = :39443')" ]; then
    echo 'Existing service, user, directory or port conflict. No changes.'
    exit 1
fi
[ -f relay.py ] && [ -f awg-bridge.service ] || exit 1
grep -Fq 'TARGET = ("127.0.0.1", 39586)' relay.py || exit 1
useradd --system --no-create-home --user-group --shell /usr/sbin/nologin awg-bridge
install -d -m 0750 -g awg-bridge "$root"
sed "s/^TARGET = .*/TARGET = (\"127.0.0.1\", $port)/" relay.py > "$root/relay.py"
install -m 0644 awg-bridge.service "$unit"
cd "$root"
openssl rand -hex 32 > access
openssl req -x509 -newkey rsa:3072 -nodes -keyout key.pem -out cert.pem -days 825 -subj '/CN=Atlas Bridge'
chgrp awg-bridge access key.pem cert.pem relay.py
chmod 0640 access key.pem cert.pem relay.py
openssl x509 -in cert.pem -outform DER | openssl dgst -sha256 -r | cut -d' ' -f1 > Atlas.bridge
cat access >> Atlas.bridge
chmod 0600 Atlas.bridge
systemctl daemon-reload
systemctl enable --now awg-bridge.service
systemctl is-active awg-bridge.service
echo 'Transfer /opt/awg-bridge/Atlas.bridge securely. This installer does not change firewall rules.'
