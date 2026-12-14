"""Regression tests for Round Fixes Part A (backend: A4, A7, A8)."""
from __future__ import annotations

import http.server
import json
import sys
import threading
import urllib.request
from pathlib import Path
from types import SimpleNamespace

import pytest
from fastapi.testclient import TestClient

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from agyhost import agentcfg, freellm, opencode, terminal
from agyhost.server import create_app


# ---- A4: tmux mouse mode + history capture ----
def test_a4_tmux_conf_enables_mouse_mode():
    conf = terminal.tmux_conf_text()
    assert "set -g mouse on" in conf
    assert "set -g history-limit 50000" in conf


def test_a4_tmux_capture_history_and_route(tmp_path):
    import asyncio
    if not terminal.find_tmux():
        pytest.skip("tmux not installed")
    sock = f"msa-hist-{tmp_path.name[:8]}"
    tm = terminal.TerminalManager(
        lambda: ["sh", "-c", "for i in $(seq 1 80); do echo LINE_$i; done; sleep 5"],
        lambda: {"HOME": str(tmp_path)},
        str(tmp_path),
        state_dir=str(tmp_path / "term"),
        use_tmux=True,
        tmux_socket=sock,
    )
    async def _run():
        try:
            await tm.ensure(cols=80, rows=20)
            await asyncio.sleep(0.6)
            lines = tm.capture_history(lines=500)
            joined = "\n".join(lines)
            assert "LINE_1" in joined
            assert "LINE_80" in joined
            return True
        finally:
            pass
    asyncio.run(_run())
    try:
        mgr = SimpleNamespace(
            home_dir=tmp_path,
            selected_agent="agy",
            theme="dark",
            freellm=None,
            term_state=None,
            provider_keys={},
        )
        app = create_app(mgr, "tok-a4", "sid-a4", terminal=tm)
        with TestClient(app) as client:
            resp = client.get("/api/v1/term/history?lines=500", headers={"Authorization": "Bearer tok-a4"})
            assert resp.status_code == 200
            data = resp.json()
            assert data["tmux"] is True
            assert any("LINE_80" in ln for ln in data["lines"])
    finally:
        asyncio.run(tm.stop())


# ---- A7: X-Routed-Via proxy + model reporting ----
def test_a7_routed_via_proxy_captures_header_and_ignores_cache():
    seen = []
    state = {"header": "groq/llama-3.3-70b-versatile"}

    class _Upstream(http.server.BaseHTTPRequestHandler):
        def log_message(self, fmt, *args):
            return

        def do_POST(self):
            length = int(self.headers.get("Content-Length") or "0")
            body = self.rfile.read(length)
            if self.path.endswith("/stream"):
                self.send_response(200)
                self.send_header("Content-Type", "text/event-stream")
                self.send_header("X-Routed-Via", state["header"])
                self.end_headers()
                self.wfile.write(b'data: {"ok":true}\n\n')
                self.wfile.flush()
                return
            out = json.dumps({"echo": body.decode("utf-8", "replace")}).encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(out)))
            self.send_header("X-Routed-Via", state["header"])
            self.end_headers()
            self.wfile.write(out)

    srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), _Upstream)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    proxy = freellm.RoutedViaProxy("127.0.0.1", srv.server_address[1], on_routed_via=seen.append)
    pport = proxy.start()
    try:
        # 1. Normal JSON completion
        req = urllib.request.Request(
            f"http://127.0.0.1:{pport}/v1/chat/completions",
            data=b'{"prompt":"hi"}',
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        with urllib.request.urlopen(req, timeout=5) as r:
            assert r.headers.get("X-Routed-Via") == "groq/llama-3.3-70b-versatile"
            assert json.loads(r.read())["echo"] == '{"prompt":"hi"}'
        assert proxy.last_routed_via == "groq/llama-3.3-70b-versatile"

        # 2. Cache/idempotency headers must not clobber the actual provider/model
        state["header"] = "cache"
        req2 = urllib.request.Request(
            f"http://127.0.0.1:{pport}/v1/chat/completions",
            data=b'{"prompt":"hi"}',
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        with urllib.request.urlopen(req2, timeout=5) as r:
            _ = r.read()
        assert proxy.last_routed_via == "groq/llama-3.3-70b-versatile"

        # 3. SSE streaming failover to another model updates live
        state["header"] = "openrouter/google/gemini-2.0-flash"
        req3 = urllib.request.Request(
            f"http://127.0.0.1:{pport}/v1/chat/completions/stream",
            data=b'{"stream":true}',
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        with urllib.request.urlopen(req3, timeout=5) as r:
            chunk = r.read()
            assert b'data: {"ok":true}' in chunk
        assert proxy.last_routed_via == "openrouter/google/gemini-2.0-flash"
        assert seen == ["groq/llama-3.3-70b-versatile", "openrouter/google/gemini-2.0-flash"]
    finally:
        proxy.stop()
        srv.shutdown()
        srv.server_close()


def test_a7_status_and_ws_report_routed_via_and_agy_model(tmp_path):
    agy_cfg = tmp_path / ".gemini" / "antigravity-cli" / "settings.json"
    agy_cfg.parent.mkdir(parents=True, exist_ok=True)
    agy_cfg.write_text(json.dumps({"model": "gemini-2.5-pro", "toolPermission": "always-proceed"}))

    class _FakeFlm:
        def status(self):
            return {
                "running": True,
                "providers": ["groq"],
                "last_routed_via": "groq/llama-3.3-70b-versatile",
                "last_routed_at": 12345.0,
            }

    tm = terminal.TerminalManager(
        lambda: ["sh", "-c", "echo ready; sleep 5"],
        lambda: {"HOME": str(tmp_path)},
        str(tmp_path),
        state_dir=str(tmp_path / "term"),
        use_tmux=False,
    )
    mgr = SimpleNamespace(
        home_dir=tmp_path,
        selected_agent="opencode",
        theme="light",
        freellm=_FakeFlm(),
        term_state=None,
        provider_keys={},
    )
    app = create_app(mgr, "tok-a7", "sid-a7", terminal=tm)
    client = TestClient(app)
    hdr = {"Authorization": "Bearer tok-a7"}

    st = client.get("/api/v1/term/status", headers=hdr).json()
    assert st["routed_via"] == "groq/llama-3.3-70b-versatile"
    assert st["agy_model"] == "gemini-2.5-pro"
    assert st["theme"] == "light"

    flm_st = client.get("/api/v1/freellm/status", headers=hdr).json()
    assert flm_st["last_routed_via"] == "groq/llama-3.3-70b-versatile"

    with client.websocket_connect("/api/v1/term/ws?token=tok-a7") as ws:
        hello = ws.receive_json()
        assert hello["t"] == "hello"
        seen_model = None
        for _ in range(5):
            msg = ws.receive()
            if msg.get("text"):
                obj = json.loads(msg["text"])
                if obj.get("t") == "model":
                    seen_model = obj
                    break
        assert seen_model is not None
        assert seen_model["routed_via"] == "groq/llama-3.3-70b-versatile"
        assert seen_model["agy_model"] == "gemini-2.5-pro"


# ---- A8: Light/Dark theme sync for OpenCode & COLORFGBG ----
def test_a8_apply_opencode_theme_and_live_config_update(tmp_path):
    # Pre-create opencode.json with custom keys
    cfg_dir = tmp_path / ".config" / "opencode"
    cfg_dir.mkdir(parents=True, exist_ok=True)
    (cfg_dir / "opencode.json").write_text(json.dumps({"permission": "allow", "model": "freellm/auto"}))

    assert agentcfg.colorfgbg_for_theme("light") == "0;15"
    assert agentcfg.colorfgbg_for_theme("dark") == "15;0"

    res_light = agentcfg.apply_opencode_theme(tmp_path, "light")
    assert res_light["theme"] == "opencode"
    assert res_light["theme_mode"] == "light"
    tui = json.loads((cfg_dir / "tui.json").read_text())
    kv = json.loads((tmp_path / ".local" / "state" / "opencode" / "kv.json").read_text())
    oc = json.loads((cfg_dir / "opencode.json").read_text())
    assert tui["theme_mode"] == "light"
    assert tui["theme"] == "opencode"
    assert kv["theme_mode"] == "light"
    assert oc["theme"] == "opencode"
    assert oc["permission"] == "allow"

    # Live switch via /api/v1/term/config
    tm = terminal.TerminalManager(
        lambda: ["cat"], lambda: {"HOME": str(tmp_path)}, str(tmp_path),
        state_dir=str(tmp_path / "term"), use_tmux=False,
    )
    mgr = SimpleNamespace(
        home_dir=tmp_path,
        selected_agent="opencode",
        theme="light",
        freellm=None,
        term_state=None,
        provider_keys={},
    )
    app = create_app(mgr, "tok-a8", "sid-a8", terminal=tm)
    client = TestClient(app)
    r = client.post("/api/v1/term/config", json={"theme": "dark"}, headers={"Authorization": "Bearer tok-a8"})
    assert r.status_code == 200
    assert r.json()["theme"] == "dark"
    assert json.loads((cfg_dir / "tui.json").read_text())["theme_mode"] == "dark"
    assert json.loads((tmp_path / ".local" / "state" / "opencode" / "kv.json").read_text())["theme_mode"] == "dark"

    # prepare_launch sets COLORFGBG and keeps secrets scrubbed
    fake_bin = tmp_path / "opencode"
    fake_bin.write_text("#!/bin/sh\necho 2.5.1\n")
    fake_bin.chmod(0o755)
    mgr.theme = "light"
    mgr.env = lambda: {"HOME": str(tmp_path), "GITHUB_PAT": "secret"}
    argv, env = opencode.prepare_launch(mgr, opencode_bin=str(fake_bin))
    assert env["COLORFGBG"] == "0;15"
    assert "GITHUB_PAT" not in env
    assert json.loads((cfg_dir / "tui.json").read_text())["theme_mode"] == "light"
