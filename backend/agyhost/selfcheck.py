"""Readiness probe: call the backend the way the app does and require JSON, never an HTML/5xx page."""
import json
import time
import urllib.error
import urllib.request


def _get(url, token, timeout):
    req = urllib.request.Request(url, headers={"Authorization": "Bearer " + token, "User-Agent": "msa-selfcheck/1"})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return r.status, r.read(4096).decode("utf-8", "replace")
    except urllib.error.HTTPError as e:
        return e.code, e.read(4096).decode("utf-8", "replace")


def check_backend(base_url, token, session_id, timeout=20):
    """Return (ok, problems). Checks health (200, ok, same session), models and chats (JSON, <500)."""
    base = base_url.rstrip("/")
    problems = []
    try:
        code, body = _get(base + "/api/v1/health", token, timeout)
        data = json.loads(body) if body.lstrip().startswith("{") else {}
        if code != 200 or not data.get("ok") or data.get("session_id") != session_id:
            problems.append(f"health: HTTP {code} {body[:120]!r}")
    except Exception as e:  # noqa: BLE001
        problems.append(f"health: {type(e).__name__}: {e}")
    for path in ("/api/v1/models", "/api/v1/chats"):
        try:
            code, body = _get(base + path, token, timeout)
            if code >= 500 or not body.lstrip().startswith("{"):
                problems.append(f"{path}: HTTP {code} {body[:120]!r}")
        except Exception as e:  # noqa: BLE001
            problems.append(f"{path}: {type(e).__name__}: {e}")
    return (not problems), problems


def check_backend_with_retry(base_url, token, session_id, attempts=8, delay=4.0, timeout=20,
                             sleep=time.sleep, check=None):
    """A brand-new tunnel hostname can take several seconds to resolve/route. Retry transport-level
    and edge-error failures a bounded number of times before reporting the last problems."""
    check = check or check_backend
    problems = []
    for i in range(max(1, attempts)):
        ok, problems = check(base_url, token, session_id, timeout=timeout)
        if ok:
            return True, []
        if i + 1 < attempts:
            sleep(delay)
    return False, problems


def check_local(port, token, session_id, attempts=10, delay=0.5, timeout=5, sleep=time.sleep):
    """Call the web server on loopback, bypassing the tunnel. Separates 'server is broken' from 'tunnel is broken'."""
    problems = []
    for i in range(max(1, attempts)):
        problems = []
        try:
            code, body = _get(f"http://127.0.0.1:{port}/api/v1/health", token, timeout)
            data = json.loads(body) if body.lstrip().startswith("{") else {}
            if code == 200 and data.get("ok") and data.get("session_id") == session_id:
                return True, []
            problems.append(f"local health: HTTP {code} {body[:120]!r}")
        except Exception as e:  # noqa: BLE001
            problems.append(f"local health: {type(e).__name__}: {e}")
        if i + 1 < attempts:
            sleep(delay)
    return False, problems


def check_after_idle(base_url, token, session_id, idle=7.0, timeout=20, sleep=time.sleep, check=None):
    """Wait past a typical keep-alive window, then ask again. A stale pooled connection between the tunnel
    client and this server shows up here instead of on the person's first tap."""
    sleep(idle)
    check = check or check_backend
    ok, problems = check(base_url, token, session_id, timeout=timeout)
    return ok, ([f"after {idle:.0f}s idle: {p}" for p in problems] if not ok else [])


def check_ws(base_url, token, session_id, timeout=15):
    """WebSocket upgrade through the same address the app will use. Returns (ok, problems)."""
    try:
        from websockets.sync.client import connect
    except Exception as e:  # noqa: BLE001
        return False, [f"websocket client unavailable: {e}"]
    ws_url = base_url.rstrip("/").replace("https://", "wss://", 1).replace("http://", "ws://", 1)
    try:
        with connect(f"{ws_url}/api/v1/term/ws?probe=1&token={token}", open_timeout=timeout, close_timeout=3,
                     additional_headers={"User-Agent": "msa-selfcheck/1"}) as ws:
            import json as _json
            msg = _json.loads(ws.recv(timeout=timeout))
        if not msg.get("ok") or msg.get("session_id") != session_id:
            return False, [f"websocket probe answered {str(msg)[:120]!r}"]
        return True, []
    except Exception as e:  # noqa: BLE001
        return False, [f"websocket: {type(e).__name__}: {str(e)[:160]}"]


def check_ws_with_retry(base_url, token, session_id, attempts=4, delay=3.0, sleep=time.sleep, check=None):
    check = check or check_ws
    problems = []
    for i in range(max(1, attempts)):
        ok, problems = check(base_url, token, session_id)
        if ok:
            return True, []
        if i + 1 < attempts:
            sleep(delay)
    return False, problems
