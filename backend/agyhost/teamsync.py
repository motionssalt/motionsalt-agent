"""B7: project files shared between teammates' runtimes without silent overwrites.

Every save appends a new revision (``files.<rev>.<runtime>.tgz`` + ``manifest.<rev>.<runtime>.json``) to the
release ``team.<project>``; nothing is replaced, so two runtimes saving at the same moment both keep their
copy. A sync does a 3-way merge per file between: the last state this runtime synced (base), the local
folder, and every head revision. A file changed on both sides keeps *both*: the local one stays at its
path, the other arrives as ``<name>.conflict-<who>-r<rev>`` and the result says so.
Presence is one small asset per runtime (``presence.<runtime>.json``), so heartbeats never collide.
"""
from __future__ import annotations

import hashlib
import io
import json
import re
import shutil
import tarfile
import tempfile
import time
from pathlib import Path
from typing import Any, Optional

from . import agentcfg, snap

KEEP_REVS = 6
PRESENCE_TTL = 120


def _slug(s: str) -> str:
    return re.sub(r"[^a-z0-9]+", "-", (s or "").lower()).strip("-")[:40] or "x"


def _sha(p: Path) -> str:
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for c in iter(lambda: f.read(1 << 20), b""):
            h.update(c)
    return h.hexdigest()


def scan(workdir: Path) -> dict[str, str]:
    return {str(p.relative_to(workdir)): _sha(p) for p in snap.project_files(workdir)}


class TeamSync:
    def __init__(self, rs, project: str, runtime_id: str, who: str, workdir: str | Path,
                 state_dir: str | Path, backup_dir: Optional[str | Path] = None, clock=time.time):
        self.rs, self.project, self.runtime, self.who = rs, _slug(project), _slug(runtime_id), who
        self.workdir, self.state_dir = Path(workdir), Path(state_dir)
        self.backup_dir = Path(backup_dir) if backup_dir else self.state_dir / "backups"
        self.clock = clock
        self.tag = f"team.{self.project}"
        self.ptag = "team.presence"

    # ---- local base state ----------------------------------------------------------------------
    def _base_path(self) -> Path:
        return self.state_dir / f"{self.project}.base.json"

    def _load_base(self) -> dict:
        try:
            return json.loads(self._base_path().read_text())
        except (OSError, ValueError):
            return {"rev": 0, "files": {}}

    def _save_base(self, rev: int, files: dict, seen: list) -> None:
        self.state_dir.mkdir(parents=True, exist_ok=True)
        self._base_path().write_text(json.dumps({"rev": rev, "files": files, "seen": seen}))

    # ---- remote --------------------------------------------------------------------------------
    def _heads(self) -> list[dict]:
        rel = self.rs.get_release(self.tag)
        if not rel:
            return []
        ms = []
        for name in self.rs.names(rel):
            m = re.fullmatch(r"manifest\.(\d+)\.([a-z0-9-]+)\.json", name)
            if m:
                raw = self.rs.get(rel, name)
                if raw:
                    d = json.loads(raw)
                    d["_rev"], d["_rt"] = int(m.group(1)), m.group(2)
                    ms.append(d)
        if not ms:
            return []
        top = max(m["_rev"] for m in ms)
        return sorted((m for m in ms if m["_rev"] == top), key=lambda m: m["_rt"])

    def _fetch_tree(self, head: dict, dest: Path) -> None:
        rel = self.rs.get_release(self.tag)
        blob = self.rs.get(rel, f"files.{head['_rev']}.{head['_rt']}.tgz")
        dest.mkdir(parents=True, exist_ok=True)
        if blob:
            tmp = Path(snap._new_tmp())
            try:
                tmp.write_bytes(blob)
                snap.safe_extract(str(tmp), dest)
            finally:
                tmp.unlink(missing_ok=True)

    # ---- merge ---------------------------------------------------------------------------------
    def sync(self) -> dict[str, Any]:
        self.workdir.mkdir(parents=True, exist_ok=True)
        base = self._load_base()
        seen = set(base.get("seen", []))
        heads = self._heads()
        bfiles = base["files"]
        local = scan(self.workdir)
        top_rev = heads[0]["_rev"] if heads else 0
        new_heads = [h for h in heads if h["_rt"] != self.runtime and f"{h['_rev']}.{h['_rt']}" not in seen]
        if not new_heads and local == bfiles and (heads or not local):
            return {"rev": max(top_rev, base["rev"]), "pushed": False, "pulled": [], "conflicts": [], "backup": None}
        conflicts: list[str] = []
        pulled: list[str] = []
        backup = None
        tmp_root = Path(tempfile.mkdtemp(prefix="teamsync-"))
        try:
            for head in new_heads:
                tree = tmp_root / f"{head['_rev']}.{head['_rt']}"
                self._fetch_tree(head, tree)
                rfiles = head.get("files", {})
                # a head that has seen everything we have seen is our descendant: its changes are relative to
                # our own base. A concurrent sibling is judged against the base it was written from.
                descendant = set(seen) <= set(head.get("seen", []))
                hbase = bfiles if descendant else head.get("base", {})
                for path in sorted(set(rfiles) | set(hbase)):
                    hb, l, r = hbase.get(path), local.get(path), rfiles.get(path)
                    if r == hb or l == r:
                        continue                          # they did not change it, or we already match
                    if l == hb:                           # only they changed it: take theirs
                        if backup is None:
                            backup = agentcfg.backup_workspace(self.workdir, self.backup_dir)
                        dst = self.workdir / path
                        if r is None:
                            dst.unlink(missing_ok=True)
                            local.pop(path, None)
                        else:
                            dst.parent.mkdir(parents=True, exist_ok=True)
                            shutil.copy2(tree / path, dst)
                            local[path] = r
                        pulled.append(path)
                    elif r is None:
                        continue                          # they deleted it, we edited it: our edit wins
                    else:                                 # both changed it differently: keep both
                        if backup is None:
                            backup = agentcfg.backup_workspace(self.workdir, self.backup_dir)
                        who = head.get("saved_by") or head["_rt"]
                        cpath = f"{path}.conflict-{_slug(who)}-r{head['_rev']}"
                        dst = self.workdir / cpath
                        dst.parent.mkdir(parents=True, exist_ok=True)
                        shutil.copy2(tree / path, dst)
                        local[cpath] = r
                        conflicts.append(cpath)
        finally:
            shutil.rmtree(tmp_root, ignore_errors=True)
        need_publish = local != bfiles and (not heads or len(heads) != 1 or local != heads[0].get("files")) \
            or (new_heads and (len(heads) > 1 or local != heads[0].get("files")))
        new_rev = max(top_rev, base["rev"])
        seen.update(f"{h['_rev']}.{h['_rt']}" for h in heads)
        if need_publish:
            seen.add(f"{top_rev + 1}.{self.runtime}")
            new_rev = self._publish(top_rev + 1, local, bfiles, sorted(seen))
        self._save_base(new_rev, local, sorted(seen))
        return {"rev": new_rev, "pushed": bool(need_publish), "pulled": pulled, "conflicts": conflicts,
                "backup": str(backup) if backup else None}

    def _publish(self, rev: int, files: dict[str, str], base_files: dict[str, str], seen: list[str]) -> int:
        rel = self.rs.ensure_release(self.tag, "MOTIONSALT team project. Managed by the app.")
        tgz = snap.make_tgz_of(sorted(snap.project_files(self.workdir)), self.workdir) if files else None
        try:
            data = Path(tgz).read_bytes() if tgz else _empty_tgz()
        finally:
            if tgz:
                Path(tgz).unlink(missing_ok=True)
        man = {"files": files, "base": base_files, "seen": seen, "saved_by": self.who, "runtime": self.runtime,
               "at": int(self.clock())}
        self.rs.put(rel, f"files.{rev}.{self.runtime}.tgz", data, size=len(data))
        mb = json.dumps(man).encode()
        self.rs.put(rel, f"manifest.{rev}.{self.runtime}.json", mb, size=len(mb))   # manifest last: head is complete
        self._prune(rel, rev)
        return rev

    def _prune(self, rel, rev: int) -> None:
        for name in self.rs.names(rel):
            m = re.fullmatch(r"(?:files|manifest)\.(\d+)\.[a-z0-9-]+\.(?:tgz|json)", name)
            if m and int(m.group(1)) <= rev - KEEP_REVS:
                self.rs.remove(rel, name)

    # ---- presence ------------------------------------------------------------------------------
    def heartbeat(self, status: str = "active") -> None:
        rel = self.rs.ensure_release(self.ptag, "MOTIONSALT presence. Managed by the app.")
        d = json.dumps({"runtime": self.runtime, "who": self.who, "project": self.project, "status": status,
                        "last_seen": int(self.clock())}).encode()
        self.rs.put(rel, f"presence.{self.runtime}.json", d, size=len(d))

    def peers(self) -> list[dict]:
        rel = self.rs.get_release(self.ptag)
        out = []
        for name in (self.rs.names(rel) if rel else []):
            if name.startswith("presence.") and name.endswith(".json") and name != f"presence.{self.runtime}.json":
                raw = self.rs.get(rel, name)
                if raw:
                    d = json.loads(raw)
                    if self.clock() - d.get("last_seen", 0) <= PRESENCE_TTL and d.get("status") != "left":
                        out.append(d)
        return sorted(out, key=lambda d: d["runtime"])

    def leave(self) -> None:
        self.heartbeat("left")


def _empty_tgz() -> bytes:
    buf = io.BytesIO()
    with tarfile.open(fileobj=buf, mode="w:gz"):
        pass
    return buf.getvalue()
