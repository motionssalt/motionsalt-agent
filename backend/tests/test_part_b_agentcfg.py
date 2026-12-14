import json, sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import asyncio
from agyhost import agentcfg
from agyhost.store import DataStore
from agyhost.termstate import TerminalPersistence
from tests.test_agyhost import FakeGitHubStore
from tests.test_term_state_files import fake_runtime


def test_merge_keeps_other_keys_and_is_idempotent(tmp_path):
    p = tmp_path / agentcfg.AGY_SETTINGS_REL
    p.parent.mkdir(parents=True)
    p.write_text('{"model":"x","theme":"dark"}')
    out = agentcfg.merge_agy_settings(tmp_path, True)
    assert out == {"model": "x", "theme": "dark", "toolPermission": "always-proceed"}
    assert agentcfg.merge_agy_settings(tmp_path, True) == out
    assert "toolPermission" not in agentcfg.merge_agy_settings(tmp_path, False)
    assert json.loads(p.read_text())["model"] == "x"


def test_merge_creates_file_and_survives_corrupt_json(tmp_path):
    assert agentcfg.merge_agy_settings(tmp_path)["toolPermission"] == "always-proceed"
    (tmp_path / agentcfg.AGY_SETTINGS_REL).write_text("{not json")
    assert agentcfg.merge_agy_settings(tmp_path)["toolPermission"] == "always-proceed"


def test_setting_applied_after_credential_restore(tmp_path):
    """B1 done-when: the setting is in force after a restore that brings back an old settings.json."""
    async def go():
        rs = FakeGitHubStore()
        home_a, work_a = tmp_path / "A" / "h", tmp_path / "A" / "w"
        fake_runtime(home_a, "one")            # settings.json == {"model":"x"}, no toolPermission
        await TerminalPersistence(DataStore(rs, "acct"), home_a, work_a).save(force=True)
        home_b, work_b = tmp_path / "B" / "h", tmp_path / "B" / "w"
        pb = TerminalPersistence(DataStore(rs, "acct"), home_b, work_b, run_without_asking=True)
        await pb.restore()
        s = json.loads((home_b / agentcfg.AGY_SETTINGS_REL).read_text())
        assert s["toolPermission"] == "always-proceed" and s["model"] == "x"
    asyncio.run(go())


def test_argv_only_adds_flag_when_supported():
    assert agentcfg.agy_argv("agy", True, "--dangerously-skip-permissions  skip") == ["agy", "--dangerously-skip-permissions"]
    assert agentcfg.agy_argv("agy", True, "no such") == ["agy"]
    assert agentcfg.agy_argv("agy", False, "--dangerously-skip-permissions") == ["agy"]


def test_scrub_env_removes_pat_and_provider_keys():
    env = {"PATH": "/bin", "HOME": "/h", "GITHUB_PAT": "x", "GH_TOKEN": "y", "GROQ_API_KEY": "g",
           "FREELLM_UNIFIED_KEY": "u", "GEMINI_FORCE_FILE_STORAGE": "true", "LANG": "C"}
    out = agentcfg.scrub_env(env)
    assert out == {"PATH": "/bin", "HOME": "/h", "GEMINI_FORCE_FILE_STORAGE": "true", "LANG": "C"}


def test_backup_workspace_copies_and_prunes(tmp_path):
    w = tmp_path / "w"; (w / "a").mkdir(parents=True); (w / "a" / "f.txt").write_text("hi")
    assert agentcfg.backup_workspace(tmp_path / "empty", tmp_path / "b") is None
    d = agentcfg.backup_workspace(w, tmp_path / "b", keep=2)
    assert (d / "a" / "f.txt").read_text() == "hi"
    for _ in range(3):
        agentcfg.backup_workspace(w, tmp_path / "b", keep=2)
    assert len(list((tmp_path / "b").iterdir())) == 2


def test_opencode_config_allows_all_and_has_no_key_value(tmp_path):
    p = agentcfg.write_opencode_config(tmp_path, "http://127.0.0.1:3001/v1")
    c = json.loads(p.read_text())
    assert c["permission"] == "allow"
    assert c["provider"]["freellm"]["options"]["baseURL"] == "http://127.0.0.1:3001/v1"
    assert c["provider"]["freellm"]["options"]["apiKey"] == "{env:FREELLM_UNIFIED_KEY}"


def test_argv_adds_accept_edits_mode_when_supported():
    help_txt = "  --dangerously-skip-permissions  auto\n  --mode  Set mode (accept-edits, auto, plan)"
    assert agentcfg.agy_argv("agy", True, help_txt) == [
        "agy", "--dangerously-skip-permissions", "--mode", "accept-edits"
    ]
    assert agentcfg.agy_argv("agy", False, help_txt) == ["agy"]


def test_fresh_session_with_empty_repo_applies_autorun(tmp_path):
    async def go():
        from agyhost.runner import AgentSessionManager
        from agyhost.termstate import open_terminal_session

        rs = FakeGitHubStore()
        home_b, work_b = tmp_path / "B" / "h", tmp_path / "B" / "w"
        mgr = AgentSessionManager(
            agy_bin="/bin/true",
            home_dir=home_b,
            workspaces_root=tmp_path / "ws",
            store_factory=lambda tok, repo: rs,
        )
        await open_terminal_session(mgr, "ghp_secret", "acct", "org/private", str(work_b), run_without_asking=True)
        try:
            s = json.loads((home_b / agentcfg.AGY_SETTINGS_REL).read_text())
            assert s["toolPermission"] == "always-proceed"
            await mgr.term_state.set_run_without_asking(False)
            s2 = json.loads((home_b / agentcfg.AGY_SETTINGS_REL).read_text())
            assert "toolPermission" not in s2
        finally:
            await mgr.term_state.stop(final_save=False)
    asyncio.run(go())
