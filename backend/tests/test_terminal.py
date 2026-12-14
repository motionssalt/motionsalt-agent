"""Terminal backend: input, output, resize, reconnect (pty and tmux) against a fake full-screen program."""
import asyncio
import json
import os
import shutil
import sys
import time
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from fastapi.testclient import TestClient
from starlette.websockets import WebSocketDisconnect

from agyhost import terminal
from agyhost.runner import AgentSessionManager
from agyhost.server import create_app

FAKE = str(Path(__file__).with_name("fake_tui.py"))
TOKEN = "test-token-123"
pytestmark = pytest.mark.timeout(60)


def make_term(tmp_path, *, use_tmux=False, sock=None, extra_env=None):
    env = {"PATH": os.environ.get("PATH", ""), "HOME": str(tmp_path), "LANG": "C.UTF-8", **(extra_env or {})}
    return terminal.TerminalManager(
        lambda: [sys.executable, FAKE], lambda: dict(env), str(tmp_path / "work"),
        state_dir=str(tmp_path / "state"), use_tmux=use_tmux, tmux_socket=sock or f"t{os.getpid()}{int(time.time()*1000)%100000}",
    )


def make_client(tmp_path, tm):
    mgr = AgentSessionManager(agy_bin="/bin/true", home_dir=tmp_path / "home", workspaces_root=tmp_path / "ws")
    return TestClient(create_app(mgr, TOKEN, "sid", terminal=tm))


def read_until(ws, needle: bytes, limit=200):
    got = b""
    for _ in range(limit):
        msg = ws.receive()
        if msg.get("bytes") is not None:
            got += msg["bytes"]
        elif msg.get("text"):
            obj = json.loads(msg["text"])
            if obj.get("t") == "exit":
                got += b"\n[exit:%d]" % obj["code"]
        if needle in got:
            return got
    raise AssertionError(f"never saw {needle!r}; got {got[-300:]!r}")


def hello(ws):
    msg = ws.receive_json()
    assert msg["t"] == "hello", msg
    return msg


def url(cols=100, rows=30, since=None, token=TOKEN):
    u = f"/api/v1/term/ws?token={token}&cols={cols}&rows={rows}"
    return u + (f"&since={since}" if since is not None else "")


def test_input_and_output_roundtrip(tmp_path):
    tm = make_term(tmp_path)
    with make_client(tmp_path, tm) as c, c.websocket_connect(url(100, 30)) as ws:
        h = hello(ws)
        assert h["alive"] and h["cols"] == 100 and h["rows"] == 30
        out = read_until(ws, b"READY")
        assert b"size=100x30" in out or read_until(ws, b"size=100x30")
        assert b"\x1b[?1049h" in out            # full-screen (alternate screen) sequences pass through untouched
        ws.send_bytes(b"a")
        read_until(ws, b"GOT:61")
        ws.send_text(json.dumps({"t": "in", "d": "\x1b[A\u00e9"}))      # arrow key + unicode
        read_until(ws, b"GOT:1b5b41c3a9")
        ws.send_text(json.dumps({"t": "in", "d": "\x03"}))              # Ctrl-C reaches the program as a byte
        read_until(ws, b"GOT:03")
        c.post("/api/v1/term/stop", headers={"Authorization": f"Bearer {TOKEN}"})


def test_resize_reaches_program(tmp_path):
    tm = make_term(tmp_path)
    with make_client(tmp_path, tm) as c, c.websocket_connect(url(80, 24)) as ws:
        hello(ws)
        read_until(ws, b"READY")
        ws.send_text(json.dumps({"t": "resize", "cols": 132, "rows": 43}))
        read_until(ws, b"SIZE:132x43")
        ws.send_text(json.dumps({"t": "resize", "cols": 5, "rows": 1}))      # clamped, never crashes the host
        read_until(ws, b"SIZE:10x3")
        c.post("/api/v1/term/stop", headers={"Authorization": f"Bearer {TOKEN}"})


def test_reconnect_keeps_running_process_and_replays(tmp_path):
    tm = make_term(tmp_path)
    with make_client(tmp_path, tm) as c:
        with c.websocket_connect(url()) as ws:
            h1 = hello(ws)
            out = read_until(ws, b"READY")
            ws.send_bytes(b"1")
            out += read_until(ws, b"GOT:31")
        # socket closed (phone lost signal): the program must still be running
        st = c.get("/api/v1/term/status", headers={"Authorization": f"Bearer {TOKEN}"}).json()
        assert st["alive"] and st["pid"] == h1["pid"]
        with c.websocket_connect(url()) as ws:                  # full replay (no `since`)
            h2 = hello(ws)
            assert h2["pid"] == h1["pid"] and h2["partial"] is False
            replay = read_until(ws, b"GOT:31")
            assert b"READY" in replay
            ws.send_bytes(b"2")
            read_until(ws, b"GOT:32")
        st2 = c.get("/api/v1/term/status", headers={"Authorization": f"Bearer {TOKEN}"}).json()
        tm.session.write(b"X")
        for _ in range(40):
            if tm.session.seq > st2["seq"]:
                break
            time.sleep(0.05)
        with c.websocket_connect(url(since=st2["seq"])) as ws:   # resume: only what was missed, never redraw everything
            h3 = hello(ws)
            assert h3["pid"] == h1["pid"] and h3["partial"] is True
            got = read_until(ws, b"GOT:58")
            assert b"READY" not in got
            assert b"SIZE:100x30" not in got
            ws.send_bytes(b"3")
            read_until(ws, b"GOT:33")
        c.post("/api/v1/term/stop", headers={"Authorization": f"Bearer {TOKEN}"})


def test_exit_code_then_fresh_process_on_next_connect(tmp_path):
    tm = make_term(tmp_path)
    with make_client(tmp_path, tm) as c:
        with c.websocket_connect(url()) as ws:
            h1 = hello(ws)
            read_until(ws, b"READY")
            ws.send_bytes(b"q")
            read_until(ws, b"[exit:7]")
        with c.websocket_connect(url()) as ws:
            h2 = hello(ws)
            assert h2["pid"] != h1["pid"] and h2["alive"]
            read_until(ws, b"READY")
        c.post("/api/v1/term/stop", headers={"Authorization": f"Bearer {TOKEN}"})


def test_websocket_requires_token(tmp_path):
    tm = make_term(tmp_path)
    with make_client(tmp_path, tm) as c:
        for bad in ("nope", ""):
            with pytest.raises(WebSocketDisconnect):
                with c.websocket_connect(url(token=bad)) as ws:
                    ws.receive_json()
        assert c.get("/api/v1/term/status").status_code == 401
        assert tm.session is None                               # nothing was started by the rejected attempts


def test_ring_buffer_limits_replay(tmp_path):
    async def go():
        env = {"PATH": os.environ["PATH"], "TERM": "xterm"}
        s = terminal.TermSession(["/bin/sh", "-c", "i=0; while [ $i -lt 400 ]; do echo line-$i-xxxxxxxxxx; i=$((i+1)); done; sleep 5"],
                                 env, str(tmp_path), buffer_limit=2048)
        s.start()
        q, replay, seq, partial = s.subscribe()
        for _ in range(200):
            await asyncio.sleep(0.05)
            if s.seq > 4000:
                break
        q2, replay2, seq2, partial2 = s.subscribe()
        assert len(replay2) <= 2048 and seq2 > 2048          # old data fell out of the ring
        q3, rep3, _, partial3 = s.subscribe(since=0)            # asked for data that is gone -> full buffer, flagged
        assert partial3 is False and len(rep3) <= 2048
        s.detach()
    asyncio.run(go())


@pytest.mark.skipif(not terminal.find_tmux(), reason="tmux not installed")
def test_tmux_survives_backend_restart(tmp_path):
    """Re-running the Colab cell creates a new backend; the old agy (inside tmux) must still be there."""
    pidfile = tmp_path / "pid.txt"
    sock = f"tt{os.getpid()}"

    async def go():
        tm1 = make_term(tmp_path, use_tmux=True, sock=sock, extra_env={"FAKE_TUI_PIDFILE": str(pidfile)})
        s1 = await tm1.ensure(90, 28)
        q, replay, seq, _ = s1.subscribe()
        await _wait_for(q, b"READY")
        pid_prog = int(pidfile.read_text())
        s1.write(b"A")
        await _wait_for(q, b"GOT:41")
        assert tm1.uses_tmux
        tm1.detach_only()                                       # the "backend restart": our client and pty vanish
        await asyncio.sleep(0.3)
        assert _pid_running(pid_prog)                           # program still alive
        tm2 = make_term(tmp_path, use_tmux=True, sock=sock, extra_env={"FAKE_TUI_PIDFILE": str(pidfile)})
        s2 = await tm2.ensure(90, 28)                           # re-attaches instead of starting a new one
        q2, _, _, _ = s2.subscribe()
        s2.write(b"B")
        await _wait_for(q2, b"GOT:42")
        assert int(pidfile.read_text()) == pid_prog             # same process answered
        s2.resize(70, 20)
        await _wait_for(q2, b"SIZE:70x20")
        await tm2.stop()
        await asyncio.sleep(0.3)
        assert not _pid_running(pid_prog)                       # explicit stop really ends it

    try:
        asyncio.run(go())
    finally:
        terminal.tmux_kill_server(terminal.find_tmux(), sock)


def _pid_running(pid: int) -> bool:
    """True if the pid exists and is not a zombie (a zombie is dead; init just has not reaped it)."""
    try:
        state = Path(f"/proc/{pid}/stat").read_text().rsplit(")", 1)[1].split()[0]
    except (FileNotFoundError, ProcessLookupError):
        return False
    return state != "Z"


async def _wait_for(q, needle: bytes, timeout=20):
    got = b""
    end = time.time() + timeout
    while time.time() < end:
        try:
            kind, val = await asyncio.wait_for(q.get(), 1.0)
        except asyncio.TimeoutError:
            continue
        if kind == "data":
            got += val
            if needle in got:
                return got
        elif kind == "exit":
            raise AssertionError(f"program exited ({val}) before {needle!r}; got {got[-300:]!r}")
    raise AssertionError(f"timeout waiting for {needle!r}; got {got[-300:]!r}")
