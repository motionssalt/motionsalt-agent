import os
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from agyhost import pairing_card
from agyhost import tunnel as T
from agyhost import tunnel_diag as D

FAKE = str(Path(__file__).with_name("fake_tunnel_bin.py"))


class FakeClock:
    def __init__(self):
        self.t = 100.0
        self.sleeps = []

    def __call__(self):
        return self.t

    def sleep(self, secs):
        self.sleeps.append(secs)
        self.t += secs


class TunnelTests(unittest.TestCase):
    def test_default_chain_has_cloudflared_and_account_free_ssh_fallbacks(self):
        chain = T.default_chain("/usr/bin/cloudflared")
        keys = [s.key for s in chain]
        self.assertEqual(keys, ["cloudflared-http2", "cloudflared-quic", "pinggy", "localhost.run"])
        self.assertIn("pinggy", [s.provider for s in chain])
        self.assertIn("localhost.run", [s.provider for s in chain])

    def test_rate_limit_classification_and_retry_after(self):
        msg = "quick tunnel provisioning failed with status 429: [10000] Tunnelstore request failed"
        self.assertEqual(D.classify(msg, exit_code=1), D.RATE_LIMITED)
        self.assertEqual(D.classify("[10000] Tunnelstore request failed", exit_code=1), D.RATE_LIMITED)
        self.assertEqual(D.parse_retry_after("429 Retry-After: 45"), 45.0)

    def test_429_skips_quic_and_reaches_fallback(self):
        with tempfile.TemporaryDirectory() as d:
            count_file = Path(d) / "calls.txt"
            old_plan = os.environ.get("FAKE_CF_PLAN")
            old_count = os.environ.get("FAKE_CF_COUNT_FILE")
            os.environ["FAKE_CF_PLAN"] = "http2=429,quic=ok,pinggy=ok"
            os.environ["FAKE_CF_COUNT_FILE"] = str(count_file)
            try:
                strategies = [
                    T.Strategy("cloudflared-http2", "cloudflared", "Cloudflare (HTTP/2)",
                               lambda p: [sys.executable, FAKE, "--protocol", "http2"], T._CF_URL, wait=5, binary=FAKE),
                    T.Strategy("cloudflared-quic", "cloudflared", "Cloudflare (QUIC)",
                               lambda p: [sys.executable, FAKE, "--protocol", "quic"], T._CF_URL, wait=5, binary=FAKE),
                    T.Strategy("pinggy", "pinggy", "Pinggy",
                               lambda p: [sys.executable, FAKE, "free@a.pinggy.io"],
                               r"https://[a-z0-9-]+(?:\.[a-z0-9-]+)*\.(?:pinggy-free\.link|free\.pinggy\.(?:link|net))\b",
                               wait=5, stdin=True, reject_hosts=()),
                ]
                clk = FakeClock()
                tun = T.open_tunnel(
                    8000,
                    binary=FAKE,
                    strategies=strategies,
                    timeouts=T.Timeouts(url=5, reach=5, total=60, backoff_base=0.1, backoff_cap=0.2, rounds=2),
                    verify=lambda url, **kw: (True, "ok"),
                    sleep=clk.sleep,
                    clock=clk,
                    rng=lambda: 0.5,
                    have_ssh=True,
                )
                try:
                    self.assertEqual(tun.provider, "pinggy")
                    self.assertEqual(tun.url, "https://fake123.a.free.pinggy.link")
                    self.assertEqual([(a.label, a.kind) for a in tun.attempts], [("Cloudflare (HTTP/2)", D.RATE_LIMITED)])
                    called = count_file.read_text().splitlines()
                    self.assertEqual(called, ["http2", "pinggy"])  # QUIC was skipped
                finally:
                    tun.close()
            finally:
                if old_plan is None:
                    os.environ.pop("FAKE_CF_PLAN", None)
                else:
                    os.environ["FAKE_CF_PLAN"] = old_plan
                if old_count is None:
                    os.environ.pop("FAKE_CF_COUNT_FILE", None)
                else:
                    os.environ["FAKE_CF_COUNT_FILE"] = old_count

    def test_429_does_not_hammer_cloudflare_in_round_two(self):
        with tempfile.TemporaryDirectory() as d:
            count_file = Path(d) / "calls.txt"
            old_plan = os.environ.get("FAKE_CF_PLAN")
            old_count = os.environ.get("FAKE_CF_COUNT_FILE")
            os.environ["FAKE_CF_PLAN"] = "http2=429,quic=ok,pinggy=ok_second_try"
            os.environ["FAKE_CF_COUNT_FILE"] = str(count_file)
            try:
                strategies = [
                    T.Strategy("cloudflared-http2", "cloudflared", "Cloudflare (HTTP/2)",
                               lambda p: [sys.executable, FAKE, "--protocol", "http2"], T._CF_URL, wait=5, binary=FAKE),
                    T.Strategy("cloudflared-quic", "cloudflared", "Cloudflare (QUIC)",
                               lambda p: [sys.executable, FAKE, "--protocol", "quic"], T._CF_URL, wait=5, binary=FAKE),
                    T.Strategy("pinggy", "pinggy", "Pinggy",
                               lambda p: [sys.executable, FAKE, "free@a.pinggy.io"],
                               r"https://[a-z0-9-]+(?:\.[a-z0-9-]+)*\.(?:pinggy-free\.link|free\.pinggy\.(?:link|net))\b",
                               wait=5, stdin=True, reject_hosts=()),
                ]
                clk = FakeClock()
                tun = T.open_tunnel(
                    8000,
                    binary=FAKE,
                    strategies=strategies,
                    timeouts=T.Timeouts(url=5, reach=5, total=120, backoff_base=0.5, backoff_cap=2.0, rounds=2, rate_limit_cooldown=60.0),
                    verify=lambda url, **kw: (True, "ok"),
                    sleep=clk.sleep,
                    clock=clk,
                    rng=lambda: 0.5,
                    have_ssh=True,
                )
                try:
                    self.assertEqual(tun.provider, "pinggy")
                    called = count_file.read_text().splitlines()
                    # Round 1: http2 (429), pinggy (fail); Round 2: cloudflare skipped, pinggy (ok)
                    self.assertEqual(called, ["http2", "pinggy", "pinggy"])
                finally:
                    tun.close()
            finally:
                if old_plan is None:
                    os.environ.pop("FAKE_CF_PLAN", None)
                else:
                    os.environ["FAKE_CF_PLAN"] = old_plan
                if old_count is None:
                    os.environ.pop("FAKE_CF_COUNT_FILE", None)
                else:
                    os.environ["FAKE_CF_COUNT_FILE"] = old_count

    def test_429_cloudflared_only_respects_retry_after_cooldown(self):
        with tempfile.TemporaryDirectory() as d:
            count_file = Path(d) / "calls.txt"
            old_plan = os.environ.get("FAKE_CF_PLAN")
            old_count = os.environ.get("FAKE_CF_COUNT_FILE")
            os.environ["FAKE_CF_PLAN"] = "http2=429_retry_after"
            os.environ["FAKE_CF_COUNT_FILE"] = str(count_file)
            try:
                strategies = [
                    T.Strategy("cloudflared-http2", "cloudflared", "Cloudflare (HTTP/2)",
                               lambda p: [sys.executable, FAKE, "--protocol", "http2"], T._CF_URL, wait=5, binary=FAKE),
                ]
                clk = FakeClock()
                with self.assertRaises(D.TunnelFailure):
                    T.open_tunnel(
                        8000,
                        binary=FAKE,
                        strategies=strategies,
                        timeouts=T.Timeouts(url=5, reach=5, total=120, backoff_base=1.0, backoff_cap=2.0, rounds=2, rate_limit_cooldown=10.0),
                        verify=lambda url, **kw: (True, "ok"),
                        sleep=clk.sleep,
                        clock=clk,
                        rng=lambda: 0.5,
                        have_ssh=False,
                    )
                # Should have waited at least 25s (Retry-After: 25) before round 2!
                self.assertTrue(any(s >= 24.0 for s in clk.sleeps), f"sleeps={clk.sleeps}")
            finally:
                if old_plan is None:
                    os.environ.pop("FAKE_CF_PLAN", None)
                else:
                    os.environ["FAKE_CF_PLAN"] = old_plan
                if old_count is None:
                    os.environ.pop("FAKE_CF_COUNT_FILE", None)
                else:
                    os.environ["FAKE_CF_COUNT_FILE"] = old_count

    def test_registry_kills_stale_tunnel_processes_on_rerun(self):
        with tempfile.TemporaryDirectory() as d:
            reg = T.Registry(d)
            proc = subprocess.Popen(["sleep", "60"], start_new_session=True)
            try:
                reg.add(proc.pid, "sleep")
                killed = reg.kill_stale()
                self.assertEqual(killed, 1)
                proc.wait(timeout=5)
                self.assertIsNotNone(proc.poll())
                self.assertEqual(reg._read(), [])
            finally:
                if proc.poll() is None:
                    proc.kill()
                    proc.wait()

    def test_failure_card_shows_providers_tried_and_redacts_secrets(self):
        tok = "SECRETTOKEN12345"
        redact = D.Redactor([tok])
        attempts = [
            D.Attempt("cloudflared", "Cloudflare (HTTP/2)", D.RATE_LIMITED,
                      f"quick tunnel provisioning failed with status 429 Bearer {tok}", 4.2, False, 1),
            D.Attempt("pinggy", "Pinggy", D.NETWORK_BLOCKED,
                      "Connection closed by 1.2.3.4 port 443", 3.1, False, 255),
        ]
        card = pairing_card.failure_card(
            "Tunnel could not be opened",
            "All providers failed",
            "diag line",
            attempts=attempts,
            probe_lines=["DNS github.com: OK"],
            redact=redact,
        )
        self.assertIn('data-state="failed"', card)
        self.assertIn("Cloudflare (HTTP/2)", card)
        self.assertIn("rate limited", card)
        self.assertIn("Tunnelstore" if False else "quick tunnel provisioning failed with status 429", card)
        self.assertIn("Pinggy", card)
        self.assertIn("network blocked", card)
        self.assertIn("Connection closed by 1.2.3.4 port 443", card)
        self.assertNotIn(tok, card)

    def test_trycloudflare_uses_public_dns_first_to_avoid_negative_cache(self):
        from unittest import mock
        from agyhost import selfcheck

        calls = []
        def fake_probe(host, timeout=3.0):
            calls.append(("probe", host))
            return True, ["198.51.100.1"]

        def fake_via_ip(ip, parts, path, hdrs, timeout):
            calls.append(("via_ip", ip, parts.hostname, path, hdrs.get("Authorization")))
            return 200, '{"ok": true, "session_id": "s1"}', "public-dns"

        with mock.patch.object(T, "_public_dns_probe", side_effect=fake_probe), \
             mock.patch.object(T, "_get_via_ip", side_effect=fake_via_ip), \
             mock.patch("urllib.request.urlopen", side_effect=AssertionError("system DNS must not be queried first")):
            st, body = selfcheck._get("https://fresh-name.trycloudflare.com/api/v1/health", "tok", 5)
        self.assertEqual(st, 200)
        self.assertIn('"ok": true', body)
        self.assertEqual(calls[0], ("probe", "fresh-name.trycloudflare.com"))
        self.assertEqual(calls[1][0], "via_ip")

    def test_selfcheck_falls_back_to_public_dns_on_gaierror(self):
        import socket
        import urllib.error
        from unittest import mock
        from agyhost import selfcheck

        with mock.patch("urllib.request.urlopen", side_effect=urllib.error.URLError(socket.gaierror(-2, "Name or service not known"))), \
             mock.patch.object(T, "_public_dns", return_value=["198.51.100.2"]), \
             mock.patch.object(T, "_get_via_ip", return_value=(401, '{"error":{"code":"unauthorized"}}', "public-dns")):
            st, body = selfcheck._get("https://some-tunnel.free.pinggy.net/api/v1/health", "tok", 5)
        self.assertEqual(st, 401)
        self.assertTrue(T.is_our_401(st, body))


if __name__ == "__main__":
    unittest.main()
