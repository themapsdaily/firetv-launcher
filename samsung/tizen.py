"""Talk to a Samsung Tizen TV over its local API (http://TV:8001, wss://TV:8002).

Standard library only, so nothing needs to be installed. On the first WebSocket
run the TV shows an "Allow access?" prompt; accept it with the remote and the
token is saved to samsung/.token for later runs. The TV's resolved LAN IP is
cached in samsung/.host (override with SAMSUNG_HOST).

  python samsung/tizen.py discover          find the TV on the LAN and cache its IP
  python samsung/tizen.py status            model, power state, Developer Mode, SDB port
  python samsung/tizen.py info              raw device info JSON (no pairing needed)
  python samsung/tizen.py backup            snapshot device info and apps to samsung/backup/
  python samsung/tizen.py apps              list installed apps via WebSocket
  python samsung/tizen.py key KEY_HOME      send a remote key
  python samsung/tizen.py launch <appId>    open an app
"""
import base64
import json
import os
import re
import socket
import ssl
import struct
import subprocess
import sys
import urllib.error
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
TOKEN_FILE = os.path.join(HERE, ".token")
HOST_FILE = os.path.join(HERE, ".host")
BACKUP_DIR = os.path.join(HERE, "backup")
KNOWN_APPS_FILE = os.path.join(HERE, "known-apps.tsv")
DEFAULT_HOST = "192.168.101.3"
TARGET_MODEL = "UA43DUE70BKLXL"
SDB_PORT = 26101
NAME = base64.b64encode(b"fire-tv-tools").decode()

# Curated Samsung/India Tizen app IDs for HTTP REST fallback probing.
BUILTIN_PROBE_IDS = [
    ("111299001912", "YouTube"),
    ("3201907018807", "Netflix"),
    ("3201910019365", "Prime Video"),
    ("3201606009684", "Spotify"),
    ("3201807016597", "Apple TV"),
    ("3201810017104", "ZEE5"),
    ("3202010022079", "Browser"),
    ("3201710015037", "Samsung TV Plus"),
    ("com.samsung.tv.tvplus", "Samsung TV Plus (pkg)"),
    ("3201909019175", "JioHotstar / Hotstar"),
    ("3201806016390", "Hotstar (alt)"),
    ("3201805016311", "SonyLIV"),
    ("3202203026841", "JioCinema"),
    ("3201901017640", "Disney+"),
    ("3201512006963", "Plex"),
    ("3201601007625", "Hulu"),
    ("3201908019041", "Apple Music"),
    ("3202004020674", "SmartThings / TV Plus"),
    ("3202103023175", "FanCode"),
    ("3202011022164", "Airtel Xstream"),
    ("3201807016545", "Voot / JioCinema (alt)"),
    ("3201710014981", "Google Play Movies"),
    ("3201606009798", "Twitch"),
    ("3201803015934", "HBO Max / Max"),
    ("3202102022926", "TizenBrew"),
    ("3202301030255", "Jellyfin"),
    ("org.tizen.browser", "Samsung Internet (pkg)"),
    ("com.samsung.tv.aria-video", "Samsung TV Plus (aria)"),
    ("com.samsung.tv.store", "Apps Store"),
]


def _fetch_info(ip, timeout=1.5):
    url = f"http://{ip}:8001/api/v2/"
    with urllib.request.urlopen(url, timeout=timeout) as resp:
        data = json.loads(resp.read().decode("utf-8", errors="replace"))
    return data


def _is_samsung_tv(info):
    if not isinstance(info, dict):
        return False
    dev = info.get("device", {})
    return (
        info.get("type") == "Samsung SmartTV"
        or dev.get("type") == "Samsung SmartTV"
        or dev.get("OS") == "Tizen"
    )


def _save_host(ip):
    with open(HOST_FILE, "w", encoding="utf-8") as f:
        f.write(ip + "\n")


def _read_cached_host():
    if os.path.exists(HOST_FILE):
        ip = open(HOST_FILE, encoding="utf-8").read().strip()
        if ip:
            return ip
    return None


def _arp_candidates():
    try:
        out = subprocess.check_output(
            ["arp", "-a"], text=True, stderr=subprocess.DEVNULL
        )
    except Exception:
        return []
    ips = []
    seen = set()
    for match in re.findall(r"\b(\d{1,3}(?:\.\d{1,3}){3})\b", out):
        if match in seen:
            continue
        seen.add(match)
        if match.endswith(".255") or match.startswith("224.") or match.startswith("239."):
            continue
        if match == "255.255.255.255" or match.startswith("127."):
            continue
        ips.append(match)
    return ips


def discover_tv(verbose=False):
    candidates = _arp_candidates()
    cached = _read_cached_host()
    ordered = []
    for ip in ([cached, DEFAULT_HOST] + candidates):
        if ip and ip not in ordered:
            ordered.append(ip)

    found = []
    for ip in ordered:
        try:
            info = _fetch_info(ip, timeout=0.8)
            if _is_samsung_tv(info):
                model = info.get("device", {}).get("modelName", "")
                if verbose:
                    print(f"Found Samsung TV at {ip} ({model})", file=sys.stderr)
                found.append((ip, info))
                if model == TARGET_MODEL:
                    _save_host(ip)
                    return ip, info
        except Exception:
            continue

    if found:
        ip, info = found[0]
        _save_host(ip)
        return ip, info
    raise SystemExit("No Samsung SmartTV found on the local network (port 8001).")


def resolve_host(force_discover=False):
    env_host = os.environ.get("SAMSUNG_HOST", "").strip()
    if env_host and not force_discover:
        return env_host

    if not force_discover:
        for ip in (_read_cached_host(), DEFAULT_HOST):
            if not ip:
                continue
            try:
                info = _fetch_info(ip, timeout=1.5)
                if _is_samsung_tv(info):
                    _save_host(ip)
                    return ip
            except Exception:
                continue

    ip, _ = discover_tv(verbose=force_discover)
    return ip


def check_tcp_port(host, port, timeout=1.0):
    sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    sock.settimeout(timeout)
    try:
        return sock.connect_ex((host, port)) == 0
    except OSError:
        return False
    finally:
        sock.close()


class WS:
    def __init__(self, host, path, timeout=40):
        ctx = ssl.create_default_context()
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE  # the TV uses a self-signed certificate
        raw = socket.create_connection((host, 8002), timeout=timeout)
        self.s = ctx.wrap_socket(raw, server_hostname=host)
        self.s.settimeout(timeout)
        key = base64.b64encode(os.urandom(16)).decode()
        self.s.sendall((
            f"GET {path} HTTP/1.1\r\nHost: {host}:8002\r\nUpgrade: websocket\r\n"
            f"Connection: Upgrade\r\nSec-WebSocket-Key: {key}\r\n"
            "Sec-WebSocket-Version: 13\r\n\r\n").encode())
        head = b""
        while b"\r\n\r\n" not in head:
            chunk = self.s.recv(1)
            if not chunk:
                raise ConnectionError("TV closed the connection during handshake")
            head += chunk
        if b" 101 " not in head.split(b"\r\n")[0]:
            raise ConnectionError(head.decode(errors="replace"))

    def settimeout(self, timeout):
        self.s.settimeout(timeout)

    def _exact(self, n):
        buf = b""
        while len(buf) < n:
            chunk = self.s.recv(n - len(buf))
            if not chunk:
                raise ConnectionError("connection closed")
            buf += chunk
        return buf

    def recv(self):
        data = b""
        while True:
            b1, b2 = self._exact(2)
            n = b2 & 0x7F
            if n == 126:
                n = struct.unpack(">H", self._exact(2))[0]
            elif n == 127:
                n = struct.unpack(">Q", self._exact(8))[0]
            mask = self._exact(4) if b2 & 0x80 else None
            payload = self._exact(n)
            if mask:
                payload = bytes(c ^ mask[i % 4] for i, c in enumerate(payload))
            op = b1 & 0x0F
            if op == 8:
                raise ConnectionError("TV closed the connection")
            if op == 9:  # ping
                self._send(payload, 10)
                continue
            data += payload
            if b1 & 0x80:
                return json.loads(data.decode())

    def _send(self, payload, op=1):
        mask = os.urandom(4)
        n = len(payload)
        head = bytes([0x80 | op])
        if n < 126:
            head += bytes([0x80 | n])
        elif n < 65536:
            head += bytes([0x80 | 126]) + struct.pack(">H", n)
        else:
            head += bytes([0x80 | 127]) + struct.pack(">Q", n)
        self.s.sendall(head + mask + bytes(c ^ mask[i % 4] for i, c in enumerate(payload)))

    def send(self, obj):
        self._send(json.dumps(obj).encode())

    def close(self):
        try:
            self.s.close()
        except OSError:
            pass


def connect(host, timeout=40):
    token = open(TOKEN_FILE, encoding="utf-8").read().strip() if os.path.exists(TOKEN_FILE) else ""
    path = f"/api/v2/channels/samsung.remote.control?name={NAME}"
    if token:
        path += f"&token={token}"
    else:
        print("Accept the 'Allow access' prompt on the TV...", file=sys.stderr)
    ws = WS(host, path, timeout=timeout)
    msg = ws.recv()
    if msg.get("event") != "ms.channel.connect":
        ws.close()
        raise SystemExit(f"Pairing refused: {msg}")
    new = msg.get("data", {}).get("token")
    if new and new != token:
        with open(TOKEN_FILE, "w", encoding="utf-8") as f:
            f.write(new)
    return ws


def load_probe_ids():
    ids = []
    seen = set()
    if os.path.exists(KNOWN_APPS_FILE):
        with open(KNOWN_APPS_FILE, encoding="utf-8") as f:
            for line in f:
                line = line.strip()
                if not line or line.startswith("#"):
                    continue
                parts = line.split("\t", 1)
                app_id = parts[0].strip()
                hint = parts[1].strip() if len(parts) > 1 else ""
                if app_id and app_id not in seen:
                    seen.add(app_id)
                    ids.append((app_id, hint))
    for app_id, hint in BUILTIN_PROBE_IDS:
        if app_id not in seen:
            seen.add(app_id)
            ids.append((app_id, hint))
    return ids


def probe_apps_http(host, timeout=2.0):
    found = []
    for app_id, hint in load_probe_ids():
        url = f"http://{host}:8001/api/v2/applications/{app_id}"
        try:
            with urllib.request.urlopen(url, timeout=timeout) as resp:
                data = json.loads(resp.read().decode("utf-8", errors="replace"))
            found.append({
                "id": data.get("id", app_id),
                "name": data.get("name", hint),
                "version": data.get("version", ""),
                "running": data.get("running", False),
                "visible": data.get("visible", False),
            })
        except urllib.error.HTTPError:
            continue
        except Exception:
            continue
    return found


def fetch_apps_ws(host, timeout=10):
    ws = None
    try:
        ws = connect(host, timeout=timeout)
        ws.settimeout(timeout)
        ws.send({"method": "ms.channel.emit",
                 "params": {"event": "ed.installedApp.get", "to": "host"}})
        while True:
            msg = ws.recv()
            if msg.get("event") == "ed.installedApp.get":
                return msg.get("data", {}).get("data", [])
    finally:
        if ws:
            ws.close()


def cmd_discover():
    ip, info = discover_tv(verbose=True)
    dev = info.get("device", {})
    print(f"IP:        {ip}")
    print(f"Model:     {dev.get('modelName', 'Unknown')}")
    print(f"Name:      {dev.get('name', info.get('name', 'Unknown'))}")
    print(f"Cached to: {HOST_FILE}")


def cmd_status():
    host = resolve_host()
    info = _fetch_info(host, timeout=3.0)
    dev = info.get("device", {})
    sdb_open = check_tcp_port(host, SDB_PORT, timeout=1.0)
    print(f"IP:            {host}")
    print(f"Model:         {dev.get('modelName', 'Unknown')} ({dev.get('name', '')})")
    print(f"OS:            {dev.get('OS', 'Unknown')} (country={dev.get('countryCode', '')}, res={dev.get('resolution', '')})")
    print(f"PowerState:    {dev.get('PowerState', 'Unknown')}")
    print(f"developerMode: {dev.get('developerMode', 'Unknown')}")
    print(f"developerIP:   {dev.get('developerIP', 'Unknown')}")
    print(f"SDB ({SDB_PORT}):   {'open' if sdb_open else 'closed'}")


def cmd_backup():
    host = resolve_host()
    os.makedirs(BACKUP_DIR, exist_ok=True)

    info = _fetch_info(host, timeout=4.0)
    info_path = os.path.join(BACKUP_DIR, "device-info.json")
    with open(info_path, "w", encoding="utf-8") as f:
        json.dump(info, f, indent=2)
    print(f"Saved device info -> {info_path}")

    ws_apps = []
    try:
        ws_apps = fetch_apps_ws(host, timeout=10)
        if ws_apps:
            ws_path = os.path.join(BACKUP_DIR, "installed-apps.json")
            with open(ws_path, "w", encoding="utf-8") as f:
                json.dump(ws_apps, f, indent=2)
            print(f"Saved {len(ws_apps)} WS installed apps -> {ws_path}")
            for app in sorted(ws_apps, key=lambda a: a.get("name", "").lower()):
                print(f'  {app.get("appId", ""):<32} {app.get("name", "")}')
        else:
            print("WS ed.installedApp.get returned empty list.")
    except (Exception, SystemExit) as exc:
        print(f"WS app list skipped/unavailable ({exc}); falling back to REST probe.")

    probed = probe_apps_http(host, timeout=2.0)
    probed_path = os.path.join(BACKUP_DIR, "probed-apps.json")
    with open(probed_path, "w", encoding="utf-8") as f:
        json.dump(probed, f, indent=2)
    print(f"Saved {len(probed)} probed apps -> {probed_path}")
    for app in probed:
        print(f'  {app["id"]:<32} {app["name"]:<22} v{app["version"]} (running={app["running"]})')


def main(argv):
    cmd = argv[0] if argv else "info"
    if cmd == "discover":
        cmd_discover()
        return
    if cmd == "status":
        cmd_status()
        return
    if cmd in ("backup", "probe"):
        cmd_backup()
        return

    host = resolve_host()
    if cmd == "info":
        print(urllib.request.urlopen(f"http://{host}:8001/api/v2/", timeout=5).read().decode())
        return
    if cmd == "apps":
        apps = fetch_apps_ws(host, timeout=15)
        for app in sorted(apps, key=lambda a: a.get("name", "").lower()):
            print(f'{app["appId"]:<32} {app["name"]}')
        return

    ws = connect(host)
    try:
        if cmd == "key":
            if len(argv) < 2:
                raise SystemExit("Usage: python samsung/tizen.py key <KEY_NAME>")
            ws.send({"method": "ms.remote.control", "params": {
                "Cmd": "Click", "DataOfCmd": argv[1], "Option": "false",
                "TypeOfRemote": "SendRemoteKey"}})
            print("sent", argv[1])
        elif cmd == "launch":
            if len(argv) < 2:
                raise SystemExit("Usage: python samsung/tizen.py launch <appId>")
            ws.send({"method": "ms.channel.emit", "params": {
                "event": "ed.apps.launch", "to": "host",
                "data": {"appId": argv[1], "action_type": "DEEP_LINK"}}})
            print(ws.recv())
        else:
            raise SystemExit(__doc__)
    finally:
        ws.close()


if __name__ == "__main__":
    main(sys.argv[1:])
