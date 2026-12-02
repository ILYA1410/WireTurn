#!/usr/bin/env python3
import argparse
import base64
import fcntl
import hashlib
import ipaddress
import json
import os
from pathlib import Path
import platform
import pwd
import re
import secrets
import shlex
import shutil
import stat
import subprocess
import tempfile
import time
from urllib.parse import urlsplit
import zlib


OPENFLUX = "v0.17.1"
FLUX_HASHES = {
    "x86_64": ("amd64", "c0d00461e8cc59e48429b239fd8044b1c1aaa3769968a7c9160c488f4bd63f3b"),
    "aarch64": ("arm64", "053456982e0668d60f7533c91ec4703870553b5022403abfd072dbf1fe57483d"),
}
QWDTT = "v1.4.5"
PREFIX = Path("/opt/wireturn-stack")
STATE = Path("/var/lib/wireturn-stack")
CONFIG = Path("/etc/wireturn-stack")
BIN = PREFIX / "openflux" / OPENFLUX / "openflux"
QBIN = PREFIX / "qwdtt" / QWDTT / "wdtt-server"
UNIT_DIR = Path("/etc/systemd/system")
FLUX_USER = "wireturn-flux"
CONTEXT = "http://#"
NAMES = {
    "yandex": "VPS · Яндекс Документы",
    "avito": "VPS · Авито",
    "telemost": "VPS · Телемост",
    "vk": "VPS · VK Звонки",
}
VK_UNIT = "wireturn-qwdtt.service"
HEADER = "# Managed by wireturn-stack\n"
Q_PORTS = (56000, 56001, 56003)
Q_INTERFACES = ("wdtt0", "wdttraw0")
Q_NETWORKS = tuple(map(ipaddress.ip_network, ("10.66.0.0/16", "10.70.0.0/16")))
Q_TAGS = {"WDTT_MANAGED", "WDTT_RAW_MANAGED"}


def run(*args, capture=False, **options):
    return subprocess.run(args, check=True, text=True, capture_output=capture, **options)


def write_file(path, data, mode=0o600, gid=0):
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as handle:
        temporary = Path(handle.name)
        try:
            os.fchmod(handle.fileno(), mode)
            os.fchown(handle.fileno(), 0, gid)
            handle.write(data.encode())
            handle.flush()
            temporary.replace(path)
        finally:
            temporary.unlink(missing_ok=True)


def install_unit(name, body):
    path = UNIT_DIR / name
    value = HEADER + body
    if path.exists():
        existing = path.read_text()
        if not existing.startswith(HEADER):
            raise SystemExit(f"Existing unmanaged unit: {name}")
        if existing == value:
            return False
        raise SystemExit(f"Existing unit differs: {name}. Review it before changing versions.")
    write_file(path, value, 0o644)
    run("systemctl", "daemon-reload")
    return True


def setup_paths():
    for directory in (PREFIX, STATE, CONFIG):
        directory.mkdir(exist_ok=True)
        directory.chmod(0o755)
    for name in ("profiles", "qwdtt"):
        (STATE / name).mkdir(mode=0o700, exist_ok=True)


def install_openflux():
    asset_arch, expected = FLUX_HASHES[platform.machine()]
    for directory in (BIN.parent.parent, BIN.parent):
        directory.mkdir(exist_ok=True)
        directory.chmod(0o755)
    if not BIN.is_file():
        BIN.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=BIN.parent) as directory:
            artifact = Path(directory) / "openflux"
            url = f"https://github.com/p1neappleXpress/OpenFlux/releases/download/{OPENFLUX}/openflux-linux-{asset_arch}"
            run("curl", "-fsSL", "--retry", "2", "--max-time", "120", "-o", str(artifact), url)
            if digest(artifact) != expected:
                raise SystemExit("OpenFlux SHA-256 mismatch")
            artifact.chmod(0o755)
            artifact.replace(BIN)
    if digest(BIN) != expected:
        raise SystemExit("Installed OpenFlux SHA-256 mismatch")


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def flux_args(channel, config, url=True):
    args = [
        str(BIN), "--role=exit", "--mode=l4", "--negotiate",
        f"--transport={channel}", f"--session-context={CONTEXT}",
        f"--encryption-key-file={config / 'key'}",
    ]
    if url:
        args.append(f"--url-file={config / 'url'}")
    return args


def new_avito_rooms(config, work, account):
    # Share output contains the secret and room list. Read it through a private
    # file and configure the permanent unit with the same room list.
    args = ["runuser", "-u", account.pw_name, "--", *flux_args("avito", config, url=False), "--share"]
    with tempfile.TemporaryFile() as log:
        process = subprocess.Popen(args, cwd=work, stdout=log, stderr=log)
        try:
            deadline = time.monotonic() + 55
            offset = 0
            while time.monotonic() < deadline:
                lines = os.pread(log.fileno(), 1 << 20, offset)
                complete, delimiter, _ = lines.rpartition(b"\n")
                if delimiter:
                    offset += len(complete) + 1
                for line in complete.splitlines():
                    if line.startswith(b"openflux://v1/"):
                        parsed = json.loads(run(str(BIN), "--parse-link", "-", capture=True,
                                                input=line.decode()).stdout)
                        transport = parsed["config"]["transports"][0]
                        if transport["type"] == "avito" and transport["url"]:
                            return transport["url"]
                if process.poll() is not None:
                    break
                time.sleep(1)
        finally:
            if process.poll() is None:
                process.terminate()
                process.wait(timeout=8)
    raise SystemExit("Avito room creation timed out or failed. No room list was installed.")


def flux_profile(channel, url, secret):
    source = dict(name=NAMES[channel], negotiate=True, context=CONTEXT, secret=secret,
                  transports=[dict(type=channel, url=url)])
    result = run(str(BIN), "--make-link", "-", capture=True, input=json.dumps(source))
    return dict(name=NAMES[channel], uri=json.loads(result.stdout)["link"], xrayEnabled=False)


def openflux(channel, input_file):
    if channel != "avito" and input_file is None:
        raise SystemExit(f"{channel} requires --url-file with an HTTPS link")
    requested = input_file.read_text(encoding="utf-8-sig").strip() if input_file else None
    if requested and channel != "avito" and (urlsplit(requested).scheme != "https" or
                                             not urlsplit(requested).hostname):
        raise SystemExit("Expected an HTTPS link")
    install_openflux()
    username = FLUX_USER if channel == "avito" else f"{FLUX_USER}-{channel}"
    try:
        account = pwd.getpwnam(username)
    except KeyError:
        run("useradd", "--system", "--user-group", "--no-create-home",
            "--home-dir", str(STATE), "--shell", "/usr/sbin/nologin", username)
        account = pwd.getpwnam(username)
    config = CONFIG / channel
    config.mkdir(mode=0o750, exist_ok=True)
    os.chown(config, 0, account.pw_gid)
    config.chmod(0o750)
    work = STATE / channel
    work.mkdir(mode=0o700, exist_ok=True)
    os.chown(work, account.pw_uid, account.pw_gid)
    if not (config / "key").exists():
        write_file(config / "key", secrets.token_hex(32) + "\n", 0o640, account.pw_gid)
    url_file = config / "url"
    if url_file.exists():
        url = url_file.read_text().strip()
        if requested is not None and requested != url:
            raise SystemExit(f"{channel} already has a different URL. Back it up before replacement.")
    else:
        url = requested or (new_avito_rooms(config, work, account) if channel == "avito" else "")
        if not url or "\n" in url:
            raise SystemExit("Missing or multiline transport URL")
        write_file(url_file, url + "\n", 0o640, account.pw_gid)
    unit = f"wireturn-openflux-{channel}.service"
    command = " ".join(flux_args(channel, config))
    install_unit(unit, f"""[Unit]
Description=WireTurn OpenFlux exit ({channel})
After=network-online.target
Wants=network-online.target

[Service]
User={username}
WorkingDirectory={work}
ExecStart={command}
Restart=on-failure
RestartSec=5
NoNewPrivileges=yes
PrivateTmp=yes
ProtectSystem=strict
ProtectHome=yes
ReadWritePaths={work}
UMask=0077

[Install]
WantedBy=multi-user.target
""")
    run("systemctl", "start", unit)
    run("systemctl", "enable", unit)
    profile = flux_profile(channel, url, (config / "key").read_text().strip())
    save_profile(channel, profile)


def save_profile(channel, profile):
    write_file(STATE / "profiles" / f"{channel}.json", json.dumps(profile, ensure_ascii=False) + "\n")


def qwdtt_rules():
    table = None
    for line in run("iptables-save", capture=True).stdout.splitlines():
        if line.startswith("*"):
            table = line[1:]
        if not line.startswith("-A "):
            continue
        fields = shlex.split(line)
        if "--comment" in fields and fields[fields.index("--comment") + 1] in Q_TAGS:
            yield table, fields[1:]


def qwdtt_preflight():
    if not stat.S_ISCHR(Path("/dev/net/tun").stat().st_mode):
        raise SystemExit("qWDTT requires /dev/net/tun")
    if Path("/proc/sys/net/ipv4/ip_forward").read_text().strip() != "1":
        raise SystemExit("Enable IPv4 forwarding separately after reviewing effects on this VPS")
    links = json.loads(run("ip", "-j", "link", "show", capture=True).stdout)
    routes = json.loads(run("ip", "-j", "-4", "route", "show", "table", "all", capture=True).stdout)
    ranges = [
        ipaddress.ip_network(route["dst"], strict=False)
        for route in routes if route.get("dst") and route["dst"] != "default"
    ]
    if any(link["ifname"] in Q_INTERFACES for link in links):
        raise SystemExit("qWDTT interface conflicts with an existing interface")
    if any(existing.overlaps(network) for existing in ranges for network in Q_NETWORKS):
        raise SystemExit("qWDTT subnet conflicts with an existing IPv4 route")
    listeners = run("ss", "-H", "-lntu", "( sport = :56000 or sport = :56001 or sport = :56003 )",
                    capture=True).stdout
    if listeners.strip() or list(qwdtt_rules()):
        raise SystemExit("qWDTT ports or firewall rules are already in use")


def install_qwdtt(artifact, expected):
    if not QBIN.is_file():
        if not artifact or not expected or digest(artifact) != expected.lower():
            raise SystemExit("Provide the pinned server binary and matching SHA-256")
        QBIN.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=QBIN.parent) as directory:
            copy = Path(directory) / QBIN.name
            shutil.copyfile(artifact, copy)
            if digest(copy) != expected.lower():
                raise SystemExit("qWDTT SHA-256 mismatch")
            copy.chmod(0o755)
            copy.replace(QBIN)
        write_file(QBIN.with_suffix(".sha256"), expected.lower() + "\n", 0o644)
    installed_hash = QBIN.with_suffix(".sha256").read_text().strip()
    if digest(QBIN) != installed_hash or (expected and expected.lower() != installed_hash):
        raise SystemExit("Installed qWDTT SHA-256 mismatch")


def qwdtt(binary, binary_sha256, peer=None, hash_file=None):
    if bool(peer) != bool(hash_file):
        raise SystemExit("Use --peer and --hash-file together to create the VK profile")
    if peer:
        peer = str(ipaddress.IPv4Address(peer))
        hashes = vk_hashes(hash_file)
    active = subprocess.run(("systemctl", "is-active", "--quiet", VK_UNIT)).returncode == 0
    if not active:
        qwdtt_preflight()
    install_qwdtt(binary, binary_sha256)
    config = STATE / "qwdtt"
    password = config / "main.password"
    if not password.exists():
        write_file(password, secrets.token_urlsafe(32) + "\n")
    dtls, wg, raw = Q_PORTS
    # Keep the legacy DTLS listener local. WireTurn raw mode uses the separate UDP port.
    install_unit(VK_UNIT, f"""[Unit]
Description=WireTurn qWDTT exit
After=network-online.target docker.service
Wants=network-online.target

[Service]
ExecStartPre=/usr/bin/python3 {PREFIX}/deploy.py qwdtt-preflight
ExecStart={QBIN} -listen 127.0.0.1:{dtls} -wg-port {wg} -listen-raw 0.0.0.0:{raw} -config-dir {config} -password-file {password} -dns 1.1.1.1,1.0.0.1
ExecStopPost=/usr/bin/python3 {PREFIX}/deploy.py qwdtt-clean
PrivateTmp=yes
ProtectHome=yes
ProtectKernelTunables=yes
ProtectSystem=strict
ReadWritePaths={config} -/run/xtables.lock
CapabilityBoundingSet=CAP_NET_ADMIN CAP_NET_RAW
NoNewPrivileges=yes
UMask=0077

[Install]
WantedBy=multi-user.target
""")
    run("systemctl", "start", VK_UNIT)
    run("systemctl", "enable", VK_UNIT)
    if peer:
        profile = dict(name=NAMES["vk"], xrayEnabled=False, kernelConfig={
            "type": "qwdtt",
            "config": dict(peer=f"{peer}:{dtls}", raw_port=str(raw), hashes=hashes,
                           password=password.read_text().strip(), workers=9,
                           obfs="audio", go_dns="yandex", device_id=""),
        })
        save_profile("vk", profile)


def vk_hashes(path):
    hashes = []
    for value in path.read_text(encoding="utf-8-sig").strip().split(","):
        value = value.strip()
        if value.startswith("https://"):
            url = urlsplit(value)
            match = re.fullmatch(r"/call/join/([A-Za-z0-9_=-]+)/?", url.path)
            if not match or url.hostname not in ("vk.com", "vk.ru", "m.vk.com", "m.vk.ru"):
                raise SystemExit("Expected a VK call link of the form https://vk.com/call/join/...")
            value = match[1]
        if not re.fullmatch(r"[A-Za-z0-9_=-]+", value):
            raise SystemExit("Expected a VK call hash or a comma-separated hash list")
        hashes.append(value)
    return ",".join(hashes)


def bundle(channels):
    profiles = [
        json.loads((STATE / "profiles" / f"{name}.json").read_text())
        for name in channels
    ]
    payload = json.dumps(profiles, ensure_ascii=False, separators=(",", ":")).encode()
    encoded = base64.urlsafe_b64encode(zlib.compress(payload, 9)).decode().rstrip("=")
    print("wireturn://" + encoded)


def configure(config, binary, binary_sha256):
    if not config.is_file() or stat.S_IMODE(config.stat().st_mode) & 0o077:
        raise SystemExit("Use a private configuration file with permissions 0600")
    values = json.loads(config.read_text(encoding="utf-8-sig"))
    avito = values.get("avito", True)
    document = values.get("yandex_document_url", "")
    meeting = values.get("telemost_url", "")
    peer = values.get("vps_ipv4", "")
    call = values.get("vk_call_link_or_hash", "")
    if call and not peer:
        raise SystemExit("Fill vps_ipv4 to enable the VK profile")
    with tempfile.TemporaryDirectory(dir=STATE) as directory:
        inputs = Path(directory)
        if call:
            vk_input = inputs / "vk"
            write_file(vk_input, call + "\n")
            vk_hashes(vk_input)
            ipaddress.IPv4Address(peer)
        for value in (document, meeting):
            if value and (urlsplit(value).scheme != "https" or not urlsplit(value).hostname):
                raise SystemExit("Use HTTPS links for Yandex Documents and Telemost")
        if avito:
            openflux("avito", None)
        for channel, value in (("yandex", document), ("telemost", meeting)):
            if value:
                url_file = inputs / channel
                write_file(url_file, value + "\n")
                openflux(channel, url_file)
        if call:
            qwdtt(binary, binary_sha256, peer, vk_input)


def main():
    parser = argparse.ArgumentParser(description="Install and inspect a dedicated WireTurn stack")
    commands = parser.add_subparsers(dest="action", required=True)
    flux = commands.add_parser("openflux")
    flux.add_argument("channel", choices=("avito", "yandex", "telemost"))
    flux.add_argument("--url-file", type=Path)
    vk = commands.add_parser("qwdtt")
    vk.add_argument("--binary", type=Path)
    vk.add_argument("--binary-sha256")
    vk.add_argument("--peer")
    vk.add_argument("--hash-file", type=Path)
    kit = commands.add_parser("configure")
    kit.add_argument("config", type=Path)
    kit.add_argument("--qwdtt-binary", type=Path)
    kit.add_argument("--qwdtt-sha256")
    commands.add_parser("qwdtt-preflight")
    commands.add_parser("qwdtt-clean")
    export = commands.add_parser("bundle")
    export.add_argument("channels", choices=tuple(NAMES), nargs="+")
    for action in ("status", "stop"):
        command = commands.add_parser(action)
        command.add_argument("channel", choices=tuple(NAMES))
    args = parser.parse_args()
    if os.geteuid() != 0:
        raise SystemExit("Run on the VPS as root")
    os.umask(0o077)
    if args.action == "bundle":
        bundle(args.channels)
        return
    if args.action == "qwdtt-preflight":
        qwdtt_preflight()
        # A failed preflight must not cause ExecStopPost to remove unrelated rules.
        write_file(STATE / "qwdtt" / "owns-network", "1\n")
        return
    if args.action == "qwdtt-clean":
        marker = STATE / "qwdtt" / "owns-network"
        if marker.exists():
            for table, rule in list(qwdtt_rules()):
                run("iptables", "-w", "-t", table, "-D", *rule)
            marker.unlink()
        return
    if args.action in ("status", "stop"):
        unit = VK_UNIT if args.channel == "vk" else f"wireturn-openflux-{args.channel}.service"
        if args.action == "status":
            run("systemctl", "show", unit, "-p", "LoadState,ActiveState,SubState,MainPID")
        else:
            path = UNIT_DIR / unit
            if path.exists() and path.read_text().startswith(HEADER):
                run("systemctl", "disable", "--now", unit)
        return
    setup_paths()
    with (STATE / ".deploy.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        if args.action == "qwdtt":
            qwdtt(args.binary, args.binary_sha256, args.peer, args.hash_file)
        elif args.action == "configure":
            configure(args.config, args.qwdtt_binary, args.qwdtt_sha256)
        else:
            openflux(args.channel, args.url_file)


if __name__ == "__main__":
    main()
