# MOTIONSALT Agent

A native Android chat front end (Kotlin + Jetpack Compose) for the unofficial [`wallentx/antigravity-cli-termux`](https://github.com/wallentx/antigravity-cli-termux) (`dev`) Antigravity CLI (`agy`) running inside Google Colab, with private persistence of logins, chat history, attachments, and workspace files in a separate **private** GitHub repository (`motionssalt/motionsalt-agent-data`).

---

## 1. Install the Android App

1. Open [GitHub Releases](https://github.com/motionssalt/motionsalt-agent/releases) and download an APK from the latest release:
   - **`MOTIONSALT-Agent-*-arm64-v8a.apk`** — recommended for most modern Android phones (smaller download).
   - **`MOTIONSALT-Agent-*-universal.apk`** — works on all supported CPU architectures (`arm64-v8a`, `armeabi-v7a`, `x86_64`).
2. Requires **Android 8.0 (API 26)** or newer.
3. Open the downloaded `.apk` on your phone and allow installation from your browser/files app if prompted.

---

## 2. Create a Fine-Grained GitHub Personal Access Token (PAT)

MOTIONSALT Agent **never** stores logins, chats, or workspace files in this public code repository. It enforces that your target data repository (`motionssalt/motionsalt-agent-data` by default) is **private**, and refuses to write if the repo is public.

Create a dedicated fine-grained PAT restricted **only** to your private data repository:

1. On GitHub, go to **Settings -> Developer settings -> Personal access tokens -> Fine-grained tokens -> Generate new token**.
2. Set a token name (for example `motionsalt-agent-phone`) and expiration.
3. Under **Repository access**, select **Only select repositories** and choose **`motionssalt/motionsalt-agent-data`** (or your own private data repo).
4. Under **Repository permissions -> Contents**, choose **Read and write** (leave all other permissions off).
5. Generate the token and copy it.
6. In the Android app, open **Settings -> Private Data Repository & GitHub PAT**, paste the PAT, verify the repo slug (`motionssalt/motionsalt-agent-data`), and tap **Save & Verify**.
   - Your PAT is encrypted on-device using **Android Keystore** (`Encrypted` storage) and is sent only to your own Colab session over the encrypted session tunnel.

---

## 3. First Sign-In & Starting a Session

1. **Read the Terms notice** on the Home screen and tap **Acknowledge**.
2. **Add a Google account**:
   - Tap **Add account**, enter a label (e.g. `Victor Main`), and sign in with Google in the isolated embedded browser.
   - Each Google account you add gets its own isolated WebView profile (`Profile` on Android 12+/WebKit multi-profile), so sessions never bleed into each other.
3. **Launch Colab**:
   - Tap your account card to open [`notebooks/MotionSalt_Agent_App.ipynb`](notebooks/MotionSalt_Agent_App.ipynb) inside the embedded browser.
   - Tap the play button on the Colab cell. Wait ~30 seconds for `agy` and the secure tunnel to start.
   - If the browser shows a page-load error, tap **Retry**. If the notebook reports a tunnel error instead, its card lists the attempted providers and failure reasons.
   - When the **Connected** pairing card appears (`MSA1.` code), the app connects automatically (or tap **Continue to App**, or paste the `MSA1.` code manually in **Connect with MSA1 code**).
4. **One-time Antigravity sign-in**:
   - On first use for an account, the chat screen shows **Sign in to Antigravity**.
   - Tap **Open Google sign-in** (opens Custom Tabs), complete Google OAuth, copy the authorization code or full callback URL shown at the end, paste it into the field in the app, and tap **Complete sign-in**.
   - Your Antigravity credentials are immediately archived (`auth.tgz`) to your private data repo under `a.<account>.auth` and automatically restored whenever you start a fresh Colab runtime later.

---

## 4. Daily Use

- **Chat & Streaming**: Send prompts and watch live streaming responses, collapsible **Reasoning** thoughts, **Plan** progress lists, **Execute** command cards (exit code, stdout/stderr, cwd), **Edit** diff cards (`+`/`-` lines), and interactive **Permission** approval buttons (`Allow` / `Deny`).
- **Models**: Switch models from the top bar dropdown (fetched directly from your live `agy` session).
- **Attachments**: Tap the paperclip icon to attach files from your phone; they are uploaded to the chat workspace (`.attachments/`) and included in your prompt.
- **Stop**: Tap the **Stop** button during a running turn to cancel the active Antigravity turn.
- **Workspace Files & Export**: Tap the folder icon to browse files created or edited in the Colab workspace and save any file to your phone using Android's system file picker (Storage Access Framework).
- **History & Runtime Restarts**: Chats, Antigravity conversation state, attachments, and workspace files are saved continuously to your private data repo. When a Colab runtime restarts, opening an existing chat restores both your workspace files and Antigravity session state.
- **Delete Account**: Deleting an account in Home clears its local isolated WebView profile and removes all `a.<account>.*` releases for that account from your private data repo.

---

## 5. Limits, Battery Keep-Alive & Risks

- **Background Keep-Alive**: A foreground notification service holds the embedded Colab browser tab open while you chat. For reliable sessions with the screen off, open **Settings -> Open app battery settings** and set battery usage to **Unrestricted**.
- **Google Colab Limits**: Colab free-tier runtimes may still disconnect or reclaim idle sessions after prolonged inactivity, and the app does not use keep-alive evasion tricks. If Colab disconnects, you receive a notification alert and can tap **Reconnect** on Home/Chat. Colab Pro / Pro+ supports longer background execution.
- **Antigravity Terms Risk**: This app executes the `wallentx/antigravity-cli-termux` `agy` CLI (`agy.va39` inside Google Colab via `qemu-user-static` + `libc6-arm64-cross`), never calls Google APIs directly with extracted tokens, and never rotates accounts. Even so, driving `agy` from a third-party app sits in a grey area of the Antigravity Terms and consumer accounts may face rate limits or Antigravity-specific suspension. **Do not rotate accounts to bypass limits.**
