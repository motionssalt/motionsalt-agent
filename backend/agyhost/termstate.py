"""Terminal-mode persistence: agy's own credential files, its conversation data and the working folder,
saved per account to the private data repo and restored on a fresh runtime.

Nothing here talks to Google. Credential files are only archived and unarchived; agy itself reads them.
Fingerprints decide what changed, so an unchanged part is never uploaded again, and a token that agy
refreshed on its own is saved the next time the loop runs.
"""
from __future__ import annotations

import asyncio
import os
import time
from pathlib import Path
from typing import Any, Callable, Optional

from . import agentcfg, snap
from .github_store import PublicRepoRefused
from .store import DataStore

PARTS = ("auth", "conv", "work")


class TerminalPersistence:
    def __init__(self, ds: DataStore, home: str | Path, workdir: str | Path, log: Callable[[str, str], None] = lambda m, lvl="INFO": None,
                 interval: float = 45.0, run_without_asking: bool = True):
        self.run_without_asking = run_without_asking
        self.ds, self.home, self.workdir = ds, Path(home), Path(workdir)
        self.log, self.interval = log, interval
        self.last_fp: dict[str, str] = {p: "" for p in PARTS}
        self.last_saved: dict[str, float] = {}
        self.last_error: str = ""
        self.restored: dict[str, int] = {}
        self._task: Optional[asyncio.Task] = None
        self._lock = asyncio.Lock() if False else None

    def _l(self) -> asyncio.Lock:
        if self._lock is None:
            self._lock = asyncio.Lock()
        return self._lock

    # ---- what exists now ------------------------------------------------------------------
    def _files(self, part: str):
        if part == "auth":
            return snap.terminal_credential_files(self.home)
        if part == "conv":
            return snap.terminal_conversation_files(self.home)
        return sorted(snap.project_files(self.workdir)) if self.workdir.exists() else []

    def fingerprint(self, part: str) -> str:
        files = self._files(part)
        # credentials: content matters (a refreshed token keeps its size); others: size + mtime is enough
        return snap.files_fingerprint(files, content=(part == "auth"))

    def _make_tgz(self, part: str):
        files = self._files(part)
        return snap.make_tgz_of(files, self.workdir if part == "work" else self.home)

    # ---- restore --------------------------------------------------------------------------
    def _restore_sync(self) -> dict[str, int]:
        out = {}
        for part in PARTS:
            blob = self.ds.load_term(part) if part != "auth" else (self.ds.load_term("auth") or self.ds.load_auth())
            if not blob:
                out[part] = 0
                continue
            if part == "work" and self.workdir.exists() and any(self.workdir.iterdir()):
                out[part] = 0            # backend restart on a live runtime: never overwrite newer files
                continue
            tmp = Path(snap._new_tmp())
            try:
                tmp.write_bytes(blob)
                out[part] = snap.safe_extract(str(tmp), self.workdir if part == "work" else self.home)
            finally:
                tmp.unlink(missing_ok=True)
        return out

    async def set_run_without_asking(self, enabled: bool) -> dict:
        async with self._l():
            self.run_without_asking = bool(enabled)
            return await asyncio.to_thread(agentcfg.merge_agy_settings, self.home, self.run_without_asking)

    async def restore(self) -> dict[str, int]:
        async with self._l():
            self.workdir.mkdir(parents=True, exist_ok=True)
            self.restored = await asyncio.to_thread(self._restore_sync)
            # Re-apply auto-run if anything in ~/.gemini exists or was restored (empty accounts stay untouched until session launch)
            if any(self.restored.values()) or (self.home / ".gemini").exists():
                await asyncio.to_thread(agentcfg.merge_agy_settings, self.home, self.run_without_asking)
            for part in PARTS:
                self.last_fp[part] = await asyncio.to_thread(self.fingerprint, part)
            self.log(f"terminal state restored: {self.restored}", "INFO")
            return dict(self.restored)

    # ---- save -----------------------------------------------------------------------------
    def _save_sync(self, force: bool) -> dict[str, str]:
        done = {}
        for part in PARTS:
            fp = self.fingerprint(part)
            if not fp or (fp == self.last_fp[part] and not force):
                continue
            tgz = self._make_tgz(part)
            if not tgz:
                continue
            try:
                self.ds.save_term(part, tgz)
                if part == "auth":
                    self.ds.save_auth(tgz)       # keep the legacy slot current too (chat mode reads it)
                self.last_fp[part] = fp
                self.last_saved[part] = time.time()
                done[part] = "saved"
            except Exception as e:  # noqa: BLE001
                done[part] = f"error: {type(e).__name__}"
                self.last_error = f"{part}: {str(e)[:160]}"
                self.log(f"terminal state save failed ({part}): {e}", "ERROR")
            finally:
                Path(tgz).unlink(missing_ok=True)
        return done

    async def save(self, force: bool = False) -> dict[str, str]:
        async with self._l():
            return await asyncio.to_thread(self._save_sync, force)

    def start(self) -> None:
        if self._task is None or self._task.done():
            self._task = asyncio.get_running_loop().create_task(self._loop())

    async def _loop(self) -> None:
        while True:
            await asyncio.sleep(self.interval)
            try:
                await self.save()
            except Exception as e:  # noqa: BLE001
                self.last_error = str(e)[:160]

    async def stop(self, final_save: bool = True) -> None:
        if self._task:
            self._task.cancel()
            self._task = None
        if final_save:
            try:
                await self.save()
            except Exception:  # noqa: BLE001
                pass

    def status(self) -> dict[str, Any]:
        return {"run_without_asking": self.run_without_asking, "restored": self.restored, "last_saved": {k: int(v) for k, v in self.last_saved.items()},
                "last_error": self.last_error, "has_credentials": bool(snap.terminal_credential_files(self.home)),
                "workdir": str(self.workdir)}


async def open_terminal_session(manager, pat: str, account_id: str, data_repo: str, workdir: str,
                                log=lambda m, lvl="INFO": None, interval: float = 45.0,
                                run_without_asking: bool = True, agent: str = "agy") -> dict[str, Any]:
    """Validate the data repo (private only), restore this account's state and start periodic saving."""
    if not pat or not pat.strip():
        raise ValueError("GitHub PAT is required.")
    if not account_id or not account_id.strip():
        raise ValueError("Account ID is required.")
    if data_repo.strip().lower() == "motionssalt/motionsalt-agent":
        raise PublicRepoRefused("Refusing to write user data to public code repository.")
    rs = manager._store_factory(pat.strip(), data_repo.strip())
    await asyncio.to_thread(rs.require_private)
    ds = DataStore(rs, account_id.strip())
    old = getattr(manager, "term_state", None)
    if old:
        await old.stop(final_save=False)
    st = TerminalPersistence(ds, manager.home_dir, workdir, log=log, interval=interval,
                             run_without_asking=run_without_asking)
    from . import opencode
    manager.selected_agent = opencode.normalize_agent(agent)
    manager.pat, manager.account_id, manager.data_repo = pat.strip(), account_id.strip(), data_repo.strip()
    manager.release_store, manager.data_store = rs, ds
    manager.term_state = st
    restored = await st.restore()
    await asyncio.to_thread(agentcfg.merge_agy_settings, manager.home_dir, st.run_without_asking)
    # Load team-shared API keys in memory (never written to workdir) and sync to FreeLLMAPI if running
    try:
        from . import teamkeys
        team_recs = await asyncio.to_thread(teamkeys.load_team_keys, rs)
        active = teamkeys.active_keys(team_recs)
        merged_keys = {**active, **getattr(manager, "provider_keys", {})}
        if merged_keys:
            manager.provider_keys = merged_keys
            flm = getattr(manager, "freellm", None)
            if flm is not None:
                await asyncio.to_thread(flm.sync_keys, merged_keys)
    except Exception as exc:  # noqa: BLE001
        log(f"team.keys load skipped: {type(exc).__name__}", "INFO")
    st.start()
    return {"ok": True, "agent": getattr(manager, "selected_agent", "agy"), "restored": restored, **st.status()}
