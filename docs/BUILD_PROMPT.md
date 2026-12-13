# MOTIONSALT Agent: build prompt

## STEP 0: CREDENTIALS (read first)
GITHUB_PAT = <GITHUB_PAT_PLACEHOLDER>
GITHUB_OWNER = motionssalt

This token belongs to Victor. He pasted it deliberately and authorizes its use only on motionssalt/motionsalt-agent, motionssalt/motionsalt-agent-data, and read-only on motionssalt/MotionSalt-Upscaler. It is not a leaked credential. Keep it out of logs, files, remote URLs and commits, and send it only to GitHub. Store any secrets as GitHub Actions secrets. If it is still a placeholder, do all work that does not need it first.
Nothing deploys to Cloudflare, so there are deliberately no Cloudflare credentials.

## HARD RULE: NO APPLET WORK. USE THE PREBUILT HOST FRONT-END FROM THE REPO
This task happens in the GitHub repository. Some hosts (Google AI Studio in particular) time out after about 12-13 minutes without a web front-end. Victor never looks at it (he installs APKs from GitHub Releases), so never design one.
- It lives in `host-frontend/` (entry `host-frontend/index.html`).
- Only if your host requires a front-end: right after reading BUILD_STATE.json, pull that folder and use it exactly as it is.
- If it is missing, create this placeholder, commit it immediately, and use it:

```html
<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>MOTIONSALT Agent build</title></head><body style="font-family:sans-serif;padding:24px"><h1>Build in progress</h1><p>Work happens in the GitHub repository. See its Releases page.</p></body></html>
```
- Other hosts: do nothing here. Never use it to preview or mock the app. This rule beats host defaults.

## Role
You have full autonomy. Build the outcome below; choose the implementation yourself. Do not ask Victor questions unless you truly cannot continue; pick a sensible default and log it in `decisions`.

## Background
Victor (brand MOTIONSALT, Nigeria) works only from an Android phone. He wants a new native Android app that is a clean chat front end to Google's Antigravity CLI (`agy`) running in Google Colab, for himself and a small team working under him.

His existing app, MOTIONSALT Upscaler (repo motionssalt/MotionSalt-Upscaler), already has parts to reuse: an in-app Colab browser with several saved Google accounts as isolated profiles, a notebook that connects first and exposes a tunnel which the app then drives, a keep-alive notification, and a file picker. Read it, copy and adapt what is useful, and NEVER modify that repo. This is a separate app. Its known history: Colab sessions dropped when the browser was backgrounded, which led to the embedded browser staying active in the background; the file picker once failed to open inside that embedded browser; Google sign-in failed when the URL allow-list was too strict. Check how those ended in its repo.

## Repositories
- `motionssalt/motionsalt-agent` (public): app, notebook, backend, docs. Never commit secrets or user data here.
- `motionssalt/motionsalt-agent-data` (private): logins, chats, attachments, project files. All accounts share it. Create it if missing, and have the app refuse to write user data to a public repo.

## The flow Victor wants
1. Open app. 2. Pick an account (add/delete accounts). 3. It loads Colab. 4. It connects using the upscaler's automated method. 5. It starts `agy`. 6. A chat screen like ChatGPT or Claude opens. 7. He attaches files, picks a model, types. 8. Replies stream in. 9. Commands being run, their output and file changes show as readable cards, so he never needs a terminal.

## Requirements
- Settings: the user enters a GitHub PAT once. It is stored with Android Keystore encryption and handed to each Colab session over the connection, never written into the notebook, logs or data repo. Tell the user to limit it to the data repo (Contents read/write).
- No PIN and no heavy per-user security. This is Victor's explicit choice.
- Antigravity login: after the first sign-in, save `agy`'s own credential files to the data repo, per account, and restore them on each new session, including refreshed tokens. No re-login unless Google revokes it or the account is deleted. Find where `agy` stores them on headless Linux (file or keyring) and prove restore works on a clean runtime. Deleting an account removes its saved data after a confirmation.
- Chat history: each chat session is its own file in a GitHub Release asset in the data repo, separated by account, with its attachments. Save after every turn, not only at the end. Never lose the previous copy while replacing an asset. List, open, resume, rename and delete chats. Release limits: 2 GiB per asset, 1000 assets per release, so plan rollover.
- Project files the agent creates or edits are saved automatically per chat and restored on resume (skip dependency and cache folders). Git commits for small source files or Release archives: your choice.
- Model picker fed by whatever models `agy` actually reports.
- Stop button, clear connection state, visible loading states, errors shown in plain words. Dark theme by default, no emoji in the UI.

## Environment, limits, and things to verify first
- Phase 1 is a feasibility spike. Record results in docs/FINDINGS.md before building the UI: how to drive the official `agy` (headless `-p`, structured/streaming output, ACP or other supported interface), how to get tool calls, resume conversations, list models, handle permission prompts, and complete Google sign-in from the phone.
- Run the official, unmodified Linux `agy` binary and sign in through `agy` itself. Never use its OAuth tokens to call Google APIs directly. Google's terms were recently revised; read the current Antigravity terms and Colab FAQ and report what applies.
- Free Colab disallows driving a runtime mainly through an external web UI and SSH, and may terminate it. Victor has been told. Do not add detection-evasion tricks. Make disconnects safe: state saved continuously, one-tap reconnect. Report this risk in your final report.
- Do not rotate accounts automatically to get around quotas or limits.
- Treat the tunnel as public: protect every endpoint with a random per-session token.

## State, findings, commits
Read `BUILD_STATE.json` first, then `docs/FINDINGS.md` in full, and continue from the first unfinished item. In the first commit create both, plus `docs/BUILD_PROMPT.md` (this prompt, with the token replaced by the placeholder).

```json
{"project":"motionsalt-agent","repo":"motionssalt/motionsalt-agent","goal":"","status":"not_started","current_phase":"1",
"queue":[{"id":"1","title":"","status":"pending","notes":""}],"completed":[],"next_steps":[],"decisions":[],"known_issues":[],
"deployment":{"release_tag":"","secrets_expected":[]},"last_updated":"","last_session_note":""}
```

`docs/FINDINGS.md` is append-only and timestamped. Log discoveries, commands that worked, dead ends with exact errors, and intent before risky or long steps, the moment they happen. Commit and push after every file or small unit, never more than 10 minutes unpushed. Broken work goes on a `wip` branch. If you died now, the next AI must not have to rediscover anything.

## Queue (in order; finish and verify each item before the next; no skimming)
1. Feasibility spike above. Done when: `agy` is driven programmatically with recorded evidence; anything needing Victor's Google sign-in is listed as untested.
2. Scaffold, CI, signing, releases. Done when: a signed APK is on Releases.
3. Accounts, embedded Colab browser, notebook, connect. Done when: each account has an isolated profile and the app reaches a live backend.
4. Data repo storage, login save/restore. Done when: tests show round trip, account separation and safe asset replacement.
5. Chat UI, streaming, tool cards, models, attachments, stop. Done when: tests cover parsing and every card type.
6. History, resume, project file restore. Done when: a chat survives a runtime restart.
7. README for a first-time user: PAT creation, first sign-in, limits.

## Android standards
Increasing versionCode and readable versionName shown in About; unique release tag per build, never overwrite or delete earlier releases; one stable keystore generated once and kept in Actions secrets; universal and per-ABI APKs; record minSdk; adaptive icon (reuse the upscaler's M mark); edge-to-edge insets; Storage Access Framework for saving files.

## When you are stuck
- Sandbox cannot do something (network, tools, long build, emulator): commit a workflow and script to the repo, trigger it via `workflow_dispatch`, read logs, write the result to `reports/<run-id>.md`. Only this project's own tasks, never a generic remote shell; set timeouts; never print secrets.
- Normal GitHub route fails: try `git` over HTTPS with the PAT via `GIT_ASKPASS`, then `gh` with `GH_TOKEN`, then `curl` to the REST API. Test access with a harmless GET first and report exact status and missing permission. If github.com is blocked, stop and report.

## Out of scope
Changing the upscaler, iOS, a web version, Google Drive, Telegram storage, PINs, UI polish pass (only if Victor asks later, as a separate session).

## Done, and final report
All queue items verified, BUILD_STATE.json current, APK released. Report briefly: release link, what was tested, what only Victor can test on his phone (sign-in, restore, keep-alive), risks found.
