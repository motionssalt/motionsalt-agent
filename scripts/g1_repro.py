#!/usr/bin/env python3
"""G1 repro: real agy (signed out), real tunnel, call every endpoint the app uses; log timings."""
import json, os, socket, sys, tempfile, threading, time, logging, urllib.request, urllib.error, ssl
from pathlib import Path
import uvicorn
ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "backend"))
from agyhost import auth, tunnel, tunnel_bin, tunnel_diag as D
from agyhost.runner import AgentSessionManager, ensure_agy_installed
from agyhost.server import create_app

def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0)); return s.getsockname()[1]

def call(base, token, method, path, body=None, timeout=60):
    t = time.monotonic()
    data = json.dumps(body).encode() if body is not None else None
    h = {"Authorization": "Bearer " + token, "User-Agent": "msa-repro", "Content-Type": "application/json"}
    req = urllib.request.Request(base + path, data=data, method=method, headers=h)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            b = r.read(600).decode("utf-8", "replace"); code = r.status
    except urllib.error.HTTPError as e:
        b = e.read(600).decode("utf-8", "replace"); code = e.code
    except Exception as e:
        b = f"EXC {type(e).__name__}: {e}"; code = -1
    print(f"[{time.monotonic()-t:6.1f}s] {method} {path} -> {code} {b[:300]!r}", flush=True)
    return code, b

def main():
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(name)s %(message)s", stream=sys.stdout)
    agy = ensure_agy_installed()
    print("agy:", agy, flush=True)
    tmp = Path(tempfile.mkdtemp(prefix="msa-g1-"))
    token = auth.new_token()
    mgr = AgentSessionManager(agy_bin=agy, home_dir=str(Path.home()), workspaces_root=tmp / "ws")
    app = create_app(mgr, session_token=token, session_id="g1")
    port = free_port()
    srv = uvicorn.Server(uvicorn.Config(app, host="127.0.0.1", port=port, log_level="info", ws="websockets"))
    threading.Thread(target=srv.run, daemon=True).start()
    for _ in range(50):
        if srv.started: break
        time.sleep(0.1)
    cf, err = None, None
    try: cf, _ = tunnel_bin.ensure_cloudflared(cache_dir=str(tmp / "cf"))
    except Exception as e: err = str(e)
    only_cf = os.environ.get("G1_ONLY_CF") == "1"
    tun = tunnel.open_tunnel(port, binary=cf, binary_error=err, timeouts=tunnel.Timeouts(rounds=2),
                             redact=D.Redactor([token]), registry=tunnel.Registry(tmp / "reg"), log=print)
    print("TUNNEL", tun.provider, tun.url, flush=True)
    for label, base in (("LOCAL", f"http://127.0.0.1:{port}"), ("TUNNEL", tun.url.rstrip("/"))):
        print(f"===== {label} (signed out, session not initialised) =====", flush=True)
        call(base, token, "GET", "/api/v1/health")
        call(base, token, "GET", "/api/v1/models")
        call(base, token, "GET", "/api/v1/chats")
        call(base, token, "POST", "/api/v1/chats", {"title": "New chat", "model": ""})
        pat = os.environ.get("DATA_PAT", "")
        if pat:
            call(base, token, "POST", "/api/v1/session/init", {"github_pat": pat, "account_id": "ci-g1"}, timeout=120)
            call(base, token, "GET", "/api/v1/health")
            call(base, token, "GET", "/api/v1/models")
            call(base, token, "GET", "/api/v1/chats")
            call(base, token, "POST", "/api/v1/chats", {"title": "New chat", "model": ""}, timeout=150)
            call(base, token, "POST", "/api/v1/auth/login/start", timeout=60)
            call(base, token, "GET", "/api/v1/health")
    tun.close(); srv.should_exit = True
    return 0
if __name__ == "__main__":
    sys.exit(main())
