"""Session orchestrator: agy installation, ACP lifecycle, login, turns, and DataStore persistence."""

import asyncio
import json
import os
import platform
import re
import shlex
import shutil
import subprocess
import tarfile
import tempfile
import time
import urllib.request
import uuid
from pathlib import Path
from typing import Any, Awaitable, Callable, Optional

from . import agentcfg, events, login, snap
from .acp import AcpClient, AcpError
from .github_store import GitHubError, PublicRepoRefused, ReleaseStore
from .store import DataStore


DEFAULT_WORKSPACES = Path("/content/workspaces")
WALLENTX_REPO = "wallentx/antigravity-cli-termux"
WALLENTX_INSTALLER_URL = f"https://raw.githubusercontent.com/{WALLENTX_REPO}/dev/install.sh"
WALLENTX_TARBALL_URL = (
    f"https://github.com/{WALLENTX_REPO}/releases/latest/download/antigravity-termux-standalone.tar.gz"
)
_ARM64_SYSROOT = Path("/usr/aarch64-linux-gnu")
_ARM64_LOADER = _ARM64_SYSROOT / "lib/ld-linux-aarch64.so.1"


def find_agy(explicit: Optional[str] = None) -> str:
    if explicit and Path(explicit).exists():
        return explicit
    for cand in (shutil.which("agy"), str(Path.home() / ".local/bin/agy"), "/usr/local/bin/agy"):
        if cand and Path(cand).exists():
            return cand
    return "agy"


def _ensure_qemu_arm64_runtime(timeout: int = 300) -> str:
    qemu = shutil.which("qemu-aarch64-static") or shutil.which("qemu-aarch64")
    if qemu and _ARM64_LOADER.exists():
        return qemu
    apt_prefix = "sudo -n " if (hasattr(os, "geteuid") and os.geteuid() != 0 and shutil.which("sudo")) else ""
    update_cmd = (
        f"({apt_prefix}apt-get update -qq || "
        f"([ -f /etc/apt/sources.list.d/ubuntu.sources ] && {apt_prefix}apt-get update -qq -o Dir::Etc::sourcelist=/etc/apt/sources.list.d/ubuntu.sources -o Dir::Etc::sourceparts=-) || "
        f"{apt_prefix}apt-get update -qq -o Dir::Etc::sourceparts=-)"
    )
    proc = subprocess.run(
        ["bash", "-lc", f"{update_cmd} && {apt_prefix}apt-get install -y -qq --no-install-recommends qemu-user-static libc6-arm64-cross"],
        capture_output=True,
        text=True,
        timeout=timeout,
    )
    if proc.returncode != 0:
        raise RuntimeError(
            "Could not install QEMU ARM64 runtime for wallentx agy: " + (proc.stderr or proc.stdout)[-300:]
        )
    qemu = shutil.which("qemu-aarch64-static") or shutil.which("qemu-aarch64")
    if not qemu or not _ARM64_LOADER.exists():
        raise RuntimeError("qemu-user-static / libc6-arm64-cross installed, but loader or qemu binary is missing.")
    return qemu


def _install_wallentx_tarball(timeout: int = 300) -> Path:
    share_dir = Path.home() / ".local/share/wallentx-agy"
    share_dir.mkdir(parents=True, exist_ok=True)
    bin_dir = Path.home() / ".local/bin"
    bin_dir.mkdir(parents=True, exist_ok=True)

    staging = Path(tempfile.mkdtemp(prefix="msa-wallentx-"))
    try:
        tgz_path = staging / "antigravity-termux-standalone.tar.gz"
        req = urllib.request.Request(WALLENTX_TARBALL_URL, headers={"User-Agent": "MOTIONSALT-Agent"})
        with urllib.request.urlopen(req, timeout=min(timeout, 120)) as resp, open(tgz_path, "wb") as out:
            shutil.copyfileobj(resp, out)
        extract_dir = staging / "extract"
        extract_dir.mkdir(parents=True, exist_ok=True)
        with tarfile.open(tgz_path, "r:gz") as tf:
            tf.extractall(extract_dir)
        va39_src = next(extract_dir.rglob("agy.va39"), None)
        if not va39_src or not va39_src.is_file():
            raise RuntimeError("wallentx release archive did not contain agy.va39.")
        va39_dest = share_dir / "agy.va39"
        shutil.copy2(va39_src, va39_dest)
        va39_dest.chmod(0o755)
    finally:
        shutil.rmtree(staging, ignore_errors=True)

    arch = platform.machine().lower()
    wrapper = bin_dir / "agy"
    if arch in ("aarch64", "arm64"):
        wrapper.write_text(f"#!/usr/bin/env bash\nexec {shlex.quote(str(va39_dest))} \"$@\"\n", encoding="utf-8")
    else:
        qemu = _ensure_qemu_arm64_runtime(timeout=timeout)
        wrapper.write_text(
            f"#!/usr/bin/env bash\nexec {shlex.quote(qemu)} -L {shlex.quote(str(_ARM64_SYSROOT))} {shlex.quote(str(va39_dest))} \"$@\"\n",
            encoding="utf-8",
        )
    wrapper.chmod(0o755)
    return wrapper


def ensure_agy_installed(explicit: Optional[str] = None, timeout: int = 300) -> str:
    path = find_agy(explicit)
    if Path(path).exists() or shutil.which(path):
        return path
    if os.environ.get("TERMUX_VERSION") and os.environ.get("PREFIX"):
        proc = subprocess.run(
            ["bash", "-lc", f"curl -fsSL {WALLENTX_INSTALLER_URL} | AGY_INSTALL_SKIP_LAUNCH=1 bash"],
            capture_output=True,
            text=True,
            timeout=timeout,
        )
        if proc.returncode != 0:
            raise RuntimeError("Could not install wallentx Antigravity CLI: " + (proc.stderr or proc.stdout)[-300:])
    else:
        _install_wallentx_tarball(timeout=timeout)
    path = find_agy(explicit)
    if not Path(path).exists() and not shutil.which(path):
        raise RuntimeError("wallentx Antigravity CLI installer finished but agy binary was not found.")
    return path


def agy_env(home: Optional[str] = None) -> dict[str, str]:
    h = home or str(Path.home())
    return {
        "HOME": h,
        "AGY_CLI_FORCE_FILE_TOKEN_STORAGE": "1",
        "GEMINI_FORCE_FILE_STORAGE": "true",
        "NO_COLOR": "1",
        "CI": "1",
        "PATH": f"{Path(h) / '.local/bin'}:{os.environ.get('PATH', '')}",
    }


def agy_version(agy_bin: str = "agy", env: Optional[dict[str, str]] = None) -> str:
    try:
        merged = {**os.environ, **(env or agy_env())}
        r = subprocess.run([agy_bin, "--version"], capture_output=True, text=True, env=merged, timeout=15)
        out = (r.stdout or r.stderr or "").strip()
        return out.splitlines()[-1][:80] if out else "unknown"
    except Exception:
        return "unknown"


def parse_models_output(raw_text: str) -> list[dict[str, str]]:
    """Parse `agy models` text or JSON into [{id, name, description}]."""
    raw = (raw_text or "").strip()
    if not raw:
        return []
    try:
        parsed = json.loads(raw)
        items = parsed if isinstance(parsed, list) else parsed.get("models") or parsed.get("availableModels") or []
        out = []
        for it in items:
            if isinstance(it, dict):
                mid = str(it.get("id") or it.get("modelId") or it.get("name") or "").strip()
                if mid:
                    out.append({
                        "id": mid,
                        "name": str(it.get("name") or it.get("displayName") or mid),
                        "description": str(it.get("description") or ""),
                    })
            elif isinstance(it, str) and it.strip():
                out.append({"id": it.strip(), "name": it.strip(), "description": ""})
        if out:
            return out
    except ValueError:
        pass

    out = []
    seen = set()
    for line in raw.splitlines():
        s = line.strip()
        low = s.lower()
        if not s or low.startswith((
            "available", "please sign in", "error", "model ", "---", "===", "fetching", "loading", "warning",
            "not logged", "not signed", "you are not", "no models", "authenticat", "checking", "usage", "failed",
        )) or s.endswith(("...", "\u2026")):
            continue
        # Handle bullets, table columns, or "model-id  Display Name"
        s = re.sub(r"^[\*\-•]\s*", "", s)
        parts = re.split(r"\s{2,}|\t|\s*\|\s*", s)
        mid = parts[0].strip().split()[0] if parts and parts[0].strip() else ""
        if not mid or mid in seen or not re.match(r"^[A-Za-z0-9._:/-]{3,}$", mid):
            continue
        seen.add(mid)
        name = parts[1].strip() if len(parts) > 1 and parts[1].strip() else mid
        desc = parts[2].strip() if len(parts) > 2 else ""
        out.append({"id": mid, "name": name, "description": desc})
    return out


def extract_models_from_session_result(res: dict[str, Any]) -> tuple[list[dict[str, str]], str]:
    """Extract models and current model id from ACP session/new or session/load result."""
    models: list[dict[str, str]] = []
    current = ""
    m_block = res.get("models")
    if isinstance(m_block, dict):
        current = str(m_block.get("currentModelId") or "")
        for item in m_block.get("availableModels") or []:
            if isinstance(item, dict):
                mid = str(item.get("modelId") or item.get("id") or "")
                if mid:
                    models.append({
                        "id": mid,
                        "name": str(item.get("name") or mid),
                        "description": str(item.get("description") or ""),
                    })
    for opt in res.get("configOptions") or []:
        if isinstance(opt, dict) and opt.get("id") == "model":
            if not current:
                current = str(opt.get("currentValue") or "")
            if not models:
                for v in opt.get("options") or []:
                    if isinstance(v, dict):
                        vid = str(v.get("value") or v.get("id") or "")
                        if vid:
                            models.append({"id": vid, "name": str(v.get("name") or vid), "description": ""})
    return models, current


class ActiveChat:
    def __init__(self, chat_id: str, workdir: Path, title: str = "New chat"):
        self.chat_id = chat_id
        self.workdir = workdir
        self.title = title
        self.agy_session_id: str = ""
        self.current_model: str = ""
        self.models: list[dict[str, str]] = []
        self.events: list[dict[str, Any]] = []
        self.use_print_fallback: bool = False
        self.turn_running: bool = False
        self.pending_attachments: list[str] = []
        self._turn_task: Optional[asyncio.Task] = None
        self._fallback_proc: Optional[asyncio.subprocess.Process] = None
        self._perm_futures: dict[str, asyncio.Future] = {}


class AgentSessionManager:
    def __init__(
        self,
        *,
        agy_bin: Optional[str] = None,
        home_dir: Optional[Path] = None,
        workspaces_root: Optional[Path] = None,
        store_factory: Optional[Callable[[str, str], ReleaseStore]] = None,
        acp_factory: Optional[Callable[..., AcpClient]] = None,
    ):
        self.agy_bin = agy_bin or find_agy()
        self.home_dir = Path(home_dir) if home_dir else Path.home()
        self.workspaces_root = Path(workspaces_root) if workspaces_root else DEFAULT_WORKSPACES
        self.workspaces_root.mkdir(parents=True, exist_ok=True)
        self._store_factory = store_factory or (lambda tok, repo: ReleaseStore(repo, tok))
        self._acp_factory = acp_factory

        self.pat: str = ""
        self.account_id: str = ""
        self.data_repo: str = ""
        self.release_store: Optional[ReleaseStore] = None
        self.data_store: Optional[DataStore] = None
        self.login_session: Optional[login.LoginSession] = None
        self.acp: Optional[AcpClient] = None
        self.active_chat: Optional[ActiveChat] = None
        self.cached_models: list[dict[str, str]] = []
        self._last_auth_fp: str = ""
        self._subscribers: set[asyncio.Queue] = set()
        self._shutdown_cb: Optional[Callable[[], None]] = None
        self._lock = asyncio.Lock()
        self.terminal = None        # TerminalManager, set by colab.run / create_app wiring
        self.term_state = None      # TerminalPersistence, set by /api/v1/term/session
        self.provider_keys: dict[str, str] = {}
        self.freellm = None         # FreeLLMService (localhost-only in Colab), optional
        self.on_provider_keys_updated = None
        self.selected_agent: str = "agy"
        self.opencode_bin: Optional[str] = None

    def env(self) -> dict[str, str]:
        return agentcfg.scrub_env({**os.environ, **agy_env(str(self.home_dir))})

    def subscribe(self) -> asyncio.Queue:
        q: asyncio.Queue = asyncio.Queue(maxsize=500)
        self._subscribers.add(q)
        return q

    def unsubscribe(self, q: asyncio.Queue) -> None:
        self._subscribers.discard(q)

    async def broadcast(self, event: dict[str, Any]) -> None:
        for q in list(self._subscribers):
            if q.full():
                try:
                    q.get_nowait()
                except asyncio.QueueEmpty:
                    pass
            try:
                q.put_nowait(event)
            except asyncio.QueueFull:
                pass

    def _require_store(self) -> DataStore:
        if not self.data_store:
            raise RuntimeError("Session is not initialized. Send GitHub PAT and account first.")
        return self.data_store

    async def init_session(self, pat: str, account_id: str, data_repo: str) -> dict[str, Any]:
        if not pat or not pat.strip():
            raise ValueError("GitHub PAT is required.")
        if not account_id or not account_id.strip():
            raise ValueError("Account ID is required.")
        if data_repo.strip().lower() == "motionssalt/motionsalt-agent":
            raise PublicRepoRefused("Refusing to write user data to public code repository.")

        rs = self._store_factory(pat.strip(), data_repo.strip())
        await asyncio.to_thread(rs.require_private)
        ds = DataStore(rs, account_id.strip())

        self.pat = pat.strip()
        self.account_id = account_id.strip()
        self.data_repo = data_repo.strip()
        self.release_store = rs
        self.data_store = ds

        restored_auth = False
        auth_bytes = await asyncio.to_thread(ds.load_auth)
        if auth_bytes:
            tmp_tgz = Path(snap._new_tmp())
            try:
                tmp_tgz.write_bytes(auth_bytes)
                await asyncio.to_thread(snap.safe_extract, str(tmp_tgz), self.home_dir)
                restored_auth = True
            finally:
                tmp_tgz.unlink(missing_ok=True)
        await asyncio.to_thread(agentcfg.merge_agy_settings, self.home_dir, True)
        self._last_auth_fp = snap.auth_fingerprint(self.home_dir)
        signed_in, status_msg = await login.status(self.agy_bin, self.env())
        models = await self.list_models(refresh=True) if signed_in else []
        return {
            "signed_in": signed_in,
            "status_message": status_msg,
            "restored_auth": restored_auth,
            "models": models,
            "agy_version": agy_version(self.agy_bin, self.env()),
        }

    async def start_login(self) -> str:
        if self.login_session:
            await self.login_session.cancel()
        self.login_session = login.LoginSession(self.agy_bin, self.env())
        url = await self.login_session.start(timeout=50)
        return url

    async def submit_login(self, code: str) -> dict[str, Any]:
        if not self.login_session:
            raise RuntimeError("No sign-in session in progress. Tap Sign in again.")
        ok, err = await self.login_session.submit(code, timeout=90)
        if not ok:
            return {"ok": False, "error": err or "Sign-in failed."}
        signed_in, status_msg = await login.status(self.agy_bin, self.env())
        if not signed_in:
            return {"ok": False, "error": status_msg or "Sign-in did not complete."}
        await self._save_auth_if_changed(force=True)
        models = await self.list_models(refresh=True)
        return {"ok": True, "models": models}

    async def logout(self) -> None:
        env = {**os.environ, **self.env()}
        try:
            proc = await asyncio.create_subprocess_exec(
                self.agy_bin, "logout",
                stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.STDOUT, env=env,
            )
            await asyncio.wait_for(proc.communicate(), 20)
        except Exception:
            pass
        for p in snap.auth_files(self.home_dir):
            p.unlink(missing_ok=True)
        self._last_auth_fp = ""
        self.cached_models = []
        if self.acp:
            await self.acp.close()
            self.acp = None

    async def _save_auth_if_changed(self, force: bool = False) -> bool:
        ds = self.data_store
        if not ds:
            return False
        fp = snap.auth_fingerprint(self.home_dir)
        if not fp:
            return False
        if not force and fp == self._last_auth_fp:
            return False
        tgz = await asyncio.to_thread(snap.make_auth_tgz, self.home_dir)
        if not tgz:
            return False
        try:
            await asyncio.to_thread(ds.save_auth, tgz)
            self._last_auth_fp = fp
            return True
        finally:
            Path(tgz).unlink(missing_ok=True)

    async def list_models(self, refresh: bool = False) -> list[dict[str, str]]:
        if self.active_chat and self.active_chat.models and not refresh:
            return self.active_chat.models
        if self.cached_models and not refresh:
            return self.cached_models
        env = {**os.environ, **self.env()}
        try:
            proc = await asyncio.create_subprocess_exec(
                self.agy_bin, "models",
                stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.STDOUT, env=env,
            )
            out, _ = await asyncio.wait_for(proc.communicate(), 30)
            parsed = parse_models_output(out.decode("utf-8", "replace"))
            if parsed:
                self.cached_models = parsed
                return parsed
        except Exception:
            pass
        return self.active_chat.models if self.active_chat and self.active_chat.models else self.cached_models

    async def _ensure_acp(self, cwd: Path) -> AcpClient:
        if self.acp and self.acp.alive:
            return self.acp
        if self._acp_factory:
            client = self._acp_factory(
                [self.agy_bin, "acp"],
                env=self.env(),
                cwd=str(cwd),
                on_update=self._on_acp_update,
                on_permission=self._on_acp_permission,
            )
        else:
            client = AcpClient(
                [self.agy_bin, "acp"],
                env=self.env(),
                cwd=str(cwd),
                on_update=self._on_acp_update,
                on_permission=self._on_acp_permission,
            )
        await client.start()
        self.acp = client
        return client

    async def _on_acp_update(self, params: dict[str, Any]) -> None:
        update = params.get("update") or params
        if not isinstance(update, dict):
            return
        ev = events.to_event(update)
        if ev:
            if self.active_chat:
                self.active_chat.events.append(ev)
            await self.broadcast(ev)

    async def _on_acp_permission(self, params: dict[str, Any]) -> Optional[str]:
        chat = self.active_chat
        if not chat:
            return None
        req_id = str(uuid.uuid4())[:12]
        ev = events.permission_event(req_id, params)
        fut: asyncio.Future = asyncio.get_running_loop().create_future()
        chat._perm_futures[req_id] = fut
        chat.events.append(ev)
        await self.broadcast(ev)
        try:
            option_id = await asyncio.wait_for(fut, timeout=600)
            return option_id
        except asyncio.TimeoutError:
            return None
        finally:
            chat._perm_futures.pop(req_id, None)

    async def resolve_permission(self, chat_id: str, req_id: str, option_id: Optional[str], option_name: str = "") -> bool:
        chat = self.active_chat
        if not chat or chat.chat_id != chat_id:
            return False
        fut = chat._perm_futures.get(req_id)
        if not fut or fut.done():
            return False
        fut.set_result(option_id)
        res_ev = {"t": "permission_result", "id": req_id, "option": option_id or "", "name": option_name or (option_id or "Cancelled")}
        chat.events.append(res_ev)
        await self.broadcast(res_ev)
        return True

    def list_chats(self) -> list[dict[str, Any]]:
        return self._require_store().list_chats()

    async def create_chat(self, title: str = "New chat", model: str = "") -> dict[str, Any]:
        ds = self._require_store()
        chat_id = "c_" + uuid.uuid4().hex[:12]
        workdir = self.workspaces_root / chat_id
        workdir.mkdir(parents=True, exist_ok=True)
        chat = ActiveChat(chat_id, workdir, title=title[:120] or "New chat")
        chat.current_model = model

        try:
            acp = await self._ensure_acp(workdir)
            res = await acp.new_session(str(workdir))
            chat.agy_session_id = str(res.get("sessionId") or "")
            models, cur_model = extract_models_from_session_result(res)
            if models:
                chat.models = models
                self.cached_models = models
            if chat.current_model and chat.current_model != cur_model:
                try:
                    await acp.set_model(chat.agy_session_id, chat.current_model)
                except AcpError:
                    pass
            elif not chat.current_model and cur_model:
                chat.current_model = cur_model
        except AcpError as e:
            if e.code == -32000:
                raise
            chat.use_print_fallback = True

        self.active_chat = chat
        idx = await asyncio.to_thread(ds.load_index)
        now = int(time.time())
        idx["chats"][chat_id] = {
            "title": chat.title,
            "created": now,
            "updated": now,
            "agy_session_id": chat.agy_session_id,
            "model": chat.current_model,
            "parts": [],
        }
        payload = json.dumps({
            "v": 1,
            "chat_id": chat_id,
            "title": chat.title,
            "agy_session_id": chat.agy_session_id,
            "model": chat.current_model,
            "events": [],
        }).encode("utf-8")
        await asyncio.to_thread(ds.put_part, idx, chat_id, "chat.json", payload)
        await asyncio.to_thread(ds.save_index, idx)
        return {
            "chat_id": chat_id,
            "title": chat.title,
            "agy_session_id": chat.agy_session_id,
            "model": chat.current_model,
            "models": chat.models or self.cached_models,
            "events": [],
            "files": [],
        }

    async def open_chat(self, chat_id: str) -> dict[str, Any]:
        ds = self._require_store()
        idx = await asyncio.to_thread(ds.load_index)
        meta = idx["chats"].get(chat_id)
        if not meta:
            raise KeyError(f"Chat {chat_id} not found")

        workdir = self.workspaces_root / chat_id
        workdir.mkdir(parents=True, exist_ok=True)
        raw_chat = await asyncio.to_thread(ds.get_part, idx, chat_id, "chat.json")
        saved = json.loads(raw_chat.decode("utf-8")) if raw_chat else {}

        for part, dest in (("agy.tgz", self.home_dir), ("proj.tgz", workdir), ("att.tgz", workdir / ".attachments")):
            blob = await asyncio.to_thread(ds.get_part, idx, chat_id, part)
            if blob:
                if part == "proj.tgz" and workdir.exists() and any(workdir.iterdir()):
                    await asyncio.to_thread(
                        agentcfg.backup_workspace, workdir, self.workspaces_root / ".backups" / chat_id
                    )
                tmp = Path(snap._new_tmp())
                try:
                    tmp.write_bytes(blob)
                    await asyncio.to_thread(snap.safe_extract, str(tmp), dest)
                finally:
                    tmp.unlink(missing_ok=True)

        chat = ActiveChat(chat_id, workdir, title=saved.get("title") or meta.get("title", "Chat"))
        chat.agy_session_id = saved.get("agy_session_id") or meta.get("agy_session_id", "")
        chat.current_model = saved.get("model") or meta.get("model", "")
        chat.events = list(saved.get("events") or [])

        try:
            acp = await self._ensure_acp(workdir)
            res = None
            if chat.agy_session_id:
                try:
                    res = await acp.load_session(chat.agy_session_id, str(workdir))
                except AcpError:
                    res = None
            if res is None:
                res = await acp.new_session(str(workdir))
                chat.agy_session_id = str(res.get("sessionId") or chat.agy_session_id)
            models, cur_model = extract_models_from_session_result(res)
            if models:
                chat.models = models
                self.cached_models = models
            if chat.current_model and chat.current_model != cur_model:
                try:
                    await acp.set_model(chat.agy_session_id, chat.current_model)
                except AcpError:
                    pass
            elif not chat.current_model and cur_model:
                chat.current_model = cur_model
        except AcpError as e:
            if e.code == -32000:
                raise
            chat.use_print_fallback = True

        self.active_chat = chat
        return {
            "chat_id": chat_id,
            "title": chat.title,
            "agy_session_id": chat.agy_session_id,
            "model": chat.current_model,
            "models": chat.models or self.cached_models,
            "events": chat.events,
            "files": self.list_workspace_files(chat_id),
        }

    async def rename_chat(self, chat_id: str, title: str) -> bool:
        ds = self._require_store()
        ok = await asyncio.to_thread(ds.rename_chat, chat_id, title)
        if ok and self.active_chat and self.active_chat.chat_id == chat_id:
            self.active_chat.title = title[:120]
        return ok

    async def delete_chat(self, chat_id: str) -> None:
        ds = self._require_store()
        if self.active_chat and self.active_chat.chat_id == chat_id:
            await self.stop_turn(chat_id)
            self.active_chat = None
        await asyncio.to_thread(ds.delete_chat, chat_id)
        shutil.rmtree(self.workspaces_root / chat_id, ignore_errors=True)

    async def set_model(self, chat_id: str, model_id: str) -> None:
        chat = self.active_chat
        if not chat or chat.chat_id != chat_id:
            raise RuntimeError("Chat is not open")
        chat.current_model = model_id
        if self.acp and self.acp.alive and chat.agy_session_id and not chat.use_print_fallback:
            try:
                await self.acp.set_model(chat.agy_session_id, model_id)
            except AcpError:
                pass

    async def save_attachment(self, chat_id: str, filename: str, data: bytes) -> str:
        chat = self.active_chat
        if not chat or chat.chat_id != chat_id:
            workdir = self.workspaces_root / chat_id
            workdir.mkdir(parents=True, exist_ok=True)
        else:
            workdir = chat.workdir
        att_dir = workdir / ".attachments"
        att_dir.mkdir(parents=True, exist_ok=True)
        safe_name = Path(filename or "attachment").name
        if safe_name in ("", ".", ".."):
            safe_name = f"file_{uuid.uuid4().hex[:8]}"
        dest = att_dir / safe_name
        dest.write_bytes(data)
        if chat and chat.chat_id == chat_id and safe_name not in chat.pending_attachments:
            chat.pending_attachments.append(safe_name)
        return safe_name

    def list_workspace_files(self, chat_id: str) -> list[dict[str, Any]]:
        workdir = self.workspaces_root / chat_id
        if not workdir.exists():
            return []
        files = []
        for p in sorted(snap.project_files(workdir)):
            rel = str(p.relative_to(workdir))
            if rel.startswith(".attachments/"):
                continue
            files.append({"path": rel, "size": p.stat().st_size})
        return files

    def resolve_workspace_file(self, chat_id: str, rel_path: str) -> Path:
        workdir = (self.workspaces_root / chat_id).resolve()
        target = (workdir / rel_path).resolve()
        if not str(target).startswith(str(workdir) + os.sep):
            raise ValueError("Invalid file path")
        if not target.is_file():
            raise FileNotFoundError(rel_path)
        return target

    async def start_turn(self, chat_id: str, text: str, model: Optional[str] = None, attachments: Optional[list[str]] = None) -> None:
        chat = self.active_chat
        if not chat or chat.chat_id != chat_id:
            raise RuntimeError("Chat is not open")
        if chat.turn_running:
            raise RuntimeError("A turn is already running")
        if model and model != chat.current_model:
            await self.set_model(chat_id, model)

        atts = list(attachments or chat.pending_attachments)
        chat.pending_attachments.clear()
        chat.turn_running = True
        chat._turn_task = asyncio.create_task(self._run_turn_bg(chat, text, atts))

    async def _run_turn_bg(self, chat: ActiveChat, text: str, atts: list[str]) -> None:
        user_ev = {"t": "user", "text": text, "attachments": atts}
        chat.events.append(user_ev)
        await self.broadcast(user_ev)

        if chat.title == "New chat" and text.strip():
            chat.title = text.strip().splitlines()[0][:60]

        prompt_text = text
        if atts:
            refs = "\n".join(f"- .attachments/{a}" for a in atts)
            prompt_text = f"{text}\n\nAttached files in workspace:\n{refs}"

        reason = "completed"
        try:
            if not chat.use_print_fallback and self.acp and self.acp.alive and chat.agy_session_id:
                res = await self.acp.prompt(chat.agy_session_id, [{"type": "text", "text": prompt_text}])
                reason = str((res or {}).get("stopReason") or "completed")
            else:
                reason = await self._run_print_fallback(chat, prompt_text)
        except asyncio.CancelledError:
            reason = "cancelled"
        except AcpError as e:
            reason = "error"
            err_ev = {"t": "error", "text": str(e)}
            chat.events.append(err_ev)
            await self.broadcast(err_ev)
        except Exception as e:
            reason = "error"
            err_ev = {"t": "error", "text": str(e)[:400]}
            chat.events.append(err_ev)
            await self.broadcast(err_ev)
        finally:
            chat.turn_running = False
            end_ev = {"t": "turn_end", "reason": reason}
            chat.events.append(end_ev)
            await self.broadcast(end_ev)
            await self._persist_chat(chat)

    async def _run_print_fallback(self, chat: ActiveChat, prompt_text: str) -> str:
        cmd = [self.agy_bin, "-p", prompt_text, "--output-format", "stream-json", "--dangerously-skip-permissions"]
        if chat.current_model:
            cmd += ["--model", chat.current_model]
        if chat.agy_session_id:
            cmd += ["--resume", chat.agy_session_id]
        env = {**os.environ, **self.env()}
        proc = await asyncio.create_subprocess_exec(
            *cmd,
            stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.STDOUT,
            cwd=str(chat.workdir), env=env,
        )
        chat._fallback_proc = proc
        reason = "completed"
        while True:
            line = await proc.stdout.readline()
            if not line:
                break
            raw = line.decode("utf-8", "replace").strip()
            if not raw:
                continue
            try:
                obj = json.loads(raw)
            except ValueError:
                ev = {"t": "text", "text": raw + "\n"}
                chat.events.append(ev)
                await self.broadcast(ev)
                continue
            ev_name = obj.get("event") or obj.get("type")
            if ev_name == "result":
                res = obj.get("result") or {}
                if res.get("conversation_id"):
                    chat.agy_session_id = str(res["conversation_id"])
                if res.get("status") == "ERROR":
                    err_ev = {"t": "error", "text": str(res.get("error") or "Command failed")}
                    chat.events.append(err_ev)
                    await self.broadcast(err_ev)
                    reason = "error"
            elif "text" in obj:
                ev = {"t": "text", "text": str(obj["text"])}
                chat.events.append(ev)
                await self.broadcast(ev)
        rc = await proc.wait()
        chat._fallback_proc = None
        if rc != 0 and reason == "completed":
            reason = "error"
        return reason

    async def stop_turn(self, chat_id: str) -> bool:
        chat = self.active_chat
        if not chat or chat.chat_id != chat_id or not chat.turn_running:
            return False
        for fut in list(chat._perm_futures.values()):
            if not fut.done():
                fut.set_result(None)
        if self.acp and self.acp.alive and chat.agy_session_id and not chat.use_print_fallback:
            try:
                await self.acp.cancel(chat.agy_session_id)
            except Exception:
                pass
        if chat._fallback_proc and chat._fallback_proc.returncode is None:
            chat._fallback_proc.terminate()
        return True

    async def _persist_chat(self, chat: ActiveChat) -> None:
        ds = self.data_store
        if not ds:
            return
        try:
            chat.events = events.coalesce(chat.events)
            idx = await asyncio.to_thread(ds.load_index)
            now = int(time.time())
            meta = idx["chats"].setdefault(chat.chat_id, {"created": now, "parts": []})
            meta["title"] = chat.title[:120]
            meta["updated"] = now
            meta["agy_session_id"] = chat.agy_session_id
            meta["model"] = chat.current_model

            chat_payload = json.dumps({
                "v": 1,
                "chat_id": chat.chat_id,
                "title": chat.title,
                "agy_session_id": chat.agy_session_id,
                "model": chat.current_model,
                "events": chat.events,
            }).encode("utf-8")
            await asyncio.to_thread(ds.put_part, idx, chat.chat_id, "chat.json", chat_payload)

            if chat.agy_session_id:
                agy_tgz = await asyncio.to_thread(snap.make_conversation_tgz, self.home_dir, chat.agy_session_id)
                if agy_tgz:
                    try:
                        with open(agy_tgz, "rb") as f:
                            await asyncio.to_thread(ds.put_part, idx, chat.chat_id, "agy.tgz", f, Path(agy_tgz).stat().st_size)
                    finally:
                        Path(agy_tgz).unlink(missing_ok=True)

            proj_tgz = await asyncio.to_thread(snap.make_project_tgz, chat.workdir)
            if proj_tgz:
                try:
                    with open(proj_tgz, "rb") as f:
                        await asyncio.to_thread(ds.put_part, idx, chat.chat_id, "proj.tgz", f, Path(proj_tgz).stat().st_size)
                finally:
                    Path(proj_tgz).unlink(missing_ok=True)

            att_dir = chat.workdir / ".attachments"
            if att_dir.exists() and any(att_dir.iterdir()):
                att_tgz = await asyncio.to_thread(snap.make_project_tgz, att_dir)
                if att_tgz:
                    try:
                        with open(att_tgz, "rb") as f:
                            await asyncio.to_thread(ds.put_part, idx, chat.chat_id, "att.tgz", f, Path(att_tgz).stat().st_size)
                    finally:
                        Path(att_tgz).unlink(missing_ok=True)

            await asyncio.to_thread(ds.save_index, idx)
            await self._save_auth_if_changed()
            await self.broadcast({"t": "save_status", "saved": True, "detail": "Saved to private data repo"})
        except Exception as exc:
            await self.broadcast({"t": "save_status", "saved": False, "detail": f"Save warning: {str(exc)[:180]}"})

    async def shutdown(self) -> None:
        if self.active_chat and self.active_chat.turn_running:
            await self.stop_turn(self.active_chat.chat_id)
        if self.login_session:
            await self.login_session.cancel()
        if self.acp:
            await self.acp.close()
            self.acp = None
        # Terminal mode: save credentials/conversations/working folder BEFORE the runtime goes away.
        if self.term_state is not None:
            try:
                await asyncio.wait_for(self.term_state.stop(final_save=True), 90)
            except Exception:  # noqa: BLE001
                pass
        if self.terminal is not None:
            try:
                await self.terminal.stop()
            except Exception:  # noqa: BLE001
                pass
        if self._shutdown_cb:
            self._shutdown_cb()
