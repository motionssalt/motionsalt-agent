curl -fsSL https://antigravity.google/cli/install.sh | bash >/dev/null 2>&1
export PATH="$HOME/.local/bin:$PATH"
agy --version
python3 spike/probe2.py
echo "--- files after"; find ~/.gemini -maxdepth 3 -type f ! -path '*/builtin/*' | head -50
echo "--- agy conversations subcommand"; agy conversations --help 2>&1 | head -20; agy usage 2>&1 | head -5; agy agents 2>&1 | head -10
echo "--- strings for settings/permission/env hints"; strings -n 8 "$(which agy)" | grep -E 'GEMINI_[A-Z_]+|ANTIGRAVITY_[A-Z_]+|AGY_[A-Z_]+' | sort -u | head -60
echo "--- strings token file names"; strings -n 6 "$(which agy)" | grep -E 'oauth-token|oauth_creds|google_accounts|FORCE_FILE' | sort -u | head
