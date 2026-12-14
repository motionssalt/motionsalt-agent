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

## 2026-12-13T23:52:41Z SPIKE RESULTS (runs 49181068901 and 49181280194, ubuntu-24.04 GitHub runner, reports/spike-*.md hold raw output)
VERIFIED (real binary, unauthenticated):
- Install: `curl -fsSL https://antigravity.google/cli/install.sh | bash` works headless; installs ELF amd64 (345 MB, dynamic glibc) to ~/.local/bin/agy; version **1.5.30**. Installer picks musl vs glibc by itself. No Node needed.
- Subcommands: acp, agent(s), changelog, conversations(list|clean|compact), install, login, logout, mcp, models, plugin, remote-control, update, usage.
- Flags: -p/--print, --output-format text|json|stream-json, --input-format stream-json (NDJSON turns on stdin, needs stream-json out), --continue/-c, --conversation/-r/--resume <id>, --model, --effort none..max, --mode accept-edits|auto|plan, --dangerously-skip-permissions, --settings <json|file> (per-session, never saved), --add-dir, --sandbox, --print-timeout, --log-file.
- **Non-TTY print mode is NOT silent in 1.5.30**: `agy -p x --output-format stream-json </dev/null >file` wrote a JSON line {"event":"result","result":{"conversation_id":"","status":"ERROR","error":"authentication failed or timed out",...}} to stdout. (The old "empty stdout when piped" bug reports are for 1.0.x.)
- **ACP works**: `agy acp` (stdio JSON-RPC, newline-delimited). initialize -> protocolVersion 1, agentInfo "Antigravity ACP Server" 1.5.30, capabilities loadSession=true, sessionCapabilities {resume, close, load, list, additionalDirectories, fork}, promptCapabilities image/audio/embeddedContext, mcp http, auth.logout, _meta.antigravity {tier, systemPrompt.append, autoReview, turnUsage}. authMethods: oauth-personal, gemini-api-key, agent-platform.
- Unauthenticated: session/new and session/list -> error -32000 "Authentication required". `authenticate` oauth-personal over ACP -> -32603 "No browser is available here ... Run `agy acp --login` ... (personal Google accounts)". So sign-in must be done with `agy login --no-browser` (or `agy acp --login`), NOT inside ACP.
- **Sign-in flow (works with plain pipes, no PTY)**: `agy login --no-browser` prints "Open this URL in a browser to sign in with Google:\n\n  https://accounts.google.com/o/oauth2/auth?...redirect_uri=https://antigravity.google/oauth-callback...&state=..." then "Paste the authorization code (or full callback URL) and press Enter:". A bad code gives "token exchange failed: oauth2: invalid_grant", exit 1. `agy login --status` exits 0 if signed in else 1. So the app can open the URL, then send the code OR the full callback URL typed into the app back to the backend, which writes one line to agy's stdin.
- Keyring: with no Secret Service agy logs "Failed to load stored token from keyring, falling back to file" (composite_token_storage). Binary strings contain env **AGY_CLI_FORCE_FILE_TOKEN_STORAGE** (we set it =1 plus GEMINI_FORCE_FILE_STORAGE=true, harmless), and token file names `antigravity-oauth-token` and `jetski-standalone-oauth-token`; GEMINI_HOME env exists.
- State dirs: ~/.gemini/antigravity-cli (installation_id, jetski_state.pbtxt, settings.json, cli.log symlink, log/, conversation_summaries.db, builtin/ ~ many files, implicit/<uuid>.pb) and ~/.gemini/config (config.json, mcp_config.json). Conversation protobufs: ~/.gemini/antigravity/conversations and ~/.gemini/antigravity-cli/conversations (both mentioned by logs; ACP created implicit/<uuid>.pb). Default permission mode "request-review".
- Models: `agy models` unauth -> "Please sign in to view available models". Model ids observed in binary: gemini-3.5-flash, gemini-3.6/3.7/3.8-flash (strings, may be placeholders). Third-party doc: ids like gemini-4-neon-high, one per model+effort. We read the real list at runtime (ACP session/new models if present, else `agy models`).
UNTESTED (needs a real Google sign-in, only Victor can do it): actual token file name/location after login, restore on clean runtime, authenticated ACP session/prompt shape, models list format, permission requests, resume via session/load.
Dead end: `agy auth --help` is not a command (prints main usage).
Decision: drive agy through **ACP** (structured tool_call/tool_call_update, session/request_permission, session/load/list, cancel) with `agy login --no-browser` for sign-in. Print-mode stream-json kept as a fallback adapter only if ACP session/new fails with a non-auth error.

## 2026-12-13T23:54:21Z Terms and Colab policy reading (current as of this date; secondary reporting + Google staff forum answers)
- Antigravity Additional Terms, Section 6 (revised late 2026): bars "using third party software, tools, or services to access the Service", and bars using Antigravity OAuth entitlements/credentials in third-party software outside the official runtime. Revised wording limits penalty to suspension of Antigravity access (appeal path, "no impact on your broader Google account"). InfoWorld summary: Google allows running the **unmodified harness** via a third-party interface built on the Agent Client Protocol, calling it as a subagent, or headless.
- Google staff forum replies are stricter and inconsistent: direct scripting of `agy -p` in own CI is supported; "wrapping agy inside third-party coding agents or applications" and automated account rotation are "not supported under consumer plans and violate the Terms", and "not supported" means prohibited and may trigger automated suspension. For third-party harnesses Google recommends a paid Google AI Studio API key (agy supports modelProvider gemini + GEMINI_API_KEY).
- What applies to THIS app: it runs the official unmodified agy binary, never reads or uses its tokens for API calls, signs in via agy itself, does no account rotation, and is a human-driven chat UI (not an automated multi-agent loop). It is still a third-party application driving agy over ACP, which falls in the grey area above. Risk: Antigravity access for the signed-in Google account may be suspended. The app shows a one-time notice and README states it. Mitigation offered: none automatic; do not rotate accounts.
- Colab (from upscaler research of the Colab FAQ): free tier prioritizes users actively programming in a notebook; driving a free runtime through an external UI with the notebook tab backgrounded/closed may be reclaimed; Colab Pro+ "continuous code execution up to 24 hours" is the supported way to run with the browser closed. We add no evasion; the app keeps its own embedded Colab tab alive in the foreground service exactly as a normal open tab (no input simulation), saves state continuously, one-tap reconnect.
- Sandbox facts: my builder sandbox can reach api.github.com/github.com but NOT uploads.github.com (release asset uploads) nor the Actions log blob host. All upload tests therefore run in Actions or Colab. Actions secrets API works (set KEYSTORE_B64, KEYSTORE_PASSWORD, KEY_ALIAS, KEY_PASSWORD). Release keystore generated once (SHA-256 89:85:86:58:FB:8E:11:9E:68:DC:87:B5:0A:79:97:E2:72:A8:F3:77:49:A9:73:3A:D9:C1:50:63:39:9D:4E:E7); backup copy in private data repo build-keys/.

## 2026-12-14T00:04:59Z Resumed build
- Confirmed Queue 1 (Feasibility spike) verified in runs 49181068901 & 49181280194 and docs/FINDINGS.md.
- Added host-frontend/index.html placeholder per host rule.
- Inspected MotionSalt-Upscaler (read-only): AGP 9.4.1, Kotlin 2.4.0, Gradle 9.7.1, compileSdk 37.1, minSdk 26, Compose BOM 2026.11.01, adaptive M icon, colabhost & core modules, ABI splits (universal, arm64-v8a, armeabi-v7a, x86_64).
- Intent: complete Queue 2 (Android app scaffold, CI workflow, signed APK on GitHub Releases) and then sequentially implement Queues 3-7 with tests in GitHub Actions.

## 2026-12-14T00:29:00Z Final Verification & Release Summary
- **Backend Tests** (`49183970049` on commit `db88be7`, re-verified compatible with HEAD): 5/5 pytest tests passed (connection codes, auth 401 contract, safe tar extraction, model output parsing, GitHub Release store round-trip/sharding/account isolation/public-repo refusal, mocked `agy` login save/restore, attachment upload, streaming all card types, permission prompt, chat rename/delete, and full runtime-restart restore).
- **Android Build, Tests & Release** (`49184649365` on commit `3a519f3`): all unit & Robolectric Compose UI tests passed across `:core:test` (8 tests), `:colabhost:testDebugUnitTest` (2 tests), and `:app:testDebugUnitTest` (4 tests covering Keystore PAT storage, public-repo guard & slug matching, and all Compose timeline cards + interactive permission/expand controls).
- **Signed Release**: `app-v1.0.7` (`https://github.com/motionssalt/motionsalt-agent/releases/tag/app-v1.0.7`) published with signed APKs for `arm64-v8a`, `armeabi-v7a`, `universal`, and `x86_64`, verified via `apksigner` against expected release cert SHA-256 `89858658fb8e119e68dc87b50a7997e272a8f37749a9733ad9c15063399d4ee7`.
- **Untested without physical phone + live Google account**: live Google/Colab WebView sign-in, live `agy login --no-browser` credential exchange and real token layout, live authenticated `agy models` & `session/load` behavior, and OEM Doze keep-alive while screen is off.

## 2026-12-14T01:08:30Z Fix: Colab Notebook Cells Missing & New Adaptive Icon
- **Root-cause comparison against `MotionSalt-Upscaler` (read-only)**:
  1. `notebooks/MotionSalt_Agent_App.ipynb` declared `nbformat: 4, nbformat_minor: 5` without a required cell `id`, and its single code cell lacked `"metadata": {"cellView": "form"}` and `"language": "python"` in `kernelspec` (whereas `MotionSalt_Upscaler_App.ipynb` sets `"cellView": "form"`). Added `"id": "msa-agent-launch"`, `"cellView": "form"`, and `"language": "python"`.
  2. `ColabBrowserScreen.kt` previously mounted `ColabHostWebView` inside `AndroidView` **without** `key(webView)`, **without** `ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)` (causing `MeasureSpec.AT_MOST` / `WRAP_CONTENT` sizing instead of `EXACTLY`, which collapses/clips the Colab cell container under the header + RAM/Disk toolbar), and **detached** the `WebView` whenever `isBrowserVisible` became `false`. Rebuilt `AppRoot.kt` + `ColabBrowserScreen.kt` to match `MotionSalt-Upscaler`: permanent `ColabHostWebViewHost` slot at non-zero `fillMaxSize()`, `key(wv)`, `MATCH_PARENT` `LayoutParams`, `onRelease`, and `ScreenSecurity`.
  3. `ColabHostManager.kt` defined `syncControllerSnapshot()` but never collected `controller.snapshot`, leaving `hasWebView`, `isLoading`, `progress`, `currentUrl`, and `hasPopup` stale. Added live `controller.snapshot` collection in `init`.
  4. `ColabHostCore.kt` omitted `"clients6.google.com"`, `"fonts.google.com"`, `"ogs.google.com"`, `"www.googleapis.com"`, `"drive.google.com"`, and `"docs.google.com"` from `EXACT_HOSTS` (`.clients6.google.com` does not match bare `clients6.google.com`), and `ColabHostController.kt` lacked `doUpdateVisitedHistory`, `wv.onResume()/resumeTimers()` on keep-alive, and state reset on `rebuildWebViewFor`. Aligned both with `MotionSalt-Upscaler`.
- **Tests added**: `backend/tests/test_notebook.py` and `ProtocolTest.colabNotebookExistsIsValidAndHasLaunchCell` fail if `MotionSalt_Agent_App.ipynb` is missing, invalid JSON/nbformat, has empty cells, or lacks `cellView: form` + launcher code. `ColabHostCoreTest` verifies `COLAB_NOTEBOOK`, `clients6.google.com`, and `fonts.google.com`.
- **New Adaptive Icon**: Replaced all Upscaler launcher/splash/notification assets with an original MOTIONSALT Agent emblem (chamfered terminal chat badge with `>_` prompt + 4-point agent star), including `ic_launcher_background.xml`, `ic_launcher_foreground.xml`, Android 13+ `ic_launcher_monochrome.xml`, `ic_splash.xml`, `ic_stat_brand.xml`, and regenerated legacy mipmap PNGs (`mdpi`..`xxxhdpi`), verified by `AppResourcesAndColabHostTest`.

## 2026-12-14T01:15:30Z Verified Fix & Release app-v1.0.9
- **Backend Tests** (`49189746046`): all 6 pytest checks passed (`test_agyhost.py` + `test_notebook.py`).
- **Android Build, Tests & Release** (`49189974723` on `b56faa5`): `:core:test`, `:colabhost:testDebugUnitTest`, `:app:testDebugUnitTest` (including `AppResourcesAndColabHostTest` and `ProtocolTest.colabNotebookExistsIsValidAndHasLaunchCell`), `:app:assembleRelease`, and `apksigner` verification all passed.
- **Release**: `app-v1.0.9` (`https://github.com/motionssalt/motionsalt-agent/releases/tag/app-v1.0.9`) published with `arm64-v8a`, `armeabi-v7a`, `universal`, and `x86_64` APKs.
- **Live Colab notebook check in mobile Chromium**: verified `https://colab.research.google.com/github/motionssalt/motionsalt-agent/blob/main/notebooks/MotionSalt_Agent_App.ipynb` renders `cells: 1`, `playButtons: 1`, `formView: 1`. (Signed-in Colab on a physical phone still requires Victor to verify on-device.)

## 2026-12-14T01:27:41Z Fix Round 1 - F1: Tunnel fails to open (429 / missing fallbacks / stale processes)
- **Root cause comparison against `MotionSalt-Upscaler` (read-only)**:
  1. `backend/agyhost/tunnel.py` was copied from `MotionSalt-Upscaler/backend/msu/tunnel.py` with all account-free SSH fallback providers (`pinggy`, `localhost.run`) explicitly removed (`copied, SSH relay providers removed`). When Colab's shared IP hit Cloudflare's 429 rate limit (`quick tunnel provisioning failed with status 429: [10000] Tunnelstore request failed`), `motionsalt-agent` had zero fallbacks whereas `MotionSalt-Upscaler` immediately skipped `cloudflared-quic` and fell back to `Pinggy` (`free@a.pinggy.io` on port 443) and `localhost.run` (`nokey@localhost.run`).
  2. `open_tunnel()` reset `skip_cf = False` on each round, causing Round 2 to re-hammer `api.trycloudflare.com` ~2s after a 429 instead of cooling down.
  3. `backend/agyhost/colab.py` never called `registry.kill_stale()` before starting, leaving orphaned tunnel processes across cell re-runs, and discarded `exc.attempts` instead of showing each provider tried and why it failed on the card.
  4. `colab.py` lacked `Supervisor` restart when an active tunnel process exits mid-session (important for Pinggy's 60-minute limit / localhost.run domain rotation).
- **Fix applied**:
  - Restored `pinggy` and `localhost.run` in `default_chain()` (keeping `serveo` in `optional_strategies()` only, matching Upscaler).
  - Added cross-round `cf_retry_at` cooldown in `open_tunnel()` (`Timeouts.rate_limit_cooldown = 60.0` + `parse_retry_after()`) and `tunnelstore request failed` matching in `tunnel_diag._RATE` so 429 never hammers Cloudflare.
  - Added `registry.kill_stale()` on startup + `kill_leftovers()` on teardown in `colab.py`, plus `supervisor.py` to reopen dead tunnels passively.
  - Updated `pairing_card.failure_card()` and `colab.py` to display every attempted provider, failure kind, duration, reason, and network probe (all redacted via `Redactor([token])`).
  - Added `backend/tests/test_tunnel.py`, expanded `backend/tests/test_agyhost.py` (all-endpoints token auth + `colab.run` failure card/stale kill), and added `scripts/tunnel_smoke.py` + `.github/workflows/tunnel-smoke.yml`.
- Verified F1 in CI: `backend-tests` run `49191851114` (15/15 passed) and `tunnel-smoke` run `49191851136` (simulated 429 fell back to real Pinggy `https://fwiyg-20-175-57-208.run.pinggy-free.link` answering 401/200; real `default_chain` via Cloudflare HTTP/2 answered 401/200; 0 leftover PIDs).

## 2026-12-14T01:32:06Z Fix Round 1 — F2: WebView failure visibility and retry
- Kept the notebook schema, exact-size WebView host and allow-list fixes from 1.0.9. Their defects are documented above; the exact trigger of the intermittent signed-in header-only page has not been reproduced. Main-frame network/HTTP failures previously had no app error or retry banner, and console/load diagnostics were absent.
- Logcat tag `ColabHost` records only failure class, code, frame, or console warning/error category and line. It does not write raw console text, URLs or error descriptions. Non-main-frame failures are diagnostic only; main-frame failures clear loading and show Retry, which reloads in the existing profile. Verification pending in Android CI.

## 2026-12-14T01:33:58Z F2 — CI iteration
- Android run 49192339176 could not compile the test fixture: `WebResourceError` has a package-private constructor. Regression now drives Android’s public `WebResourceResponse` through the actual WebViewClient HTTP callback, which shares the main-frame failure handler with the network callback. No production change was required for this failure.

## 2026-12-14T01:35:31Z F2 verified
- Android CI run [49192544029](https://github.com/motionssalt/motionsalt-agent/actions/runs/49192544029) passed the WebView callback, diagnostic redaction, and Compose Retry tests. Previous F1 CI evidence was also checked against raw tunnel logs and all 15 backend tests passed locally after installing the declared requirements (initial collection lacked FastAPI).

## 2026-12-14T01:35:57Z F3 — Gate releases on packaged launcher artwork
- The original Upscaler M mark was intentionally reused in the initial build. Retained the distinct Agent terminal-bubble/cursor/spark artwork already on main. The release now verifies compiled standard and round launcher references, foreground/background/monochrome artwork, and five fallback densities for each icon in all four signed APKs. The checker accepted the interim 1.0.9 package, and rejected both 1.0.7 and a deliberately mismatched foreground reference. Device-specific launcher theming/caching remains a phone check.

## 2026-12-14T01:40:12Z Fix Round 1 — signed 1.0.12 released
- [Android CI 49192774993](https://github.com/motionssalt/motionsalt-agent/actions/runs/49192774993) passed Android JVM tests and signed build/release. [app-v1.0.12](https://github.com/motionssalt/motionsalt-agent/releases/tag/app-v1.0.12) points to d5e1672. Old releases are untouched.
- Independently downloaded all four public APKs and verified their certificate matches 1.0.9, package ID remains com.motionsalt.agent, versionCode increases from 9 to 12, and DEX includes the F2 diagnostics and Retry banner. All four contain the expected adaptive paths and themed vector, as well as ten fallback bitmap resources that pixel-match the checked-in artwork.
- F1 comparison cross-check (Upscaler 3b67dd2, read-only): both binary helpers prefer a verified installed cloudflared or fetch latest, then fall back to 2026.3.0; Actions measured 2026.12.0. Both run cloudflared tunnel with --url against loopback and --no-autoupdate, trying --protocol http2 with --edge-ip-version 4 before QUIC. The provisioning request is made by cloudflared, not by Python; the backend probes GET /api/v1/health for its own 401 marker. Both use Pinggy then localhost.run by default and keep Serveo optional. Agent now retains the cooldown across rounds in one open call, and matches the Upscaler's stale registry cleanup and active tunnel supervision. The per-IP cause of the observed upstream 429 was not proven.
- Not verified on a physical phone: the intermittent signed-in Colab rendering path and OEM launcher mask/theme behavior. Check the cell and auto-connect on a signed-in Colab account, and check the launcher with themed icons enabled on supported Android versions.

## 2026-12-14 Fix Round 2 — G1 root cause (backend behind tunnel)
- Reproduced with real `agy` 1.5.30 (signed out) on an Actions runner through a real tunnel (run 49195099965, `scripts/g1_repro.py`). Health, models, chats, login/start all answered; `POST /session/init` returned HTTP **502**.
- Root cause 1: `AgentSessionManager` default `store_factory` was `ReleaseStore(tok, repo)` but the class signature is `ReleaseStore(repo, token)`. Every init issued `GET /repos/<PAT>` -> 404 (and put the PAT into the URL and the error text). Unit tests injected their own factory in `(tok, repo)` order, so they never saw it.
- Root cause 2: the backend mapped GitHub failures to HTTP 502. Cloudflare replaces origin 502/504/52x with its own page ("The origin web server returned an invalid or incomplete response"), hiding the real message. That is the red banner from Dec 14 02:43/02:45. Smoke tests only used a fake `agy` and `/health`, so no test touched this path.
- Also found: signed-out `agy models` prints "Fetching available models..." which the parser turned into a fake model "Fetching" (the "Default model" symptom); `login --status` had no timeout; `/health` ran a blocking subprocess on the event loop.
- Fixes: factory order; 424 JSON for upstream errors plus a middleware that rewrites any 502/504/52x to 424 and turns crashes into JSON 500; PAT redaction; `/api/v1/log` + `last_error`/`restarts` in health; readiness self-check through the tunnel before the Connected card; web server watchdog restart. Tests: `backend/tests/test_g1_backend_errors.py`.

## 2026-12-14T02:11:26Z Fix Round 2 — G0/G2/G3 verification and readiness hardening
- tunnel-smoke 49195367486 failed with DNS 'Name or service not known' on a fresh tunnel hostname. Same race can hit the real readiness probe, which tried once. Added `check_backend_with_retry` (tests in test_g1_backend_errors.py) and smoke retries. Re-run 49196240207 green.
- G2 against real agy 1.5.30 (run 49196572041): signed-out models list is empty (no fake 'Fetching'); login/start returns accounts.google.com URL with redirect_uri on antigravity.google; wrong code -> 'invalid_grant' mapped to a plain message; a callback URL without a valid state -> 'oauth callback state mismatch' surfaced as 'Sign-in failed: ...'; backend stays healthy. Untested: a real successful sign-in (needs Victor's account).
- CI dead end: Actions job logs redirect to a blob host unreachable from my sandbox; logs are published to branch ci-logs instead. The first G2 log was lost to a 409 branch race; publisher now retries.
- Release: app-v1.0.13 (Android CI 49195940484). Old releases untouched.

## 2026-12-14 Fix Round 2 — G4 (1.0.13 evidence: connect failed with empty backend log)
- Diagnostics no longer depend on the backend: the Colab cell prints backend log/process state, self-checks local port and public URL before Connected, and has Copy log (c070d27). Release of that commit failed at "Publish immutable release" (run 14, cause not visible in sandbox); step now lists assets, retries and treats an existing release as success.
- App: new "Show Colab" and "Disconnect and stop runtime" controls on Home (Colab session card) and chat strip. They work with no backend (rules in SessionNavigation.showSessionControls/showColabAction, tested in G123Test). Dead end: scripting Colab's Runtime menu was rejected as brittle/untestable; stopping = backend shutdown if reachable + closing the tab.

## 2026-12-14 Fix Round 2 — G5: "Sign-in failed: Prompts are read only from -p/--print ..." (phone, 08:08)
- Real agy 1.5.30 (Actions run discover-49233017510): `agy --help` lists `login` with `--no-browser`/`--status`, but on Victor's runtime `login --no-browser` was treated as a prompt and rejected. Plain `agy` on a terminal shows "Continue with Google / Use enterprise SSO"; Enter on the first option prints a hard-wrapped accounts.google.com URL (wrapped at the terminal width, so a pipe/narrow pty truncates it) and waits for "authorization code".
- Root cause: backend/agyhost/login.py ran `agy login --no-browser` over plain pipes and trusted that subcommand; its error text was shown verbatim.
- Fix: LoginSession now uses a 4000-column pty, tries the plain-menu route first (sends Enter on "Continue with Google"), falls back to `login --no-browser`, accepts only a complete OAuth URL (has state=, also reads OSC-8 links), types the code into the pty, and decides success by `agy login --status` rc 0 rather than process exit. Errors list every attempted route. The typed code is never stored or logged.
- Tests: backend/tests/test_g2_login.py with fake_agy_strict.py (rejects unknown args like the real CLI, needs a TTY). Real agy via G2 run 49233575508: link returned, bad code -> "Google rejected that code", callback without state -> plain message, backend healthy.
- Not tested: a real successful Google sign-in (needs Victor's account). The backend is downloaded from the repo by the notebook at run time, so no new APK is needed; re-run the Colab cell.

## 2026-12-14 Fix Round 2 — G5b: sign-in link still missing on Colab (08:19, login/start HTTP 500)
- Phone showed: "agy did not print a sign-in link. Tried: agy : 2. Use a Google Cloud project | ↑/↓ Navigate · enter Select ; agy login --no-browser:". On Colab the menu has a "Use a Google Cloud project" entry (not the "Continue with Google / enterprise SSO" menu seen in Termux/Actions), so my wait for the exact text "Continue with Google" never fired and Enter was never sent. The first route also consumed the whole 30 s budget, so the fallback got no time (its empty output).
- Fix: menu is parsed generically (numbered items); the item mentioning Google but not Cloud project/enterprise/SSO is chosen with arrow keys + Enter, else the first; 20 s budget per route, 50 s total; failure text now includes the menu items seen and the last output lines. Tests: cloud-first menu variant, parser/keys, failure message with menu.
- Unknown: what the real Colab menu's item 1 is and whether a screen follows after choosing it; the next failure text will show it (Copy log).

## 2026-12-14 Fix Round 2 — G5c: code accepted, then "Sign-in failed: ↑/↓ Navigate · enter Confirm Gemini 4 Hydrogen · high" (08:26)
- The link worked on Colab (menu fix G5b). After the code, real agy goes on to a first-run screen ("enter Confirm", default model Gemini 4 Hydrogen · high). submit() judged any other output as failure/exit and surfaced the last screen line as an error.
- Fix: only explicit rejection text (invalid_grant, state mismatch, token exchange failed, oauth2:, ...) is an error; "enter Confirm" screens get Enter (max 3); success = `agy login --status` rc 0 polled every 2 s; timeout message shows the last screen. Tests: confirm-screen fake, navigation hint is not an error.
- The failed attempt's process was killed, so that code is spent: tap Get sign-in link again.

## 2026-12-14 Fix Round 2 — G5d: Colab agy rejects `login` entirely (08:31)
- Phone error ended with `agy login --no-browser: Error: unexpected argument "login"`, and the plain-`agy` route showed first-run wizard screens ("[Next]", "enter Confirm Gemini 4 Hydrogen · high") instead of the login menu. Reading: the 08:26 sign-in had in fact saved a token, but `agy login --status` is unsupported on Colab's agy, so the backend kept reporting signed-out (and killed agy mid-wizard).
- Fix: status falls back, when `login` is rejected, to `agy models` listing real models, then to a saved oauth/token file; start() refuses with "Already signed in" instead of opening a pointless flow; wizard screens ([Next], press Enter to continue, enter Confirm) get Enter before and after the menu. Tests: fake without `login`, pre-menu wizard, already-signed-in.
- Unconfirmed on Colab: that item 1 of the wizard doesn't change the account choice; and what `agy models` prints there. Copy log on failure shows the last screens.

## 2026-12-14 Fix Round 2 — G5e: chat works but agy answers "no valid license (#3501)" (08:35)
- Phone: login was detected (no sign-in card), models loaded (Gemini 4 Hydrogen (High)), chat sent, every reply was "You do not have a valid license of this product ... try using the latest version and logging in again. (#3501)".
- Likely cause (not provable without the account): the 08:26 attempt saved a token, then my code killed agy in the middle of its first-run setup ("[Next]", "enter Confirm"). Other possibility: this Google account has no Antigravity entitlement; then re-signing in cannot help and the account itself must be checked.
- Fix: after the token appears, submit() now walks the remaining setup screens (Enter on each new one, until 3 s quiet, max 15 s) before stopping agy; logout clears the cached model list; app: "Sign in again" button under an assistant message containing the license error (core LicenseError, tested), which calls /auth/logout and restarts the sign-in card. Backend change is live after re-running the Colab cell; the button needs the new APK.

## 2026-12-14T08:05:42Z Terminal mode T2 - terminal backend (started; older G/F bug queues are replaced by the terminal_mode queue)
- New `backend/agyhost/terminal.py`: `TermSession` (pty child, 2 MiB ring buffer, per-byte sequence numbers, `since=` resume, slow-client drop), `TerminalManager` (one session per runtime). Routes in server.py: `POST /api/v1/term/start|stop`, `GET /api/v1/term/status`, `WS /api/v1/term/ws?token=&cols=&rows=&since=` (binary = output/raw input, JSON = hello/exit/resize/in/ping). Same per-session token as every other endpoint; unauthenticated sockets are closed with 4401 and start nothing.
- Persistence design: when `tmux` exists the pty child is a tmux client (`tmux -L msa new-session -A`), so the real `agy` runs inside the tmux server and a re-run Colab cell (new backend process) re-attaches to the same process. Without tmux the process survives WebSocket reconnects only. Colab image: tmux must be apt-installed by the notebook (done in a later commit of this queue).
- Dead end 1 (test, not product): fake TUI wrote through buffered `sys.stdout` inside its SIGWINCH handler -> `RuntimeError: reentrant call` killed it ~50% of runs and the test hung. Fixed with `os.write`. Lesson: any TUI helper must use unbuffered writes in signal handlers.
- Dead end 2: zombie after `tmux kill-server` looks alive to `os.kill(pid,0)` in a container whose init does not reap; the test reads /proc/<pid>/stat state instead.
- Tests (`backend/tests/test_terminal.py`, 7): input/unicode/Ctrl-C bytes, alt-screen passthrough, resize incl. clamping, reconnect keeps the same pid + full replay + `since` partial resume with repaint, exit code then fresh process, token enforcement, ring-buffer limit, tmux survives backend restart and explicit stop kills the program. Full backend suite 49 passed locally.

## 2026-12-14T08:12:34Z Terminal mode T1 verified, T2 done, T4/T5 backend done
- T1 evidence: Actions run 49241209517 (tunnel-smoke, real runner, commit 8720570). Real cloudflared 2026.12.0 on a fresh runner got **`quick tunnel provisioning failed with status 429: [10000] Tunnelstore request failed`** on HTTP/2 in both smokes, so the 429 is genuine Cloudflare quick-tunnel rate limiting of that egress IP, not a bug in our request. Behaviour verified: QUIC is skipped after a 429 (no hammering), 60 s Cloudflare cooldown across rounds, account-free fallback to Pinggy opened a real tunnel (`https://*.free.pinggy.net`), unauthenticated /health -> our 401, authenticated -> 200, and a **terminal WebSocket round trip** (type `z`, read `GOT:7a` from the fake TUI) passed through the real tunnel. The "origin web server returned an invalid or incomplete response" root causes were found earlier (G1: PAT/ReleaseStore argument order -> 502 hidden by Cloudflare; keep-alive 5 s vs cloudflared pool); they stay covered by test_g1_backend_errors.py and the idle re-check.
- New in this round: the Colab cell now also proves the **WebSocket upgrade** through the public address (`/api/v1/term/ws?probe=1`, answers `{"t":"probe"}` without starting agy) before it shows Connected; failure text says the tunnel passes web requests but not the live terminal connection. Tests: test_g1_diagnostics.py (+2).
- Dead end: patching `selfcheck.time.sleep` in a test patches the global `time.sleep`, which made the web-server start wait return instantly ("web server did not start within 10s"). Patch the retry function instead.
- T4 (backend): `termfiles.py` + routes `POST /api/v1/term/upload?type=true` (saves to `<workdir>/uploads/<safe name>`, never overwrites, 100 MB cap, optionally types the quoted path into the running terminal), `GET /api/v1/term/files`, `GET /api/v1/term/files/download` (folders as zip). Path escapes (`..`, absolute, symlink to /etc) are rejected with 400. Tests in test_term_state_files.py.
- T5 (backend): `termstate.py` `TerminalPersistence`: archives (a) agy credential files (`~/.gemini/**` names matching oauth/token/cred/account/installation_id/settings/config, plus any `antigravity*`/`agy*`/`jetski*` dir in ~, ~/.config, ~/.local/share), (b) conversation data (everything else under `~/.gemini` except logs/builtin/cache/plugins), (c) the working folder (deps and .git skipped) as `auth.tgz`/`conv.tgz`/`work.tgz` in release `a.<account>.term` of the private data repo, every 45 s only if a fingerprint changed (credentials fingerprinted by content so a refreshed token is saved), and again on `session/shutdown`. Restore on `POST /api/v1/term/session`: credentials+conversations always, working folder only into an empty folder (a backend restart on a live runtime never overwrites newer files). Public data repo refused; the PAT is never in an archive. Tests: full round trip into a clean home/workdir, refreshed-token save, account separation, restore-does-not-overwrite, route-level save+restore across two simulated runtimes. Never calls Google.
- **Needs Victor's real sign-in (unverifiable here):** the real credential file name/location written by the interactive `agy` on Colab (we archive by name pattern + wide directory scan, but the pattern list came from the Actions spike and the Termux/Colab behaviour may differ), and that agy accepts the restored token on a new runtime. The Settings screen of the next APK shows what was saved/restored so he can see this.
- Notebook now installs tmux with apt (best effort, non fatal).

## 2026-12-14T08:26:08Z Terminal mode T1 + T2 verified green on GitHub Actions
- Root cause of `tunnel-smoke` failure on `bf8ef84` (run `49241956763`): `tunnel._get` queried OS `systemd-resolved` first for brand-new `*.trycloudflare.com` hostnames, caching `NXDOMAIN` (`[Errno -2] Name or service not known`) for >60s before Cloudflare DNS propagated, while `selfcheck._get`, `selfcheck.check_ws`, and `scripts/tunnel_smoke.py` lacked `_public_dns` fallback.
- Fix (`c81ecfa`): `tunnel._get` probes `1.1.1.1`/`8.8.8.8` first for `*.trycloudflare.com` (never poisoning `systemd-resolved`), `selfcheck._get` delegates to `tunnel._get`, `selfcheck.check_ws` and `scripts/tunnel_smoke.py` fall back to `_public_dns` (`sock=` for `wss://`), and `colab.py` verifies both `/api/v1/health` and `/api/v1/term/ws?probe=1` inside the default `open_tunnel` verifier so edge/WS failures automatically fall back to Pinggy/localhost.run.
- Regression tests added in `backend/tests/test_tunnel.py` (`test_trycloudflare_uses_public_dns_first_to_avoid_negative_cache`, `test_selfcheck_falls_back_to_public_dns_on_gaierror`).
- Verified green on `c81ecfa`: `Tunnel Smoke Test` `49243764652` (simulated 429 -> Pinggy + real default_chain -> Pinggy, both passing authenticated `/health` and terminal WebSocket round trip), `Backend Tests` `49243764639` (including tmux persistence tests for T2), `G1 Repro` `49243764707`.

## 2026-12-14T08:40:00Z Terminal mode T3-T7 complete and signed release app-v1.0.20 published
- **T3 (Android Terminal Screen):** `TerminalScreen.kt`, `TerminalWebViewController.kt`, `core/TerminalKeys.kt`, `core/TerminalProtocol.kt`, and `assets/terminal/` (`xterm.js` + `addon-fit` + `terminal-links.js`) wire full interactive TUI rendering, `since=` tmux resume (`replay_bytes`), Esc/Tab/S-Tab/Ctrl/Alt sticky keys, arrow keys (normal & application-cursor), Paste button, font size, copy selection, and Google sign-in link banner + Custom Tab opening.
- **T4 (Files):** Android Attach SAF picker uploads via `POST /api/v1/term/upload?type=true` into `uploads/` and types the shell-quoted path; `TerminalFilesSheet.kt` browses `workdir`, inserts path on tap, and streams files or folder zips via `GET /api/v1/term/files/download` into SAF destinations.
- **T5 (Persistence):** Backend `TerminalPersistence` verified across 61 backend tests (`49244666381`) including token-refresh fingerprinting, account separation, private-repo enforcement, and live-workdir non-overwrite; Android Settings displays live sync status and `"Save state now"`. Requires Victor's real Google sign-in on device to verify the exact live `agy` credential files and cross-runtime reuse.
- **T6 (Navigation & Failure Controls):** `Show Colab` and `Disconnect and stop runtime` appear on both Home and Terminal screens even when `errorText != null` (`SessionNavigation.showSessionControls(..., hasError)`), and `"Return to terminal"` appears in both Home top bar and content card when live.
- **T7 (App Icon):** Confirmed `ic_launcher_foreground.xml` (navy/teal terminal speech-shield `>_` + spark), `ic_launcher_background.xml`, monochrome vector `ic_launcher_monochrome.xml`, and all 10 density PNGs differ completely from `MotionSalt-Upscaler`; `scripts/verify_launcher_apk.py` verified every compiled APK in release run `49245412554`.
- **CI & Release:**
  - `Backend Tests`: `49244666381` (61 passed)
  - `Tunnel Smoke Test`: `49244666482` (real Pinggy fallback + authenticated `/health` + terminal WS round-trip)
  - `G1 Repro`: `49244666359`, `G2 Sign-in (real agy)`: `49244666449`
  - `Android Build, Tests & Release`: `49245412554` (JS tests 9/9 passed, `:core:test`, `:colabhost:testDebugUnitTest`, `:app:testDebugUnitTest` including Robolectric `TerminalScreenUiTest` + `TerminalApiClientTest`, signed `app-v1.0.20`)
  - Release URL: https://github.com/motionssalt/motionsalt-agent/releases/tag/app-v1.0.20

## 2026-12-14T09:13:00Z Fix terminal WebView 1-row collapse, theme background, and touch scroll (app-v1.0.22)
- **Root cause from device screenshot (`app-v1.0.20`, Light theme):**
  1. `terminal.html` gave `html,body` fixed `background:#0A0E14` without `height:100%`/`position:fixed` and `.xterm` lacked `height:100%`, while `terminal-app.js` called `fit.fit()` + `A.onReady(cols, rows)` immediately on load before Android `AndroidView` finished measuring `#t`. When initial height was 1 row, tmux/PTY started tiny and `.xterm` painted only row 0 (`#FAFBFD`) while `#t` padding and rows below stayed dark `#0A0E14`.
  2. `setDark(false)` only updated `document.body.style.background`, leaving `html` and `#t` `#0A0E14`, and `TerminalWebViewController` did not set `WebView.setBackgroundColor(...)`, `MATCH_PARENT` `LayoutParams`, `loadWithOverviewMode = false`, `isAlgorithmicDarkeningAllowed = false` (API 33+), `OnLayoutChangeListener` fit triggers, or `fit()` after `TermControlEvent.Hello`.
  3. Native Android WebView vertical scrollbars remained enabled (`10px` `#BFBFBF` thumb visible), while `xterm.js` 6.0.0 did not scroll terminal scrollback on mobile finger drags without custom `touchstart`/`touchmove` translation to `term.scrollLines(...)`.
- **Fix (`0312d63`):**
  - `terminal.html`: locked `html,body` (`position:fixed;inset:0;width:100%;height:100%;overflow:hidden`), `#t` (`position:absolute;inset:0;padding:2px 4px;touch-action:none`), `.xterm{width:100%;height:100%}`, and `.xterm .xterm-viewport{overflow-y:hidden!important;background:transparent!important}`.
  - `terminal-app.js`: gated `A.onReady` on `#t` having real bounds (`>=32x32` via `ResizeObserver` / `resize` / `fonts.ready`, 350ms fallback), synced `documentElement`, `body`, `#t`, and `term.refresh` inside `setDark()`, and added vertical touch-swipe -> `term.scrollLines()` handling.
  - `TerminalScreen.kt` & `TerminalWebViewController.kt`: set `MATCH_PARENT` `LayoutParams`, synced `WebView.setBackgroundColor` on attach + Compose `update` + `setDark`, disabled scrollbars and `isAlgorithmicDarkeningAllowed` (API 33+), and refit via `OnLayoutChangeListener` + `TermControlEvent.Hello`.
- **Verification:**
  - Headless Chromium (`playwright-core`, mobile touch profile `412x800`): confirmed `onReady` stays `0` at `412x1`, fires `50x52` after `412x800`, fills full viewport (`xtermH=796`, `rowCount=52`, `docScrollH=800`), matches `#FAFBFD`/`#0A0E14` across all layers, and scrolls lines on touch drag.
  - JS unit suite (`node --test app/terminal-js-tests/*.test.js`): 2 suites (`layout.test.js` + `links.test.js`) passed.
  - Android CI (`Android Build, Tests & Release` run `49251047982`): `tests` (`151520903431`, incl. Robolectric `TerminalScreenUiTest`) and `release` (`151521929648`) both passed.
  - Release URL: https://github.com/motionssalt/motionsalt-agent/releases/tag/app-v1.0.22

## 2026-12-14T10:28:00Z Revert Termux app mode + run unofficial wallentx/antigravity-cli-termux in Colab
- **Direction fix:** Reverted the unwanted Termux local-host Android app migration cleanly (`a295cac`) back to the Colab Terminal Mode baseline and published clean signed release **`app-v1.0.25`** (CI run `49263796391`, `https://github.com/motionssalt/motionsalt-agent/releases/tag/app-v1.0.25`).
- **Why direct `install.sh` cannot run directly on Colab (`reports/spike-49263824176.md`):**
  - `wallentx/antigravity-cli-termux` (`dev/install.sh`) explicitly aborts (`exit 1`) when `TERMUX_VERSION`/`PREFIX` are missing, and `antigravity-termux-standalone.tar.gz` ships an Android Bionic ARM64 C bootstrapper `agy` (`/system/bin/linker64`) + VA39-patched ARM64 Linux binary `agy.va39` (`/lib/ld-linux-aarch64.so.1`).
- **Verified Colab execution (`reports/spike-49264476577.md`):**
  - Installing `qemu-user-static` + `libc6-arm64-cross` on `ubuntu-24.04` `x86_64` and running `qemu-aarch64-static -L /usr/aarch64-linux-gnu agy.va39` works cleanly end-to-end: `--version` -> `1.5.30`, `login --no-browser` -> prints `accounts.google.com` OAuth URL, `acp` `initialize` -> full JSON-RPC handshake, and interactive PTY `agy` renders the full ANSI sign-in TUI.
- **Implementation:**
  - `backend/agyhost/runner.py`: `ensure_agy_installed()` downloads `wallentx/antigravity-cli-termux` `antigravity-termux-standalone.tar.gz` into `~/.local/share/wallentx-agy/agy.va39` and writes an executable `~/.local/bin/agy` wrapper invoking `qemu-aarch64-static -L /usr/aarch64-linux-gnu` with absolute paths (unaffected by per-account `HOME` overrides in `agy_env()`).
  - `notebooks/MotionSalt_Agent_App.ipynb`: pre-installs `tmux qemu-user-static libc6-arm64-cross` in the background setup thread alongside the repo download.
  - `backend/tests/test_wallentx_colab.py`: tests tarball extraction, QEMU wrapper generation, `HOME`-override safety, Termux fallback, and notebook validation.

## 2026-12-14T11:20:30Z OpenCode Round Started
- Added `opencode_round` queue (Part A: A1-A7 local-first smoothness; Part B: B1-B7 auto-run, API keys, FreeLLMAPI, OpenCode, safety, README, concurrent runtime sharing) to `BUILD_STATE.json`.
- Confirmed `host-frontend/index.html` placeholder already exists; host does not require web applet work.
- Local verification note: `backend/tests/test_g1_diagnostics.py` and `test_term_state_files.py` currently import `from tests.test_agyhost import ...`, which in this container is shadowed by an unrelated globally installed `/usr/local/lib/python3.13/dist-packages/tests/__init__.py` unless `backend/tests/__init__.py` exists; JS tests (`node --test app/terminal-js-tests/*.test.js`) pass 2/2 suites (11 assertions).
- Intent: execute A1 (full network-wait audit of every user action across Android + backend + JS) before implementing A2-A7 and B1-B7.

## 2026-12-14T11:22:30Z A1 Audit — Every action that waits on the network or drops state
Measured across Android UI (`AppRoot`, `TerminalScreen`, `TerminalWebViewController`, `HomeAndSettingsScreens`, `TerminalFilesSheet`, `ChatScreen`, `AgentViewModel`, `AgentApiClient`, `GitHubDataRepoClient`), JS (`terminal-app.js`), and backend (`server.py`, `terminal.py`, `termstate.py`, `runner.py`):

1. **Typing (`terminal-app.js:42`, `TerminalWebViewController.kt:402-405, 438-445`)**:
   - Every keystroke in xterm.js calls `A.onInput(d)` -> `ws.send(inputJson(d))` -> PTY -> `agy` TUI echoes back over WS before characters appear/update. Under a 2s RTT or dropped socket: each keystroke stalls 2s+, IME composition/autocorrect/swipe breaks TUI cursor state, offline sends are silently dropped (`webSocket ?: return`), and unsent text is lost on restart.
   - Chat mode (`ChatScreen.kt:107`, `AgentViewModel.kt:906-936`): `inputText` is unpersisted `remember` state; offline sends block on a connect modal instead of queuing locally.
2. **Scrolling & History (`terminal-app.js:10, 57-85`, `terminal.py:266, 268`, `TerminalWebViewController.kt:340, 364`)**:
   - `xterm.js` `scrollback: 20000` works locally in normal buffer (`tmux` `mouse off`), **but** full-screen TUIs (`agy` / `opencode`) use the alternate screen buffer (`?1049h`) where xterm has zero scrollback and redraws overwrite prior output. No local search UI, and no local readable transcript view exists.
   - On WS overflow or reconnect, `TerminalWebViewController` calls `msaTerm.reset()` (`line 340`), wiping phone-side scrollback, and `server.py:408` triggers `sess.redraw()` (`SIGWINCH` full repaint).
3. **Menus (`TerminalScreen.kt:267`, `ChatScreen.kt:228`)**:
   - Terminal More menu & extra keys bar are purely local (0 ms).
   - Model menu and chat drawer depend solely on in-memory `ui.models` / `ui.chats` populated on connect; empty when offline or before connect completes.
4. **Screen switches (`TerminalScreen.kt:151-179`, `AppRoot.kt:71-92`)**:
   - `TerminalWebViewHost` creates and **destroys** the `WebView` on `DisposableEffect` dispose whenever the user leaves `AppRoute.Terminal` (e.g., to `Home`, `Settings`, or showing Colab). Switching back recreates `WebView`, reloads `terminal.html`, closes and reopens the terminal WebSocket, and loses xterm's in-memory scrollback!
5. **Files (`AgentViewModel.kt:651-675, 955-971`, `TerminalFilesSheet.kt`)**:
   - `openTerminalFilesSheet()` and every directory tap call `client.listTerminalFiles(relPath)` with no local cache: blocks showing `"Loading working folder..."` on every open/navigation, unreadable when Colab is off. No local cache of opened/viewed text files or last-updated timestamp.
6. **Chats & Transcripts (`AgentViewModel.kt:732-791`)**:
   - `openChatsFor()` offline clears `chats` & `timeline` and hits GitHub API (`fetchChatList`/`fetchChat`) directly without showing a local cache first; fails if network is cut. Terminal mode has no local cached transcript readable offline.
7. **Settings (`HomeAndSettingsScreens.kt:336-494`, `AgentViewModel.kt:705-729`)**:
   - `AppPrefs` & `PatKeystoreStorage` load immediately locally, but `termSessionStatus` (persistence status, saved timestamps, workdir) is only fetched from live Colab and not cached locally; `"Save state now"` waits on synchronous backend release upload.
8. **Startup & Connect (`AgentViewModel.kt:196-212, 335-414`)**:
   - `AgentViewModel.init` does not load cached chats/files/models/settings/drafts/last-updated timestamps.
   - `connectWithCode()` runs `health()` -> `openTerminalSession()` (synchronous GitHub Release check + download/extract of `auth.tgz`, `conv.tgz`, `work.tgz`) sequentially **before** calling `terminal.attachClient(client)`, delaying terminal startup until all remote archives finish restoring.
9. **Sync, Uploads, Downloads & Connection State (`TerminalWebViewController.kt:312-406`, `AgentViewModel.kt:603-703`)**:
   - WebSocket uses uncompressed frames (`ws="websockets"` without permessage-deflate negotiation or app-level gzip/chunk coalescing), `evalJs` posts per chunk without `requestAnimationFrame` batching, no RTT/latency measurement or quiet connection badge, and `uploadTerminalAttachments` reads entire files into RAM (`readBytes()`), blocks `uploadingFiles`, has no byte progress, and cannot resume after a drop. `downloadTerminalFileTo` also has no progress or Range resume.

Intent: implement Part A (A2-A7) systematically, keeping all WebView/scrollback state alive across routes, adding local SQLite/JSON cache, offline queue, compressed incremental WS, background resumable transfers, and automated 2s-delay + offline tests.

## 2026-12-14T11:26:50Z Part A backend + core foundations
- Backend (`terminal.py`, `termfiles.py`, `server.py`, `colab.py`):
  - Added idempotent input `id` + `enter` support (`TermSession.write_with_id` + `ack` frame) so queued offline sends never execute twice on retry.
  - Enabled `ws_per_message_deflate=True` on uvicorn, added `z=1` zlib frame compression, coalesced output bursts up to 64 KB per frame, removed `sess.redraw()` on `since=` partial reconnects, and added `ts` RTT echo to `ping`/`pong`.
  - Added resumable chunked upload (`/api/v1/term/upload/chunk`, `/api/v1/term/upload/status`), HTTP `Range` (`206`) downloads, and `/api/v1/term/files/read` preview.
- Core (`TerminalProtocol.kt`, `TerminalKeys.kt`, `TerminalSendQueue.kt`, `TerminalTranscript.kt`, `PartACoreTest.kt`):
  - Added `encodeComposeSubmit`, `z=1` frame decoding, `Ack`/`Pong(ts)`, persistent single-flight `TerminalSendQueue`, and ANSI-stripping deduplicating `TerminalTranscriptBuffer`.
- Verified: `test_terminal.py`, `test_part_a_sync_transfers.py`, and `test_term_state_files.py` (18/18 passed).

## 2026-12-14 Part A compile fix
- CI runs 49276629640 / 49277090408 failed in :app:compileDebugKotlin: `StoredChat` field is `chatId` (not `id`), `LocalCacheStore` import missing in AgentViewModel, and `TransferManager.runUpload` had a branch typed `Any` instead of `Long`. Fixed all three; unknown-size uploads now stage once to measure, then upload with the measured total.
- Tooling note: job log download redirects to a blob host that is not reachable from the agent sandbox; read CI logs from the `ci-logs` branch (scripts/ci_publish_log.sh) instead.

## 2026-12-14 Part B progress (B1, B5, B7 core)
- FreeLLMAPI facts (checked in repo clone, tag v0.16.72, MIT): Node >=20.18 <25; `HOST=127.0.0.1` restricts binding; PORT default 3001; declarative startup config via `FREEAPI_CONFIG_PATH`/`FREEAPI_CONFIG_JSON` (admin, keys[{platform,key}], customProviders, models, fallback, routing); login `POST /api/auth/login` -> bearer; unified key `GET /api/settings/api-key`. It syncs a signed model catalog from freellmapi.co twice a day (outbound only; no keys or prompts sent per its README).
- B1: `toolPermission: always-proceed` merged into ~/.gemini/antigravity-cli/settings.json after restore and at every launch; `--dangerously-skip-permissions` only when `agy --help` lists it. No separate edit-mode key is documented, the skip flag/setting covers edits and commands. Unverified against a real signed-in agy (needs Victor's real run).
- B5: agent env scrubbed (GitHub/PAT/TOKEN/API_KEY/provider vars; agy's own AGY_CLI_FORCE_FILE_TOKEN_STORAGE whitelisted); `ReleaseStore.delete_release` refuses by default (DeletionRefused) and no server route deletes releases; `backup_workspace` copies the workspace aside before any pull that changes files.
- B7: `teamsync.py` append-only revisions per runtime (`files.<rev>.<runtime>.tgz` + manifest with base/seen ancestry); 3-way merge per file; both-changed => conflict copy `name.conflict-<who>-r<rev>`; concurrent same-rev saves become sibling heads and are joined by the next sync; presence = one asset per runtime. Dead end: first version diffed only the newest head against our base and treated a sibling's missing file as a delete; fixed with ancestry (descendant => our base, sibling => its own base).

## 2026-12-14T12:10:00Z B1 completion & probe 49282365528
- Verified in GitHub Actions spike 49282365528: `wallentx` `agy.va39 --help` supports both `--dangerously-skip-permissions` and `--mode` (`accept-edits, auto, plan`). `agentcfg.agy_argv` now adds `--mode accept-edits` when listed in `--help` so file edits are auto-accepted as well as commands, in addition to merging `toolPermission: always-proceed` into `settings.json` on every restore and launch.
- Verified `anomalyco/opencode` `v2.5.1` (`opencode-linux-x64.tar.gz`) runs standalone on Ubuntu 24.04 x86_64 and supports `--auto`, `--standalone`, `--continue`, `--session`, and `opencode run --auto`.
- Wired Settings toggle `"Run commands without asking"` (on by default in `AppPrefs`) to `/api/v1/term/session` and `/api/v1/term/config`, and scrubbed child env in `acp.py`, `login.py`, and `runner.py`.

## 2026-12-14T12:20:00Z B1 CI fix + B2 completion
- Fixed two failures on `231e07c`:
  1. `termstate.TerminalPersistence.restore()` unconditionally wrote `~/.gemini/antigravity-cli/settings.json` even for an untouched account, breaking `test_term_state_files` isolation check (`not (h3 / '.gemini').exists()`). Now `restore()` merges `settings.json` when anything was restored or `.gemini` exists, and `open_terminal_session()` + `colab._default_terminal` + `runner.init_session` always apply `merge_agy_settings`.
  2. `SettingsScreenContent` in `HomeAndSettingsScreens.kt` still referenced `onBack`/`vm` from before refactor; fixed to pure callbacks and added default-valued B2 API key callbacks.
- Implemented **B2 (API Keys Settings)**:
  - `ApiProviders.kt` & `providers.py`: 15 curated pure API-key FreeLLMAPI providers (Google AI Studio, Groq, OpenRouter, Cerebras, Mistral, NVIDIA NIM, Cohere, HuggingFace Router, Ollama Cloud, Zhipu GLM, Requesty, Routeway, Sea-Lion, LongCat, Cloudflare). Zero keyless or subscription/login-borrowing providers.
  - `ApiKeysKeystoreStorage.kt`: Android Keystore AES-GCM encrypted storage on device + registers every key with `Redaction`.
  - `GitHubDataRepoClient.kt` & `teamkeys.py`: LWW per-provider sync to `team.keys` release (`api_keys.json`) in the private data repo using `.new`/`.prev` atomic asset swap after `requirePrivateTarget`.
  - `ProviderKeyTester.kt`, `/api/v1/providers/test`, `/api/v1/term/keys`, `HomeAndSettingsScreens.kt`: Add/Edit/Delete/Test/Get-key UI with explicit notice that everyone with access to the data repo can use the keys; raw keys redacted from logs and error messages.

## 2026-12-14T12:28:00Z B3 FreeLLMAPI integration
- Verified locally with Node 22 and `tashfeenahmed/freellmapi` `v0.16.72` (`dc8228cd`):
  - `npm ci --workspace=shared --workspace=server --include-workspace-root=false && npm run build -w server` compiles in ~8s with `better-sqlite3` and all `.ts` DB migrations included in `server/dist`.
  - Setting `NODE_ENV=production` triggers automatic DB migrations on boot and requires a 64-hex `ENCRYPTION_KEY` (stored `0600` inside `/tmp/msa-freellm/state/`, outside `workdir`).
  - `FREEAPI_CONFIG_JSON` avoids writing plaintext provider keys to disk.
  - Setting `settings['keyless_defaults'] = 'skip'` and pruning `api_keys` outside `providers.ALLOWED_IDS` guarantees no keyless or login-borrowing providers run.
  - Added `freellm.py`, wired into `colab.py`, `termstate.py`, `server.py`, and `test_part_b_freellm.py` (with Node 22 in `backend-tests.yml`). Fixed `PartBApiKeysTest.kt` `Add key` selector (`onAllNodesWithText(...)[0]`).

## 2026-12-14T12:35:00Z B4 OpenCode v2.5.1 integration
- Probed real `opencode v2.5.1` (`opencode debug paths` and live OpenAI SSE loop):
  - Data/sessions live in `~/.local/share/opencode` (`opencode.db`) and `~/.local/state/opencode`; caches in `~/.cache/opencode`.
  - Custom `@ai-sdk/openai-compatible` model entries require `"tool_call": true` for OpenCode to advertise `edit`, `write`, `shell`, etc.
  - Shell tool name in `v2.5.1` is `"shell"` (`{"command": ...}`) and edit tool is `"edit"` (`{"path", "oldString", "newString"}`).
  - Added `backend/agyhost/opencode.py`, updated `snap.py`, `agentcfg.py`, `terminal.py`, `runner.py`, `termstate.py`, `server.py`, `colab.py`, and Android UI (`AppPrefs`, `AgentApiClient`, `AgentViewModel`, `TerminalWebViewController`, `HomeAndSettingsScreens`, `TerminalScreen`) with an agent switcher (`Antigravity` vs `OpenCode`) and `test_part_b_opencode.py` + `PartBAgentSwitcherTest.kt`.

## 2026-12-14T12:38:00Z Fix CI failures from B4 commit (`b35d64b`)
- `opencode.py`: closed file descriptor returned by `tempfile.mkstemp(...)` before `os.replace`, fixing `OSError: [Errno 26] Text file busy` in `test_opencode_real_edits_file_and_runs_command_without_prompt`.
- `server.py`: added `agent: str = "agy"` (plus `teammate` and `runtime_id` for B7) to `SessionInitReq`, fixing HTTP 400 (`AttributeError` on `req.agent`) in `test_session_route_saves_on_shutdown_and_restores_on_new_runtime`.
- `HomeAndSettingsScreens.kt`: replaced `AlertDialog` for API key entry with an in-window modal `Surface` scrim inside `SettingsScreenContent`, avoiding Robolectric `Dialog` window `AppNotIdleException` in `PartBApiKeysTest`.
- `runner.py`: added Ubuntu-sources fallback for `apt-get update` in `_ensure_qemu_arm64_runtime` so broken 3rd-party apt repos (e.g. `packages.microsoft.com` 403 on GitHub Actions) do not block `qemu-user-static` installation.

## 2026-12-14T12:42:00Z B5, B6, and B7 completion
- **B5 (Auto-run safety)**:
  - Added `FREEAPI` to `agentcfg._SECRET_NAME` and `set -g update-environment ''` in `terminal.tmux_conf_text()` so neither `FREEAPI_CONFIG_JSON`, `GITHUB_PAT`, nor provider keys can leak into agent shells.
  - Wired `agentcfg.backup_workspace` into `runner.AgentSessionManager.open_chat` before `proj.tgz` extraction over non-empty workspaces, and into `TeamSync.sync` before writing `.conflict-*` files.
  - Expanded `test_part_b_safety.py` to test `DataStore.purge_account` refusal on `ReleaseStore`, secret-free `opencode` + `terminal` env and workdir/home trees, and workspace backup before `open_chat` overwrite.
- **B6 (README)**:
  - Updated `README.md` with step-by-step instructions and direct links for all 15 supported API-key providers, what to do when free limits run out, OpenCode/FreeLLMAPI failover, auto-run safety, and team sharing.
- **B7 (Team sharing across concurrent runtimes)**:
  - Added `snap.safe_extract_new_only` for non-clobbering conversation merges.
  - Wired `TeamSync` (`team.shared` project files + `team.presence` heartbeat/peers) and `team.state` (shared `auth.tgz` / `conv.tgz`) into `termstate.open_terminal_session` and `TerminalPersistence`, plus `/api/v1/term/persist` peer refresh and `teammate`/`runtime_id` in `SessionInitReq`.
  - Updated Android (`AgentApiClient`, `LocalCacheStore`, `AgentViewModel`, `TerminalScreen`, `HomeAndSettingsScreens`) to pass teammate nickname, poll active peers, display `Active teammates: ...` in Terminal & Settings, and show conflict notices when both copies are kept.
  - Added end-to-end two-runtime concurrent save + 3rd runtime restore + active peers test in `test_part_b_teamsync.py`, plus `TerminalApiClientTest` and `TerminalScreenUiTest` coverage.


## 2026-12-14T13:43:55Z Round Fixes & UI — Part A started
- Added `round_fixes_ui` section (A1-A8) to `BUILD_STATE.json`.
- Baseline release: `app-v1.0.36`.
- Scope for this session: Part A (A1-A8) fixes + regression tests + signed APK release. Stop before Part B.


## 2026-12-14T13:57:17Z Round Fixes & UI — Part A (A1-A8) released as app-v1.0.41 (STOP GATE)
- **OpenCode v2.5.1 & FreeLLMAPI v0.16.72 probe (`reports/spike-49300623195.md`)**:
  - OpenCode v2.5.1 built-in theme names include `"opencode"` and `"github"`; live mode is stored in `~/.config/opencode/tui.json` (`theme`, `theme_mode`) and `~/.local/state/opencode/kv.json` (`theme_mode`).
  - FreeLLMAPI v0.16.72 sets `X-Routed-Via: <platform>/<modelId>` on `/v1/chat/completions`, `/v1/messages`, and `/v1/responses` (and `"cache"` / `"idempotency"` on replays).
- **Implemented & verified A1-A8**:
  - A1: BackHandler hierarchy (`SessionNavigation.resolveBack`) + route back stack + Home moves task to back.
  - A2: Persistent Colab & Terminal WebViews in `AppRoot` + `SessionService` wake lock & WiFiLock.
  - A3: Explicit Minimize buttons for Colab & Terminal + compact `MinimizedSessionBar` restore bar.
  - A4: `tmux set -g mouse on` + `/api/v1/term/history`, alt-screen SGR wheel / arrow fallback + normal-buffer momentum, `requestDisallowInterceptTouchEvent`, full-height `InlineTranscriptHistoryView` + `"Load tmux history"` + Jump to bottom.
  - A5: Upscaler-style `Permissions.kt` with `POST_NOTIFICATIONS` system popup and `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` direct dialog.
  - A6: Distinct `SessionService` notifications (ongoing `510`, connected `520`, agent finished / waiting `530`, disconnected / runtime ended `599`) + `AgentNotificationDetector` + OSC 9/777/bell forwarding.
  - A7: Loopback `RoutedViaProxy` in `freellm.py` + WS `model` events + `/api/v1/term/status` + `/api/v1/freellm/status` + `"Now using: provider/model"` strip.
  - A8: Full 16-color >=4.5:1 WCAG ANSI light/dark palettes + OSC 11/10 replies + `COLORFGBG` + live OpenCode theme sync via `/api/v1/term/config`.
- **CI Verification**:
  - Backend tests (`49301443052`): 99 passed, 0 failed.
  - Terminal JS tests (local + CI `49301884191`): 4/4 suites passed.
  - Android build, unit/Robolectric tests & signed release (`49301884191`): green (`BUILD SUCCESSFUL`).
- **Release**: `app-v1.0.41` (https://github.com/motionssalt/motionsalt-agent/releases/tag/app-v1.0.41, commit `8729875`, versionCode `41`, same signing key, `com.motionsalt.agent`, 4 verified APKs).
- **STOP GATE**: Stopping here. Part B UI rebuild must run in a fresh session.
