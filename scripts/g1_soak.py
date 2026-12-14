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

def main():
    tmp = Path(tempfile.mkdtemp(prefix="msa-soak-"))
    fake = tmp / "agy"; fake.write_text("#!/bin/sh\necho 'agy 1.5.30-soak'\n"); fake.chmod(0o755)
    token = auth.new_token()
    mgr = AgentSessionManager(agy_bin=str(fake), home_dir=str(tmp), workspaces_root=tmp / "ws")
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
    tun = tunnel.open_tunnel(port, binary=cf, binary_error=err, timeouts=tunnel.Timeouts(rounds=2),
                             redact=D.Redactor([token]), registry=tunnel.Registry(tmp / "reg"), log=print)
    print(f"KEEPALIVE={KA} provider={tun.provider}", flush=True)
    time.sleep(8)  # DNS/route settle
    bad = 0
    for gap in GAPS:
        time.sleep(gap)
        print(f"--- after idle {gap}s", flush=True)
        if not curl(tun.url.rstrip("/"), token): bad += 1
    tun.close(); srv.should_exit = True
    print(f"RESULT keepalive={KA} failures={bad}", flush=True)
    return 1 if bad else 0
if __name__ == "__main__":
    sys.exit(main())
