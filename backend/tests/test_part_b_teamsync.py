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
