#!/usr/bin/env python3
"""Discovery: what does the REAL, currently installed agy accept for sign-in? Prints help, then drives plain `agy` in a pty."""
import os, pty, select, subprocess, sys, time, re
sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "backend"))
from agyhost.runner import ensure_agy_installed
agy = ensure_agy_installed()
print("agy path:", agy, flush=True)
env = dict(os.environ, AGY_CLI_FORCE_FILE_TOKEN_STORAGE="1", TERM="xterm-256color", NO_COLOR="")
def run(args, t=30):
    print("\n$ agy", " ".join(args), flush=True)
    try:
        p = subprocess.run([agy, *args], capture_output=True, text=True, timeout=t, env=env, stdin=subprocess.DEVNULL)
        print("rc", p.returncode); print((p.stdout + p.stderr)[-3000:], flush=True)
    except Exception as e:
        print("EXC", e, flush=True)
run(["--version"]); run(["--help"]); run(["login", "--help"]); run(["login", "--status"]); run(["auth", "--help"])
def pty_session(args, keys, secs=25):
    print("\n=== PTY agy", args, "keys", keys, flush=True)
    pid, fd = pty.fork()
    if pid == 0:
        os.environ.update(env); os.execv(agy, [agy, *args])
    import fcntl, termios, struct
    fcntl.ioctl(fd, termios.TIOCSWINSZ, struct.pack("HHHH", 50, 200, 0, 0))
    buf = b""; end = time.time() + secs; sent = 0
    while time.time() < end:
        r, _, _ = select.select([fd], [], [], 0.5)
        if r:
            try: d = os.read(fd, 65536)
            except OSError: break
            if not d: break
            buf += d
        elif sent < len(keys) and time.time() > end - secs + 6 * (sent + 1):
            os.write(fd, keys[sent]); print("sent", keys[sent], flush=True); sent += 1
    try: os.kill(pid, 9)
    except Exception: pass
    txt = re.sub(rb"\x1b\[[0-9;?]*[A-Za-z]|\x1b\][^\x07]*\x07", b"", buf).decode("utf-8", "replace")
    print(txt[-4000:], flush=True)
    print("URLS:", re.findall(r"https://\S+", txt), flush=True)
pty_session([], [])
pty_session([], [b"\r"])
pty_session([], [b"\x1b[B", b"\r"])
pty_session(["--no-browser"], [b"\r"])
