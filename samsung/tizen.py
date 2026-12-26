"""Talk to a Samsung Tizen TV over its local remote-control API (wss://TV:8002).

Standard library only, so nothing needs to be installed. On the first run the TV
shows an "Allow access?" prompt; accept it with the remote and the token is saved
to samsung/.token for later runs.

  python samsung/tizen.py info              device info (no pairing needed)
  python samsung/tizen.py apps              list installed apps
  python samsung/tizen.py key KEY_HOME      send a remote key
  python samsung/tizen.py launch <appId>    open an app

TV address comes from SAMSUNG_HOST (default 192.168.101.3).
"""
import base64, json, os, socket, ssl, struct, sys, urllib.request

HOST = os.environ.get("SAMSUNG_HOST", "192.168.101.3")
HERE = os.path.dirname(os.path.abspath(__file__))
TOKEN_FILE = os.path.join(HERE, ".token")
NAME = base64.b64encode(b"fire-tv-tools").decode()


class WS:
    def __init__(self, host, path, timeout=40):
        ctx = ssl.create_default_context()
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE  # the TV uses a self-signed certificate
        raw = socket.create_connection((host, 8002), timeout=timeout)
        self.s = ctx.wrap_socket(raw, server_hostname=host)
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


def connect():
    token = open(TOKEN_FILE).read().strip() if os.path.exists(TOKEN_FILE) else ""
    path = f"/api/v2/channels/samsung.remote.control?name={NAME}"
    if token:
        path += f"&token={token}"
    else:
        print("Accept the 'Allow access' prompt on the TV...", file=sys.stderr)
    ws = WS(HOST, path)
    msg = ws.recv()
    if msg.get("event") != "ms.channel.connect":
        raise SystemExit(f"Pairing refused: {msg}")
    new = msg.get("data", {}).get("token")
    if new and new != token:
        with open(TOKEN_FILE, "w") as f:
            f.write(new)
    return ws


def main(argv):
    cmd = argv[0] if argv else "info"
    if cmd == "info":
        print(urllib.request.urlopen(f"http://{HOST}:8001/api/v2/", timeout=5).read().decode())
        return
    ws = connect()
    if cmd == "apps":
        ws.send({"method": "ms.channel.emit",
                 "params": {"event": "ed.installedApp.get", "to": "host"}})
        while True:
            msg = ws.recv()
            if msg.get("event") == "ed.installedApp.get":
                for app in sorted(msg["data"]["data"], key=lambda a: a["name"].lower()):
                    print(f'{app["appId"]:<32} {app["name"]}')
                return
    elif cmd == "key":
        ws.send({"method": "ms.remote.control", "params": {
            "Cmd": "Click", "DataOfCmd": argv[1], "Option": "false",
            "TypeOfRemote": "SendRemoteKey"}})
        print("sent", argv[1])
    elif cmd == "launch":
        ws.send({"method": "ms.channel.emit", "params": {
            "event": "ed.apps.launch", "to": "host",
            "data": {"appId": argv[1], "action_type": "DEEP_LINK"}}})
        print(ws.recv())
    else:
        raise SystemExit(__doc__)


if __name__ == "__main__":
    main(sys.argv[1:])
