"""Tests for B2: API-key providers list, key tester, team.keys sync, and server redaction."""
from __future__ import annotations

import json
import sys
import threading
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

from fastapi.testclient import TestClient

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from agyhost import diaglog, providers, teamkeys
from agyhost.runner import AgentSessionManager
from agyhost.server import create_app


class FakeStore:
    def __init__(self, private=True):
        self.private = private
        self.releases = {}
        self.assets = {}

    def require_private(self):
        if not self.private:
            raise ValueError("Refusing non-private repo")

    def get_release(self, tag):
        return self.releases.get(tag)

    def ensure_release(self, tag, body=""):
        if tag not in self.releases:
            self.releases[tag] = {"id": len(self.releases) + 1, "tag_name": tag, "upload_url": f"https://u/{tag}{{?name}}"}
        return self.releases[tag]

    def get(self, rel, name):
        return self.assets.get((rel["tag_name"], name))

    def put(self, rel, name, src, size=None):
        data = src if isinstance(src, (bytes, bytearray)) else Path(src).read_bytes()
        self.assets[(rel["tag_name"], name)] = bytes(data)


def test_allowed_providers_exclude_keyless_and_subscription_logins():
    ids = set(providers.ALLOWED_IDS)
    assert {"google", "groq", "openrouter", "cerebras", "mistral", "nvidia"} <= ids
    for banned in ("kilo", "ovh", "aihorde", "hfspaces", "tanod", "claude-code", "codex", "antigravity"):
        assert banned not in ids


def test_test_provider_key_http_and_no_secret_in_message():
    seen = {}

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, fmt, *args):
            return

        def do_GET(self):
            seen["x-goog-api-key"] = self.headers.get("x-goog-api-key")
            seen["auth"] = self.headers.get("Authorization")
            if seen.get("x-goog-api-key") == "AIzaValidSecretKey123":
                self.send_response(200)
                self.end_headers()
                self.wfile.write(b"{}")
            elif seen.get("auth") == "Bearer gsk_rate_limited_999":
                self.send_response(429)
                self.end_headers()
            else:
                self.send_response(401)
                self.end_headers()

    srv = HTTPServer(("127.0.0.1", 0), Handler)
    th = threading.Thread(target=srv.serve_forever, daemon=True)
    th.start()
    url = f"http://127.0.0.1:{srv.server_address[1]}/v1/models"
    try:
        ok, msg = providers.test_provider_key("google", "AIzaValidSecretKey123", override_url=url)
        assert ok and "accepted" in msg and "AIzaValidSecretKey123" not in msg

        ok2, msg2 = providers.test_provider_key("groq", "gsk_rate_limited_999", override_url=url)
        assert ok2 and "rate-limited" in msg2 and "gsk_rate_limited_999" not in msg2

        ok3, msg3 = providers.test_provider_key("groq", "gsk_bad_secret_111", override_url=url)
        assert not ok3 and "rejected" in msg3 and "gsk_bad_secret_111" not in msg3

        ok4, msg4 = providers.test_provider_key("cloudflare", "badformat", override_url=url)
        assert not ok4 and "account_id:api_token" in msg4
    finally:
        srv.shutdown()
        srv.server_close()


def test_team_keys_merge_lww_and_sync():
    rs = FakeStore()
    local_a = {
        "google": {"key": "AIzaOld", "updated_at": 100, "deleted": False},
        "groq": {"key": "gsk_local", "updated_at": 300, "deleted": False},
    }
    merged_a = teamkeys.sync_team_keys(rs, local_a)
    assert teamkeys.active_keys(merged_a) == {"google": "AIzaOld", "groq": "gsk_local"}

    # Device B updates google and deletes groq at later timestamp
    local_b = {
        "google": {"key": "AIzaNewer", "updated_at": 200, "deleted": False},
        "groq": {"key": "", "updated_at": 400, "deleted": True},
        "openrouter": {"key": "sk-or-b", "updated_at": 150, "deleted": False},
    }
    merged_b = teamkeys.sync_team_keys(rs, local_b)
    assert teamkeys.active_keys(merged_b) == {"google": "AIzaNewer", "openrouter": "sk-or-b"}

    # Sync back to A picks up B's updates without resurrecting deleted groq
    merged_a2 = teamkeys.sync_team_keys(rs, merged_a)
    assert merged_a2 == merged_b


def test_server_term_keys_route_redacts_secrets_and_filters_unknown(tmp_path):
    mgr = AgentSessionManager(agy_bin="/bin/true", home_dir=tmp_path / "h", workspaces_root=tmp_path / "ws")
    seen_callbacks = []

    async def on_update(clean):
        seen_callbacks.append(dict(clean))

    mgr.on_provider_keys_updated = on_update
    log = diaglog.LogBuffer(["tok"])
    app = create_app(mgr, "tok", "sid", log=log)
    secret_g = "AIzaVerySecretGoogleKeyXYZ"
    secret_q = "gsk_VerySecretGroqKeyXYZ"
    with TestClient(app) as client:
        r = client.post(
            "/api/v1/term/keys",
            headers={"Authorization": "Bearer tok"},
            json={"keys": {"google": secret_g, "groq": secret_q, "kilo": "should-be-filtered", "antigravity": "nope"}},
        )
        assert r.status_code == 200
        assert r.json() == {"ok": True, "count": 2}
        assert seen_callbacks == [{"google": secret_g, "groq": secret_q}]
        # Verify LogBuffer redacts the registered provider secrets if anything ever logs them
        log.note(f"test key {secret_g} and {secret_q}")
        dumped = log.text()
        assert secret_g not in dumped and secret_q not in dumped
