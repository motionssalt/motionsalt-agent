import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from agyhost.teamsync import TeamSync, scan
from tests.test_agyhost import FakeGitHubStore


def mk(rs, tmp, name, who, t=[1000.0]):
    return TeamSync(rs, "proj", name, who, tmp / name / "work", tmp / name / "state", clock=lambda: t[0])


def write(ts, rel, text):
    p = ts.workdir / rel; p.parent.mkdir(parents=True, exist_ok=True); p.write_text(text)


def read_all(ts):
    return {k: (ts.workdir / k).read_text() for k in scan(ts.workdir)}


def test_two_runtimes_lose_nothing(tmp_path):
    rs = FakeGitHubStore()
    a, b = mk(rs, tmp_path, "rt-a", "Ann"), mk(rs, tmp_path, "rt-b", "Bob")
    write(a, "shared.py", "v0\n"); write(a, "a_only.txt", "A")
    a.sync(); b.sync()
    assert read_all(b) == {"shared.py": "v0\n", "a_only.txt": "A"}
    # both edit while the other is offline: same file differently, plus one new file each
    write(a, "shared.py", "from-ann\n"); write(a, "new_a.txt", "na")
    write(b, "shared.py", "from-bob\n"); write(b, "new_b.txt", "nb")
    ra = a.sync()                      # Ann saves first
    rb = b.sync()                      # Bob saves second: must not clobber Ann
    assert rb["conflicts"] and rb["backup"]
    ra2 = a.sync()                     # Ann picks everything up
    for ts in (a, b):
        got = read_all(ts)
        assert got["new_a.txt"] == "na" and got["new_b.txt"] == "nb" and got["a_only.txt"] == "A"
        texts = {v for k, v in got.items() if k.startswith("shared.py")}
        assert texts == {"from-ann\n", "from-bob\n"}               # both versions kept
    # converged: a further sync changes nothing and a third runtime restores the latest state
    a.sync(); b.sync()                 # settle: a conflict copy may take one more round to reach everyone
    assert not a.sync()["pushed"] and not b.sync()["pushed"]
    c = mk(rs, tmp_path, "rt-c", "Cy"); c.sync()
    assert read_all(c) == read_all(a) == read_all(b)


def test_simultaneous_same_revision_saves_are_both_kept(tmp_path):
    """Both runtimes read the same head and publish revision 2 before seeing each other."""
    rs = FakeGitHubStore()
    a, b = mk(rs, tmp_path, "rt-a", "Ann"), mk(rs, tmp_path, "rt-b", "Bob")
    write(a, "base.txt", "0"); a.sync(); b.sync()
    write(a, "x.txt", "ann"); write(b, "y.txt", "bob")
    a.sync(); b.sync()
    # a revision-2 head from each? B saw A's rev 2 already here, so force a true race:
    rs2 = FakeGitHubStore()
    a, b = mk(rs2, tmp_path, "r-a", "Ann"), mk(rs2, tmp_path, "r-b", "Bob")
    write(a, "base.txt", "0"); a.sync(); b.sync()
    write(a, "x.txt", "ann"); write(b, "y.txt", "bob")
    orig = b._heads
    b._heads = lambda: orig() if not hasattr(b, "_seen") else orig()    # B reads before A publishes
    heads_before = b._heads()
    a.sync()
    b._heads = lambda: heads_before
    b.sync()                           # publishes rev 2 as well: two heads at rev 2
    b._heads = orig
    assert len(a._heads()) == 2
    a.sync(); b.sync()
    for ts in (a, b):
        assert read_all(ts) == {"base.txt": "0", "x.txt": "ann", "y.txt": "bob"}


def test_deletes_propagate_and_edit_beats_delete(tmp_path):
    rs = FakeGitHubStore()
    a, b = mk(rs, tmp_path, "rt-a", "Ann"), mk(rs, tmp_path, "rt-b", "Bob")
    write(a, "f.txt", "1"); write(a, "g.txt", "1"); a.sync(); b.sync()
    (a.workdir / "f.txt").unlink(); write(b, "g.txt", "edited")
    a.sync(); (a.workdir / "g.txt").unlink(); a.sync()
    b.sync()
    got = read_all(b)
    assert "f.txt" not in got and got["g.txt"] == "edited"       # delete applied; edit survives a delete


def test_presence_shows_other_active_people(tmp_path):
    t = [1000.0]
    rs = FakeGitHubStore()
    a, b = mk(rs, tmp_path, "rt-a", "Ann", t), mk(rs, tmp_path, "rt-b", "Bob", t)
    a.heartbeat(); b.heartbeat()
    assert [p["who"] for p in a.peers()] == ["Bob"]
    t[0] += 500
    assert a.peers() == []
    b.heartbeat(); assert [p["who"] for p in a.peers()] == ["Bob"]
    b.leave(); assert a.peers() == []


def test_two_live_runtimes_share_state_presence_and_lose_nothing_end_to_end(tmp_path):
    """End-to-end B7 test across two simulated Colab runtimes via FastAPI routes + 3rd runtime restore."""
    import os
    from fastapi.testclient import TestClient
    from agyhost import teamkeys, terminal
    from agyhost.runner import AgentSessionManager
    from agyhost.server import create_app
    from tests.test_term_state_files import fake_runtime

    rs = FakeGitHubStore()
    pat = "github_pat_team_secret"
    # Pre-seed team.keys so both runtimes receive shared provider keys
    teamkeys.sync_team_keys(rs, {"groq": {"key": "gsk_team_shared", "updated_at": 100, "deleted": False}})

    def mk_runtime(tag: str):
        base = tmp_path / tag
        base.mkdir(parents=True, exist_ok=True)
        mgr = AgentSessionManager(
            agy_bin="/bin/true",
            home_dir=base / "home",
            workspaces_root=base / "ws",
            store_factory=lambda tok, repo: rs,
        )
        tm = terminal.TerminalManager(
            lambda: [sys.executable, str(Path(__file__).with_name("fake_tui.py"))],
            lambda: {"PATH": os.environ["PATH"], "HOME": str(base / "home")},
            str(base / "work"),
            state_dir=str(base / "state"),
            use_tmux=False,
        )
        mgr.terminal = tm
        return TestClient(create_app(mgr, "tok-" + tag, "sid-" + tag, terminal=tm)), mgr, tm, {"Authorization": f"Bearer tok-{tag}"}

    c1, mgr1, tm1, h1 = mk_runtime("rt1")
    c2, mgr2, tm2, h2 = mk_runtime("rt2")
    with c1:
        r1 = c1.post("/api/v1/term/session", headers=h1, json={
            "github_pat": pat, "account_id": "acct-victor", "teammate": "Victor",
            "data_repo": "motionssalt/motionsalt-agent-data", "agent": "opencode",
        })
        assert r1.status_code == 200
        assert mgr1.provider_keys.get("groq") == "gsk_team_shared"
        fake_runtime(mgr1.home_dir, "team-login")
        # Add an OpenCode session file too
        oc_sess = mgr1.home_dir / ".local" / "share" / "opencode" / "storage" / "session"
        oc_sess.mkdir(parents=True, exist_ok=True)
        (oc_sess / "s1.json").write_text('{"id":"s1"}')
        Path(tm1.cwd, "app.py").write_text("base\n")
        Path(tm1.cwd, "notes.txt").write_text("from-r1\n")
        s1 = c1.post("/api/v1/term/persist/save", headers=h1)
        assert s1.status_code == 200 and s1.json()["saved"]["auth"] == "saved"

        with c2:
            # Second teammate has their own phone Colab account_id, same private data repo
            r2 = c2.post("/api/v1/term/session", headers=h2, json={
                "github_pat": pat, "account_id": "acct-sarah", "teammate": "Sarah",
                "data_repo": "motionssalt/motionsalt-agent-data", "agent": "opencode",
            })
            assert r2.status_code == 200
            j2 = r2.json()
            assert j2["restored"]["auth"] >= 3 and j2["restored"]["work"] >= 2
            assert "rt-team-login" in (mgr2.home_dir / ".gemini/antigravity-cli/antigravity-oauth-token").read_text()
            assert (mgr2.home_dir / ".local/share/opencode/storage/session/s1.json").is_file()
            assert Path(tm2.cwd, "app.py").read_text() == "base\n"
            assert mgr2.provider_keys.get("groq") == "gsk_team_shared"

            # Both runtimes see each other as active teammates
            p1 = c1.get("/api/v1/term/persist", headers=h1, params={"refresh": "true"}).json()
            p2 = c2.get("/api/v1/term/persist", headers=h2, params={"refresh": "true"}).json()
            assert any(p["who"] == "Sarah" for p in p1["peers"])
            assert any(p["who"] == "Victor" for p in p2["peers"])

            # Concurrent edits on both runtimes: same file differently + one unique file each
            Path(tm1.cwd, "app.py").write_text("victor-edit\n")
            Path(tm1.cwd, "victor_only.txt").write_text("V")
            Path(tm2.cwd, "app.py").write_text("sarah-edit\n")
            Path(tm2.cwd, "sarah_only.txt").write_text("S")

            assert c1.post("/api/v1/term/persist/save", headers=h1).status_code == 200
            sv2 = c2.post("/api/v1/term/persist/save", headers=h2).json()
            assert sv2["status"]["conflicts"]  # conflict copy reported to UI
            assert c1.post("/api/v1/term/persist/save", headers=h1).status_code == 200
            assert c2.post("/api/v1/term/persist/save", headers=h2).status_code == 200

            for workdir in (tm1.cwd, tm2.cwd):
                assert Path(workdir, "victor_only.txt").read_text() == "V"
                assert Path(workdir, "sarah_only.txt").read_text() == "S"
                app_variants = {p.read_text() for p in Path(workdir).glob("app.py*")}
                assert app_variants == {"victor-edit\n", "sarah-edit\n"}

    # After c1 closes/stops, c3 restores latest state and c1 is no longer active
    import asyncio
    asyncio.run(mgr1.term_state.stop(final_save=False))
    c3, mgr3, tm3, h3 = mk_runtime("rt3")
    with c3:
        r3 = c3.post("/api/v1/term/session", headers=h3, json={
            "github_pat": pat, "account_id": "acct-cy", "teammate": "Cy",
            "data_repo": "motionssalt/motionsalt-agent-data",
        })
        assert r3.status_code == 200
        j3 = r3.json()
        assert Path(tm3.cwd, "victor_only.txt").read_text() == "V"
        assert Path(tm3.cwd, "sarah_only.txt").read_text() == "S"
        assert {p.read_text() for p in Path(tm3.cwd).glob("app.py*")} == {"victor-edit\n", "sarah-edit\n"}
        assert not any(p["who"] == "Victor" for p in j3["peers"])
