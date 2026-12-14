"""G1 regression: session/init used swapped ReleaseStore args (GET /repos/<PAT> -> 404 -> HTTP 502,
which Cloudflare replaces with 'origin returned an invalid or incomplete response')."""
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from fastapi.testclient import TestClient  # noqa: E402

from agyhost import runner, selfcheck  # noqa: E402
from agyhost.diaglog import LogBuffer  # noqa: E402
from agyhost.github_store import ReleaseStore  # noqa: E402
from agyhost.runner import AgentSessionManager, parse_models_output  # noqa: E402
from agyhost.server import create_app  # noqa: E402

PAT = "github_pat_" + "A" * 30
TOKEN = "tok123"


class FakeResp:
    def __init__(self, status, payload):
        self.status_code, self._p, self.text = status, payload, str(payload)

    def json(self):
        return self._p


class FakeSession:
    def __init__(self, private=True):
        self.calls, self.private = [], private

    def request(self, method, url, headers=None, **kw):
        self.calls.append((method, url, (headers or {}).get("Authorization")))
        if url.endswith("/repos/motionssalt/motionsalt-agent-data"):
            return FakeResp(200, {"private": self.private})
        if "/releases" in url:
            return FakeResp(404, {"message": "Not Found"})
        return FakeResp(404, {"message": "Not Found"})


def make_client(session, tmp):
    class Store(ReleaseStore):
        def __init__(self, repo, token, **kw):
            super().__init__(repo, token, session=session, retries=1, sleep=lambda s: None)

    patcher = mock.patch.object(runner, "ReleaseStore", Store)
    patcher.start()
    mgr = AgentSessionManager(agy_bin="/bin/true", home_dir=tmp / "home", workspaces_root=tmp / "ws")
    log = LogBuffer([TOKEN])
    app = create_app(mgr, session_token=TOKEN, session_id="s1", log=log)
    return patcher, TestClient(app, raise_server_exceptions=False), log


class G1Test(unittest.TestCase):
    def test_default_factory_puts_repo_in_url_and_token_in_header(self):
        with tempfile.TemporaryDirectory() as d:
            sess = FakeSession(private=True)
            patcher, client, _ = make_client(sess, Path(d))
            try:
                client.post("/api/v1/session/init", json={"github_pat": PAT, "account_id": "a"},
                            headers={"Authorization": "Bearer " + TOKEN})
            finally:
                patcher.stop()
            first = sess.calls[0]
            self.assertEqual(first[1], "https://api.github.com/repos/motionssalt/motionsalt-agent-data")
            self.assertEqual(first[2], "Bearer " + PAT)
            self.assertNotIn(PAT, first[1])

    def test_github_failure_is_424_json_never_502_and_hides_pat(self):
        class Bad(FakeSession):
            def request(self, method, url, headers=None, **kw):
                return FakeResp(404, {"message": "Not Found " + PAT})
        with tempfile.TemporaryDirectory() as d:
            patcher, client, log = make_client(Bad(), Path(d))
            try:
                r = client.post("/api/v1/session/init", json={"github_pat": PAT, "account_id": "a"},
                                headers={"Authorization": "Bearer " + TOKEN})
            finally:
                patcher.stop()
            self.assertEqual(r.status_code, 424)
            self.assertTrue(r.headers["content-type"].startswith("application/json"))
            self.assertNotIn(PAT, r.text)
            self.assertNotIn(PAT, log.text())
            self.assertIn("data repository", r.json()["detail"])

    def test_any_502_504_from_a_handler_is_rewritten(self):
        with tempfile.TemporaryDirectory() as d:
            mgr = AgentSessionManager(agy_bin="/bin/true", home_dir=Path(d) / "h", workspaces_root=Path(d) / "w")
            app = create_app(mgr, session_token=TOKEN)

            @app.get("/api/v1/boom502")
            async def boom():
                from fastapi import HTTPException
                raise HTTPException(status_code=502, detail="x")

            @app.get("/api/v1/crash")
            async def crash():
                raise RuntimeError("kaput")

            c = TestClient(app, raise_server_exceptions=False)
            h = {"Authorization": "Bearer " + TOKEN}
            self.assertEqual(c.get("/api/v1/boom502", headers=h).status_code, 424)
            r = c.get("/api/v1/crash", headers=h)
            self.assertEqual(r.status_code, 500)
            self.assertIn("kaput", r.json()["detail"])
            self.assertIn("kaput", c.get("/api/v1/log", headers=h).json()["last_error"])

    def test_signed_out_models_output_is_not_a_model(self):
        for noise in ("Fetching available models...", "Fetching models\nNot logged in. Run agy login.", "Loading..."):
            self.assertEqual(parse_models_output(noise), [], noise)
        self.assertEqual([m["id"] for m in parse_models_output("gemini-3-pro  Gemini 3 Pro\nclaude-sonnet-4  Claude")],
                         ["gemini-3-pro", "claude-sonnet-4"])

    def test_selfcheck_detects_html_error_page(self):
        import http.server, threading

        class H(http.server.BaseHTTPRequestHandler):
            def do_GET(self):
                self.send_response(502)
                self.end_headers()
                self.wfile.write(b"<html>The origin web server returned an invalid or incomplete response</html>")

            def log_message(self, *a):
                pass
        srv = http.server.HTTPServer(("127.0.0.1", 0), H)
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        ok, problems = selfcheck.check_backend(f"http://127.0.0.1:{srv.server_port}", TOKEN, "s1", timeout=5)
        srv.shutdown()
        self.assertFalse(ok)
        self.assertTrue(any("health" in p for p in problems))

    def test_selfcheck_passes_on_real_app(self):
        import socket, threading, time, uvicorn
        with tempfile.TemporaryDirectory() as d:
            mgr = AgentSessionManager(agy_bin="/bin/true", home_dir=Path(d) / "h", workspaces_root=Path(d) / "w")
            app = create_app(mgr, session_token=TOKEN, session_id="s1")
            with socket.socket() as s:
                s.bind(("127.0.0.1", 0)); port = s.getsockname()[1]
            srv = uvicorn.Server(uvicorn.Config(app, host="127.0.0.1", port=port, log_level="warning"))
            threading.Thread(target=srv.run, daemon=True).start()
            for _ in range(50):
                if srv.started: break
                time.sleep(0.1)
            ok, problems = selfcheck.check_backend(f"http://127.0.0.1:{port}", TOKEN, "s1", timeout=15)
            srv.should_exit = True
            self.assertTrue(ok, problems)


if __name__ == "__main__":
    unittest.main()


def test_readiness_retries_then_succeeds():
    from agyhost import selfcheck
    calls = []

    def fake(base, tok, sid, timeout=20):
        calls.append(1)
        return (len(calls) >= 3), ([] if len(calls) >= 3 else ["health: URLError: Name or service not known"])

    slept = []
    ok, problems = selfcheck.check_backend_with_retry("https://x", "t", "s", attempts=5, delay=1, sleep=slept.append, check=fake)
    assert ok and not problems and len(calls) == 3 and slept == [1, 1]


def test_readiness_gives_up_with_last_problems():
    from agyhost import selfcheck
    ok, problems = selfcheck.check_backend_with_retry(
        "https://x", "t", "s", attempts=3, delay=0, sleep=lambda _s: None,
        check=lambda *a, **k: (False, ["health: HTTP 502 'x'"]))
    assert not ok and problems == ["health: HTTP 502 'x'"]
