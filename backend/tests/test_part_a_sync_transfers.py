"""Part A backend tests: idempotent input acks, compressed incremental WS sync, resumable chunked upload, Range download, file preview."""
import json
import os
import sys
import time
import zlib
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from fastapi.testclient import TestClient

from agyhost import terminal
from agyhost.runner import AgentSessionManager
from agyhost.server import create_app

FAKE = str(Path(__file__).with_name("fake_tui.py"))
TOKEN = "part-a-token"
AUTH = {"Authorization": f"Bearer {TOKEN}"}
pytestmark = pytest.mark.timeout(60)


def _decode_z(frame: bytes) -> bytes:
    assert len(frame) >= 1
    if frame[0] == 1:
        return zlib.decompress(frame[1:])
    assert frame[0] == 0
    return frame[1:]


def _make_client(tmp_path):
    env = {"PATH": os.environ.get("PATH", ""), "HOME": str(tmp_path), "LANG": "C.UTF-8"}
    tm = terminal.TerminalManager(
        lambda: [sys.executable, FAKE], lambda: dict(env), str(tmp_path / "work"),
        state_dir=str(tmp_path / "state"), use_tmux=False,
    )
    mgr = AgentSessionManager(agy_bin="/bin/true", home_dir=tmp_path / "home", workspaces_root=tmp_path / "ws")
    return tm, TestClient(create_app(mgr, TOKEN, "sid", terminal=tm))


def _read_z_until(ws, needle: bytes, limit=150) -> bytes:
    got = b""
    for _ in range(limit):
        msg = ws.receive()
        if msg.get("bytes") is not None:
            got += _decode_z(msg["bytes"])
        if needle in got:
            return got
    raise AssertionError(f"never saw {needle!r}; got {got[-300:]!r}")


def test_idempotent_input_ack_and_ping_ts(tmp_path):
    tm, client = _make_client(tmp_path)
    with client as c, c.websocket_connect(f"/api/v1/term/ws?token={TOKEN}&cols=100&rows=30&z=1") as ws:
        h = ws.receive_json()
        assert h["t"] == "hello" and h["z"] is True
        _read_z_until(ws, b"READY")

        # Ping echoes ts for RTT latency
        ws.send_text(json.dumps({"t": "ping", "ts": 123456789}))
        pong = None
        for _ in range(20):
            m = ws.receive()
            if m.get("text"):
                obj = json.loads(m["text"])
                if obj.get("t") == "pong":
                    pong = obj
                    break
        assert pong == {"t": "pong", "ts": 123456789}

        # Idempotent input with enter=True: sending the same id twice writes only once
        ws.send_text(json.dumps({"t": "in", "id": "msg-1", "d": "A", "enter": True}))
        ack1 = None
        got = b""
        for _ in range(50):
            m = ws.receive()
            if m.get("text"):
                obj = json.loads(m["text"])
                if obj.get("t") == "ack":
                    ack1 = obj
            elif m.get("bytes") is not None:
                got += _decode_z(m["bytes"])
            if ack1 and b"GOT:41" in got and b"GOT:0d" in got:
                break
        assert ack1 == {"t": "ack", "id": "msg-1"}

        # Duplicate retry with same id -> receives ack again, must NOT emit GOT:41 again
        ws.send_text(json.dumps({"t": "in", "id": "msg-1", "d": "A", "enter": True}))
        ack2 = None
        dup_out = b""
        for _ in range(10):
            m = ws.receive()
            if m.get("text"):
                obj = json.loads(m["text"])
                if obj.get("t") == "ack":
                    ack2 = obj
                    break
            elif m.get("bytes") is not None:
                dup_out += _decode_z(m["bytes"])
        assert ack2 == {"t": "ack", "id": "msg-1"}
        assert b"GOT:41" not in dup_out
        c.post("/api/v1/term/stop", headers=AUTH)


def test_compressed_incremental_reconnect_does_not_redraw(tmp_path):
    tm, client = _make_client(tmp_path)
    with client as c:
        with c.websocket_connect(f"/api/v1/term/ws?token={TOKEN}&cols=100&rows=30&z=1") as ws:
            h1 = ws.receive_json()
            out = _read_z_until(ws, b"READY")
            # Also generate >300 bytes to exercise zlib frame compression (0x01)
            ws.send_bytes(b"1234567890")
            _read_z_until(ws, b"31323334353637383930")
        st = c.get("/api/v1/term/status", headers=AUTH).json()
        seq_before = st["seq"]
        tm.session.write(b"Z")
        for _ in range(40):
            if tm.session.seq > seq_before:
                break
            time.sleep(0.05)

        with c.websocket_connect(f"/api/v1/term/ws?token={TOKEN}&cols=100&rows=30&since={seq_before}&z=1") as ws:
            h2 = ws.receive_json()
            assert h2["partial"] is True and h2["z"] is True
            missed = _read_z_until(ws, b"GOT:5a")
            assert b"READY" not in missed
            assert b"SIZE:100x30" not in missed
        c.post("/api/v1/term/stop", headers=AUTH)


def test_resumable_chunked_upload_range_download_and_preview(tmp_path):
    tm, client = _make_client(tmp_path)
    payload = (b"Hello MOTIONSALT Part A!\n" * 400)  # ~10 KB
    split = 4096
    with client as c:
        # Chunk 1
        r1 = c.post(
            f"/api/v1/term/upload/chunk?upload_id=up1&filename=notes.txt&offset=0&total={len(payload)}",
            headers=AUTH,
            content=payload[:split],
        )
        assert r1.status_code == 200
        assert r1.json()["complete"] is False
        assert r1.json()["received"] == split

        # Query offset after simulated drop
        st = c.get("/api/v1/term/upload/status?upload_id=up1", headers=AUTH)
        assert st.status_code == 200 and st.json()["offset"] == split

        # Idempotent retry of already-received chunk 1 must stay clean
        r1_dup = c.post(
            f"/api/v1/term/upload/chunk?upload_id=up1&filename=notes.txt&offset=0&total={len(payload)}",
            headers=AUTH,
            content=payload[:split],
        )
        assert r1_dup.status_code == 200 and r1_dup.json()["received"] == split

        # Chunk 2 finishes upload
        r2 = c.post(
            f"/api/v1/term/upload/chunk?upload_id=up1&filename=notes.txt&offset={split}&total={len(payload)}",
            headers=AUTH,
            content=payload[split:],
        )
        assert r2.status_code == 200
        body2 = r2.json()
        assert body2["complete"] is True
        assert body2["size"] == len(payload)
        assert Path(body2["path"]).read_bytes() == payload

        # File preview read
        pv = c.get("/api/v1/term/files/read?path=uploads/notes.txt", headers=AUTH)
        assert pv.status_code == 200
        assert pv.json()["name"] == "notes.txt"
        assert pv.json()["content"].startswith("Hello MOTIONSALT Part A!")

        # Range download resume (first 100 bytes, then remaining bytes)
        d1 = c.get("/api/v1/term/files/download?path=uploads/notes.txt", headers={**AUTH, "Range": "bytes=0-99"})
        assert d1.status_code == 206
        assert d1.headers["accept-ranges"] == "bytes"
        assert d1.headers["content-range"] == f"bytes 0-99/{len(payload)}"
        assert len(d1.content) == 100

        d2 = c.get("/api/v1/term/files/download?path=uploads/notes.txt", headers={**AUTH, "Range": "bytes=100-"})
        assert d2.status_code == 206
        assert d1.content + d2.content == payload

        # Invalid range -> 416
        d_bad = c.get("/api/v1/term/files/download?path=uploads/notes.txt", headers={**AUTH, "Range": f"bytes={len(payload) + 10}-"})
        assert d_bad.status_code == 416
