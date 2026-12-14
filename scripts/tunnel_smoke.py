#!/usr/bin/env python3
"""Live tunnel smoke test for CI: runs agyhost backend briefly behind real tunnels and verifies
that unauthenticated /api/v1/health returns 401 and authenticated /api/v1/health returns 200."""

import json
import os
import socket
import ssl
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path

import uvicorn

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "backend"))

from agyhost import auth, tunnel, tunnel_bin, tunnel_diag as D  # noqa: E402
from agyhost.runner import AgentSessionManager  # noqa: E402
from agyhost.server import create_app  # noqa: E402


def free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return int(s.getsockname()[1])


def verify_authenticated_health(url: str, token: str, session_id: str, attempts: int = 12) -> None:
    """New tunnel hostnames can take a while to resolve; retry transport errors before failing."""
    last: Exception | None = None
    for i in range(attempts):
        try:
            _verify_once(url, token, session_id)
            return
        except urllib.error.URLError as exc:
            if isinstance(exc, urllib.error.HTTPError):
                raise
            last = exc
            print(f"retry {i + 1}/{attempts}: {exc.reason}", flush=True)
            time.sleep(5)
    raise AssertionError(f"tunnel hostname never became reachable: {last}")


def _verify_once(url: str, token: str, session_id: str) -> None:
    health_url = url.rstrip("/") + "/api/v1/health"
    # 1. Unauthenticated must fail with our 401 JSON
    req_unauth = urllib.request.Request(health_url, headers={"User-Agent": "MotionSalt-Agent-Smoke/1"})
    try:
        with urllib.request.urlopen(req_unauth, timeout=15, context=ssl.create_default_context()) as r:
            raise AssertionError(f"Expected 401 without token, got {r.status}")
    except urllib.error.HTTPError as exc:
        body = exc.read(4096).decode("utf-8", "replace")
        assert tunnel.is_our_401(exc.code, body), f"Expected our 401, got {exc.code}: {body}"

    # 2. Authenticated must return 200 with ok=True and matching session_id
    req_auth = urllib.request.Request(
        health_url,
        headers={
            "User-Agent": "MotionSalt-Agent-Smoke/1",
            "Authorization": f"Bearer {token}",
        },
    )
    with urllib.request.urlopen(req_auth, timeout=15, context=ssl.create_default_context()) as r:
        assert r.status == 200, f"Expected 200 with token, got {r.status}"
        data = json.loads(r.read(4096).decode("utf-8", "replace"))
        assert data.get("ok") is True, f"Unexpected health JSON: {data}"
        assert data.get("session_id") == session_id, f"Session mismatch: {data}"
    print(f"PASS authenticated health check via {url} (session_id={session_id})", flush=True)


def main() -> int:
    with tempfile.TemporaryDirectory(prefix="msa-smoke-") as d:
        tmp = Path(d)
        fake_agy = tmp / "agy"
        fake_agy.write_text("#!/bin/sh\necho 'agy 1.5.30-smoke'\n", encoding="utf-8")
        fake_agy.chmod(0o755)

        fake_cf_429 = tmp / "fake-cf-429.sh"
        fake_cf_429.write_text(
            "#!/bin/sh\n"
            "echo 'ERR quick tunnel provisioning failed with status 429: [10000] Tunnelstore request failed'\n"
            "exit 1\n",
            encoding="utf-8",
        )
        fake_cf_429.chmod(0o755)

        token = auth.new_token()
        session_id = "ci_smoke"
        redact = D.Redactor([token])
        reg = tunnel.Registry(tmp / "reg")

        mgr = AgentSessionManager(
            agy_bin=str(fake_agy),
            home_dir=tmp / "home",
            workspaces_root=tmp / "ws",
        )
        app = create_app(mgr, session_token=token, session_id=session_id)
        port = free_port()
        cfg = uvicorn.Config(app, host="127.0.0.1", port=port, log_level="warning")
        srv = uvicorn.Server(cfg)
        th = threading.Thread(target=srv.run, daemon=True)
        th.start()
        for _ in range(50):
            if srv.started:
                break
            time.sleep(0.1)
        assert srv.started, "Local server failed to start"

        try:
            # Test 1: Simulated 429 on cloudflared -> must fall back to real SSH provider and answer authenticated /health
            print("=== Smoke 1: Simulated 429 fallback to real SSH provider ===", flush=True)
            chain_429 = tunnel.default_chain(str(fake_cf_429))
            tun1 = tunnel.open_tunnel(
                port,
                binary=str(fake_cf_429),
                strategies=chain_429,
                timeouts=tunnel.Timeouts(url=25, reach=45, total=120, backoff_base=1.0, backoff_cap=4.0, rounds=1),
                redact=redact,
                registry=reg,
                log=print,
            )
            try:
                print(f"Fallback opened: provider={tun1.provider} label={tun1.label} url={tun1.url}", flush=True)
                assert tun1.provider in ("pinggy", "localhost.run"), f"Unexpected fallback provider: {tun1.provider}"
                assert tun1.attempts and tun1.attempts[0].kind == D.RATE_LIMITED
                verify_authenticated_health(tun1.url, token, session_id)
            finally:
                tun1.close()
            assert reg._read() == [], f"Leftover PIDs after Smoke 1: {reg._read()}"

            # Test 2: Full real default_chain (real cloudflared + real SSH fallbacks)
            print("=== Smoke 2: Real default_chain ===", flush=True)
            cf_bin, cf_err = None, None
            try:
                cf_bin, ver = tunnel_bin.ensure_cloudflared(cache_dir=str(tmp / "cf"))
                print(f"cloudflared ready: {ver}", flush=True)
            except Exception as exc:
                cf_err = str(exc)
                print(f"cloudflared unavailable ({cf_err}); continuing with fallbacks", flush=True)

            tun2 = tunnel.open_tunnel(
                port,
                binary=cf_bin,
                binary_error=cf_err,
                timeouts=tunnel.Timeouts(url=25, reach=45, total=140, backoff_base=1.0, backoff_cap=4.0, rounds=1),
                redact=redact,
                registry=reg,
                log=print,
            )
            try:
                print(f"Default chain opened: provider={tun2.provider} label={tun2.label} url={tun2.url}", flush=True)
                verify_authenticated_health(tun2.url, token, session_id)
            finally:
                tun2.close()
            assert reg._read() == [], f"Leftover PIDs after Smoke 2: {reg._read()}"
        finally:
            srv.should_exit = True
            th.join(timeout=5)
    print("ALL TUNNEL SMOKE CHECKS PASSED", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
