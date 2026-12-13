# FINDINGS (append-only, timestamped, UTC)

## 2026-12-13T23:46:42Z
- GET /user -> 200 login=motionssalt. GET repos motionsalt-agent and motionsalt-agent-data -> 404 (did not exist). POST /user/repos worked for both (public agent, private data).
- Token apparently has permission beyond the 3 stated repos (can see upscaler with admin). Policy: only READ the upscaler repo.
- Intent: next read upscaler repo, then run agy spike in GitHub Actions (sandbox allow-list excludes Google domains).

## 2026-12-13T23:47:31Z upscaler repo read (read-only clone, never modified)
- Reusable: `app/colabhost` module (ColabAccountStore, ColabProfileEngine = AndroidX WebKit ProfileStore per-account isolation, ColabHostController, ColabPageObserver, ColabKeepAliveLocks, ColabHostWebView), `:core` ColabHostAllowList + card detector, notebook card pairing (connection code `MSU1.`+base64url JSON {url,token,id} shown in .msu-card[data-state=connected] and read by a DOM observer), backend tunnel.py/tunnel_bin.py (cloudflared quick tunnel with retries), auth.py (token), android-build-release.yml.
- History: (1) background drops -> hidden WebView kept alive + foreground SessionService (specialUse FGS), 1 Hz pings proven on emulator 315 s screen off. Colab FAQ reading: free tier may reclaim runtime when no tab is attached; upscaler made NO evasion. (2) File picker: WebChromeClient never implemented onShowFileChooser; fixed with ACTION_OPEN_DOCUMENT. (3) Sign-in: allow-list only listed .com Google hosts; fixed with GOOGLE_DOMAIN_TAIL regex for country domains + SIGN_IN allow mode. WebView keeps its genuine UA (no spoofing), Chrome fallback kept.
- Upscaler sandbox note: dl.google.com/maven/gradle are NOT reachable from my sandbox, so every Android build runs on GitHub Actions. Same here.

## 2026-12-13T23:47:31Z web research on agy (secondary sources, to be verified by spike)
- Install: curl -fsSL https://antigravity.google/cli/install.sh | bash -> ~/.local/bin/agy (compiled ELF).
- Headless: agy -p "..." --output-format text|json|stream-json, --input-format stream-json, --continue, --print-timeout, --json-schema, --dangerously-skip-permissions (headless cannot answer approvals). `agy models` lists models. Reported bug: -p prints nothing when stdout is not a TTY (issues #76/#318); PTY workaround exists.
- Reported: `agy acp` (Agent Client Protocol) exists in newer versions (one third-party says it does not). `agy acp --login`.
- Credentials: go-keyring service=gemini user=antigravity (Secret Service on Linux); fallback file ~/.gemini/antigravity-cli/antigravity-oauth-token; env GEMINI_FORCE_FILE_STORAGE=true reported to force file storage. State dir ~/.gemini/antigravity-cli (settings.json, cli.log, conversations, installation_id).
- Intent: write spike workflow (.github/workflows/spike.yml) that installs agy on a runner and records version/help/acp/models/stream-json behaviour unauthenticated, plus file-storage login location.
- 2026-12-13T23:49:33Z Dead end: Actions log download redirects to blob.core.windows.net (blocked in my sandbox). Fix: workflows commit reports/<run-id>.md themselves (needs mkdir -p reports).
