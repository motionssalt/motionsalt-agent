"""Localhost / Termux entrypoint for MOTIONSALT Agent (no Colab or public tunnel required)."""
from __future__ import annotations

import argparse
import importlib.util
import json
import os
import signal
import socket
import subprocess
import sys
import time
import uuid
from pathlib import Path
from typing import Optional

import uvicorn

from . import auth, connection, diaglog, selfcheck
from .runner import AgentSessionManager, ensure_agy_installed, is_termux_env
from .server import create_app
from .terminal import TerminalManager, agy_terminal_env, default_workdir


def default_state_dir() -> Path:
    explicit = (os.environ.get("MSA_STATE_DIR") or "").strip()
    if explicit:
        return Path(explicit)
    return Path.home() / ".config/motionsalt-agent"


def _free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return int(s.getsockname()[1])


def _pid_alive(pid: int) -> bool:
    if pid <= 0:
        return False
    try:
        os.kill(pid, 0)
    except OSError:
        return False
    stat = Path(f"/proc/{pid}/stat")
    if stat.exists():
        try:
            state = stat.read_text().rsplit(")", 1)[-1].strip().split()[0]
            if state == "Z":
                return False
        except Exception:  # noqa: BLE001
            pass
    return True


def _write_json_0600(path: Path, data: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(".tmp")
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    try:
        os.write(fd, (json.dumps(data, indent=2) + "\n").encode("utf-8"))
    finally:
        os.close(fd)
    os.replace(tmp, path)


def read_live_host(state_dir: Path, *, check_fn=None) -> Optional[dict]:
    meta_path = state_dir / "termux-host.json"
    if not meta_path.exists():
        return None
    try:
        info = json.loads(meta_path.read_text())
    except Exception:  # noqa: BLE001
        return None
    pid = int(info.get("pid") or 0)
    port = int(info.get("port") or 0)
    token = str(info.get("token") or "")
    session_id = str(info.get("session_id") or "")
    code = str(info.get("code") or "")
    if not (_pid_alive(pid) and port > 0 and token and session_id and code):
        return None
    probe = check_fn or selfcheck.check_local
    ok, _ = probe(port, token, session_id)
    return info if ok else None


def _ws_backend() -> str:
    if importlib.util.find_spec("websockets") is not None:
        return "websockets"
    if importlib.util.find_spec("wsproto") is not None:
        return "wsproto"
    return "auto"


def serve_blocking(
    *,
    state_dir: Optional[Path] = None,
    port: int = 0,
    agy_bin: Optional[str] = None,
    skip_install: bool = False,
    force_starlette: bool = False,
) -> None:
    sdir = state_dir or default_state_dir()
    sdir.mkdir(parents=True, exist_ok=True)
    resolved_agy = agy_bin if skip_install and agy_bin else ensure_agy_installed(agy_bin)
    token = auth.new_token()
    session_id = "termux-" + uuid.uuid4().hex[:8]
    bind_port = port if port > 0 else _free_port()

    manager = AgentSessionManager(agy_bin=resolved_agy, workspaces_root=sdir / "workspaces")
    log = diaglog.attach(diaglog.LogBuffer([token]))
    workdir = default_workdir(manager.workspaces_root)
    term = TerminalManager(
        lambda: [resolved_agy],
        lambda: agy_terminal_env(manager.env()),
        workdir,
        state_dir=str(sdir / "term"),
    )
    manager.terminal = term
    app = create_app(
        manager,
        session_token=token,
        session_id=session_id,
        log=log,
        terminal=term,
        force_starlette=force_starlette,
    )

    config = uvicorn.Config(
        app,
        host="127.0.0.1",
        port=bind_port,
        log_level="warning",
        ws=_ws_backend(),
        timeout_keep_alive=120,
    )
    server = uvicorn.Server(config)
    meta_path = sdir / "termux-host.json"

    def _request_stop(*_args):
        server.should_exit = True

    manager._shutdown_cb = _request_stop
    signal.signal(signal.SIGTERM, _request_stop)
    signal.signal(signal.SIGINT, _request_stop)

    url = f"http://127.0.0.1:{bind_port}"
    code = connection.encode_code(url, token, session_id)
    meta = {
        "pid": os.getpid(),
        "port": bind_port,
        "url": url,
        "token": token,
        "session_id": session_id,
        "code": code,
        "agy_bin": resolved_agy,
        "workdir": workdir,
        "mode": "termux" if is_termux_env() else "linux",
    }
    _write_json_0600(meta_path, meta)
    try:
        server.run()
    finally:
        if meta_path.exists():
            try:
                cur = json.loads(meta_path.read_text())
                if int(cur.get("pid") or 0) == os.getpid():
                    meta_path.unlink(missing_ok=True)
            except Exception:  # noqa: BLE001
                meta_path.unlink(missing_ok=True)


def start_daemon(
    *,
    state_dir: Optional[Path] = None,
    port: int = 0,
    agy_bin: Optional[str] = None,
    skip_install: bool = False,
    reuse: bool = True,
    timeout: float = 45.0,
) -> dict:
    sdir = state_dir or default_state_dir()
    sdir.mkdir(parents=True, exist_ok=True)
    if reuse:
        existing = read_live_host(sdir)
        if existing is not None:
            return {**existing, "reused": True}

    if not skip_install:
        resolved_agy = ensure_agy_installed(agy_bin)
    else:
        resolved_agy = agy_bin or "agy"

    meta_path = sdir / "termux-host.json"
    meta_path.unlink(missing_ok=True)
    log_path = sdir / "host.log"
    cmd = [sys.executable, "-m", "agyhost.local_host", "--serve", "--state-dir", str(sdir), "--skip-install"]
    if port > 0:
        cmd.extend(["--port", str(port)])
    if resolved_agy:
        cmd.extend(["--agy-bin", resolved_agy])

    log_f = open(log_path, "ab")
    try:
        proc = subprocess.Popen(
            cmd,
            stdin=subprocess.DEVNULL,
            stdout=log_f,
            stderr=subprocess.STDOUT,
            start_new_session=True,
            close_fds=True,
        )
    finally:
        log_f.close()

    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if proc.poll() is not None:
            tail = log_path.read_text(errors="replace")[-600:] if log_path.exists() else ""
            raise RuntimeError(f"Termux local host exited with {proc.returncode}: {tail}")
        info = read_live_host(sdir)
        if info is not None and int(info.get("pid") or 0) == proc.pid:
            return {**info, "reused": False}
        time.sleep(0.15)

    tail = log_path.read_text(errors="replace")[-600:] if log_path.exists() else ""
    raise RuntimeError(f"Timed out waiting for Termux local host on 127.0.0.1: {tail}")


def main(argv: Optional[list[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="MOTIONSALT Agent Termux / localhost host")
    parser.add_argument("--serve", action="store_true", help="Run uvicorn foreground server")
    parser.add_argument("--daemon", action="store_true", help="Start or reuse detached background host and print MSA1 code")
    parser.add_argument("--port", type=int, default=0)
    parser.add_argument("--state-dir", default="")
    parser.add_argument("--agy-bin", default="")
    parser.add_argument("--skip-install", action="store_true")
    parser.add_argument("--force-starlette", action="store_true")
    parser.add_argument("--no-reuse", action="store_true")
    parser.add_argument("--json", action="store_true")
    args = parser.parse_args(argv)

    sdir = Path(args.state_dir) if args.state_dir else default_state_dir()
    if args.serve:
        serve_blocking(
            state_dir=sdir,
            port=args.port,
            agy_bin=args.agy_bin or None,
            skip_install=args.skip_install,
            force_starlette=args.force_starlette,
        )
        return 0

    info = start_daemon(
        state_dir=sdir,
        port=args.port,
        agy_bin=args.agy_bin or None,
        skip_install=args.skip_install,
        reuse=not args.no_reuse,
    )
    if args.json:
        print(json.dumps(info))
    else:
        print(info["code"])
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
