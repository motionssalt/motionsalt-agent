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
