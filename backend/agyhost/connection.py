"""Connection code: ``MSA1.`` + base64url(JSON {"v":1,"url","token","id"}).

The notebook card shows it; the Android app reads it from the Colab page and parses it
with the same rules (see backend/tests/vectors/connection_codes.json)."""
import base64
import json
import re

PREFIX = "MSA1."
_CODE_RE = re.compile(r"MSA1\.[A-Za-z0-9_\-]+")


class ConnectionCodeError(ValueError):
    pass


def _b64e(raw: bytes) -> str:
    return base64.urlsafe_b64encode(raw).decode("ascii").rstrip("=")


def _b64d(s: str) -> bytes:
    s = s.strip()
    return base64.urlsafe_b64decode(s + "=" * (-len(s) % 4))


def encode_code(url: str, token: str, session_id: str) -> str:
    payload = {"v": 1, "url": url, "token": token, "id": session_id}
    return PREFIX + _b64e(json.dumps(payload, separators=(",", ":")).encode("utf-8"))


def extract_code(text: str) -> str:
    if not text or not text.strip():
        raise ConnectionCodeError("empty input")
    for candidate in (text.strip(), re.sub(r"\s+", "", text)):
        m = _CODE_RE.search(candidate)
        if m:
            return m.group(0)
    raise ConnectionCodeError("no MSA1 connection code found")


def decode_code(text: str) -> dict:
    code = extract_code(text)
    try:
        data = json.loads(_b64d(code[len(PREFIX):]).decode("utf-8"))
    except Exception as e:  # noqa: BLE001
        raise ConnectionCodeError(f"code is not valid base64/JSON: {e}") from e
    if not isinstance(data, dict) or data.get("v") != 1:
        raise ConnectionCodeError("unsupported code version")
    for k in ("url", "token", "id"):
        if not isinstance(data.get(k), str) or not data[k]:
            raise ConnectionCodeError(f"missing field: {k}")
    if not re.match(r"^https?://[^\s/]+", data["url"]):
        raise ConnectionCodeError("url is not http(s)")
    return {"v": 1, "url": data["url"].rstrip("/"), "token": data["token"], "id": data["id"]}
