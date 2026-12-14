#!/usr/bin/env python3
"""G2: exercise the sign-in endpoints against the REAL `agy` binary (signed out). Asserts, exits non-zero on failure.
Cannot complete a real Google sign-in (needs Victor's account); everything up to code exchange is real."""
import json, socket, sys, tempfile, threading, time, urllib.request, urllib.error, urllib.parse
from pathlib import Path
import uvicorn
ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "backend"))
from agyhost import auth
from agyhost.runner import AgentSessionManager, ensure_agy_installed
from agyhost.server import create_app

def call(base, token, method, path, body=None, timeout=90):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(base + path, data=data, method=method, headers={
        "Authorization": "Bearer " + token, "Content-Type": "application/json", "User-Agent": "msa-g2"})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            code, b = r.status, r.read().decode()
    except urllib.error.HTTPError as e:
        code, b = e.code, e.read().decode()
    print(f"{method} {path} -> {code} {b[:300]!r}", flush=True)
    return code, (json.loads(b) if b.startswith("{") else {})

def check(cond, msg):
    print(("PASS " if cond else "FAIL ") + msg, flush=True)
    if not cond:
        global failed; failed = True
failed = False

def main():
    agy = ensure_agy_installed()
    tmp = Path(tempfile.mkdtemp(prefix="msa-g2-"))
    token = auth.new_token()
    mgr = AgentSessionManager(agy_bin=agy, home_dir=str(Path.home()), workspaces_root=tmp / "ws")
    app = create_app(mgr, session_token=token, session_id="g2")
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0)); port = s.getsockname()[1]
    srv = uvicorn.Server(uvicorn.Config(app, host="127.0.0.1", port=port, log_level="warning"))
    threading.Thread(target=srv.run, daemon=True).start()
    for _ in range(50):
        if srv.started: break
        time.sleep(0.1)
    base = f"http://127.0.0.1:{port}"
    code, h = call(base, token, "GET", "/api/v1/health")
    check(code == 200 and h.get("ok"), "health ok")
    code, m = call(base, token, "GET", "/api/v1/models")
    names = [x if isinstance(x, str) else json.dumps(x) for x in m.get("models", [])]
    check(code == 200 and not any("Fetching" in n for n in names), "signed-out model list has no bogus 'Fetching' entry")
    code, st = call(base, token, "POST", "/api/v1/auth/login/start")
    url = st.get("url", "")
    q = urllib.parse.parse_qs(urllib.parse.urlparse(url).query)
    check(code == 200 and url.startswith("https://accounts.google.com/"), "login/start returns a Google URL")
    check("antigravity.google" in (q.get("redirect_uri") or [""])[0], "redirect_uri is the Antigravity callback page")
    check(bool(q.get("state")) and bool(q.get("client_id")), "URL carries state and client_id")
    code, r = call(base, token, "POST", "/api/v1/auth/login/submit", {"code": "not-a-real-code"})
    check(code == 200 and r.get("ok") is False and r.get("error"), "bad code -> ok:false with a plain message")
    print("ERROR TEXT:", r.get("error"), flush=True)
    code, st2 = call(base, token, "POST", "/api/v1/auth/login/start")
    check(code == 200 and st2.get("url", "").startswith("https://accounts.google.com/"), "a new link can be requested after a failed code")
    code, r = call(base, token, "POST", "/api/v1/auth/login/submit", {"code": "http://localhost/?error=access_denied"})
    check(code == 200 and r.get("ok") is False, "callback URL without a code is rejected cleanly")
    code, h = call(base, token, "GET", "/api/v1/health")
    check(code == 200, "backend still healthy after failed sign-ins")
    srv.should_exit = True
    return 1 if failed else 0

if __name__ == "__main__":
    sys.exit(main())
