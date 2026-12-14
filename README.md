# MOTIONSALT Agent

A native Android terminal and mobile UI front end (Kotlin + Jetpack Compose) for Antigravity CLI (`agy`) running locally on-device inside **Termux (`com.termux`)** via [`wallentx/antigravity-cli-termux`](https://github.com/wallentx/antigravity-cli-termux) (`dev` branch), with optional encrypted cloud persistence in a **private** GitHub repository (`motionssalt/motionsalt-agent-data`) and a collapsed legacy Google Colab fallback.

---

## 1. Install MOTIONSALT Agent & Termux

1. **MOTIONSALT Agent APK**: Open [GitHub Releases](https://github.com/motionssalt/motionsalt-agent/releases) and download an APK from the latest release:
   - **`MOTIONSALT-Agent-*-arm64-v8a.apk`** — recommended for most modern Android phones (smaller download).
   - **`MOTIONSALT-Agent-*-universal.apk`** — works on all supported CPU architectures (`arm64-v8a`, `armeabi-v7a`, `x86_64`).
   - Requires **Android 8.0 (API 26)** or newer.
2. **Termux (`com.termux`)**: Install Termux from **F-Droid** or **Termux GitHub Releases** (do not use the legacy Google Play build).
   - On `aarch64` Android phones, [`wallentx/antigravity-cli-termux`](https://github.com/wallentx/antigravity-cli-termux) provides the Termux `glibc` wrapper for `agy` (`$PREFIX/bin/agy`).

---

## 2. One-Time Termux Setup & Running Locally (`127.0.0.1`)

1. Open **Termux** once and run the bootstrap command (also shown with a **Copy setup** button on the app Home screen):

   ```bash
   pkg update -y && pkg install -y curl && curl -fsSL https://raw.githubusercontent.com/motionssalt/motionsalt-agent/main/scripts/termux_start.sh | bash
   ```

   What `scripts/termux_start.sh` does:
   - Installs required Termux packages (`curl`, `tar`, `python`, `tmux`, `ca-certificates`, `resolv-conf`, `glibc-repo` + `glibc`, plus `qemu-user-aarch64` automatically if your CPU lacks `atomics`).
   - Runs `curl -fsSL https://raw.githubusercontent.com/wallentx/antigravity-cli-termux/dev/install.sh | bash` (with `AGY_INSTALL_SKIP_LAUNCH=1`) to install `$PREFIX/bin/agy`.
   - Sets `allow-external-apps = true` in `~/.termux/termux.properties` so 1-tap launches from MOTIONSALT Agent work.
   - Creates a clean Python virtualenv (`~/.local/share/motionsalt-agent/venv`) with pure-Python ASGI dependencies (`starlette`, `uvicorn`, `h11`, `wsproto`, `requests`, `python-multipart` — no Rust/Clang compilation needed).
   - Starts `python -m agyhost.local_host --daemon` bound strictly to `127.0.0.1` with a random per-session Bearer token and opens `motionsalt-agent://connect?code=...` into the app.

2. **One-tap launch thereafter**: On the app **Home** screen, read and acknowledge the Terms notice, grant the Termux `RUN_COMMAND` permission when prompted, and tap **Start in Termux**.
   - Tapping **Update Termux host** runs `scripts/termux_start.sh --update --no-open` to refresh both `wallentx/antigravity-cli-termux` and `agyhost`.
   - Tapping **Stop local host** cleanly shuts down the background `127.0.0.1` host.

3. **First-time Antigravity sign-in**:
   - Once Terminal Mode opens, `agy` starts interactively inside `tmux` / PTY.
   - Follow the on-screen Google sign-in prompt: tap the detected sign-in URL banner (opens Custom Tabs / Chrome), complete Google OAuth, copy the authorization code or callback URL, and tap **Paste** in the terminal toolbar.

---

## 3. Optional Private Cloud Backup & Restore (GitHub PAT)

Running locally in Termux works **without** a GitHub token. If you want encrypted cloud backup and cross-device/reinstall restore of your Antigravity auth tokens, `~/.gemini` conversation history, and working files:

1. Create a fine-grained PAT on GitHub (**Settings -> Developer settings -> Personal access tokens -> Fine-grained tokens**):
   - Under **Repository access**, select **Only select repositories** and choose your **private** data repo (`motionssalt/motionsalt-agent-data` by default; public repos are refused).
   - Under **Repository permissions -> Contents**, choose **Read and write** (leave all other permissions off).
2. In MOTIONSALT Agent, open **Settings -> Private Data Repository & GitHub PAT**, enter the repo slug and PAT, and tap **Save & Verify**.
   - Your PAT is stored encrypted via **Android Keystore** and only sent over `127.0.0.1` (or your Legacy Colab session) when syncing releases (`a.<account>.term`).

---

## 4. Daily Use (Terminal Mode)

- **Interactive TUI**: Full-screen `xterm.js` terminal with WebSocket byte-sequence resume (`since=`) over `tmux`, extra keys (`Esc`, `Tab`, `S-Tab`, sticky `Ctrl`/`Alt`, arrow keys), touch swipe scrollback, adjustable font size, **Copy**, and **Paste**.
- **Attach**: Upload a file from Android via the system file picker (`POST /api/v1/term/upload?type=true`), saved into `uploads/` with its shell-quoted path typed directly into the terminal.
- **Files**: Browse your Termux working folder (`~/motionsalt-work` by default) and download any file or zipped directory via Storage Access Framework.
- **Settings**: Inspect persistence sync status or tap **Save state now** when a private GitHub PAT is configured.

---

## 5. Remote Google Colab (Legacy Fallback)

If you prefer running upstream `agy` on Google Colab instead of locally in Termux, expand **Remote Google Colab (Legacy)** on the **Home** screen:

1. Configure your fine-grained GitHub PAT in **Settings** (required for Colab session persistence).
2. Add an account (isolated per-account Android WebKit profile) and open [`notebooks/MotionSalt_Agent_App.ipynb`](notebooks/MotionSalt_Agent_App.ipynb) in the embedded browser.
3. Run the notebook cell to pair via `MSA1.` code.

---

## 6. Limits, Battery Keep-Alive & Risks

- **Battery Optimization**: Enable **Unrestricted** battery usage for **both MOTIONSALT Agent and Termux** (**Settings -> Open app battery settings**) so Android Doze does not suspend your local `agyhost` daemon or foreground notification with the screen off.
- **Antigravity Terms & Unofficial Termux Wrapper**: Local Termux mode runs [`wallentx/antigravity-cli-termux`](https://github.com/wallentx/antigravity-cli-termux) (`dev` branch) inside `com.termux`, which is an unofficial Termux wrapper around Google Antigravity CLI (`agy`). Driving `agy` from a third-party mobile client sits in a grey area of the Antigravity Terms and consumer accounts may encounter rate limits or Antigravity-specific suspension. **Do not rotate accounts to bypass limits.**
