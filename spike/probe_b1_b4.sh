#!/usr/bin/env bash
set -Eeuo pipefail
mkdir -p /tmp/bprobe
curl -fsSL -o /tmp/bprobe/pkg.tgz https://github.com/wallentx/antigravity-cli-termux/releases/latest/download/antigravity-termux-standalone.tar.gz
tar -xzf /tmp/bprobe/pkg.tgz -C /tmp/bprobe
sudo apt-get update -qq && sudo apt-get install -y -qq qemu-user-static libc6-arm64-cross
printf '#!/usr/bin/env bash\nexec qemu-aarch64-static -L /usr/aarch64-linux-gnu /tmp/bprobe/agy.va39 "$@"\n' > /tmp/bprobe/agy
chmod +x /tmp/bprobe/agy
echo "=== AGY HELP ==="
/tmp/bprobe/agy --help || true
echo "=== AGY SETTINGS STRINGS ==="
strings /tmp/bprobe/agy.va39 | grep -iE "toolPermission|accept-edits|always-proceed|executionMode|permissionMode|autoAccept|defaultMode" | sort -u | head -n 80 || true

echo "=== OPENCODE v2.5.1 ==="
curl -fsSL -o /tmp/bprobe/opencode.tar.gz https://github.com/anomalyco/opencode/releases/download/v2.5.1/opencode-linux-x64.tar.gz
mkdir -p /tmp/bprobe/oc
tar -xzf /tmp/bprobe/opencode.tar.gz -C /tmp/bprobe/oc
ls -la /tmp/bprobe/oc
/tmp/bprobe/oc/opencode --version || true
/tmp/bprobe/oc/opencode --help || true
/tmp/bprobe/oc/opencode run --help || true
