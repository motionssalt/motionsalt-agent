# MOTIONSALT Agent

A native Android terminal & chat client (Kotlin + Jetpack Compose) for running **Google Antigravity CLI (`agy`)** and **OpenCode** (via a local **FreeLLMAPI** gateway) inside Google Colab, with team-shared persistence of logins, settings, API keys, conversations, and project files in a separate **private** GitHub repository (`motionssalt/motionsalt-agent-data`).

---

## 1. Install the Android App

1. Open [GitHub Releases](https://github.com/motionssalt/motionsalt-agent/releases) and download an APK from the latest release:
   - **`MOTIONSALT-Agent-*-arm64-v8a.apk`** — recommended for most modern Android phones (smaller download).
   - **`MOTIONSALT-Agent-*-universal.apk`** — works on all supported CPU architectures (`arm64-v8a`, `armeabi-v7a`, `x86_64`).
2. Requires **Android 8.0 (API 26)** or newer.
3. Open the downloaded `.apk` on your phone and allow installation from your browser/files app if prompted.

---

## 2. Create a Fine-Grained GitHub Personal Access Token (PAT)

MOTIONSALT Agent **never** stores logins, keys, conversations, or workspace files in this public code repository. It enforces that your target data repository (`motionssalt/motionsalt-agent-data` by default) is **private**, and refuses to write if the repo is public.

Create a dedicated fine-grained PAT restricted **only** to your private data repository:

1. On GitHub, go to **Settings -> Developer settings -> Personal access tokens -> Fine-grained tokens -> Generate new token**.
2. Set a token name (for example `motionsalt-agent-phone`) and expiration.
3. Under **Repository access**, select **Only select repositories** and choose **`motionssalt/motionsalt-agent-data`** (or your own private data repo).
4. Under **Repository permissions -> Contents**, choose **Read and write** (leave all other permissions off).
5. Generate the token and copy it.
6. In the Android app, open **Settings -> Private Data Repository & GitHub PAT**, paste the PAT, verify the repo slug (`motionssalt/motionsalt-agent-data`), and tap **Save & Verify**.
   - Your PAT is encrypted on-device using **Android Keystore** and is sent only to your own Colab session over the encrypted session tunnel. It is never placed in the agent's environment or working folder.

---

## 3. First Sign-In & Starting a Session

1. **Read the Terms notice** on the Home screen and tap **Acknowledge**.
2. **Add a Google account**:
   - Tap **Add account**, enter a label (e.g. `Victor Main`), and sign in with Google in the isolated embedded browser.
   - Each Google account you add gets its own isolated WebView profile, so sessions never bleed into each other.
3. **Choose your Terminal Agent** (Home card or Terminal **More -> Switch to OpenCode / Antigravity**):
   - **Antigravity (`agy`)** — runs `wallentx/antigravity-cli-termux` inside Colab using your Google account sign-in.
   - **OpenCode** — runs the pinned official OpenCode CLI inside Colab pointed at a local **FreeLLMAPI** gateway (`127.0.0.1` only, never exposed through the tunnel) using the API keys configured in Settings.
4. **Launch Colab**:
   - Tap your account card to open [`notebooks/MotionSalt_Agent_App.ipynb`](notebooks/MotionSalt_Agent_App.ipynb) inside the embedded browser.
   - Tap the play button on the Colab cell. Wait ~30 seconds for the backend and secure tunnel to start.
   - When the **Connected** pairing card appears (`MSA1.` code), the app connects automatically (or tap **Continue to App**, or paste the `MSA1.` code manually in **Connect with MSA1 code**).
5. **One-time Antigravity sign-in** (if using Antigravity):
   - Follow the Google sign-in link in the terminal or chat screen, complete Google OAuth, and paste back the code/URL if prompted.
   - Credentials are archived to your private data repo (`team.state` and `a.<account>.term`) and automatically restored on future runtimes.

---

## 4. Getting API Keys (for OpenCode & FreeLLMAPI)

In **Settings -> API Keys (FreeLLMAPI & OpenCode)** you can add **one key per provider**, test it, edit it, or delete it. Keys are encrypted on your phone with Android Keystore and synced via `team.keys` in your private data repo.

> **Team sharing notice:** Everyone with access to your private data repository (`motionssalt/motionsalt-agent-data`) can use any API keys you save here.

FreeLLMAPI runs strictly on `127.0.0.1` inside Colab and only loads providers for which you configure an API key (keyless/login-borrowing providers are disabled). Tap **Get key** next to any provider in Settings, or use the links below:

| Provider | Where to get an API key | Key format | Free-tier notes |
| --- | --- | --- | --- |
| **Google AI Studio** | [aistudio.google.com/apikey](https://aistudio.google.com/apikey) | `AIza...` | Sign in with Google, click **Create API key**. Free Gemini RPM/RPD quota per model. |
| **Groq** | [console.groq.com/keys](https://console.groq.com/keys) | `gsk_...` | Create a free GroqCloud account -> **API Keys -> Create API Key**. Fast Llama/Qwen/DeepSeek models with RPM & daily token caps. |
| **OpenRouter** | [openrouter.ai/keys](https://openrouter.ai/keys) | `sk-or-...` | Sign in -> **Keys -> Create Key**. Accesses `:free` models (daily request caps apply; higher daily caps with a $10+ top-up). |
| **Cerebras** | [cloud.cerebras.ai](https://cloud.cerebras.ai) | `csk-...` | Sign up at Cerebras Inference -> **API Keys**. High-speed free inference quota. |
| **Mistral** | [console.mistral.ai/api-keys/](https://console.mistral.ai/api-keys/) | API key | Sign in to La Plateforme -> **API Keys**. Free Experiment tier (rate limited; phone verification may be required). |
| **NVIDIA NIM** | [build.nvidia.com/settings/api-keys](https://build.nvidia.com/settings/api-keys) | `nvapi-...` | Sign in to NVIDIA Build -> **Get API Key / Generate Key**. Free developer credits / ~40 RPM. |
| **Cohere** | [dashboard.cohere.com/api-keys](https://dashboard.cohere.com/api-keys) | API key | Sign in to Cohere Dashboard -> **API Keys -> Trial keys**. Rate-limited free trial key. |
| **HuggingFace Router** | [huggingface.co/settings/tokens](https://huggingface.co/settings/tokens) | `hf_...` | **Settings -> Access Tokens -> Create new token** (enable *Make calls to Inference Providers*). Monthly free credit allowance. |
| **Ollama Cloud** | [ollama.com/settings/keys](https://ollama.com/settings/keys) | API key | Sign in at Ollama -> **Settings -> Keys -> Add API Key**. Free cloud-hosted open models. |
| **Zhipu AI (Z.ai)** | [z.ai/manage-apikey/apikey-list](https://z.ai/manage-apikey/apikey-list) | API key | Sign in to Z.ai -> **API Keys -> Create**. Free GLM Flash tier. |
| **Requesty** | [requesty.ai](https://www.requesty.ai) | API key | Create an account and copy your router API key. Includes ~200 free requests/day across free models. |
| **Routeway** | [routeway.ai](https://routeway.ai) | API key | Sign up and generate an API key for the free community router pool. |
| **SEA-LION** | [sea-lion.ai](https://sea-lion.ai) | API key | Request/create a developer key on SEA-LION. 10 RPM recurring free tier. |
| **LongCat** | [longcat.chat/platform](https://longcat.chat/platform) | API key | Sign in to LongCat Open Platform and create an API key. Daily free token quota. |
| **Cloudflare Workers AI** | [dash.cloudflare.com](https://dash.cloudflare.com) | `account_id:api_token` | In Cloudflare Dashboard, copy your **Account ID** and create an **API Token** with *Workers AI: Read/Edit*. Enter them together as `account_id:api_token`. Includes 10,000 neurons/day free. |

---

## 5. What to Do When Free Limits Run Out

Free-tier APIs enforce requests-per-minute (RPM), tokens-per-minute (TPM), and daily request/token caps (HTTP `429`). When you hit a limit:

1. **Add keys for 3–5 different providers in Settings (recommended)**:
   - FreeLLMAPI automatically fails over from a rate-limited or failing provider (`429` / `5xx` / timeout) to the next configured provider without stopping your OpenCode session.
   - Pairing **Google AI Studio + Groq + Cerebras + OpenRouter + Cloudflare Workers AI** gives deep automatic fallback capacity.
2. **Wait for the reset window**:
   - **Per-minute limits (RPM/TPM)** reset within 60 seconds — wait briefly and retry your prompt.
   - **Daily limits (RPD/TPD)** usually reset at midnight UTC (or 24 hours from first use depending on the provider).
3. **Tap `Test` in Settings** to check which keys are currently healthy vs. rate-limited (`429`).
4. **Switch to Antigravity (`agy`)** via **Terminal -> More -> Switch to Antigravity** (or on the Home screen) if your OpenCode provider keys are temporarily exhausted, or switch back to **OpenCode** when Antigravity consumer limits reset.
5. **Upgrade a single provider when needed**:
   - Most providers (Google AI Studio, OpenRouter, Groq, Mistral, Cloudflare) let you attach pay-as-you-go billing on the same key with very low per-token cost if a project needs uninterrupted heavy throughput.
6. **Do not rotate multiple accounts** to bypass free-tier quotas — that violates provider terms of service and can get your keys suspended.

---

## 6. Auto-Run, Local-First Speed & Team Sharing

- **Local-First Terminal**: Compose typing, offline drafts, offline send queue, 50k-line scrollback, search, copy, readable transcript view, and cached file/chat/settings views work instantly on your phone even when Colab is slow or disconnected. Output syncs incrementally with compressed WebSocket frames, and file uploads/downloads run in the background with resume support.
- **Run Commands Without Asking** (on by default in Settings):
  - `agy` receives `toolPermission: "always-proceed"` merged into `~/.gemini/antigravity-cli/settings.json` (plus `--dangerously-skip-permissions --mode accept-edits` when supported by the installed CLI).
  - OpenCode runs with `"permission": "allow"` and `--auto`.
  - **Safety**: Your GitHub PAT and real provider API keys are stripped from the agent's environment and never written into the workspace folder; workspaces are backed up before restore/overwrite; and the Colab backend cannot delete releases in the data repo.
- **Team Sharing Across Concurrent Colab Runtimes**:
  - Each teammate runs their own Colab runtime from their own phone against the shared private data repo.
  - Logins, settings, API keys (`team.keys`), conversations (`team.state`), and project files (`team.shared`) are shared automatically.
  - When two runtimes save concurrently, project files are merged 3-way per revision. If both teammates edited the same file differently, **both versions are kept** (`<file>.conflict-<name>-r<rev>`) and the app notifies you—neither teammate's work is silently overwritten.
  - Active teammates are displayed live in the Terminal header and in **Settings -> Terminal Persistence**.

---

## 7. Limits, Battery Keep-Alive & Risks

- **Background Keep-Alive**: A foreground notification holds the embedded Colab browser tab open while you work. For reliable sessions with the screen off, open **Settings -> Open app battery settings** and set battery usage to **Unrestricted**.
- **Google Colab Limits**: Colab free-tier runtimes may still disconnect or reclaim idle sessions after prolonged inactivity, and the app does not use keep-alive evasion tricks. State is saved continuously and reconnects automatically. Colab Pro / Pro+ supports longer execution.
- **Antigravity Terms Risk**: Running `agy` from a third-party client sits in a grey area of Google's Antigravity Terms, and consumer accounts may hit rate limits or suspension. Use **OpenCode + your own API keys** if you want standard developer-API terms.
