"""Tests for B3: FreeLLMAPI bound strictly to 127.0.0.1, API-key-only, and failover."""
from __future__ import annotations

import json
import os
import sqlite3
import sys
import threading
import time
import urllib.request
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from agyhost import freellm


def test_loopback_required_and_non_api_key_providers_filtered():
    with pytest.raises(ValueError):
        freellm.FreeLLMService(host="0.0.0.0")
    with pytest.raises(ValueError):
        freellm.FreeLLMService(host="192.168.1.10")

    filtered = freellm.filter_allowed_keys({
        "google": "AIzaKey1",
        "groq": "gsk_Key2",
        "kilo": "no-key",
        "ovh": "no-key",
        "aihorde": "0000000000",
        "hfspaces": "abc",
        "tanod": "abc",
        "claude-code": "oauth-tok",
        "codex": "oauth-tok",
        "antigravity": "oauth-tok",
        "empty": "   ",
    })
    assert filtered == {"google": "AIzaKey1", "groq": "gsk_Key2"}


def test_freellm_real_failover_and_api_key_only_isolation(tmp_path):
    """Real FreeLLMAPI v0.16.72 on 127.0.0.1 fails over from failing fake provider A to working B."""
    calls: list[int] = []

    class FakeUpstreamHandler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            return

        def do_GET(self):
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(json.dumps({"data": [{"id": "fake-model"}]}).encode())

        def do_POST(self):
            length = int(self.headers.get("Content-Length", "0"))
            _ = self.rfile.read(length)
            calls.append(self.server.server_port)
            if getattr(self.server, "should_fail", False):
                self.send_response(429)
                self.send_header("Content-Type", "application/json")
                self.end_headers()
                self.wfile.write(json.dumps({"error": {"message": "rate limit", "type": "rate_limit_error"}}).encode())
                return
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(json.dumps({
                "id": "chatcmpl-failover",
                "object": "chat.completion",
                "created": int(time.time()),
                "model": "good-model",
                "choices": [{
                    "index": 0,
                    "message": {"role": "assistant", "content": "FAILOVER_OK"},
                    "finish_reason": "stop",
                }],
                "usage": {"prompt_tokens": 5, "completion_tokens": 2, "total_tokens": 7},
            }).encode())

    srv_a = HTTPServer(("127.0.0.1", 0), FakeUpstreamHandler)
    srv_a.should_fail = True
    srv_b = HTTPServer(("127.0.0.1", 0), FakeUpstreamHandler)
    srv_b.should_fail = False
    for s in (srv_a, srv_b):
        threading.Thread(target=s.serve_forever, daemon=True).start()

    secrets_seen: list[str] = []
    pre_clone = Path("/tmp/freellmapi")
    source_dir = pre_clone if (pre_clone / "server" / "dist" / "index.js").exists() else None
    svc = freellm.FreeLLMService(
        state_dir=tmp_path / "flm-state",
        install_dir=tmp_path / "flm-install" if source_dir is None else pre_clone,
        source_dir=source_dir,
        add_secret=secrets_seen.append,
    )
    try:
        ukey = svc.start(
            {"google": "AIzaUnitFakeKey12345"},
            custom_providers=[
                {
                    "baseUrl": f"http://127.0.0.1:{srv_a.server_address[1]}/v1",
                    "apiKey": "sk-fake-a",
                    "label": "fake-a",
                    "models": [{"model": "fail-model", "intelligenceRank": 1, "speedRank": 1, "fallbackEnabled": True}],
                },
                {
                    "baseUrl": f"http://127.0.0.1:{srv_b.server_address[1]}/v1",
                    "apiKey": "sk-fake-b",
                    "label": "fake-b",
                    "models": [{"model": "good-model", "intelligenceRank": 2, "speedRank": 2, "fallbackEnabled": True}],
                },
            ],
            fallback=[
                {
                    "platform": "custom",
                    "modelId": "fail-model",
                    "endpoint": f"http://127.0.0.1:{srv_a.server_address[1]}/v1",
                    "priority": 1,
                    "enabled": True,
                },
                {
                    "platform": "custom",
                    "modelId": "good-model",
                    "endpoint": f"http://127.0.0.1:{srv_b.server_address[1]}/v1",
                    "priority": 2,
                    "enabled": True,
                },
            ],
            routing={"strategy": "priority"},
        )
        assert ukey and ukey in secrets_seen
        assert "AIzaUnitFakeKey12345" in secrets_seen

        # Verify status exposes no raw key values
        st = svc.status()
        assert st["running"] is True
        assert st["host"] == "127.0.0.1"
        assert "AIzaUnitFakeKey12345" not in json.dumps(st)
        assert ukey not in json.dumps(st)

        # Verify keyless defaults disabled & zero keyless/login rows exist in SQLite
        conn = sqlite3.connect(str(svc.db_path))
        row = conn.execute("SELECT value FROM settings WHERE key='keyless_defaults'").fetchone()
        platforms = {r[0] for r in conn.execute("SELECT platform FROM api_keys").fetchall()}
        conn.close()
        assert row and row[0] == "skip"
        assert "kilo" not in platforms and "ovh" not in platforms and "aihorde" not in platforms

        # Verify failover from failing fake server A -> working fake server B
        req = urllib.request.Request(
            f"{svc.openai_base_url}/chat/completions",
            data=json.dumps({"model": "auto", "messages": [{"role": "user", "content": "hi"}]}).encode(),
            headers={"Authorization": f"Bearer {ukey}", "Content-Type": "application/json"},
        )
        with urllib.request.urlopen(req, timeout=15) as resp:
            payload = json.loads(resp.read())
        assert payload["choices"][0]["message"]["content"] == "FAILOVER_OK"
        assert calls == [srv_a.server_address[1], srv_b.server_address[1]]
    finally:
        svc.stop()
        srv_a.shutdown()
        srv_b.shutdown()
