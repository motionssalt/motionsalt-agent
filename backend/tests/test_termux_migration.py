"""Tests for migration to wallentx/antigravity-cli-termux and Termux localhost host."""
from __future__ import annotations

import json
import os
import subprocess
import sys
import time
from pathlib import Path

import pytest
import requests

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from starlette.testclient import TestClient

from agyhost import connection, local_host, runner, terminal
from agyhost.server import create_app

pytestmark = pytest.mark.timeout(60)

FAKE_TUI = str(Path(__file__).with_name("fake_tui.py"))
REPO_ROOT = Path(__file__).resolve().parents[2]


def test_termux_detection_find_agy_and_env(tmp_path, monkeypatch):
    prefix = tmp_path / "usr"
    (prefix / "bin").mkdir(parents=True)
    agy_bin = prefix / "bin/agy"
    agy_bin.write_text("#!/bin/sh\necho 1.5.30\n")
    agy_bin.chmod(0o755)

    monkeypatch.setenv("TERMUX_VERSION", "0.118.1")
    monkeypatch.setenv("PREFIX", str(prefix))
    monkeypatch.setenv("PATH", "/usr/bin:/bin")

    assert runner.is_termux_env() is True
    assert runner.find_agy() == str(agy_bin)

    base = runner.agy_env(str(tmp_path / "home"))
    assert base["TERMUX_VERSION"] == "0.118.1"
    assert base["PREFIX"] == str(prefix)
    assert str(prefix / "bin") in base["PATH"].split(":")

    term_env = terminal.agy_terminal_env(base)
    assert term_env["TERMUX_VERSION"] == "0.118.1"
    assert term_env["PREFIX"] == str(prefix)
    assert "NO_COLOR" not in term_env
    assert "CI" not in term_env
    assert term_env["TERM"] == "xterm-256color"


def test_ensure_agy_installed_uses_wallentx_termux_installer(tmp_path, monkeypatch):
    prefix = tmp_path / "usr"
    (prefix / "bin").mkdir(parents=True)
    monkeypatch.setenv("TERMUX_VERSION", "0.118.1")
    monkeypatch.setenv("PREFIX", str(prefix))
    monkeypatch.setenv("PATH", str(prefix / "bin"))
    monkeypatch.setattr(runner.shutil, "which", lambda _name: None)

    calls = []

    def fake_run(cmd, *, capture_output, text, timeout, env=None):
        calls.append((cmd, env))
        agy = prefix / "bin/agy"
        agy.write_text("#!/bin/sh\necho 1.5.30\n")
        agy.chmod(0o755)
        return subprocess.CompletedProcess(cmd, 0, stdout="ok", stderr="")

    monkeypatch.setattr(runner.subprocess, "run", fake_run)
    resolved = runner.ensure_agy_installed()
    assert resolved == str(prefix / "bin/agy")
    assert len(calls) == 1
    cmd, env = calls[0]
    assert "wallentx/antigravity-cli-termux/dev/install.sh" in cmd[2]
    assert env["AGY_INSTALL_SKIP_LAUNCH"] == "1"


def test_termux_find_tmux_and_default_workdir(tmp_path, monkeypatch):
    prefix = tmp_path / "usr"
    (prefix / "bin").mkdir(parents=True)
    tmux_bin = prefix / "bin/tmux"
    tmux_bin.write_text("#!/bin/sh\n")
    tmux_bin.chmod(0o755)

    monkeypatch.setenv("PREFIX", str(prefix))
    monkeypatch.setenv("TERMUX_VERSION", "0.118.1")
    monkeypatch.delenv("MSA_WORKDIR", raising=False)
    monkeypatch.setattr(terminal.shutil, "which", lambda _name: None)
    assert terminal.find_tmux() == str(tmux_bin)

    monkeypatch.setenv("HOME", str(tmp_path / "termux_home"))
    wd = terminal.default_workdir(tmp_path / "ws")
    if Path("/content").is_dir() and os.access("/content", os.W_OK):
        assert wd == "/content/work"
    else:
        assert wd == str(tmp_path / "termux_home/motionsalt-work")


def test_starlette_fallback_serves_terminal_rest_and_ws(tmp_path, monkeypatch):
    monkeypatch.setenv("TERMUX_VERSION", "0.118.1")
    monkeypatch.setenv("PREFIX", str(tmp_path / "usr"))
    env = {"PATH": os.environ.get("PATH", ""), "HOME": str(tmp_path), "LANG": "C.UTF-8"}
    tm = terminal.TerminalManager(
        lambda: [sys.executable, FAKE_TUI],
        lambda: dict(env),
        str(tmp_path / "work"),
        state_dir=str(tmp_path / "state"),
        use_tmux=False,
    )
    mgr = runner.AgentSessionManager(agy_bin="/bin/true", home_dir=tmp_path / "home", workspaces_root=tmp_path / "ws")
    app = create_app(mgr, "tok-starlette", "sid-s", terminal=tm, force_starlette=True)
    with TestClient(app) as client:
        try:
            assert client.get("/api/v1/health").status_code == 401
            h = client.get("/api/v1/health", headers={"Authorization": "Bearer tok-starlette"})
            assert h.status_code == 200
            assert h.json()["mode"] == "termux"
            assert h.json()["session_id"] == "sid-s"

            with client.websocket_connect("/api/v1/term/ws?token=tok-starlette&probe=1") as ws:
                probe = ws.receive_json()
                assert probe == {"t": "probe", "ok": True, "session_id": "sid-s"}

            with client.websocket_connect("/api/v1/term/ws?token=tok-starlette&cols=80&rows=24") as ws:
                hello = ws.receive_json()
                assert hello["t"] == "hello"
                assert hello["cols"] == 80
                got = b""
                for _ in range(100):
                    msg = ws.receive()
                    if msg.get("bytes") is not None:
                        got += msg["bytes"]
                        if b"READY" in got:
                            break
                assert b"READY" in got
                ws.send_json({"t": "in", "d": "z"})
                for _ in range(100):
                    msg = ws.receive()
                    if msg.get("bytes") is not None:
                        got += msg["bytes"]
                        if b"GOT:7a" in got:
                            break
                assert b"GOT:7a" in got

            up = client.post(
                "/api/v1/term/upload?type=true",
                headers={"Authorization": "Bearer tok-starlette"},
                files={"file": ("hello.txt", b"hi termux", "text/plain")},
            )
            assert up.status_code == 200
            assert up.json()["name"] == "hello.txt"

            ls = client.get("/api/v1/term/files", headers={"Authorization": "Bearer tok-starlette"})
            assert ls.status_code == 200
            assert any(i["name"] == "uploads" for i in ls.json()["items"])

            dl = client.get("/api/v1/term/files/download?path=uploads/hello.txt", headers={"Authorization": "Bearer tok-starlette"})
            assert dl.status_code == 200
            assert dl.content == b"hi termux"
        finally:
            client.post("/api/v1/term/stop", headers={"Authorization": "Bearer tok-starlette"})


def test_local_host_daemon_starts_reuses_and_shuts_down(tmp_path):
    fake_agy = tmp_path / "fake_agy.py"
    fake_agy.write_text("#!/usr/bin/env python3\nimport sys\nif '--version' in sys.argv: print('agy 1.5.30')\n")
    fake_agy.chmod(0o755)
    state_dir = tmp_path / "state"

    env = {
        **os.environ,
        "PYTHONPATH": str(REPO_ROOT / "backend"),
        "MSA_WORKDIR": str(tmp_path / "work"),
    }
    res1 = subprocess.run(
        [
            sys.executable, "-m", "agyhost.local_host",
            "--daemon", "--skip-install", "--agy-bin", str(fake_agy),
            "--state-dir", str(state_dir), "--json",
        ],
        capture_output=True, text=True, timeout=30, env=env, check=True,
    )
    info1 = json.loads(res1.stdout)
    assert info1["reused"] is False
    parsed = connection.decode_code(info1["code"])
    assert parsed["url"].startswith("http://127.0.0.1:")

    r = requests.get(f"{parsed['url']}/api/v1/health", headers={"Authorization": f"Bearer {parsed['token']}"}, timeout=5)
    assert r.status_code == 200
    assert r.json()["ok"] is True

    res2 = subprocess.run(
        [
            sys.executable, "-m", "agyhost.local_host",
            "--daemon", "--skip-install", "--agy-bin", str(fake_agy),
            "--state-dir", str(state_dir), "--json",
        ],
        capture_output=True, text=True, timeout=30, env=env, check=True,
    )
    info2 = json.loads(res2.stdout)
    assert info2["reused"] is True
    assert info2["code"] == info1["code"]

    shut = requests.post(
        f"{parsed['url']}/api/v1/session/shutdown",
        headers={"Authorization": f"Bearer {parsed['token']}"},
        timeout=5,
    )
    assert shut.status_code == 200
    for _ in range(40):
        if not (state_dir / "termux-host.json").exists():
            break
        time.sleep(0.1)
    assert not (state_dir / "termux-host.json").exists()


def test_termux_start_script_syntax_and_urls():
    script = REPO_ROOT / "scripts/termux_start.sh"
    assert script.is_file()
    txt = script.read_text()
    assert "wallentx/antigravity-cli-termux/dev/install.sh" in txt
    assert "AGY_INSTALL_SKIP_LAUNCH=1" in txt
    assert "allow-external-apps = true" in txt
    assert "motionsalt-agent://connect?code=" in txt
    r = subprocess.run(["bash", "-n", str(script)], capture_output=True, text=True)
    assert r.returncode == 0, r.stderr
