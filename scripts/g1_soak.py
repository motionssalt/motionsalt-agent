#!/usr/bin/env python3
"""Idle soak: real tunnel + real backend, request /health with growing idle gaps, using curl over HTTP/2 with
OkHttp-like headers. Env KEEPALIVE = uvicorn timeout_keep_alive seconds. Exit 1 if any request is not our JSON 200."""
import json, os, socket, subprocess, sys, tempfile, threading, time
from pathlib import Path
import uvicorn
ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "backend"))
from agyhost import auth, tunnel, tunnel_bin, tunnel_diag as D
from agyhost.runner import AgentSessionManager
from agyhost.server import create_app

KA = int(os.environ.get("KEEPALIVE", "5"))
GAPS = [0, 3, 8, 20, 40, 100]

def curl(url, token):
    t = time.monotonic()
    p = subprocess.run(["curl", "-sS", "--http2", "-m", "30", "-o", "-", "-w", "\n%{http_code} %{http_version}",
        "-H", "Authorization: Bearer " + token, "-H", "Accept: application/json", "-H", "User-Agent: okhttp/4.12.0",
        url + "/api/v1/health"], capture_output=True, text=True)
    out = (p.stdout or "") + (p.stderr or "")
    body, _, tail = out.rpartition("\n")
    ok = tail.startswith("200") and '"ok":true' in body.replace(" ", "")
    print(f"[{time.monotonic()-t:5.1f}s] health -> {tail.strip()} ok={ok} body={body[:160]!r}", flush=True)
    return ok

def call(url, token, method, path, body=None):
    t = time.monotonic()
    cmd = ["curl", "-sS", "--http2", "-m", "120", "-o", "-", "-w", "\n%{http_code} %{http_version}", "-X", method,
           "-H", "Authorization: Bearer " + token, "-H", "Accept: application/json", "-H", "User-Agent: okhttp/4.12.0",
           "-H", "Accept-Encoding: gzip", "--compressed"]
    if body is not None:
        cmd += ["-H", "Content-Type: application/json; charset=utf-8", "-d", json.dumps(body)]
    p = subprocess.run(cmd + [url + path], capture_output=True, text=True)
    out = (p.stdout or "") + (p.stderr or "")
    resp, _, tail = out.rpartition("\n")
    code = tail.split()[0] if tail.split() else "?"
    cloudflare_page = "Cloudflare" in resp and "<html" in resp.lower()
    good = code.isdigit() and int(code) < 500 and not cloudflare_page
    print(f"[{time.monotonic()-t:5.1f}s] {method} {path} -> {tail.strip()} {'OK' if good else 'BAD'} {resp[:140]!r}", flush=True)
    return good


def app_flow(base, token):
    """What the app does on connect, in order, plus a duplicate concurrent connect (auto-connect + deep link)."""
    bad = 0
    pat = os.environ.get("DATA_PAT", "")
    init = {"github_pat": pat, "account_id": "ci-soak", "data_repo": "motionssalt/motionsalt-agent-data"}
    steps = [("GET", "/api/v1/health", None)]
    if pat:
        steps += [("POST", "/api/v1/session/init", init)]
    steps += [("GET", "/api/v1/models?refresh=false", None), ("GET", "/api/v1/chats", None),
              ("POST", "/api/v1/chats", {"title": "New chat", "model": ""}), ("POST", "/api/v1/auth/login/start", {}),
              ("GET", "/api/v1/log?lines=200", None), ("GET", "/api/v1/health", None)]
    for m, path, body in steps:
        if not call(base, token, m, path, body): bad += 1
    print("--- duplicate concurrent connect", flush=True)
    results = []
    def worker(m, path, body): results.append(call(base, token, m, path, body))
    ths = [threading.Thread(target=worker, args=("GET", "/api/v1/health", None)) for _ in range(2)]
    if pat:
        ths += [threading.Thread(target=worker, args=("POST", "/api/v1/session/init", init)) for _ in range(2)]
    [t.start() for t in ths]; [t.join() for t in ths]
    bad += results.count(False)
    return bad


def main():
    tmp = Path(tempfile.mkdtemp(prefix="msa-soak-"))
    if os.environ.get("FLOW") == "app":
        from agyhost.runner import ensure_agy_installed
        agy_path = ensure_agy_installed()
    else:
        fake = tmp / "agy"; fake.write_text("#!/bin/sh\necho 'agy 1.5.30-soak'\n"); fake.chmod(0o755); agy_path = str(fake)
    token = auth.new_token()
    mgr = AgentSessionManager(agy_bin=agy_path, home_dir=str(tmp) if os.environ.get("FLOW") != "app" else str(Path.home()), workspaces_root=tmp / "ws")
    app = create_app(mgr, session_token=token, session_id="soak")
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0)); port = s.getsockname()[1]
    srv = uvicorn.Server(uvicorn.Config(app, host="127.0.0.1", port=port, log_level="warning", ws="websockets",
                                        timeout_keep_alive=KA))
    threading.Thread(target=srv.run, daemon=True).start()
    for _ in range(50):
        if srv.started: break
        time.sleep(0.1)
    cf, err = None, None
    try: cf, _ = tunnel_bin.ensure_cloudflared(cache_dir=str(tmp / "cf"))
    except Exception as e: err = str(e)
    strategies = None
    if os.environ.get("FORCE_CF") == "1" and cf:
        strategies = [x for x in tunnel.default_chain(cf) if x.provider == "cloudflared"]
    tun = tunnel.open_tunnel(port, binary=cf, binary_error=err, strategies=strategies, timeouts=tunnel.Timeouts(rounds=4),
                             redact=D.Redactor([token]), registry=tunnel.Registry(tmp / "reg"), log=print)
    print(f"KEEPALIVE={KA} provider={tun.provider}", flush=True)
    time.sleep(8)  # DNS/route settle
    bad = 0
    if os.environ.get("FLOW") == "app":
        bad += app_flow(tun.url.rstrip("/"), token)
        time.sleep(8)
        bad += app_flow(tun.url.rstrip("/"), token)
        tun.close(); srv.should_exit = True
        print(f"RESULT keepalive={KA} provider={tun.provider} failures={bad}", flush=True)
        return 1 if bad else 0
    for gap in GAPS:
        time.sleep(gap)
        print(f"--- after idle {gap}s", flush=True)
        if not curl(tun.url.rstrip("/"), token): bad += 1
    tun.close(); srv.should_exit = True
    print(f"RESULT keepalive={KA} failures={bad}", flush=True)
    return 1 if bad else 0
if __name__ == "__main__":
    sys.exit(main())
