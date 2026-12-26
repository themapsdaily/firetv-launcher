"""Signs in to GoodWatch once, read-only, and keeps the refresh token for the TV.

    python taste/goodwatch_auth.py            opens the approval page in the browser
    python taste/goodwatch_auth.py call <tool> '<json arguments>'     tries a tool, prints the reply

The token goes in taste/goodwatch-token.json (gitignored). Refresh tokens change on every use, so
only one device can hold it: once the TV has it, sign in again here to use "call".
"""
import base64
import hashlib
import http.server
import json
import os
import secrets
import sys
import urllib.error
import urllib.parse
import urllib.request
import webbrowser

HERE = os.path.dirname(os.path.abspath(__file__))
TOKEN = os.path.join(HERE, "goodwatch-token.json")
AUTH = "https://goodwatch.app/api/auth/oauth2/"
MCP = "https://goodwatch.app/mcp"
SCOPE = "mcp:read offline_access"
PORT = 8765
REDIRECT = f"http://127.0.0.1:{PORT}/callback"
AGENT = "HomeLauncher/0.3 (personal Fire TV launcher)"


def send(url, body, headers):
    req = urllib.request.Request(url, data=body, headers={"User-Agent": AGENT, **headers})
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            return r.read().decode("utf-8")
    except urllib.error.HTTPError as e:
        sys.exit(f"HTTP {e.code} from {url}: {e.read().decode('utf-8', 'replace')[:600]}")


def save(client, reply):
    with open(TOKEN, "w", encoding="utf-8") as f:
        json.dump({"client_id": client, "refresh_token": reply["refresh_token"]}, f)


def exchange(fields):
    return json.loads(send(AUTH + "token", urllib.parse.urlencode({**fields, "resource": MCP}).encode(),
                           {"Content-Type": "application/x-www-form-urlencoded"}))


def sign_in():
    client = json.loads(send(AUTH + "register", json.dumps({
        "client_name": "Fire TV Home", "redirect_uris": [REDIRECT], "token_endpoint_auth_method": "none",
        "grant_types": ["authorization_code", "refresh_token"], "response_types": ["code"], "scope": SCOPE,
    }).encode(), {"Content-Type": "application/json"}))["client_id"]
    verifier, state = secrets.token_urlsafe(64), secrets.token_urlsafe(24)
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
    got = {}

    class Callback(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            url = urllib.parse.urlparse(self.path)
            q = {k: v[0] for k, v in urllib.parse.parse_qs(url.query).items()}
            if url.path == "/callback" and secrets.compare_digest(q.get("state", ""), state):
                got.update(q)
            self.send_response(200)
            self.send_header("Content-Type", "text/plain; charset=utf-8")
            self.end_headers()
            self.wfile.write(b"Connected. You can close this tab." if "code" in got else b"Not connected.")

        def log_message(self, *args):
            pass

    server = http.server.HTTPServer(("127.0.0.1", PORT), Callback)
    url = AUTH + "authorize?" + urllib.parse.urlencode({
        "response_type": "code", "client_id": client, "redirect_uri": REDIRECT, "scope": SCOPE, "state": state,
        "code_challenge": challenge, "code_challenge_method": "S256", "resource": MCP})
    print("Approve in the browser:\n" + url, flush=True)
    webbrowser.open(url)
    while "code" not in got and "error" not in got:
        server.handle_request()
    if "error" in got:
        sys.exit("refused: " + got.get("error_description", got["error"]))
    save(client, exchange({"grant_type": "authorization_code", "code": got["code"], "redirect_uri": REDIRECT,
                           "client_id": client, "code_verifier": verifier}))
    print("signed in; token saved")


def rpc(method, params):
    held = json.load(open(TOKEN, encoding="utf-8"))
    reply = exchange({"grant_type": "refresh_token", "refresh_token": held["refresh_token"], "client_id": held["client_id"]})
    save(held["client_id"], reply)
    out = send(MCP, json.dumps({"jsonrpc": "2.0", "id": 1, "method": method, "params": params}).encode(), {
        "Authorization": "Bearer " + reply["access_token"], "Content-Type": "application/json",
        "Accept": "application/json, text/event-stream", "MCP-Protocol-Version": "2025-06-18"})
    if not out.lstrip().startswith("{"):   # an event stream: the reply is its last data line
        out = [l[5:] for l in out.splitlines() if l.startswith("data:")][-1]
    return json.loads(out)


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    if sys.argv[1:2] == ["call"]:
        print(json.dumps(rpc("tools/call", {"name": sys.argv[2], "arguments": json.loads(sys.argv[3])}), ensure_ascii=False, indent=1))
    elif sys.argv[1:2] == ["tools"]:
        print(json.dumps(rpc("tools/list", {}), ensure_ascii=False, indent=1))
    else:
        sign_in()
