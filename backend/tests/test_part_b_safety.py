import asyncio
import json
import sys
from pathlib import Path
import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from agyhost import agentcfg, opencode, snap, terminal
from agyhost.github_store import DeletionRefused, ReleaseStore
from agyhost.runner import AgentSessionManager
from agyhost.store import DataStore


class BoomOnDelete:
    def request(self, method, url, **kwargs):
        if method == "DELETE":
            raise AssertionError(f"DELETE must never be called: {url}")
        class _Resp:
            status_code = 200
            text = "[]"
            def json(self):
                if "/releases?" in url:
                    return [{"id": 7, "tag_name": "a.victor.auth"}]
                return []
        return _Resp()


def test_release_deletion_refused_without_http_call():
    rs = ReleaseStore("o/r", "tok", session=BoomOnDelete())
    with pytest.raises(DeletionRefused):
        rs.delete_release({"id": 1, "tag_name": "a.x.auth"})
    with pytest.raises(DeletionRefused):
        DataStore(rs, "victor").purge_account()


def test_no_server_route_deletes_releases():
    src = (Path(__file__).resolve().parents[1] / "agyhost" / "server.py").read_text()
    assert "purge_account" not in src and "delete_release" not in src


def test_runner_and_opencode_env_and_workdir_scrub_secrets(monkeypatch, tmp_path):
    pat = "github_pat_secret1234567890"
    groq = "gsk_secret1234567890"
    google = "AIzaSySecretKey1234567890"
    monkeypatch.setenv("GITHUB_PAT", pat)
    monkeypatch.setenv("GROQ_API_KEY", groq)
    monkeypatch.setenv("OPENROUTER_API_KEY", "sk-or-secret123")
    monkeypatch.setenv("FREEAPI_CONFIG_JSON", json.dumps({"keys": [{"platform": "groq", "key": groq}]}))

    home = tmp_path / "home"
    ws = tmp_path / "ws"
    work = ws / "terminal"
    work.mkdir(parents=True)
    mgr = AgentSessionManager(agy_bin="agy", home_dir=home, workspaces_root=ws)
    mgr.pat = pat
    mgr.provider_keys = {"groq": groq, "google": google}

    env = mgr.env()
    assert "GITHUB_PAT" not in env
    assert "GROQ_API_KEY" not in env
    assert "OPENROUTER_API_KEY" not in env
    assert "FREEAPI_CONFIG_JSON" not in env
    assert env["AGY_CLI_FORCE_FILE_TOKEN_STORAGE"] == "1"

    oc_bin = tmp_path / "opencode"
    oc_bin.write_text("#!/bin/sh\necho 2.5.1\n")
    oc_bin.chmod(0o755)
    _, oc_env = opencode.prepare_launch(mgr, opencode_bin=str(oc_bin))
    term_env = terminal.agy_terminal_env(oc_env, extra_allow=("FREELLM_UNIFIED_KEY",))
    for v in term_env.values():
        assert pat not in v
        assert groq not in v
        assert google not in v
    assert "FREEAPI_CONFIG_JSON" not in term_env

    # Neither workdir nor home_dir contains PAT or provider keys on disk
    assert agentcfg.find_secrets_in_tree(work, [pat, groq, google]) == []
    assert agentcfg.find_secrets_in_tree(home, [pat, groq, google]) == []


def test_open_chat_backs_up_workspace_before_restore_overwrite(tmp_path):
    from tests.test_agyhost import FakeGitHubStore

    rs = FakeGitHubStore()
    ds = DataStore(rs, "victor")
    src_work = tmp_path / "src_work"
    src_work.mkdir()
    (src_work / "app.py").write_text("remote_version\n")
    tgz = snap.make_project_tgz(src_work)
    idx = ds.load_index()
    ds.put_part(idx, "c1", "chat.json", json.dumps({"title": "T", "events": []}).encode())
    ds.put_part(idx, "c1", "proj.tgz", Path(tgz).read_bytes())
    ds.save_index(idx)
    Path(tgz).unlink(missing_ok=True)

    ws_root = tmp_path / "workspaces"
    chat_work = ws_root / "c1"
    chat_work.mkdir(parents=True)
    (chat_work / "app.py").write_text("local_before_restore\n")
    (chat_work / "extra.txt").write_text("keep_backup\n")

    mgr = AgentSessionManager(
        agy_bin="/bin/true",
        home_dir=tmp_path / "home",
        workspaces_root=ws_root,
        store_factory=lambda tok, repo: rs,
    )
    mgr.data_store = ds

    class FakeAcp:
        async def load_session(self, *a):
            return {"models": {"availableModels": []}}
        async def new_session(self, *a):
            return {"sessionId": "s1", "models": {"availableModels": []}}

    async def fake_ensure_acp(workdir):
        return FakeAcp()

    mgr._ensure_acp = fake_ensure_acp
    asyncio.run(mgr.open_chat("c1"))

    assert (chat_work / "app.py").read_text() == "remote_version\n"
    backups = list((ws_root / ".backups" / "c1").iterdir())
    assert len(backups) == 1
    assert (backups[0] / "app.py").read_text() == "local_before_restore\n"
    assert (backups[0] / "extra.txt").read_text() == "keep_backup\n"
