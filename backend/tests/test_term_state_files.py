"""T4 files and T5 persistence: round trips against an in-memory GitHub Releases store."""
import asyncio
import io
import json
import os
import sys
import zipfile
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from fastapi.testclient import TestClient

from agyhost import snap, termfiles, terminal
from agyhost.github_store import PublicRepoRefused
from agyhost.runner import AgentSessionManager
from agyhost.server import create_app
from agyhost.store import DataStore
from agyhost.termstate import TerminalPersistence, open_terminal_session
from tests.test_agyhost import FakeGitHubStore

pytestmark = pytest.mark.timeout(90)
TOKEN = "tok-files"
PAT = "github_pat_SECRET_VALUE_123"


def fake_runtime(root: Path, marker: str):
    """Lay out what a signed-in interactive agy leaves behind (names from the spike; unverified on Colab)."""
    g = root / ".gemini"
    (g / "antigravity-cli" / "conversations").mkdir(parents=True)
    (g / "antigravity-cli" / "implicit").mkdir(parents=True)
    (g / "antigravity-cli" / "log").mkdir(parents=True)
    (g / "antigravity-cli" / "builtin").mkdir(parents=True)
    (g / "antigravity-cli" / "antigravity-oauth-token").write_text(json.dumps({"refresh_token": "rt-" + marker}))
    (g / "antigravity-cli" / "installation_id").write_text("inst-" + marker)
    (g / "antigravity-cli" / "settings.json").write_text('{"model":"x"}')
    (g / "antigravity-cli" / "conversations" / "c1.pb").write_bytes(b"\x00conv-" + marker.encode())
    (g / "antigravity-cli" / "implicit" / "u1.pb").write_bytes(b"implicit")
    (g / "antigravity-cli" / "log" / "cli.log").write_text("noise " + PAT)
    (g / "antigravity-cli" / "builtin" / "big.bin").write_bytes(b"x" * 5000)


def tree(root: Path):
    return {str(p.relative_to(root)): p.read_bytes() for p in sorted(root.rglob("*")) if p.is_file()}


def test_round_trip_credentials_conversations_workdir(tmp_path):
    async def go():
        rs = FakeGitHubStore()
        home_a, work_a = tmp_path / "A" / "home", tmp_path / "A" / "work"
        fake_runtime(home_a, "one")
        (work_a / "proj" / "node_modules").mkdir(parents=True)
        (work_a / "proj" / "node_modules" / "skip.js").write_text("dep")
        (work_a / "proj" / "main.py").write_text("print(1)")
        (work_a / "uploads").mkdir()
        (work_a / "uploads" / "data.csv").write_text("a,b\n1,2\n")
        pa = TerminalPersistence(DataStore(rs, "acct-1"), home_a, work_a)
        saved = await pa.save()
        assert set(saved) == {"auth", "conv", "work"} and all(v == "saved" for v in saved.values())
        assert await pa.save() == {}                                    # nothing changed: nothing uploaded

        # brand-new runtime: empty home, empty working folder
        home_b, work_b = tmp_path / "B" / "home", tmp_path / "B" / "work"
        pb = TerminalPersistence(DataStore(rs, "acct-1"), home_b, work_b)
        n = await pb.restore()
        assert n["auth"] >= 3 and n["conv"] >= 2 and n["work"] == 2
        assert (home_b / ".gemini/antigravity-cli/antigravity-oauth-token").read_text() == json.dumps({"refresh_token": "rt-one"})
        assert (home_b / ".gemini/antigravity-cli/conversations/c1.pb").read_bytes() == b"\x00conv-one"
        assert (work_b / "proj/main.py").read_text() == "print(1)"
        assert (work_b / "uploads/data.csv").read_text() == "a,b\n1,2\n"
        assert not (work_b / "proj/node_modules").exists()               # dependency folders are skipped
        assert not (home_b / ".gemini/antigravity-cli/log").exists()      # logs/builtin are not state
        assert not (home_b / ".gemini/antigravity-cli/builtin").exists()
        assert (os.stat(home_b / ".gemini/antigravity-cli/antigravity-oauth-token").st_mode & 0o077) == 0
        assert await pb.save() == {}                                     # restored state is not re-uploaded

    asyncio.run(go())


def test_refreshed_token_is_saved_and_accounts_stay_separate(tmp_path):
    async def go():
        rs = FakeGitHubStore()
        home1, work1 = tmp_path / "h1", tmp_path / "w1"
        fake_runtime(home1, "alice")
        p1 = TerminalPersistence(DataStore(rs, "alice"), home1, work1)
        await p1.save()
        tok = home1 / ".gemini/antigravity-cli/antigravity-oauth-token"
        tok.write_text(json.dumps({"refresh_token": "rt-alice-REFRESHED"}))   # same size class, new content
        assert (await p1.save()).get("auth") == "saved"
        home2, work2 = tmp_path / "h2", tmp_path / "w2"
        fake_runtime(home2, "bob")
        p2 = TerminalPersistence(DataStore(rs, "bob"), home2, work2)
        await p2.save()
        for acct, marker in (("alice", "rt-alice-REFRESHED"), ("bob", "rt-bob")):
            h = tmp_path / f"restore-{acct}"
            await TerminalPersistence(DataStore(rs, acct), h, tmp_path / f"rw-{acct}").restore()
            assert marker in (h / ".gemini/antigravity-cli/antigravity-oauth-token").read_text()
        # a third account sees nothing
        h3 = tmp_path / "restore-carol"
        out = await TerminalPersistence(DataStore(rs, "carol"), h3, tmp_path / "rw-carol").restore()
        assert out == {"auth": 0, "conv": 0, "work": 0} and not (h3 / ".gemini").exists()
        # no archive contains the PAT (it only lives in memory) and no tag is outside the account's prefix
        blobs = b"".join(a["data"] for a in rs.assets.values())
        assert PAT.encode() not in blobs
        assert all(t.startswith("a.alice.") or t.startswith("a.bob.") for t in rs.releases)

    asyncio.run(go())


def test_restore_never_overwrites_live_workdir(tmp_path):
    async def go():
        rs = FakeGitHubStore()
        w1 = tmp_path / "w1"; (w1).mkdir(); (w1 / "a.txt").write_text("saved")
        await TerminalPersistence(DataStore(rs, "x"), tmp_path / "h1", w1).save()
        w2 = tmp_path / "w2"; w2.mkdir(); (w2 / "a.txt").write_text("newer live edit")
        out = await TerminalPersistence(DataStore(rs, "x"), tmp_path / "h2", w2).restore()
        assert out["work"] == 0 and (w2 / "a.txt").read_text() == "newer live edit"
    asyncio.run(go())


def test_public_repo_refused_and_pat_not_leaked(tmp_path):
    async def go():
        mgr = AgentSessionManager(agy_bin="/bin/true", home_dir=tmp_path / "h", workspaces_root=tmp_path / "ws",
                                  store_factory=lambda tok, repo: FakeGitHubStore(tok, repo, private=False))
        with pytest.raises(PublicRepoRefused):
            await open_terminal_session(mgr, PAT, "a", "motionssalt/motionsalt-agent-data", str(tmp_path / "w"))
        with pytest.raises(PublicRepoRefused):
            await open_terminal_session(mgr, PAT, "a", "motionssalt/motionsalt-agent", str(tmp_path / "w"))
    asyncio.run(go())


def _client(tmp_path, rs):
    mgr = AgentSessionManager(agy_bin="/bin/true", home_dir=tmp_path / "home", workspaces_root=tmp_path / "ws",
                              store_factory=lambda tok, repo: rs)
    tm = terminal.TerminalManager(lambda: [sys.executable, str(Path(__file__).with_name("fake_tui.py"))],
                                  lambda: {"PATH": os.environ["PATH"], "HOME": str(tmp_path)}, str(tmp_path / "work"),
                                  state_dir=str(tmp_path / "state"), use_tmux=False)
    mgr.terminal = tm
    return TestClient(create_app(mgr, TOKEN, "sid", terminal=tm)), mgr, tm


H = {"Authorization": f"Bearer {TOKEN}"}


def test_session_route_saves_on_shutdown_and_restores_on_new_runtime(tmp_path):
    rs = FakeGitHubStore()
    c, mgr, tm = _client(tmp_path / "r1", rs)
    (tmp_path / "r1").mkdir(exist_ok=True)
    with c:
        r = c.post("/api/v1/term/session", headers=H, json={"github_pat": PAT, "account_id": "victor", "data_repo": "motionssalt/motionsalt-agent-data"})
        assert r.status_code == 200 and r.json()["restored"] == {"auth": 0, "conv": 0, "work": 0}
        fake_runtime(mgr.home_dir, "v1")                       # the person signs in inside the terminal...
        Path(tm.cwd, "notes.txt").write_text("hello")           # ...and agy writes a file
        assert c.post("/api/v1/term/persist/save", headers=H).json()["saved"]["auth"] == "saved"
        st = c.get("/api/v1/term/persist", headers=H).json()
        assert st["has_credentials"] and "auth" in st["last_saved"]
    c2, mgr2, tm2 = _client(tmp_path / "r2", rs)                  # new runtime, same data repo
    with c2:
        r = c2.post("/api/v1/term/session", headers=H, json={"github_pat": PAT, "account_id": "victor", "data_repo": "motionssalt/motionsalt-agent-data"})
        assert r.status_code == 200 and r.json()["restored"]["auth"] >= 3 and r.json()["restored"]["work"] == 1
        assert "rt-v1" in (mgr2.home_dir / ".gemini/antigravity-cli/antigravity-oauth-token").read_text()
        assert Path(tm2.cwd, "notes.txt").read_text() == "hello"
        bad = c2.post("/api/v1/term/session", headers=H, json={"github_pat": PAT, "account_id": "v", "data_repo": "motionssalt/motionsalt-agent"})
        assert bad.status_code == 400
        assert PAT not in bad.text


def test_files_upload_list_download_and_escape_attempts(tmp_path):
    c, mgr, tm = _client(tmp_path, FakeGitHubStore())
    with c:
        r = c.post("/api/v1/term/upload", headers=H, files={"file": ("my report (final).txt", b"data!", "text/plain")})
        assert r.status_code == 200
        j = r.json()
        assert j["name"] == "my_report_final.txt" and Path(j["path"]).read_bytes() == b"data!"
        assert Path(j["path"]).parent == Path(tm.cwd).resolve() / "uploads"
        r2 = c.post("/api/v1/term/upload", headers=H, files={"file": ("my report (final).txt", b"v2", "text/plain")})
        assert r2.json()["name"] == "my_report_final-1.txt"          # never overwrites
        r3 = c.post("/api/v1/term/upload", headers=H, files={"file": ("../../etc/passwd", b"x", "text/plain")})
        assert Path(r3.json()["path"]).parent == Path(tm.cwd).resolve() / "uploads"
        listing = c.get("/api/v1/term/files", headers=H, params={"path": "uploads"}).json()
        assert {i["name"] for i in listing["items"]} >= {"my_report_final.txt", "my_report_final-1.txt"}
        d = c.get("/api/v1/term/files/download", headers=H, params={"path": "uploads/my_report_final.txt"})
        assert d.status_code == 200 and d.content == b"data!"
        z = c.get("/api/v1/term/files/download", headers=H, params={"path": "uploads"})
        names = zipfile.ZipFile(io.BytesIO(z.content)).namelist()
        assert z.status_code == 200 and "uploads/my_report_final.txt" in names
        for evil in ("../../etc/passwd", "/etc/passwd", "uploads/../../.."):
            assert c.get("/api/v1/term/files/download", headers=H, params={"path": evil}).status_code == 400
            assert c.get("/api/v1/term/files", headers=H, params={"path": evil}).status_code == 400
        os.symlink("/etc", Path(tm.cwd) / "link")
        assert c.get("/api/v1/term/files/download", headers=H, params={"path": "link/passwd"}).status_code == 400
        assert c.get("/api/v1/term/files/download").status_code == 401


def test_upload_types_the_path_into_the_running_terminal(tmp_path):
    c, mgr, tm = _client(tmp_path, FakeGitHubStore())
    with c, c.websocket_connect(f"/api/v1/term/ws?token={TOKEN}&cols=100&rows=30") as ws:
        got = b""
        while b"READY" not in got:
            m = ws.receive()
            got += m.get("bytes") or b""
        r = c.post("/api/v1/term/upload", headers=H, params={"type": "true"}, files={"file": ("pic.png", b"png", "image/png")})
        assert r.json()["typed"] is True
        want = (r.json()["path"] + " ").encode().hex()
        while f"GOT:{want}" not in got.decode("latin1"):
            m = ws.receive()
            got += m.get("bytes") or b""
        c.post("/api/v1/term/stop", headers=H)


def test_termfiles_helpers():
    assert termfiles.safe_name("a b/c d.txt") == "c_d.txt"
    assert termfiles.safe_name("") == "upload" and termfiles.safe_name("....") == "upload"
    assert termfiles.quote_for_terminal("/content/work/a.txt") == "/content/work/a.txt"
    assert termfiles.quote_for_terminal("/c/it's here") == "'/c/it'\\''s here'"
