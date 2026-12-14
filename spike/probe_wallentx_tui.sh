#!/usr/bin/env bash
set -Eeuo pipefail
mkdir -p /tmp/wtest
curl -fsSL -o /tmp/wtest/pkg.tgz https://github.com/wallentx/antigravity-cli-termux/releases/latest/download/antigravity-termux-standalone.tar.gz
tar -xzf /tmp/wtest/pkg.tgz -C /tmp/wtest
sudo apt-get update -qq
sudo apt-get install -y -qq qemu-user-static libc6-arm64-cross

python3 - <<PY
from pathlib import Path
p = Path("/tmp/wtest/agy-wrap")
p.write_text("#!/usr/bin/env bash\nexec qemu-aarch64-static -L /usr/aarch64-linux-gnu /tmp/wtest/agy.va39 \"$@\"\n")
p.chmod(0o755)
PY

echo "=== ACP initialize ==="
python3 - <<PY
import json, select, subprocess
p = subprocess.Popen(
    ["/tmp/wtest/agy-wrap", "acp"],
    stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True
)
req = json.dumps({"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":1,"clientCapabilities":{},"clientInfo":{"name":"probe","version":"1"}}})
p.stdin.write(req + "\n")
p.stdin.flush()
r, _, _ = select.select([p.stdout], [], [], 15)
line = p.stdout.readline() if r else ""
print("ACP_LINE:", line[:500])
p.terminate()
_, err = p.communicate(timeout=5)
print("ACP_ERR:", err[:400])
PY

echo "=== Interactive PTY TUI (8s) ==="
python3 - <<PY
import os, pty, select, fcntl, termios, struct, time, subprocess
master, slave = pty.openpty()
fcntl.ioctl(slave, termios.TIOCSWINSZ, struct.pack("HHHH", 30, 100, 0, 0))
env = {**os.environ, "TERM": "xterm-256color", "HOME": "/tmp/whome", "AGY_CLI_FORCE_FILE_TOKEN_STORAGE": "1"}
os.makedirs("/tmp/whome", exist_ok=True)
p = subprocess.Popen(
    ["/tmp/wtest/agy-wrap"],
    stdin=slave, stdout=slave, stderr=slave, env=env, close_fds=True, start_new_session=True
)
os.close(slave)
out = b""
deadline = time.monotonic() + 8.0
while time.monotonic() < deadline:
    r, _, _ = select.select([master], [], [], 0.3)
    if master in r:
        try:
            chunk = os.read(master, 4096)
            if not chunk:
                break
            out += chunk
        except OSError:
            break
    if p.poll() is not None:
        break
print("PTY_POLL:", p.poll(), "BYTES:", len(out))
print("PTY_REPR:", repr(out[:1200]))
if p.poll() is None:
    p.terminate()
    p.wait(timeout=5)
os.close(master)
PY
