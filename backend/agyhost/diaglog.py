"""In-memory, redacted backend log that the app can fetch (`GET /api/v1/log`) and copy."""
import collections
import logging
import re
import threading
import time

_TOKEN_RE = re.compile(r"(gh[pousr]_|github_pat_)[A-Za-z0-9_]{10,}")


class LogBuffer(logging.Handler):
    def __init__(self, secrets=(), maxlen=400):
        super().__init__(level=logging.INFO)
        self._secrets = [s for s in secrets if s]
        self._lines = collections.deque(maxlen=maxlen)
        self._lock = threading.Lock()
        self.last_error = ""

    def add_secret(self, s):
        if s and s not in self._secrets:
            self._secrets.append(s)

    def redact(self, text):
        text = str(text)
        for s in self._secrets:
            text = text.replace(s, "<secret>")
        return _TOKEN_RE.sub("<github-token>", text)

    def note(self, msg, level="INFO"):
        line = f"{time.strftime('%H:%M:%S')} {level} {self.redact(msg)}"[:600]
        with self._lock:
            self._lines.append(line)
            if level in ("ERROR", "CRITICAL"):
                self.last_error = line

    def emit(self, record):
        try:
            self.note(record.getMessage(), record.levelname)
        except Exception:  # noqa: BLE001
            pass

    def text(self, limit=200):
        with self._lock:
            return "\n".join(list(self._lines)[-limit:])


def attach(buf, names=("uvicorn.error", "uvicorn.access", "agyhost")):
    for n in names:
        lg = logging.getLogger(n)
        lg.setLevel(logging.INFO)
        if buf not in lg.handlers:
            lg.addHandler(buf)
    return buf
