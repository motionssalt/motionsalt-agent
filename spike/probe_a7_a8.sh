#!/usr/bin/env bash
set -euo pipefail
mkdir -p /tmp/probe
echo "=== 1. OpenCode v2.5.1 themes & config ==="
curl -fsSL "https://github.com/anomalyco/opencode/releases/download/v2.5.1/opencode-linux-x64.tar.gz" -o /tmp/probe/oc.tgz
tar -xzf /tmp/probe/oc.tgz -C /tmp/probe
OC=$(find /tmp/probe -name opencode -type f | head -1)
chmod +x "$OC"
"$OC" --version
echo "--- strings around theme / tui.json / kv.json ---"
strings "$OC" | grep -oE '"(opencode|tokyonight|everforest|ayu|catppuccin|gruvbox|kanagawa|nord|matrix|one-dark|github|solarized|rosepine|dracula|monokai|material|zenburn|palenight|nightowl|vesper|aura|flexoki|mercury|orng|osaka-jade|cobalt2|synthwave84|lucent-orng|vercel)"' | sort -u | head -n 60 || true
echo "--- kv.json / theme_mode / tui.json refs ---"
strings "$OC" | grep -oE '.{0,30}(theme_mode|tui\.json|kv\.json|opencode\.json).{0,40}' | sort -u | head -n 40 || true
echo "--- opencode config/schema/help ---"
"$OC" --help 2>&1 || true
"$OC" debug --help 2>&1 || true
"$OC" debug paths 2>&1 || true
"$OC" debug config 2>&1 || true
echo "=== 2. FreeLLMAPI v0.16.72 X-Routed-Via ==="
git clone --depth 1 --branch v0.16.72 https://github.com/tashfeenahmed/freellmapi.git /tmp/probe/freellm
grep -rnIE 'X-Routed-Via|routed-via|routedVia' /tmp/probe/freellm/server/src/ || true
echo "=== 3. agy --help & models/config ==="
curl -fsSL "https://github.com/wallentx/antigravity-cli-termux/releases/latest/download/antigravity-termux-standalone.tar.gz" -o /tmp/probe/agy.tgz 2>/dev/null || true
if [ -f /tmp/probe/agy.tgz ]; then
  tar -tzf /tmp/probe/agy.tgz | head -n 20 || true
fi
echo "=== 4. tmux version ==="
tmux -V || true
echo "DONE"
