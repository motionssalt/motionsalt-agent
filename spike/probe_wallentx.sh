#!/usr/bin/env bash
set -Eeuo pipefail
uname -a
mkdir -p /tmp/wtest
curl -fsSL -o /tmp/wtest/pkg.tgz https://github.com/wallentx/antigravity-cli-termux/releases/latest/download/antigravity-termux-standalone.tar.gz
tar -xzf /tmp/wtest/pkg.tgz -C /tmp/wtest
ls -la /tmp/wtest
file /tmp/wtest/agy /tmp/wtest/agy.va39 || true

echo "=== Test 1: direct install.sh on Linux ==="
bash -c "curl -fsSL https://raw.githubusercontent.com/wallentx/antigravity-cli-termux/dev/install.sh | bash" || echo "direct_install_exit=$?"

echo "=== Test 2: qemu-user-static + libc6-arm64-cross on Ubuntu x86_64 ==="
sudo apt-get update -qq
sudo apt-get install -y -qq qemu-user-static libc6-arm64-cross
echo "--- qemu-aarch64-static agy.va39 --version ---"
qemu-aarch64-static -L /usr/aarch64-linux-gnu /tmp/wtest/agy.va39 --version || echo "va39_version_exit=$?"
echo "--- qemu-aarch64-static agy.va39 login --no-browser (5s timeout) ---"
timeout 8s qemu-aarch64-static -L /usr/aarch64-linux-gnu /tmp/wtest/agy.va39 login --no-browser </dev/null || echo "va39_login_exit=$?"
echo "--- qemu-aarch64-static -R 512G agy.va39 --version ---"
qemu-aarch64-static -R 512G -L /usr/aarch64-linux-gnu /tmp/wtest/agy.va39 --version || echo "va39_R512G_exit=$?"
echo "--- qemu-aarch64-static agy.va39 acp initialize ---"
python3 - <<PY
import json, subprocess, time
p = subprocess.Popen(
    ["qemu-aarch64-static", "-L", "/usr/aarch64-linux-gnu", "/tmp/wtest/agy.va39", "acp"],
    stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True
)
req = json.dumps({"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":1,"clientCapabilities":{},"clientInfo":{"name":"probe","version":"1"}}})
p.stdin.write(req + "\n")
p.stdin.flush()
time.sleep(2)
p.terminate()
out, err = p.communicate(timeout=5)
print("ACP_OUT:", out[:600])
print("ACP_ERR:", err[:600])
PY
