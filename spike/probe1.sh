set -x
uname -a; id; echo "DISPLAY=$DISPLAY"
curl -fsSL https://antigravity.google/cli/install.sh -o /tmp/install.sh; wc -c /tmp/install.sh; head -c 4000 /tmp/install.sh
bash /tmp/install.sh
export PATH="$HOME/.local/bin:$PATH"
which agy; ls -la "$(which agy)"; file "$(which agy)" || true
agy --version
agy --help 2>&1 | head -120
agy acp --help 2>&1 | head -60
agy models --help 2>&1 | head -30
agy models 2>&1 | head -40
ls -laR ~/.gemini 2>/dev/null | head -60
echo '--- non-tty -p unauth'
timeout 60 agy -p "say hi" --output-format stream-json < /dev/null > /tmp/o.txt 2> /tmp/e.txt; echo "exit=$?"; head -c 2000 /tmp/o.txt; echo ---; head -c 2000 /tmp/e.txt
echo '--- acp initialize'
printf '%s\n' '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":1,"clientCapabilities":{"fs":{"readTextFile":true,"writeTextFile":true},"terminal":true}}}' | timeout 30 agy acp 2>/tmp/acp_err.txt | head -c 4000; echo; head -c 2000 /tmp/acp_err.txt
echo '--- login help'
agy auth --help 2>&1 | head -30; agy login --help 2>&1 | head -30
ls -laR ~/.gemini | head -80
tail -50 ~/.gemini/antigravity-cli/cli.log 2>/dev/null
