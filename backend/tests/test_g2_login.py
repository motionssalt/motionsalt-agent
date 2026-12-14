import asyncio, os, sys
from pathlib import Path
import pytest
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from agyhost import login

FAKE = str(Path(__file__).with_name("fake_agy_strict.py"))

def run(coro):
    return asyncio.new_event_loop().run_until_complete(coro)

def env(tmp, mode="menu-only"):
    return {"HOME": str(tmp), "FAKE_AGY_MODE": mode}

def test_menu_flow_gets_link_then_signs_in(tmp_path):
    async def go():
        s = login.LoginSession(FAKE, env(tmp_path))
        url = await s.start(timeout=20)
        assert url.startswith("https://accounts.google.com/") and "state=fakestate" in url and "redirect_uri=" in url
        ok, err = await s.submit("4/0AGoodCode", timeout=20)
        assert ok, err
        assert (await login.status(FAKE, env(tmp_path)))[0]
        assert "4/0AGoodCode" not in " ".join(s.output)
    run(go())

def test_rejected_login_subcommand_is_not_what_we_run_first(tmp_path):
    """The failure on the phone: `agy login --no-browser` is read as a prompt. The menu route must work anyway."""
    async def go():
        s = login.LoginSession(FAKE, env(tmp_path, "menu-only"))
        await s.start(timeout=20)
        assert s.attempts == []  # first (menu) strategy succeeded; no rejected argument was tried
        await s.cancel()
    run(go())

def test_fallback_to_login_subcommand_when_menu_missing(tmp_path, monkeypatch):
    monkeypatch.setattr(login, "STRATEGIES", ((["--definitely-unknown"], False), (["login", "--no-browser"], False)))
    async def go():
        s = login.LoginSession(FAKE, env(tmp_path, "login-ok"))
        url = await s.start(timeout=20)
        assert "state=" in url
        assert any("Prompts are read only" in a for a in s.attempts)
        await s.cancel()
    run(go())

def test_all_strategies_rejected_gives_plain_error(tmp_path, monkeypatch):
    monkeypatch.setattr(login, "STRATEGIES", ((["login", "--no-browser"], False),))
    async def go():
        s = login.LoginSession(FAKE, env(tmp_path, "menu-only"))
        with pytest.raises(RuntimeError) as e:
            await s.start(timeout=10)
        assert "did not print a sign-in link" in str(e.value) and "Prompts are read only" in str(e.value)
    run(go())

def test_wrong_code_reports_google_rejection_and_stays_signed_out(tmp_path):
    async def go():
        s = login.LoginSession(FAKE, env(tmp_path))
        await s.start(timeout=20)
        ok, err = await s.submit("bad-code", timeout=20)
        assert not ok and "Google rejected that code" in err
        assert not (await login.status(FAKE, env(tmp_path)))[0]
    run(go())

def test_find_url_prefers_osc8_and_rejects_truncated():
    assert login.find_url("\x1b]8;;https://accounts.google.com/o?state=abc\x07Click\x1b]8;;\x07") == "https://accounts.google.com/o?state=abc"
    assert login.find_url("https://accounts.google.com/o?client_id=1&code_challenge=short") is None


def test_menu_with_cloud_project_option_picks_google_account(tmp_path):
    """Colab's menu offers 'Use a Google Cloud project' (seen on the phone); the plain Google sign-in must be chosen."""
    async def go():
        e = env(tmp_path); e["FAKE_MENU"] = "cloud-first"
        s = login.LoginSession(FAKE, e)
        url = await s.start(timeout=30)
        assert "state=fakestate" in url
        assert s.menu and "Cloud project" in s.menu[0]
        await s.cancel()
    run(go())

def test_menu_parsing_and_keys():
    items = login.parse_menu("Select login method:\n > 1. Use a Google Cloud project\n2. Continue with Google\n")
    assert items == {1: "Use a Google Cloud project", 2: "Continue with Google"}
    assert login.menu_keys(items) == b"\x1b[B\r"
    assert login.menu_keys({1: "Continue with Google", 2: "Use enterprise SSO"}) == b"\r"
    assert login.menu_keys({1: "Alpha", 2: "Beta"}) == b"\r"

def test_failure_message_includes_menu_seen(tmp_path, monkeypatch):
    monkeypatch.setattr(login, "STRATEGIES", (([], True),))
    async def go():
        e = env(tmp_path); e["FAKE_MENU"] = "cloud-first"
        monkeypatch.setattr(login, "menu_keys", lambda items: b"\r")  # wrong choice -> no link
        monkeypatch.setattr(login, "ROUTE_SECONDS", 6)
        s = login.LoginSession(FAKE, e)
        with pytest.raises(RuntimeError) as ex:
            await s.start(timeout=10)
        assert "[menu: 1. Use a Google Cloud project" in str(ex.value)
    run(go())


def test_first_run_model_confirm_screen_is_accepted(tmp_path):
    """Phone 08:26: after the code, agy showed 'enter Confirm / Gemini 4 Hydrogen · high' and we reported a failure."""
    async def go():
        e = env(tmp_path); e["FAKE_POST_LOGIN"] = "confirm"
        s = login.LoginSession(FAKE, e)
        await s.start(timeout=20)
        ok, err = await s.submit("4/0AGoodCode", timeout=30)
        assert ok, err
    run(go())

def test_navigation_hints_are_not_errors(tmp_path):
    assert not login.REJECT_RE.search("↑/↓ Navigate · enter ConfirmGemini 4 Hydrogen · high")
    assert login.REJECT_RE.search('oauth2: "invalid_grant"')


def test_status_works_when_login_subcommand_is_unsupported(tmp_path):
    """Colab agy answers `unexpected argument "login"`: signed-out must be judged without it, and sign-in must still finish."""
    async def go():
        e = env(tmp_path); e["FAKE_NO_LOGIN_CMD"] = "1"
        assert (await login.status(FAKE, e))[0] is False
        s = login.LoginSession(FAKE, e)
        await s.start(timeout=20)
        ok, err = await s.submit("4/0AGoodCode", timeout=30)
        assert ok, err
        assert (await login.status(FAKE, e))[0] is True
        with pytest.raises(RuntimeError) as ex:
            await login.LoginSession(FAKE, e).start(timeout=10)
        assert "Already signed in" in str(ex.value)
    run(go())

def test_onboarding_wizard_screens_before_menu_are_passed(tmp_path):
    async def go():
        e = env(tmp_path); e["FAKE_PRE_WIZARD"] = "1"
        s = login.LoginSession(FAKE, e)
        url = await s.start(timeout=30)
        assert "state=" in url
        await s.cancel()
    run(go())


def test_setup_screens_after_token_are_finished_before_agy_is_killed(tmp_path):
    """#3501 'no valid license' followed a sign-in whose first-run setup was cut short."""
    async def go():
        e = env(tmp_path); e["FAKE_POST_LOGIN"] = "late-wizard"
        s = login.LoginSession(FAKE, e)
        await s.start(timeout=20)
        ok, err = await s.submit("4/0AGoodCode", timeout=30)
        assert ok, err
        assert (tmp_path / ".gemini" / "onboarded").exists()
    run(go())
