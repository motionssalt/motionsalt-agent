"""Interactive terminal backend: runs a program (the official `agy`) in a pseudo-terminal.

Design
- ``TermSession`` owns one pty child. Output goes to a ring buffer (replayed to a client that
  reconnects) and to every subscribed WebSocket queue. Input and resize come from clients.
- Closing a WebSocket never touches the child: the session lives in ``TerminalManager``.
- When ``tmux`` exists, the pty child is a *tmux client* (``tmux new-session -A``). The real program
  runs inside the tmux server, so even if this backend process is restarted (Colab cell re-run) the
  new backend re-attaches to the same running ``agy``. Without tmux the program survives WebSocket
  reconnects only (documented limitation).
- Every output byte has a sequence number. A client that reconnects passes ``since=<seq>`` and only
  receives what it missed; if that data fell out of the ring buffer it gets a full replay instead.
"""

from __future__ import annotations

import asyncio
from collections import deque
import fcntl
import os
import pty
import shlex
import shutil
import signal
import struct
import subprocess
import termios
import time
from pathlib import Path
from typing import Callable, Optional

DEFAULT_BUFFER = 2 * 1024 * 1024
MIN_COLS, MAX_COLS, MIN_ROWS, MAX_ROWS = 10, 500, 3, 200
TMUX_SESSION = "msa"


def clamp_size(cols, rows) -> tuple[int, int]:
    try:
        c, r = int(cols), int(rows)
    except (TypeError, ValueError):
        c, r = 80, 24
    return max(MIN_COLS, min(MAX_COLS, c)), max(MIN_ROWS, min(MAX_ROWS, r))


def _set_winsize(fd: int, cols: int, rows: int) -> None:
    fcntl.ioctl(fd, termios.TIOCSWINSZ, struct.pack("HHHH", rows, cols, 0, 0))


class TermSession:
    """One program in one pty. Must be started inside a running asyncio loop."""

    def __init__(self, argv: list[str], env: dict[str, str], cwd: str, cols: int = 80, rows: int = 24,
                 buffer_limit: int = DEFAULT_BUFFER, queue_limit: int = 4000):
        self.argv, self.env, self.cwd = list(argv), dict(env), cwd
        self.cols, self.rows = clamp_size(cols, rows)
        self.buffer_limit, self.queue_limit = buffer_limit, queue_limit
        self.proc: Optional[subprocess.Popen] = None
        self.master: Optional[int] = None
        self.exit_code: Optional[int] = None
        self.started_at = 0.0
        self._buf = bytearray()
        self._buf_start = 0          # sequence number of _buf[0]
        self._subs: set[asyncio.Queue] = set()
        self._out = bytearray()      # pending input not yet accepted by the pty
        self._loop: Optional[asyncio.AbstractEventLoop] = None
        self._writer_on = False
        self._seen_ids: deque[str] = deque()
        self._seen_id_set: set[str] = set()

    # ---- state ----------------------------------------------------------------------------
    @property
    def seq(self) -> int:
        return self._buf_start + len(self._buf)

    @property
    def alive(self) -> bool:
        return self.proc is not None and self.exit_code is None

    @property
    def pid(self) -> Optional[int]:
        return self.proc.pid if self.proc else None

    # ---- lifecycle ------------------------------------------------------------------------
    def start(self) -> None:
        self._loop = asyncio.get_running_loop()
        master, slave = pty.openpty()
        try:
            _set_winsize(slave, self.cols, self.rows)

            def _child_setup():
                os.setsid()
                fcntl.ioctl(0, termios.TIOCSCTTY, 0)

            self.proc = subprocess.Popen(
                self.argv, stdin=slave, stdout=slave, stderr=slave, cwd=self.cwd, env=self.env,
                close_fds=True, preexec_fn=_child_setup,
            )
        except BaseException:
            os.close(master)
            raise
        finally:
            os.close(slave)
        self.master = master
        os.set_blocking(master, False)
        self.started_at = time.time()
        self._loop.add_reader(master, self._on_readable)

    def _on_readable(self) -> None:
        if self.master is None:
            return
        try:
            data = os.read(self.master, 65536)
        except BlockingIOError:
            return
        except OSError:
            data = b""
        if not data:
            self._finish()
            return
        self._push(data)

    def _push(self, data: bytes) -> None:
        self._buf += data
        extra = len(self._buf) - self.buffer_limit
        if extra > 0:
            del self._buf[:extra]
            self._buf_start += extra
        for q in list(self._subs):
            if q.qsize() >= self.queue_limit:
                self._subs.discard(q)      # slow client: drop it, it will reconnect with since=
                q.put_nowait(("overflow", None))
            else:
                q.put_nowait(("data", data))

    def _finish(self) -> None:
        """EOF on the pty: wait (briefly, without blocking the loop) for the exit status."""
        if self._loop and self.master is not None:
            try:
                self._loop.remove_reader(self.master)
            except Exception:  # noqa: BLE001
                pass

        def _poll(tries=0):
            code = self.proc.poll() if self.proc else 0
            if code is None and tries < 100:
                self._loop.call_later(0.05, _poll, tries + 1)
                return
            if code is None:
                try:
                    self.proc.kill()
                except Exception:  # noqa: BLE001
                    pass
                code = self.proc.wait()
            self.exit_code = code
            self._close_master()
            for q in list(self._subs):
                q.put_nowait(("exit", code))

        _poll()

    def _close_master(self) -> None:
        if self.master is not None:
            try:
                if self._writer_on and self._loop:
                    self._loop.remove_writer(self.master)
            except Exception:  # noqa: BLE001
                pass
            self._writer_on = False
            try:
                os.close(self.master)
            except OSError:
                pass
            self.master = None

    # ---- io -------------------------------------------------------------------------------
    def write(self, data: bytes) -> None:
        if not self.alive or self.master is None or not data:
            return
        self._out += data
        self._flush()

    def write_with_id(self, msg_id: str, data: bytes, *, enter: bool = False) -> bool:
        """Write `data` (and optional Enter) at most once per `msg_id` for idempotent retries."""
        if not msg_id:
            self.write(data)
            if enter:
                self._schedule_enter()
            return True
        if msg_id in self._seen_id_set:
            return False
        if len(self._seen_ids) >= 512:
            oldest = self._seen_ids.popleft()
            self._seen_id_set.discard(oldest)
        self._seen_ids.append(msg_id)
        self._seen_id_set.add(msg_id)
        self.write(data)
        if enter:
            self._schedule_enter()
        return True

    def _schedule_enter(self) -> None:
        if self._loop and self._loop.is_running():
            self._loop.call_later(0.02, self.write, b"\r")
        else:
            self.write(b"\r")

    def _flush(self) -> None:
        while self._out and self.master is not None:
            try:
                n = os.write(self.master, bytes(self._out[:4096]))
            except BlockingIOError:
                if not self._writer_on and self._loop:
                    self._loop.add_writer(self.master, self._flush)
                    self._writer_on = True
                return
            except OSError:
                self._out.clear()
                break
            del self._out[:n]
        if self._writer_on and self._loop and self.master is not None:
            self._loop.remove_writer(self.master)
            self._writer_on = False

    def resize(self, cols: int, rows: int) -> None:
        self.cols, self.rows = clamp_size(cols, rows)
        if self.master is not None:
            try:
                _set_winsize(self.master, self.cols, self.rows)
            except OSError:
                pass

    def redraw(self) -> None:
        """Force a full-screen program to repaint (SIGWINCH needs a size *change*)."""
        if self.master is None:
            return
        c, r = self.cols, self.rows
        try:
            _set_winsize(self.master, max(MIN_COLS, c - 1), r)
            _set_winsize(self.master, c, r)
        except OSError:
            pass

    # ---- clients --------------------------------------------------------------------------
    def subscribe(self, since: Optional[int] = None) -> tuple[asyncio.Queue, bytes, int, bool]:
        """Register a client. Returns (queue, replay, seq_after_replay, was_partial)."""
        q: asyncio.Queue = asyncio.Queue()
        if since is not None and self._buf_start <= since <= self.seq:
            replay, partial = bytes(self._buf[since - self._buf_start:]), True
        else:
            replay, partial = bytes(self._buf), False
        self._subs.add(q)
        if self.exit_code is not None:
            q.put_nowait(("exit", self.exit_code))
        return q, replay, self.seq, partial

    def unsubscribe(self, q: asyncio.Queue) -> None:
        self._subs.discard(q)

    # ---- teardown -------------------------------------------------------------------------
    def detach(self) -> None:
        """Close our pty and kill only the *client* process (tmux keeps the real program alive)."""
        if self._loop and self.master is not None:
            try:
                self._loop.remove_reader(self.master)
            except Exception:  # noqa: BLE001
                pass
        if self.proc and self.proc.poll() is None:
            try:
                os.killpg(self.proc.pid, signal.SIGTERM)
            except Exception:  # noqa: BLE001
                pass
            try:
                self.proc.wait(timeout=3)
            except Exception:  # noqa: BLE001
                try:
                    self.proc.kill()
                except Exception:  # noqa: BLE001
                    pass
        if self.exit_code is None:
            self.exit_code = self.proc.returncode if self.proc and self.proc.returncode is not None else -1
        self._close_master()
        for q in list(self._subs):
            q.put_nowait(("exit", self.exit_code))


# ---- tmux ---------------------------------------------------------------------------------
def find_tmux() -> Optional[str]:
    return shutil.which("tmux")


def tmux_conf_text() -> str:
    return "\n".join([
        "set -g status off",
        "set -g mouse on",
        "set -g escape-time 0",
        "set -g history-limit 50000",
        "set -g default-terminal xterm-256color",
        "set -ga terminal-overrides ',xterm-256color:Tc'",
        "set -g window-size latest",
        "set -g remain-on-exit off",
        "set -g update-environment ''",
        "set -g allow-passthrough on",
        "set -ga terminal-features '*:hyperlinks'",
        "",
    ])


def build_launch(argv: list[str], *, cwd: str, cols: int, rows: int, state_dir: str,
                 tmux_bin: Optional[str], socket: str = "msa") -> tuple[list[str], bool]:
    """Return (argv to run inside our pty, uses_tmux)."""
    if not tmux_bin:
        return list(argv), False
    conf = Path(state_dir) / "tmux.conf"
    conf.parent.mkdir(parents=True, exist_ok=True)
    conf.write_text(tmux_conf_text())
    cmd = ["new-session", "-A", "-s", TMUX_SESSION, "-x", str(cols), "-y", str(rows), "-c", cwd, shlex.join(argv)]
    return [tmux_bin, "-L", socket, "-f", str(conf), *cmd], True


def tmux_kill_server(tmux_bin: Optional[str], socket: str = "msa") -> None:
    if not tmux_bin:
        return
    try:
        subprocess.run([tmux_bin, "-L", socket, "kill-server"], capture_output=True, timeout=10)
    except Exception:  # noqa: BLE001
        pass


def tmux_has_session(tmux_bin: Optional[str], socket: str = "msa") -> bool:
    if not tmux_bin:
        return False
    try:
        r = subprocess.run([tmux_bin, "-L", socket, "has-session", "-t", TMUX_SESSION], capture_output=True, timeout=10)
        return r.returncode == 0
    except Exception:  # noqa: BLE001
        return False


class TerminalManager:
    """Keeps exactly one terminal session alive for the runtime."""

    def __init__(self, argv_factory: Callable[[], list[str]], env_factory: Callable[[], dict[str, str]],
                 cwd: str, *, state_dir: str = "/tmp/msa-term", use_tmux: Optional[bool] = None,
                 tmux_socket: str = "msa", buffer_limit: int = DEFAULT_BUFFER):
        self.argv_factory, self.env_factory, self.cwd = argv_factory, env_factory, cwd
        self.state_dir = state_dir
        self.tmux_bin = find_tmux() if use_tmux in (None, True) else None
        if use_tmux is True and not self.tmux_bin:
            raise RuntimeError("tmux requested but not installed")
        self.tmux_socket = tmux_socket
        self.buffer_limit = buffer_limit
        self.session: Optional[TermSession] = None
        self.uses_tmux = False
        self._lock = asyncio.Lock() if False else None  # created lazily inside the running loop

    def _get_lock(self) -> asyncio.Lock:
        if self._lock is None:
            self._lock = asyncio.Lock()
        return self._lock

    def status(self) -> dict:
        s = self.session
        return {
            "alive": bool(s and s.alive),
            "pid": s.pid if s else None,
            "cols": s.cols if s else None,
            "rows": s.rows if s else None,
            "seq": s.seq if s else 0,
            "exit_code": s.exit_code if s else None,
            "tmux": self.uses_tmux,
            "cwd": self.cwd,
        }

    async def ensure(self, cols: int = 80, rows: int = 24) -> TermSession:
        async with self._get_lock():
            if self.session and self.session.alive:
                return self.session
            return self._launch(cols, rows)

    def _launch(self, cols: int, rows: int) -> TermSession:
        os.makedirs(self.cwd, exist_ok=True)
        cols, rows = clamp_size(cols, rows)
        argv, tm = build_launch(self.argv_factory(), cwd=self.cwd, cols=cols, rows=rows,
                                state_dir=self.state_dir, tmux_bin=self.tmux_bin, socket=self.tmux_socket)
        env = dict(self.env_factory())
        env.setdefault("TERM", "xterm-256color")
        s = TermSession(argv, env, self.cwd, cols, rows, buffer_limit=self.buffer_limit)
        s.start()
        self.session, self.uses_tmux = s, tm
        return s

    async def restart(self, cols: int = 80, rows: int = 24) -> TermSession:
        async with self._get_lock():
            await self._stop_locked()
            return self._launch(cols, rows)

    async def _stop_locked(self) -> None:
        s = self.session
        if s is not None:
            s.detach()
        if self.uses_tmux:
            await asyncio.to_thread(tmux_kill_server, self.tmux_bin, self.tmux_socket)
        self.session = None

    async def stop(self) -> None:
        async with self._get_lock():
            await self._stop_locked()

    def capture_history(self, lines: int = 2000) -> list[str]:
        """Capture tmux pane scrollback history (A4) as plain text lines."""
        if not self.tmux_bin or not self.uses_tmux:
            return []
        lim = max(100, min(10000, int(lines)))
        try:
            r = subprocess.run(
                [self.tmux_bin, "-L", self.tmux_socket, "capture-pane", "-p", "-J", "-S", f"-{lim}", "-t", TMUX_SESSION],
                capture_output=True, text=True, timeout=10,
            )
            if r.returncode != 0:
                return []
            out = r.stdout.splitlines()
            while out and not out[-1].strip():
                out.pop()
            return out
        except Exception:  # noqa: BLE001
            return []

    def detach_only(self) -> None:
        """Drop our pty client but leave tmux (and agy) running: what a backend restart does."""
        if self.session is not None:
            self.session.detach()
            self.session = None


def agy_terminal_env(base: dict[str, str], extra_allow: tuple[str, ...] = ()) -> dict[str, str]:
    """Environment for the interactive terminal agent (scrubs PAT & real provider keys)."""
    from .agentcfg import scrub_env
    env = {k: v for k, v in os.environ.items() if k not in ("NO_COLOR", "CI")}
    env.update({k: v for k, v in base.items() if k not in ("NO_COLOR", "CI")})
    env = scrub_env(env, extra_allow=extra_allow)      # the agent never sees the GitHub PAT or provider keys (B5)
    env.update({"TERM": "xterm-256color", "COLORTERM": "truecolor", "LANG": env.get("LANG") or "C.UTF-8"})
    if "COLORFGBG" not in env:
        env["COLORFGBG"] = "15;0"
    return env


def default_workdir(workspaces_root: Path) -> str:
    """Colab's /content is what people expect as the working folder; elsewhere use a private folder."""
    content = Path("/content")
    if content.is_dir() and os.access(content, os.W_OK):
        return str(content / "work")
    return str(Path(workspaces_root) / "terminal")
