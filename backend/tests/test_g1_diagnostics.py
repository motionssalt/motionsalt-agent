"""Diagnostics must not depend on reaching the backend through the app: the Colab cell shows process state,
backend log and self-check results, and the card has a Copy log button."""
import tempfile
import threading
import unittest
from pathlib import Path
from unittest import mock

from agyhost import colab, diaglog, pairing_card, selfcheck, statuspanel, tunnel as T
from agyhost.runner import AgentSessionManager
from tests.test_agyhost import _make_fake_agy


def _run(d, opener, **kw):
    fake_agy = d / "agy"
    _make_fake_agy(fake_agy)
    cards, panels = [], []
    colab.run(
        cards.append, state_dir=str(d), wait=False, agy_installer=lambda: str(fake_agy),
        ensure_binary=lambda: ("/fake/cf", "x"), opener=opener, update_panel=panels.append,
        manager_factory=lambda b: AgentSessionManager(agy_bin=b, home_dir=d / "h", workspaces_root=d / "w"),
        **kw)
    return cards, panels


class DiagnosticsTest(unittest.TestCase):
    def test_connected_shows_checks_log_and_copy_button_without_secrets(self):
        with tempfile.TemporaryDirectory() as d:
            def opener(port, **kw):
                return T.Tunnel(f"http://127.0.0.1:{port}", lambda: None, lambda: True, "fake", "Fake", lambda: ["cloudflared: registered"])
            cards, panels = _run(Path(d), opener, idle_recheck=0.2, public_attempts=2, public_delay=0.1)
            self.assertIn('data-state="connected"', cards[-1])
            panel = panels[-1]
            self.assertIn("Copy log", panel)
            for needle in ("web server thread alive: True", "accepting connections: True", "local port answers",
                           "public address answers", "still answers after", "backend log", "tunnel: fake alive: True"):
                self.assertIn(needle, panel)
            self.assertNotIn("MSA1.", panel)

    def test_connected_requires_terminal_websocket_check(self):
        with tempfile.TemporaryDirectory() as d:
            def opener(port, **kw):
                return T.Tunnel(f"http://127.0.0.1:{port}", lambda: None, lambda: True, "fake", "Fake", lambda: [])
            cards, panels = _run(Path(d), opener, idle_recheck=0, public_attempts=2, public_delay=0.1)
            self.assertIn("ok  terminal WebSocket works via fake", panels[-1])

    def test_websocket_failure_blocks_connected_card(self):
        with tempfile.TemporaryDirectory() as d:
            def opener(port, **kw):
                return T.Tunnel(f"http://127.0.0.1:{port}", lambda: None, lambda: True, "fake", "Fake", lambda: [])
            with mock.patch.object(selfcheck, "check_ws", return_value=(False, ["websocket: InvalidStatus: HTTP 400"])), \
                    mock.patch.object(selfcheck.time, "sleep", lambda s: None):
                cards, _ = _run(Path(d), opener, idle_recheck=0, public_attempts=2, public_delay=0.01)
            self.assertNotIn('data-state="connected"', "".join(cards))
            self.assertIn("not the live terminal connection", cards[-1])
            self.assertIn("FAIL websocket", cards[-1])

    def test_public_failure_card_has_stage_log_and_copy(self):
        with tempfile.TemporaryDirectory() as d:
            def opener(port, **kw):
                return T.Tunnel("http://127.0.0.1:1", lambda: None, lambda: True, "fake", "Fake", lambda: [])
            cards, panels = _run(Path(d), opener, idle_recheck=0, public_attempts=2, public_delay=0.01)
            last = cards[-1]
            self.assertIn('data-state="failed"', last)
            self.assertIn("did not pass its checks", last)
            self.assertIn("FAIL public address", last)
            self.assertIn("Copy log", last)
            self.assertIn("local port answers", last)  # local stage passed, so the fault is the tunnel side

    def test_local_failure_is_reported_before_any_tunnel(self):
        with tempfile.TemporaryDirectory() as d:
            opened = []
            with mock.patch.object(selfcheck, "check_local", return_value=(False, ["local health: HTTP 500 'boom'"])):
                cards, _ = _run(Path(d), lambda port, **kw: opened.append(port), idle_recheck=0)
            self.assertFalse(opened)
            self.assertIn("does not answer on this runtime", cards[-1])
            self.assertIn("FAIL local port", cards[-1])
            self.assertIn("Copy log", cards[-1])

    def test_snapshot_reports_dead_server_and_tunnel(self):
        log = diaglog.LogBuffer(["s3cr3t-token"])
        log.note("web server stopped: RuntimeError: boom s3cr3t-token", "ERROR")
        th = threading.Thread(target=lambda: None); th.start(); th.join()
        dead = T.Tunnel("https://x", lambda: None, lambda: False, "pinggy", "P", lambda: ["ssh: connection closed"])
        text = statuspanel.snapshot(holder={"thread": th, "server": None}, port=1, tunnel=dead, log=log, checks=["ok  x"])
        for needle in ("thread alive: False", "accepting connections: False", "tunnel: pinggy alive: False",
                       "ssh: connection closed", "last error:", "web server stopped"):
            self.assertIn(needle, text)
        self.assertNotIn("s3cr3t-token", text)

    def test_copy_button_present_on_panel(self):
        self.assertIn("Copy log", pairing_card.panel_card("a\nb"))
        self.assertIn("execCommand('copy')", pairing_card.panel_card("a"))


if __name__ == "__main__":
    unittest.main()
