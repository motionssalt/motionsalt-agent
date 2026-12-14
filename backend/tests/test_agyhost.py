import asyncio
import json
import os
import stat
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from agyhost import auth, connection, events, snap
from agyhost.github_store import GitHubError, PublicRepoRefused, ReleaseStore
from agyhost.runner import AgentSessionManager, parse_models_output
from agyhost.server import create_app
from agyhost.store import DataStore
from agyhost.tunnel import is_our_401


class FakeResponse:
    def __init__(self, status_code=200, json_data=None, content=b"", text=""):
        self.status_code = status_code
        self._json = json_data
        self.content = content
        self.text = text or (json.dumps(json_data) if json_data is not None else "")

    def json(self):
        return self._json


class FakeGitHubStore(ReleaseStore):
    """In-memory ReleaseStore faithfully modelling GitHub Releases + assets + private-repo checks."""

    def __init__(self, token="t", repo="motionssalt/motionsalt-agent-data", private=True):
        self.token = token
        self.repo = repo
        self.is_private = private
        self.releases = {}  # tag -> {id, tag_name, upload_url}
        self.assets = {}    # asset_id -> {id, release_id, name, state, data}
        self._next_id = 100

    def require_private(self):
        if not self.is_private:
            raise PublicRepoRefused(f"{self.repo} is public.")
        return True

    def get_release(self, tag):
        return self.releases.get(tag)

    def ensure_release(self, tag, body=""):
        if tag not in self.releases:
            self._next_id += 1
            rid = self._next_id
            self.releases[tag] = {
                "id": rid,
                "tag_name": tag,
                "upload_url": f"https://uploads.github.test/releases/{rid}/assets{{?name}}",
            }
        return self.releases[tag]

    def list_releases(self, prefix=""):
        return [r for t, r in list(self.releases.items()) if t.startswith(prefix)]

    def delete_release(self, rel):
        rid = rel["id"]
        self.releases.pop(rel["tag_name"], None)
        for aid in [k for k, v in self.assets.items() if v["release_id"] == rid]:
            del self.assets[aid]

    def list_assets(self, rel):
        rid = rel["id"]
        return [dict(v) for v in self.assets.values() if v["release_id"] == rid]

    def upload(self, rel, name, data):
        raw = data if isinstance(data, (bytes, bytearray)) else data.read()
        self._next_id += 1
        aid = self._next_id
        rec = {"id": aid, "release_id": rel["id"], "name": name, "state": "uploaded", "data": bytes(raw)}
        self.assets[aid] = rec
        return dict(rec)

    def rename_asset(self, asset, new_name):
        self.assets[asset["id"]]["name"] = new_name
        return dict(self.assets[asset["id"]])

    def delete_asset(self, asset):
        self.assets.pop(asset["id"], None)

    def download(self, asset):
        return self.assets[asset["id"]]["data"]


def _make_fake_agy(bin_path: Path):
    script = r"""#!/usr/bin/env python3
import json, os, sys, uuid
from pathlib import Path

home = Path(os.environ.get("HOME", str(Path.home())))
auth_file = home / ".gemini" / "antigravity-cli" / "antigravity-oauth-token"
args = sys.argv[1:]

if args == ["--version"]:
    print("1.5.30-mock")
    sys.exit(0)

if args == ["models"]:
    if not auth_file.exists():
        print("Please sign in to view available models")
        sys.exit(1)
    print("gemini-4-neon-high  Gemini 4 High")
    print("gemini-3.5-flash    Gemini 3.5 Flash")
    sys.exit(0)

if args[:2] == ["login", "--status"]:
    if auth_file.exists():
        print("Signed in")
        sys.exit(0)
    print("Not signed in")
    sys.exit(1)

if args[:2] == ["login", "--no-browser"]:
    print("Open this URL in a browser to sign in with Google:", flush=True)
    print("  https://accounts.google.com/o/oauth2/auth?state=teststate", flush=True)
    print("Paste the authorization code (or full callback URL) and press Enter:", flush=True)
    code = sys.stdin.readline().strip()
    if "bad" in code:
        print('Error: token exchange failed: oauth2: "invalid_grant"', flush=True)
        sys.exit(1)
    auth_file.parent.mkdir(parents=True, exist_ok=True)
    auth_file.write_text(json.dumps({"access_token": "tok-" + code}))
    sys.exit(0)

if args == ["logout"]:
    if auth_file.exists():
        auth_file.unlink()
    sys.exit(0)

if args == ["acp"]:
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        msg = json.loads(line)
        mid = msg.get("id")
        method = msg.get("method")
        params = msg.get("params") or {}
        if method == "initialize":
            resp = {
                "jsonrpc": "2.0",
                "id": mid,
                "result": {
                    "protocolVersion": 1,
                    "agentInfo": {"name": "Mock ACP", "version": "1.5.30"},
                    "agentCapabilities": {"loadSession": True},
                },
            }
            print(json.dumps(resp), flush=True)
        elif method == "session/new":
            sid = "sess-" + uuid.uuid4().hex[:8]
            conv_dir = home / ".gemini" / "antigravity-cli" / "implicit"
            conv_dir.mkdir(parents=True, exist_ok=True)
            (conv_dir / f"{sid}.pb").write_bytes(b"pbdata")
            resp = {
                "jsonrpc": "2.0",
                "id": mid,
                "result": {
                    "sessionId": sid,
                    "models": {
                        "currentModelId": "gemini-4-neon-high",
                        "availableModels": [
                            {"modelId": "gemini-4-neon-high", "name": "Gemini 4 High"},
                            {"modelId": "gemini-3.5-flash", "name": "Gemini 3.5 Flash"},
                        ],
                    },
                },
            }
            print(json.dumps(resp), flush=True)
        elif method == "session/load":
            sid = params["sessionId"]
            resp = {"jsonrpc": "2.0", "id": mid, "result": {"sessionId": sid}}
            print(json.dumps(resp), flush=True)
        elif method == "session/set_model":
            print(json.dumps({"jsonrpc": "2.0", "id": mid, "result": {}}), flush=True)
        elif method == "session/prompt":
            sid = params["sessionId"]
            # Create a project file in cwd
            Path("hello.txt").write_text("created by agent\n")
            # Stream thought, tool call, permission request, tool update, diff edit, and text
            print(json.dumps({
                "jsonrpc": "2.0", "method": "session/update",
                "params": {"update": {"sessionUpdate": "agent_thought_chunk", "content": {"type": "text", "text": "Thinking..."}}}
            }), flush=True)
            print(json.dumps({
                "jsonrpc": "2.0", "method": "session/update",
                "params": {"update": {"sessionUpdate": "tool_call", "toolCallId": "t1", "kind": "execute", "title": "echo hi", "status": "pending", "rawInput": {"command": "echo hi"}}}
            }), flush=True)
            # Ask permission
            print(json.dumps({
                "jsonrpc": "2.0", "id": 9001, "method": "session/request_permission",
                "params": {"toolCall": {"toolCallId": "t1", "title": "Run echo hi"}, "options": [{"optionId": "allow", "name": "Allow once", "kind": "allow_once"}]}
            }), flush=True)
            # Wait for permission reply
            perm_reply = json.loads(sys.stdin.readline())
            outcome = perm_reply["result"]["outcome"]["outcome"]
            print(json.dumps({
                "jsonrpc": "2.0", "method": "session/update",
                "params": {"update": {"sessionUpdate": "tool_call_update", "toolCallId": "t1", "status": "completed", "rawOutput": {"output": f"hi ({outcome})", "exit_code": 0}}}
            }), flush=True)
            print(json.dumps({
                "jsonrpc": "2.0", "method": "session/update",
                "params": {"update": {"sessionUpdate": "tool_call", "toolCallId": "t2", "kind": "edit", "title": "Create hello.txt", "status": "completed", "content": [{"type": "diff", "path": "hello.txt", "oldText": "", "newText": "created by agent\n"}]}}
            }), flush=True)
            print(json.dumps({
                "jsonrpc": "2.0", "method": "session/update",
                "params": {"update": {"sessionUpdate": "agent_message_chunk", "content": {"type": "text", "text": "Done!"}}}
            }), flush=True)
            print(json.dumps({"jsonrpc": "2.0", "id": mid, "result": {"stopReason": "end_turn"}}), flush=True)
        elif method == "session/cancel":
            pass
"""
    bin_path.write_text(script)
    bin_path.chmod(bin_path.stat().st_mode | stat.S_IEXEC)


class AgyHostTest(unittest.TestCase):
    def test_connection_code_and_auth(self):
        tok = auth.new_token()
        code = connection.encode_code("https://abc.trycloudflare.com", tok, "s1")
        parsed = connection.decode_code("Link: " + code)
        self.assertEqual(parsed["url"], "https://abc.trycloudflare.com")
        self.assertEqual(parsed["token"], tok)
        self.assertEqual(parsed["id"], "s1")
        self.assertTrue(auth.token_ok(tok, tok))
        self.assertFalse(auth.token_ok("wrong", tok))

    def test_store_round_trip_account_separation_and_safe_replace(self):
        rs = FakeGitHubStore(private=True)
        ds1 = DataStore(rs, "Victor Main", shard_limit=3)
        ds2 = DataStore(rs, "Team Two", shard_limit=3)

        # Safe replace leaves valid copy if .prev or .new exists
        rel = ds1.rs.ensure_release(ds1.tag("chats", 1))
        ds1.rs.put(rel, "c1.chat.json", b'{"v":1}')
        ds1.rs.put(rel, "c1.chat.json", b'{"v":2}')
        self.assertEqual(ds1.rs.get(rel, "c1.chat.json"), b'{"v":2}')
        self.assertEqual(ds1.rs.names(rel), {"c1.chat.json"})

        # Rollover check
        idx = ds1.load_index()
        for i in range(4):
            ds1.put_part(idx, f"chat{i}", "chat.json", b"{}")
        ds1.save_index(idx)
        self.assertGreaterEqual(idx["shard"], 2)

        # Account separation and purge
        idx2 = ds2.load_index()
        ds2.put_part(idx2, "other", "chat.json", b'{"keep":true}')
        ds2.save_index(idx2)

        ds1.purge_account()
        self.assertEqual(ds1.list_chats(), [])
        self.assertEqual(len(ds2.list_chats()), 1)

    def test_safe_extract_rejects_traversal(self):
        import tarfile
        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            bad_tgz = d / "bad.tgz"
            src = d / "src.txt"
            src.write_text("hi")
            with tarfile.open(bad_tgz, "w:gz") as tf:
                tf.add(src, arcname="../evil.txt")
            with self.assertRaises(ValueError):
                snap.safe_extract(str(bad_tgz), d / "out")

    def test_parse_models(self):
        m = parse_models_output("gemini-4-neon-high  Gemini 4 High\ngemini-3.5-flash  Flash")
        self.assertEqual([x["id"] for x in m], ["gemini-4-neon-high", "gemini-3.5-flash"])

    def test_end_to_end_login_save_restore_chat_and_runtime_restart(self):
        from fastapi.testclient import TestClient

        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            fake_agy = d / "agy"
            _make_fake_agy(fake_agy)

            shared_store = FakeGitHubStore(private=True)
            home1 = d / "home1"
            home1.mkdir()
            ws1 = d / "ws1"

            mgr1 = AgentSessionManager(
                agy_bin=str(fake_agy),
                home_dir=home1,
                workspaces_root=ws1,
                store_factory=lambda tok, repo: shared_store,
            )
            tok = "test-session-token-123"
            with TestClient(create_app(mgr1, tok, "s1")) as client1:

                # 1. Unauthorized health must match tunnel.is_our_401
                r401 = client1.get("/api/v1/health")
                self.assertEqual(r401.status_code, 401)
                self.assertTrue(is_our_401(r401.status_code, r401.text))

                hdr = {"Authorization": f"Bearer {tok}"}
                self.assertEqual(client1.get("/api/v1/health", headers=hdr).status_code, 200)

                # 2. Refuse public repo
                r_pub = client1.post("/api/v1/session/init", headers=hdr, json={
                    "github_pat": "pat", "account_id": "acct1", "data_repo": "motionssalt/motionsalt-agent"
                })
                self.assertEqual(r_pub.status_code, 400)

                # 3. Init on clean runtime -> not signed in yet
                r_init = client1.post("/api/v1/session/init", headers=hdr, json={
                    "github_pat": "pat", "account_id": "acct1", "data_repo": "motionssalt/motionsalt-agent-data"
                })
                self.assertEqual(r_init.status_code, 200)
                self.assertFalse(r_init.json()["signed_in"])

                # 4. Login flow -> saves auth.tgz to shared_store
                r_start = client1.post("/api/v1/auth/login/start", headers=hdr)
                self.assertIn("accounts.google.com", r_start.json()["url"])
                r_sub = client1.post("/api/v1/auth/login/submit", headers=hdr, json={"code": "goodcode1"})
                self.assertTrue(r_sub.json()["ok"])
                self.assertGreaterEqual(len(r_sub.json()["models"]), 2)

                # 5. Create chat, upload attachment, run turn + answer permission + verify file saved
                c = client1.post("/api/v1/chats", headers=hdr, json={"title": "Test chat"}).json()
                cid = c["chat_id"]

                r_att = client1.post(
                    f"/api/v1/chats/{cid}/attachments",
                    headers=hdr,
                    files={"file": ("note.txt", b"hello attachment", "text/plain")},
                )
                self.assertEqual(r_att.json()["name"], "note.txt")

                with client1.websocket_connect(f"/api/v1/ws?token={tok}") as ws:
                    r_turn = client1.post(f"/api/v1/chats/{cid}/turn", headers=hdr, json={"text": "Create hello"})
                    self.assertEqual(r_turn.status_code, 200)
                    seen = []
                    while True:
                        ev = ws.receive_json()
                        seen.append(ev)
                        if ev.get("t") == "permission":
                            client1.post(f"/api/v1/chats/{cid}/permission", headers=hdr, json={
                                "id": ev["id"], "option_id": "allow", "option_name": "Allow once"
                            })
                        if ev.get("t") == "save_status":
                            break

                    types = [e["t"] for e in seen]
                    self.assertIn("user", types)
                    self.assertIn("thought", types)
                    self.assertIn("tool", types)
                    self.assertIn("permission", types)
                    self.assertIn("text", types)
                    self.assertIn("turn_end", types)
                    self.assertIn("save_status", types)

                files = client1.get(f"/api/v1/chats/{cid}/files", headers=hdr).json()["files"]
                self.assertTrue(any(f["path"] == "hello.txt" for f in files))

            # Check rename and bad login handling via separate client
            r_ren = client1.patch(f"/api/v1/chats/{cid}", headers=hdr, json={"title": "Renamed chat"})
            self.assertTrue(r_ren.json()["ok"])
            # 6. Simulate runtime restart: completely fresh home2 and ws2!
            home2 = d / "home2"
            home2.mkdir()
            ws2 = d / "ws2"
            mgr2 = AgentSessionManager(
                agy_bin=str(fake_agy),
                home_dir=home2,
                workspaces_root=ws2,
                store_factory=lambda tok, repo: shared_store,
            )
            with TestClient(create_app(mgr2, tok, "s2")) as client2:
                r_init2 = client2.post("/api/v1/session/init", headers=hdr, json={
                    "github_pat": "pat", "account_id": "acct1", "data_repo": "motionssalt/motionsalt-agent-data"
                })
                self.assertTrue(r_init2.json()["signed_in"])
                self.assertTrue(r_init2.json()["restored_auth"])

                chats = client2.get("/api/v1/chats", headers=hdr).json()["chats"]
                self.assertEqual(len(chats), 1)
                opened = client2.post(f"/api/v1/chats/{cid}/open", headers=hdr).json()
                self.assertTrue(any(e.get("t") == "text" and "Done!" in e.get("text", "") for e in opened["events"]))
                self.assertTrue((ws2 / cid / "hello.txt").exists())
                dl = client2.get(f"/api/v1/chats/{cid}/files/download?path=hello.txt", headers=hdr)
                self.assertEqual(dl.status_code, 200)
                self.assertIn(b"created by agent", dl.content)
                self.assertEqual(chats[0]["title"], "Renamed chat")
                client2.delete(f"/api/v1/chats/{cid}", headers=hdr)
                self.assertEqual(client2.get("/api/v1/chats", headers=hdr).json()["chats"], [])


    
    def test_every_endpoint_requires_per_session_token(self):
        from fastapi.testclient import TestClient
        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            fake_agy = d / "agy"
            _make_fake_agy(fake_agy)
            mgr = AgentSessionManager(
                agy_bin=str(fake_agy),
                home_dir=d / "home",
                workspaces_root=d / "ws",
                store_factory=lambda tok, repo: FakeGitHubStore(private=True),
            )
            tok = "session-secret-xyz987"
            with TestClient(create_app(mgr, tok, "s_auth")) as client:
                endpoints = [
                    ("GET", "/api/v1/health"),
                    ("POST", "/api/v1/session/init"),
                    ("POST", "/api/v1/auth/login/start"),
                    ("POST", "/api/v1/auth/login/submit"),
                    ("POST", "/api/v1/auth/logout"),
                    ("GET", "/api/v1/models"),
                    ("GET", "/api/v1/chats"),
                    ("POST", "/api/v1/chats"),
                    ("POST", "/api/v1/chats/c1/open"),
                    ("PATCH", "/api/v1/chats/c1"),
                    ("DELETE", "/api/v1/chats/c1"),
                    ("POST", "/api/v1/chats/c1/model"),
                    ("POST", "/api/v1/chats/c1/attachments"),
                    ("POST", "/api/v1/chats/c1/turn"),
                    ("POST", "/api/v1/chats/c1/stop"),
                    ("POST", "/api/v1/chats/c1/permission"),
                    ("GET", "/api/v1/chats/c1/files"),
                    ("GET", "/api/v1/chats/c1/files/download?path=a"),
                    ("POST", "/api/v1/session/shutdown"),
                ]
                for method, path in endpoints:
                    r_no = client.request(method, path)
                    self.assertEqual(r_no.status_code, 401, f"{method} {path} missing token -> {r_no.status_code}")
                    self.assertTrue(is_our_401(r_no.status_code, r_no.text))
                    r_bad = client.request(method, path, headers={"Authorization": "Bearer wrong-token"})
                    self.assertEqual(r_bad.status_code, 401, f"{method} {path} wrong token -> {r_bad.status_code}")
                with self.assertRaises(Exception):
                    with client.websocket_connect("/api/v1/ws?token=wrong-token") as ws:
                        ws.receive_text()

    def test_colab_run_kills_stale_and_shows_failed_providers_on_error(self):
        import subprocess
        from agyhost import colab, tunnel as T, tunnel_diag as D
        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            fake_agy = d / "agy"
            _make_fake_agy(fake_agy)
            stale = subprocess.Popen(["sleep", "60"], start_new_session=True)
            try:
                T.Registry(d).add(stale.pid, "sleep")
                cards = []
                def failing_opener(port, **kw):
                    attempts = [
                        D.Attempt("cloudflared", "Cloudflare (HTTP/2)", D.RATE_LIMITED,
                                  "quick tunnel provisioning failed with status 429: [10000] Tunnelstore request failed", 3.2, False, 1),
                        D.Attempt("pinggy", "Pinggy", D.NETWORK_BLOCKED, "Connection closed port 443", 2.0, False, 255),
                    ]
                    raise D.TunnelFailure("No tunnel provider could be opened (rate_limited).", D.RATE_LIMITED, attempts, "429")
                colab.run(
                    cards.append,
                    state_dir=str(d),
                    wait=False,
                    agy_installer=lambda: str(fake_agy),
                    ensure_binary=lambda: ("/fake/cf", "cloudflared 2026.3.0"),
                    opener=failing_opener,
                    probe=lambda: {"https_github": {"ok": True, "detail": "HTTP 200"}},
                    manager_factory=lambda b: AgentSessionManager(agy_bin=b, home_dir=d / "h", workspaces_root=d / "w"),
                )
                stale.wait(timeout=5)
                self.assertIsNotNone(stale.poll())
                last = cards[-1]
                self.assertIn('data-state="failed"', last)
                self.assertIn("Cloudflare (HTTP/2)", last)
                self.assertIn("Pinggy", last)
                self.assertIn("rate limited", last)
                self.assertIn("network blocked", last)
                self.assertIn("Tunnelstore request failed", last)
            finally:
                if stale.poll() is None:
                    stale.kill()
                    stale.wait()

if __name__ == "__main__":
        unittest.main()
