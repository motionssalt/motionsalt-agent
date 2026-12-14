# Migration to `wallentx/antigravity-cli-termux` (Termux Local Host)

Date: 2026-12-14
Target CLI: [`wallentx/antigravity-cli-termux`](https://github.com/wallentx/antigravity-cli-termux) (`dev` branch)

```bash
pkg update && pkg install curl
curl -fsSL https://raw.githubusercontent.com/wallentx/antigravity-cli-termux/dev/install.sh | bash
```

---

## 1. Why Switch

Previously, **MOTIONSALT Agent** launched Google's official x86_64 Linux `agy` binary (`https://antigravity.google/cli/install.sh`) inside a **Google Colab** runtime, tunneling HTTP and WebSocket traffic through `cloudflared`, Pinggy, or `localhost.run` back to the Android app. That path suffered from:

- Colab session disconnections, account WebView prompts, and runtime reclaim timeouts.
- Quick-tunnel provisioning failures (`429 Tunnelstore request failed`), DNS negative caching, and tunnel drops.

Switching to **`wallentx/antigravity-cli-termux`** moves the primary execution host onto the Android device itself inside **Termux (`com.termux`)**, eliminating Colab and public tunnels from normal use while preserving the terminal UI, extra keys, bracketed paste, clickable OAuth links, file upload/download, and private GitHub data persistence (`motionssalt/motionsalt-agent-data`).

---

## 2. Technical Analysis of `wallentx/antigravity-cli-termux`

Inspecting `install.sh`, `build.sh`, and `lib/agy_helper.c` (`dev` branch, release `v1.5.30`) establishes exact runtime constraints:

1. **Architecture & OS:** `aarch64` only, native Termux only (`TERMUX_VERSION` and `PREFIX` must be non-empty; `$PREFIX/bin` must exist). It explicitly refuses non-Termux Linux environments (such as Colab or PRoot).
2. **Twin-binary layout:**
   - `$PREFIX/bin/agy`: C bootstrapper compiled against Android Bionic (`lib/agy_helper.c`). It clears `LD_PRELOAD` and `LD_LIBRARY_PATH`, sets `GODEBUG=netdns=cgo` and `SSL_CERT_FILE=$PREFIX/etc/tls/cert.pem`, verifies `$PREFIX/etc/resolv.conf`, checks CPU LSE atomics via `getauxval(AT_HWCAP)` (wrapping with `$PREFIX/bin/qemu-aarch64` if missing), and execs `$PREFIX/glibc/lib/ld-linux-aarch64.so.1 --library-path $PREFIX/glibc/lib $PREFIX/bin/agy.va39`.
   - `$PREFIX/bin/agy.va39`: VA39-patched ARM64 glibc Antigravity engine binary.
3. **Required Termux packages:** `curl`, `tar`, `glibc-repo` + `glibc`, `ca-certificates`, `resolv-conf`, `python`, `tmux`, and `qemu-user-aarch64` (only when `/proc/cpuinfo` lacks `atomics`).
4. **Non-interactive install hook:** `install.sh` honors `AGY_INSTALL_SKIP_LAUNCH=1`, exiting cleanly after verifying `$PREFIX/bin/agy --version` instead of blocking inside `exec agy`.

---

## 3. Target Architecture (Termux Host + MOTIONSALT Agent)

### Why run inside Termux (`com.termux`) rather than app-private `filesDir`
- On Android 10+ (`targetSdk 37`), SELinux (`app_data_file`) blocks `execve`/`mmap(PROT_EXEC)` on binaries downloaded into `filesDir`, and `wallentx/antigravity-cli-termux` itself depends on Termux's `$PREFIX/glibc`, `$PREFIX/etc/tls/cert.pem`, and `$PREFIX/etc/resolv.conf` plus in-place `agy update`.
- Running the lightweight **`agyhost`** Python PTY/tmux host inside **Termux** bound to **`127.0.0.1`** lets `wallentx/antigravity-cli-termux` execute natively with zero SELinux conflicts, zero public tunnels, sub-millisecond loopback latency, and full tmux persistence.

### How Termux + App Communicate Safely
1. **Loopback HTTP + WebSocket (`127.0.0.1:<port>`):**
   - `agyhost` binds exclusively to `127.0.0.1` and requires the same ephemeral `Bearer` `session_token` encoded in `MSA1.` pairing codes (`{"v":1,"url":"http://127.0.0.1:<port>","token":"...","id":"termux"}`).
   - Android `res/xml/network_security_config.xml` keeps `cleartextTrafficPermitted="false"` for all remote hosts while allowing cleartext solely for `127.0.0.1` and `localhost`.
2. **One-command bootstrap + automatic 1-tap start (`scripts/termux_start.sh`):**
   - First run: user copies/pastes one command into Termux (or taps **Copy setup command** -> **Open Termux** in-app). `scripts/termux_start.sh`:
     1. Installs missing Termux prerequisites (`curl`, `tar`, `python`, `tmux`, `ca-certificates`, `resolv-conf`, `glibc-repo`/`glibc`, and `qemu-user-aarch64` if needed).
     2. Installs `wallentx/antigravity-cli-termux` (`dev`) with `AGY_INSTALL_SKIP_LAUNCH=1` if `$PREFIX/bin/agy` is absent.
     3. Enables `allow-external-apps = true` in `~/.termux/termux.properties` and reloads Termux settings so future starts run silently from MOTIONSALT Agent via `com.termux.RUN_COMMAND`.
     4. Installs/updates `agyhost` into `~/.local/share/motionsalt-agent/` using pure-Python runtime deps (`starlette`, `uvicorn`, `h11`, `wsproto`, `requests`, `python-multipart` — avoiding Rust `pydantic-core` compilation failures on Android `aarch64`), starts or reuses the healthy local `127.0.0.1` server, and opens `motionsalt-agent://connect?code=MSA1....` to return directly to the app terminal.
   - Subsequent runs: tapping **Start in Termux** in MOTIONSALT Agent invokes `com.termux.app.RunCommandService` silently in the background (`com.termux.RUN_COMMAND`), receives the `MSA1.` code via explicit `BroadcastReceiver` callback or deep-link, and connects straight into `TerminalScreen`.
3. **Pure-Python ASGI compatibility (`backend/agyhost/server.py`):**
   - PyPI does not publish `android_arm64` wheels for `pydantic-core` (needed by `fastapi`).
   - `agyhost/server.py` retains `FastAPI` when present (Colab / desktop / CI) and provides a pure-Starlette compatible router fallback (`_CompatApp`) when `fastapi` is absent on Termux, preserving identical REST + WebSocket behavior.
4. **Legacy Colab fallback:**
   - Existing Colab WebView / notebook support remains available under a secondary **Remote Google Colab (Legacy)** section on Home so existing persistence data and tests remain intact.

---

## 4. Migration Checklist

| Step | Scope | Details |
| --- | --- | --- |
| **M1** | **Docs & Plan** | Document migration architecture in `docs/MIGRATION_TERMUX.md`, `BUILD_STATE.json`, and `docs/FINDINGS.md`. |
| **M2** | **Backend & Termux Bootstrap** | Update `runner.py` (`find_agy`, `agy_env`, `ensure_agy_installed` for Termux), `terminal.py` (`default_workdir` in Termux), `server.py` (pure-Starlette fallback when `fastapi`/`pydantic` unavailable), `colab.py`/`local_host.py` (`--host 127.0.0.1` local entrypoint reusing or starting server + emitting `MSA1.`), and `scripts/termux_start.sh`. |
| **M3** | **Android Termux Integration** | Add `network_security_config.xml` (loopback cleartext only), `com.termux.permission.RUN_COMMAND` + `<queries>` for `com.termux`, `TermuxHostBridge` + `TermuxResultReceiver`, Termux-first `HomeScreen` (with one-tap Start / Copy command / Open Termux / MSA1 paste + Legacy Colab collapsible card), and updated `SessionService` + `SettingsScreen` copy. |
| **M4** | **Tests & CI** | Add Python tests (`backend/tests/test_termux_migration.py`) covering Termux `find_agy`/`ensure_agy_installed`, `TERMUX_VERSION`/`PREFIX` preservation in `agy_terminal_env`, pure-Starlette fallback routes + `/api/v1/term/ws`, and `local_host` pairing/reuse; add Android unit/Robolectric tests (`TermuxHostBridgeTest` + `TerminalScreenUiTest`). Verify all GitHub Actions workflows green. |
| **M5** | **Release & Docs Sync** | Build and publish a new signed APK release (`app-v1.0.x`), update `README.md`, `BUILD_STATE.json`, and `docs/FINDINGS.md`. |
