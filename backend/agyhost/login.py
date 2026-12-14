"""Sign in to Antigravity by driving the real `agy` through a pseudo-terminal.

Real agy (1.5.30) shows an interactive menu when started with no arguments and signed out
("Continue with Google" / "Use enterprise SSO"). Choosing Google prints a hard-wrapped accounts.google.com URL and then
waits for an authorization code. Some builds reject `agy login ...` ("Prompts are read only from -p/--print ...")
because they read unknown arguments as a prompt, so the plain-menu route is tried first and `login --no-browser` second.
Nothing here logs the typed code or any credential."""
import asyncio
import os
import pty
import re
import signal
import struct
import fcntl
import termios
from pathlib import Path

URL_RE = re.compile(r"https://accounts\.google\.com/\S+")
ANSI_RE = re.compile(r"\x1b\][^\x07\x1b]*(?:\x07|\x1b\\)|\x1b\[[0-9;?<>=$ ]*[A-Za-z~]|\x1b[()][A-Za-z0-9]|\x1b[=>M78]")
OSC8_RE = re.compile(r"\x1b\]8;[^;\x07\x1b]*;(https://[^\x07\x1b]+)(?:\x07|\x1b\\)")
ROUTE_SECONDS = 20
REJECT_RE = re.compile(r"invalid_grant|state mismatch|token exchange failed|authentication failed|invalid code|oauth2?:", re.I)
CONFIRM_RE = re.compile(r"enter\s*confirm|\[next\]|press enter to continue", re.I)
COLS = 4000  # wide enough that the URL is never hard-wrapped

# Strategies, in order. Each is (argv, needs_menu_enter).
STRATEGIES = (([], True), (["login", "--no-browser"], False))


MENU_ITEM_RE = re.compile(r"^[ \t]*(?:[>\u276f\u203a][ \t]*)?(\d+)\.[ \t]+(\S.*?)[ \t]*$", re.M)
_NOT_GOOGLE_SIGNIN = re.compile(r"cloud project|enterprise|sso|workforce|vertex|api key", re.I)


def parse_menu(text: str) -> dict:
    """{number: label} of a numbered menu in the cleaned terminal text (later redraws win)."""
    return {int(n): label for n, label in MENU_ITEM_RE.findall(text)}


def menu_keys(items: dict) -> bytes:
    """Keystrokes that pick the plain Google account sign-in; the highlighted item at start is the first one."""
    order = sorted(items)
    target = next((n for n in order if re.search("google", items[n], re.I) and not _NOT_GOOGLE_SIGNIN.search(items[n])), order[0])
    return b"\x1b[B" * order.index(target) + b"\r"


def clean(raw: str) -> str:
    return ANSI_RE.sub("", raw).replace("\r", "\n")


def find_url(raw: str):
    """URL from an OSC-8 hyperlink or from plain text; only a complete OAuth URL (has state=) is accepted."""
    for m in OSC8_RE.finditer(raw):
        if "accounts.google.com" in m.group(1) and "state=" in m.group(1):
            return m.group(1)
    for m in URL_RE.finditer(clean(raw)):
        if "state=" in m.group(0):
            return m.group(0)
    return None


class LoginSession:
    def __init__(self, agy="agy", env=None):
        self.agy, self.env = agy, env or {}
        self.pid = None
        self.fd = None
        self.url = None
        self.raw = ""
        self.output = []
        self.error = None
        self.done = asyncio.Event()
        self.ok = False
        self.attempts = []
        self.menu = []
        self._code = ""
        self._timeout = None

    # ---- process plumbing -------------------------------------------------
    def _spawn(self, argv):
        from .agentcfg import scrub_env
        env = dict(os.environ)
        env.update(self.env)
        env = scrub_env(env)
        env.update({"TERM": "xterm-256color", "COLUMNS": str(COLS), "LINES": "50", "NO_COLOR": "1"})
        pid, fd = pty.fork()
        if pid == 0:
            try:
                os.environ.clear()
                os.environ.update(env)
                os.execv(self.agy, [self.agy, *argv])
            finally:
                os._exit(127)
        fcntl.ioctl(fd, termios.TIOCSWINSZ, struct.pack("HHHH", 50, COLS, 0, 0))
        self.pid, self.fd = pid, fd
        self.raw = ""

    async def _pump(self, seconds):
        """Read whatever the child printed for up to `seconds` (returns early on EOF)."""
        loop = asyncio.get_running_loop()
        end = loop.time() + seconds
        while loop.time() < end:
            data = await self._read_some()
            if data is None:
                return False
            await asyncio.sleep(0.1)
        return True

    async def _read_some(self):
        import select
        try:
            r, _, _ = select.select([self.fd], [], [], 0)
            if r:
                d = os.read(self.fd, 65536)
                if not d:
                    return None
                self.raw += d.decode("utf-8", "replace")
                self.raw = self.raw[-200000:]
                return d
        except OSError:
            return None
        return b""

    def _alive(self):
        if self.pid is None:
            return False
        try:
            pid, _ = os.waitpid(self.pid, os.WNOHANG)
            return pid == 0
        except ChildProcessError:
            return False

    def _kill(self):
        if self.pid:
            try:
                os.kill(self.pid, signal.SIGKILL)
                os.waitpid(self.pid, 0)
            except (ProcessLookupError, ChildProcessError):
                pass
        if self.fd is not None:
            try:
                os.close(self.fd)
            except OSError:
                pass
        self.pid = self.fd = None

    def _tail(self):
        lines = [l.strip() for l in clean(self.raw).split("\n") if l.strip()]
        return [l[-300:] for l in lines[-6:]]

    # ---- public API -------------------------------------------------------
    async def start(self, timeout=30):
        if await status_ok(self.agy, self.env):
            raise RuntimeError("Already signed in to Antigravity. Reconnect to load your models.")
        loop = asyncio.get_running_loop()
        deadline = loop.time() + timeout
        for argv, needs_menu in STRATEGIES:
            self._spawn(argv)
            label = "agy " + " ".join(argv)
            sent_enter = False
            onboard = 0
            route_end = min(deadline, loop.time() + ROUTE_SECONDS)
            while loop.time() < route_end:
                data = await self._read_some()
                text = clean(self.raw)
                url = find_url(self.raw)
                if url:
                    self.url = url
                    self.output = self._tail()
                    self._timeout = asyncio.create_task(self._expire(600))
                    return url
                items = parse_menu(text) if needs_menu and not sent_enter else {}
                if len(items) >= 2 and re.search(r"select|navigate", text, re.I):
                    await asyncio.sleep(0.4)  # let the menu finish drawing
                    items = parse_menu(clean(self.raw))
                    self.menu = [f"{n}. {items[n]}" for n in sorted(items)]
                    os.write(self.fd, menu_keys(items))
                    sent_enter = True
                if not items and not sent_enter and onboard < 8 and len(CONFIRM_RE.findall(text)) > onboard:
                    onboard += 1  # first-run screens ("[Next]", "enter Confirm") sit in front of the login menu
                    os.write(self.fd, b"\r")
                    await asyncio.sleep(1.0)
                if data is None or not self._alive():
                    break
                await asyncio.sleep(0.15)
            menu = f" [menu: {' / '.join(self.menu)}]" if self.menu else ""
            self.attempts.append(f"{label}{menu}: " + " | ".join(self._tail()[-3:])[:250])
            self._kill()
        raise RuntimeError("agy did not print a sign-in link. Tried: " + " ; ".join(self.attempts)[-900:])

    async def _expire(self, secs):
        await asyncio.sleep(secs)
        await self.cancel()

    async def submit(self, code, timeout=90):
        if self.pid is None or not self._alive():
            raise RuntimeError("sign-in is not waiting for a code. Start it again.")
        code = code.strip()
        self._code = code
        mark = len(self.raw)
        os.write(self.fd, code.encode() + b"\r")
        loop = asyncio.get_running_loop()
        end = loop.time() + timeout
        confirms = 0
        last_status = 0.0
        while loop.time() < end:
            data = await self._read_some()
            fresh = clean(self.raw[mark:]).replace(code, "[code]") if code else clean(self.raw[mark:])
            lines = [l for l in fresh.split("\n") if l.strip()]
            if REJECT_RE.search(fresh):
                self.error = _friendly(lines)
                self._kill()
                return False, self.error
            # Post-login first-run screens (e.g. "enter Confirm" for the default model): accept the default.
            if confirms < 8 and len(CONFIRM_RE.findall(fresh)) > confirms:
                confirms += 1
                os.write(self.fd, b"\r")
                await asyncio.sleep(1.5)
                continue
            if loop.time() - last_status >= 2.0:
                last_status = loop.time()
                if await status_ok(self.agy, self.env):
                    self.ok = True
                    await self._settle()
                    self._kill()
                    self.done.set()
                    return True, None
            if data is None or not self._alive():
                if await status_ok(self.agy, self.env):
                    self.ok = True
                    self.done.set()
                    return True, None
                self.error = _friendly(lines)
                return False, self.error
            await asyncio.sleep(0.5)
        self.error = "Google did not confirm in time. Last screen: " + " | ".join(self._tail()[-3:])[:300]
        await self.cancel()
        return False, self.error

    async def _settle(self, max_seconds=15, quiet_seconds=3.0):
        """The token is saved before agy's first-run setup ("[Next]", "enter Confirm") finishes. Killing agy there left
        an account that answers "no valid license (#3501)", so walk the setup screens to the end first."""
        loop = asyncio.get_running_loop()
        end = loop.time() + max_seconds
        quiet_since = loop.time()
        seen = len(CONFIRM_RE.findall(clean(self.raw)))
        presses = 0
        while loop.time() < end and self._alive() and presses < 8:
            data = await self._read_some()
            if data is None:
                return
            if data:
                quiet_since = loop.time()
            n = len(CONFIRM_RE.findall(clean(self.raw)))
            if n > seen:
                seen = n
                presses += 1
                os.write(self.fd, b"\r")
                quiet_since = loop.time()
                await asyncio.sleep(1.0)
            elif loop.time() - quiet_since >= quiet_seconds:
                return
            await asyncio.sleep(0.3)

    async def cancel(self):
        if self._timeout:
            self._timeout.cancel()
        self._kill()
        self.done.set()


def _friendly(lines):
    text = " ".join(lines[-6:])
    if "invalid_grant" in text:
        return "Google rejected that code. Sign in again and paste the new code."
    if "state mismatch" in text.lower():
        return "Sign-in failed: that callback link does not belong to this sign-in attempt. Tap Get sign-in link again."
    return "Sign-in failed: " + (lines[-1] if lines else "unknown error")[:200]


UNSUPPORTED_RE = re.compile(r"unexpected argument|Prompts are read only", re.I)
MODEL_LINE_RE = re.compile(r"^[A-Za-z][\w.\-]*\s{2,}\S", re.M)


def creds_present(env=None) -> bool:
    """A saved OAuth/token file under ~/.gemini (agy runs with file token storage)."""
    home = Path((env or {}).get("HOME") or os.environ.get("HOME") or Path.home()) / ".gemini"
    if not home.exists():
        return False
    for dirpath, dirnames, filenames in os.walk(home):
        if len(Path(dirpath).relative_to(home).parts) >= 3:
            dirnames[:] = []
            continue
        dirnames[:] = [d for d in dirnames if d not in ("log", "logs", "cache", "builtin", "conversations", "brain")]
        for fn in filenames:
            if re.search(r"oauth|token", fn, re.I) and not fn.endswith((".log", ".db")):
                p = Path(dirpath) / fn
                if p.is_file() and p.stat().st_size > 20:
                    return True
    return False


async def _run(agy, env, *args, timeout=30):
    from .agentcfg import scrub_env
    e = dict(os.environ)
    e.update(env or {})
    e = scrub_env(e)
    p = await asyncio.create_subprocess_exec(agy, *args, stdout=asyncio.subprocess.PIPE,
                                             stderr=asyncio.subprocess.STDOUT, env=e, stdin=asyncio.subprocess.DEVNULL)
    try:
        out, _ = await asyncio.wait_for(p.communicate(), timeout)
    except asyncio.TimeoutError:
        try:
            p.kill()
        except ProcessLookupError:
            pass
        return None, "timed out"
    return p.returncode, out.decode("utf-8", "replace").strip()[:600]


async def _run_status(agy, env):
    """`agy login --status`; some builds (seen on Colab) reject `login` as an unexpected argument, so then judge by
    `agy models` (real model lines) and by a saved token file."""
    rc, out = await _run(agy, env, "login", "--status")
    if rc is None:
        return None, "Checking the Antigravity sign-in timed out."
    if rc == 0 or not UNSUPPORTED_RE.search(out):
        return rc, out[:300]
    mrc, mout = await _run(agy, env, "models")
    if mrc == 0 and MODEL_LINE_RE.search(mout) and "sign in" not in mout.lower() and "not logged in" not in mout.lower():
        return 0, "Signed in (models listed)"
    if creds_present(env):
        return 0, "Signed in (saved token found)"
    return 1, "Not signed in"


async def status_ok(agy="agy", env=None):
    rc, _ = await _run_status(agy, env)
    return rc == 0


async def status(agy="agy", env=None):
    rc, msg = await _run_status(agy, env)
    return rc == 0, msg
