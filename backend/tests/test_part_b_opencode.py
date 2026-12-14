"""Tests for B4: OpenCode pinned v2.5.1, FreeLLMAPI config, auto edit+shell without prompt, persistence, switcher."""
from __future__ import annotations

import asyncio
import json
import os
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

from fastapi.testclient import TestClient

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from agyhost import agentcfg, opencode, snap
from agyhost.runner import AgentSessionManager
from agyhost.server import create_app
from agyhost.store import DataStore
from agyhost.termstate import TerminalPersistence


class FakeGitHubStore:
    def __init__(self):
        self.releases = {}
        self.assets = {}

    def require_private(self):
        return None

    def get_release(self, tag):
        return self.releases.get(tag)

    def ensure_release(self, tag, body=""):
        if tag not in self.releases:
            self.releases[tag] = {"id": len(self.releases) + 1, "tag_name": tag, "upload_url": f"https://u/{tag}{{?name}}"}
        return self.releases[tag]

    def get(self, rel, name):
        return self.assets.get((rel["tag_name"], name))

    def put(self, rel, name, src, size=None):
        data = src if isinstance(src, (bytes, bytearray)) else (src.read() if hasattr(src, "read") else Path(src).read_bytes())
        self.assets[(rel["tag_name"], name)] = bytes(data)


def test_opencode_config_and_scrubbed_launch(tmp_path):
    class FakeFlm:
        running = True
        openai_base_url = "http://127.0.0.1:4321/v1"
        unified_key = "flm_unified_secret_999"

        def sync_keys(self, keys):
            return len(keys)

    home = tmp_path / "home"
    work = tmp_path / "work"
    work.mkdir(parents=True)
    mgr = AgentSessionManager(agy_bin="/bin/true", home_dir=home, workspaces_root=work)
    mgr.freellm = FakeFlm()
    mgr.provider_keys = {"google": "AIzaRealKeyMustNotLeak", "groq": "gsk_MustNotLeak"}

    # Fake binary so no network download is needed inside this pure unit test
    oc_bin = tmp_path / "opencode"
    oc_bin.write_text("#!/bin/sh\necho opencode v2.5.1\n")
    oc_bin.chmod(0o755)

    old_pat = os.environ.get("GITHUB_PAT")
    os.environ["GITHUB_PAT"] = "github_pat_ShouldBeScrubbed"
    os.environ["GOOGLE_API_KEY"] = "AIzaEnvMustBeScrubbed"
    try:
        argv, env = opencode.prepare_launch(mgr, run_without_asking=True, opencode_bin=str(oc_bin))
    finally:
        if old_pat is None:
            os.environ.pop("GITHUB_PAT", None)
        else:
            os.environ["GITHUB_PAT"] = old_pat
        os.environ.pop("GOOGLE_API_KEY", None)

    assert argv == [str(oc_bin), "--standalone", "--auto"]
    assert env["FREELLM_UNIFIED_KEY"] == "flm_unified_secret_999"
    assert "GITHUB_PAT" not in env and "GOOGLE_API_KEY" not in env
    cfg = json.loads((home / ".config" / "opencode" / "opencode.json").read_text())
    assert cfg["permission"] == "allow"
    assert cfg["provider"]["freellm"]["options"]["baseURL"] == "http://127.0.0.1:4321/v1"
    assert cfg["provider"]["freellm"]["options"]["apiKey"] == "{env:FREELLM_UNIFIED_KEY}"
    assert cfg["provider"]["freellm"]["models"]["auto"]["tool_call"] is True
    assert not list(work.iterdir())  # workdir stays clean (zero secrets/config written to project dir)


def test_opencode_real_edits_file_and_runs_command_without_prompt(tmp_path):
    """Real pinned opencode v2.5.1 edits a file and runs a shell command against a fake OpenAI model without prompting."""
    import subprocess

    seen_auth: list[str] = []

    class FakeOpenAI(BaseHTTPRequestHandler):
        def log_message(self, *args):
            return

        def do_POST(self):
            raw = self.rfile.read(int(self.headers.get("Content-Length", "0")))
            req = json.loads(raw)
            seen_auth.append(self.headers.get("Authorization", ""))
            has_tools = bool(req.get("tools"))
            last_role = (req.get("messages") or [{}])[-1].get("role")
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.end_headers()
            if has_tools and last_role != "tool":
                tcs = [
                    {
                        "id": "call_edit_1",
                        "type": "function",
                        "function": {
                            "name": "edit",
                            "arguments": json.dumps({"path": "target.txt", "oldString": "before", "newString": "after"}),
                        },
                    },
                    {
                        "id": "call_shell_1",
                        "type": "function",
                        "function": {
                            "name": "shell",
                            "arguments": json.dumps({"command": "echo SHELL_EXECUTED_OK > shell_marker.txt"}),
                        },
                    },
                ]
                for idx, tc in enumerate(tcs):
                    c1 = {
                        "id": "c1", "object": "chat.completion.chunk", "created": int(time.time()), "model": "auto",
                        "choices": [{"index": 0, "delta": {"role": "assistant", "tool_calls": [{
                            "index": idx, "id": tc["id"], "type": "function",
                            "function": {"name": tc["function"]["name"], "arguments": ""},
                        }]}, "finish_reason": None}],
                    }
                    c2 = {
                        "id": "c1", "object": "chat.completion.chunk", "created": int(time.time()), "model": "auto",
                        "choices": [{"index": 0, "delta": {"tool_calls": [{
                            "index": idx, "function": {"arguments": tc["function"]["arguments"]},
                        }]}, "finish_reason": None}],
                    }
                    self.wfile.write(f"data: {json.dumps(c1)}\n\n".encode())
                    self.wfile.write(f"data: {json.dumps(c2)}\n\n".encode())
                self.wfile.write(
                    f"data: {json.dumps({'id':'c1','object':'chat.completion.chunk','created':int(time.time()),'model':'auto','choices':[{'index':0,'delta':{},'finish_reason':'tool_calls'}]})}\n\n".encode()
                )
                self.wfile.write(b"data: [DONE]\n\n")
            else:
                ev = {
                    "id": "c2", "object": "chat.completion.chunk", "created": int(time.time()), "model": "auto",
                    "choices": [{"index": 0, "delta": {"role": "assistant", "content": "DONE_OK"}, "finish_reason": None}],
                }
                self.wfile.write(f"data: {json.dumps(ev)}\n\n".encode())
                self.wfile.write(
                    f"data: {json.dumps({'id':'c2','object':'chat.completion.chunk','created':int(time.time()),'model':'auto','choices':[{'index':0,'delta':{},'finish_reason':'stop'}]})}\n\n".encode()
                )
                self.wfile.write(b"data: [DONE]\n\n")

    srv = HTTPServer(("127.0.0.1", 0), FakeOpenAI)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    try:
        oc_bin = opencode.ensure_opencode_installed()
        home = tmp_path / "home"
        work = tmp_path / "work"
        work.mkdir(parents=True)
        (work / "target.txt").write_text("before\n")

        class FakeFlm:
            running = True
            openai_base_url = f"http://127.0.0.1:{srv.server_address[1]}/v1"
            unified_key = "flm_unified_live_key"

            def sync_keys(self, keys):
                return len(keys)

        mgr = AgentSessionManager(agy_bin="/bin/true", home_dir=home, workspaces_root=work)
        mgr.freellm = FakeFlm()
        argv, env = opencode.prepare_launch(mgr, run_without_asking=True, opencode_bin=oc_bin)
        assert "--auto" in argv and "--continue" not in argv

        # Run non-interactive command with the exact same scrubbed env & config
        cmd = [oc_bin, "run", "--standalone", "--auto", "--format", "json", "edit target.txt and run shell"]
        res = subprocess.run(cmd, cwd=str(work), env=env, capture_output=True, text=True, timeout=60)
        assert res.returncode == 0, res.stderr[-500:]
        assert (work / "target.txt").read_text().strip() == "after"
        assert (work / "shell_marker.txt").read_text().strip() == "SHELL_EXECUTED_OK"
        assert all(a == "Bearer flm_unified_live_key" for a in seen_auth)
        assert opencode.has_saved_sessions(home) is True

        # Persistence across runtimes (save from home, restore into home2 -> --continue added!)
        async def persist_and_restore():
            rs = FakeGitHubStore()
            await TerminalPersistence(DataStore(rs, "team1"), home, work).save(force=True)
            home2 = tmp_path / "home2"
            work2 = tmp_path / "work2"
            out = await TerminalPersistence(DataStore(rs, "team1"), home2, work2).restore()
            assert out["conv"] >= 1
            assert opencode.has_saved_sessions(home2) is True
            argv2 = opencode.opencode_argv(oc_bin, run_without_asking=True, resume=opencode.has_saved_sessions(home2))
            assert "--continue" in argv2

        asyncio.run(persist_and_restore())
    finally:
        srv.shutdown()


def test_server_agent_switcher_routes(tmp_path):
    from agyhost import terminal

    mgr = AgentSessionManager(agy_bin="/bin/true", home_dir=tmp_path / "h", workspaces_root=tmp_path / "ws")
    tm = terminal.TerminalManager(
        lambda: [sys.executable, str(Path(__file__).with_name("fake_tui.py"))],
        lambda: {"PATH": os.environ["PATH"], "HOME": str(tmp_path)},
        str(tmp_path / "work"),
        state_dir=str(tmp_path / "state"),
        use_tmux=False,
    )
    mgr.terminal = tm
    app = create_app(mgr, "tok", "sid", terminal=tm)
    H = {"Authorization": "Bearer tok"}
    with TestClient(app) as c:
        assert c.get("/api/v1/term/status", headers=H).json()["agent"] == "agy"
        r = c.post("/api/v1/term/config", headers=H, json={"agent": "opencode"})
        assert r.status_code == 200 and r.json()["agent"] == "opencode"
        assert mgr.selected_agent == "opencode"

        bad = c.post("/api/v1/term/config", headers=H, json={"agent": "unknown_agent"})
        assert bad.status_code == 400

        r2 = c.post("/api/v1/term/start", headers=H, json={"cols": 80, "rows": 24, "restart": True, "agent": "agy"})
        assert r2.status_code == 200 and r2.json()["agent"] == "agy"
        c.post("/api/v1/term/stop", headers=H)
