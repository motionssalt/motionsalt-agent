"""Terminal mode persistence: auth, conversations, and project files in the private data repo.

Every account gets its own release ``a.<acct>.term`` (plus ``a.<acct>.auth`` mirror for legacy chat mode).
When ``team_sync=True`` (used by ``open_terminal_session``), teammates sharing the same data repo also
share:
  - latest logins, settings, and conversations via ``team.state`` (with non-clobbering ``conv`` merge)
  - project files via ``TeamSync`` (``team.<project>``, 3-way merge + ``.conflict-...`` copies)
  - live teammate presence via ``team.presence`` (heartbeat + ``peers``)
"""

from __future__ import annotations

import asyncio
import hashlib
import time
import uuid
from pathlib import Path
from typing import Any, Callable, Optional

from . import agentcfg, snap
from .github_store import PublicRepoRefused
from .store import DataStore
from .teamsync import TeamSync

PARTS = ("auth", "conv", "work")
TEAM_STATE_TAG = "team.state"


class TerminalPersistence:
    def __init__(
        self,
        ds: DataStore,
        home: str | Path,
        workdir: str | Path,
        log: Callable[[str, str], None] = lambda m, lvl="INFO": None,
        interval: float = 45.0,
        run_without_asking: bool = True,
        *,
        team_sync: bool = False,
        team_project: str = "shared",
        runtime_id: str = "",
        teammate: str = "",
        state_dir: str | Path | None = None,
    ):
        self.run_without_asking = run_without_asking
        self.ds, self.home, self.workdir = ds, Path(home), Path(workdir)
        self.log, self.interval = log, interval
        self.last_fp: dict[str, str] = {p: "" for p in PARTS}
        self.last_saved: dict[str, float] = {}
        self.last_error: str = ""
        self.restored: dict[str, int] = {}
        self._task: Optional[asyncio.Task] = None
        self._lock = asyncio.Lock() if False else None

        self.team_sync = bool(team_sync)
        self.active_peers: list[dict[str, Any]] = []
        self.last_conflicts: list[str] = []
        self.sync_rev: int = 0
        self._last_peers_check: float = 0.0
        self._last_remote_conv_hash: str = ""
        if self.team_sync:
            sdir = Path(state_dir) if state_dir else (self.home.parent / ".msa-teamsync")
            self.team: Optional[TeamSync] = TeamSync(
                ds.rs,
                project=team_project,
                runtime_id=runtime_id or uuid.uuid4().hex[:10],
                who=teammate or ds.aid,
                workdir=self.workdir,
                state_dir=sdir,
            )
        else:
            self.team = None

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

    # ---- team state helpers ---------------------------------------------------------------
    def _load_state_blob(self, part: str) -> Optional[bytes]:
        if self.team_sync and part in ("auth", "conv"):
            rel = self.ds.rs.get_release(TEAM_STATE_TAG)
            if rel:
                blob = self.ds.rs.get(rel, f"{part}.tgz")
                if blob:
                    return blob
        if part == "auth":
            return self.ds.load_term("auth") or self.ds.load_auth()
        return self.ds.load_term(part)

    def _save_state_blob(self, part: str, tgz_path: str) -> None:
        if self.team_sync and part in ("auth", "conv"):
            rel = self.ds.rs.ensure_release(TEAM_STATE_TAG, "MOTIONSALT team state. Managed by the app.")
            data = Path(tgz_path).read_bytes()
            self.ds.rs.put(rel, f"{part}.tgz", data, size=len(data))
            if part == "conv":
                self._last_remote_conv_hash = hashlib.sha256(data).hexdigest()
        self.ds.save_term(part, tgz_path)
        if part == "auth":
            self.ds.save_auth(tgz_path)

    def _merge_remote_conv_before_save(self) -> None:
        if not self.team_sync:
            return
        rel = self.ds.rs.get_release(TEAM_STATE_TAG)
        if not rel:
            return
        blob = self.ds.rs.get(rel, "conv.tgz")
        if not blob:
            return
        h = hashlib.sha256(blob).hexdigest()
        if h == self._last_remote_conv_hash:
            return
        tmp = Path(snap._new_tmp())
        try:
            tmp.write_bytes(blob)
            snap.safe_extract_new_only(str(tmp), self.home)
        finally:
            tmp.unlink(missing_ok=True)
        self._last_remote_conv_hash = h

    def _record_conflicts(self, new_conflicts: list[str]) -> None:
        if not new_conflicts:
            return
        seen = set(self.last_conflicts)
        merged = list(self.last_conflicts)
        for c in new_conflicts:
            if c not in seen:
                seen.add(c)
                merged.append(c)
        self.last_conflicts = merged[-20:]

    # ---- restore --------------------------------------------------------------------------
    def _restore_sync(self, force_work: bool = False) -> dict[str, int]:
        out: dict[str, int] = {}
        for part in ("auth", "conv"):
            blob = self._load_state_blob(part)
            if not blob:
                out[part] = 0
                continue
            if part == "conv" and self.team_sync:
                self._last_remote_conv_hash = hashlib.sha256(blob).hexdigest()
            tmp = Path(snap._new_tmp())
            try:
                tmp.write_bytes(blob)
                out[part] = snap.safe_extract(str(tmp), self.home)
            finally:
                tmp.unlink(missing_ok=True)

        if self.team is not None:
            res = self.team.sync()
            if res.get("rev", 0) == 0 and not res.get("pulled") and (
                not self.workdir.exists() or not any(self.workdir.iterdir())
            ):
                legacy_blob = self.ds.load_term("work")
                if legacy_blob:
                    tmp = Path(snap._new_tmp())
                    try:
                        tmp.write_bytes(legacy_blob)
                        out["work"] = snap.safe_extract(str(tmp), self.workdir)
                    finally:
                        tmp.unlink(missing_ok=True)
                    res = self.team.sync()
                else:
                    out["work"] = 0
            else:
                out["work"] = len(res.get("pulled") or []) + len(res.get("conflicts") or [])
            self.sync_rev = int(res.get("rev") or 0)
            self._record_conflicts(list(res.get("conflicts") or []))
            if res.get("pulled") or res.get("conflicts"):
                self.last_saved["work"] = time.time()
            try:
                self.team.heartbeat("active")
                self.active_peers = self.team.peers()
                self._last_peers_check = time.time()
            except Exception:  # noqa: BLE001
                pass
        else:
            blob = self.ds.load_term("work")
            if not blob:
                out["work"] = 0
            elif self.workdir.exists() and any(self.workdir.iterdir()) and not force_work:
                out["work"] = 0
            else:
                if self.workdir.exists() and any(self.workdir.iterdir()):
                    agentcfg.backup_workspace(self.workdir, self.home.parent / ".msa-backups" / self.ds.aid)
                tmp = Path(snap._new_tmp())
                try:
                    tmp.write_bytes(blob)
                    out["work"] = snap.safe_extract(str(tmp), self.workdir)
                finally:
                    tmp.unlink(missing_ok=True)
        return out

    async def set_run_without_asking(self, enabled: bool) -> dict:
        async with self._l():
            self.run_without_asking = bool(enabled)
            return await asyncio.to_thread(agentcfg.merge_agy_settings, self.home, self.run_without_asking)

    async def restore(self, force_work: bool = False) -> dict[str, int]:
        async with self._l():
            self.workdir.mkdir(parents=True, exist_ok=True)
            self.restored = await asyncio.to_thread(self._restore_sync, force_work)
            # Re-apply auto-run if anything in ~/.gemini exists or was restored (empty accounts stay untouched until session launch)
            if any(self.restored.values()) or (self.home / ".gemini").exists():
                await asyncio.to_thread(agentcfg.merge_agy_settings, self.home, self.run_without_asking)
            for part in PARTS:
                self.last_fp[part] = await asyncio.to_thread(self.fingerprint, part)
            self.log(f"terminal state restored: {self.restored}", "INFO")
            return dict(self.restored)

    # ---- save -----------------------------------------------------------------------------
    def _save_sync(self, force: bool) -> dict[str, str]:
        done: dict[str, str] = {}
        for part in ("auth", "conv"):
            fp = self.fingerprint(part)
            if not fp or (fp == self.last_fp[part] and not force):
                continue
            if part == "conv" and self.team_sync:
                try:
                    self._merge_remote_conv_before_save()
                    fp = self.fingerprint(part)
                except Exception:  # noqa: BLE001
                    pass
            tgz = self._make_tgz(part)
            if not tgz:
                continue
            try:
                self._save_state_blob(part, tgz)
                self.last_fp[part] = fp
                self.last_saved[part] = time.time()
                done[part] = "saved"
            except Exception as e:  # noqa: BLE001
                done[part] = f"error: {type(e).__name__}"
                self.last_error = f"{part}: {str(e)[:160]}"
                self.log(f"terminal state save failed ({part}): {e}", "ERROR")
            finally:
                Path(tgz).unlink(missing_ok=True)

        if self.team is not None:
            try:
                res = self.team.sync()
                self.sync_rev = int(res.get("rev") or 0)
                self._record_conflicts(list(res.get("conflicts") or []))
                if res.get("pushed") or res.get("pulled") or res.get("conflicts"):
                    self.last_saved["work"] = time.time()
                    done["work"] = "saved"
                self.last_fp["work"] = self.fingerprint("work")
                self.team.heartbeat("active")
                self.active_peers = self.team.peers()
                self._last_peers_check = time.time()
            except Exception as e:  # noqa: BLE001
                done["work"] = f"error: {type(e).__name__}"
                self.last_error = f"work: {str(e)[:160]}"
                self.log(f"team project sync failed: {e}", "ERROR")
        else:
            fp = self.fingerprint("work")
            if fp and (fp != self.last_fp["work"] or force):
                tgz = self._make_tgz("work")
                if tgz:
                    try:
                        self.ds.save_term("work", tgz)
                        self.last_fp["work"] = fp
                        self.last_saved["work"] = time.time()
                        done["work"] = "saved"
                    except Exception as e:  # noqa: BLE001
                        done["work"] = f"error: {type(e).__name__}"
                        self.last_error = f"work: {str(e)[:160]}"
                        self.log(f"terminal state save failed (work): {e}", "ERROR")
                    finally:
                        Path(tgz).unlink(missing_ok=True)
        return done

    async def save(self, force: bool = False) -> dict[str, str]:
        async with self._l():
            return await asyncio.to_thread(self._save_sync, force)

    def _refresh_peers_sync(self) -> list[dict[str, Any]]:
        if self.team is None:
            return []
        self.team.heartbeat("active")
        self.active_peers = self.team.peers()
        self._last_peers_check = time.time()
        return list(self.active_peers)

    async def refresh_peers(self, *, min_age: float = 8.0) -> list[dict[str, Any]]:
        if self.team is None:
            return []
        if time.time() - self._last_peers_check < min_age:
            return list(self.active_peers)
        async with self._l():
            if time.time() - self._last_peers_check < min_age:
                return list(self.active_peers)
            return await asyncio.to_thread(self._refresh_peers_sync)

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
        if self.team is not None:
            try:
                await asyncio.to_thread(self.team.leave)
            except Exception:  # noqa: BLE001
                pass

    def status(self) -> dict[str, Any]:
        return {
            "run_without_asking": self.run_without_asking,
            "restored": self.restored,
            "last_saved": {k: int(v) for k, v in self.last_saved.items()},
            "last_error": self.last_error,
            "has_credentials": bool(snap.terminal_credential_files(self.home)),
            "workdir": str(self.workdir),
            "peers": list(self.active_peers),
            "conflicts": list(self.last_conflicts),
            "sync_rev": self.sync_rev,
            "teammate": self.team.who if self.team else "",
            "runtime_id": self.team.runtime if self.team else "",
        }


async def open_terminal_session(
    manager,
    pat: str,
    account_id: str,
    data_repo: str,
    workdir: str,
    log=lambda m, lvl="INFO": None,
    interval: float = 45.0,
    run_without_asking: bool = True,
    agent: str = "agy",
    teammate: str = "",
    runtime_id: str = "",
    team_project: str = "shared",
) -> dict[str, Any]:
    """Validate the data repo (private only), restore this account/team state and start periodic saving."""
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
    rt_id = runtime_id.strip() or getattr(manager, "runtime_id", "") or uuid.uuid4().hex[:10]
    manager.runtime_id = rt_id
    who = teammate.strip() or account_id.strip()
    st = TerminalPersistence(
        ds,
        manager.home_dir,
        workdir,
        log=log,
        interval=interval,
        run_without_asking=run_without_asking,
        team_sync=True,
        team_project=team_project,
        runtime_id=rt_id,
        teammate=who,
        state_dir=Path(manager.home_dir).parent / ".msa-teamsync",
    )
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
