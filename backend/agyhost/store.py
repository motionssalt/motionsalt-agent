"""Per-account data layout inside the private data repo (all via GitHub Releases).

  a.<acct>.auth        auth.tgz                       agy login files
  a.<acct>.meta        index.json                     chat list
  a.<acct>.chats.<n>   <chat>.chat.json | .agy.tgz | .proj.tgz | .att.tgz
(account ids are [a-z0-9-] so the dot-delimited prefix "a.<acct>." never matches another account)
Rollover: a new chat goes to the highest shard unless it already holds >= SHARD_LIMIT assets.
"""
import json
import re
import time

from .github_store import ReleaseStore

SHARD_LIMIT = 880     # 4 assets per chat, plus transient .new/.prev; GitHub allows 1000
PARTS = ("chat.json", "agy.tgz", "proj.tgz", "att.tgz")


def slug(label):
    s = re.sub(r"[^a-z0-9]+", "-", (label or "").lower()).strip("-")[:40]
    return s or "account"


class DataStore:
    def __init__(self, rs: ReleaseStore, account_id, shard_limit=SHARD_LIMIT):
        self.rs, self.aid, self.shard_limit = rs, slug(account_id), shard_limit
        self._rel = {}

    def _release(self, tag):
        if tag not in self._rel:
            self._rel[tag] = self.rs.ensure_release(tag, "MOTIONSALT Agent data. Managed by the app.")
        return self._rel[tag]

    def tag(self, kind, n=None):
        return f"a.{self.aid}.{kind}" + (f".{n}" if n else "")

    # ---- login -----------------------------------------------------------------------------
    def save_auth(self, path):
        with open(path, "rb") as f:
            self.rs.put(self._release(self.tag("auth")), "auth.tgz", f, size=_size(path))

    def load_auth(self):
        rel = self.rs.get_release(self.tag("auth"))
        return self.rs.get(rel, "auth.tgz") if rel else None

    # ---- terminal mode state (one release per account: tag a.<acct>.term) ------------------
    def save_term(self, part, path):
        with open(path, "rb") as f:
            self.rs.put(self._release(self.tag("term")), f"{part}.tgz", f, size=_size(path))

    def load_term(self, part):
        rel = self.rs.get_release(self.tag("term"))
        return self.rs.get(rel, f"{part}.tgz") if rel else None

    # ---- index -----------------------------------------------------------------------------
    def load_index(self):
        rel = self.rs.get_release(self.tag("meta"))
        raw = self.rs.get(rel, "index.json") if rel else None
        if not raw:
            return {"v": 1, "chats": {}, "shard": 1}
        idx = json.loads(raw)
        idx.setdefault("chats", {})
        idx.setdefault("shard", 1)
        return idx

    def save_index(self, idx):
        self.rs.put(self._release(self.tag("meta")), "index.json", json.dumps(idx).encode())

    def list_chats(self):
        chats = [dict(id=k, **v) for k, v in self.load_index()["chats"].items()]
        return sorted(chats, key=lambda c: c.get("updated", 0), reverse=True)

    # ---- chats -----------------------------------------------------------------------------
    def _pick_shard(self, idx):
        n = idx.get("shard", 1)
        rel = self.rs.get_release(self.tag("chats", n))
        if rel and len(self.rs.list_assets(rel)) >= self.shard_limit:
            n += 1
            idx["shard"] = n
        return n

    def put_part(self, idx, chat_id, part, data, size=None):
        """Store one part of a chat; `idx` is updated in place (caller saves it)."""
        meta = idx["chats"].setdefault(chat_id, {"title": "New chat", "created": int(time.time()), "updated": int(time.time())})
        if "shard" not in meta:
            meta["shard"] = self._pick_shard(idx)
        rel = self._release(self.tag("chats", meta["shard"]))
        self.rs.put(rel, f"{chat_id}.{part}", data, size=size)
        meta.setdefault("parts", [])
        if part not in meta["parts"]:
            meta["parts"].append(part)

    def get_part(self, idx, chat_id, part):
        meta = idx["chats"].get(chat_id)
        if not meta or part not in meta.get("parts", []):
            return None
        rel = self.rs.get_release(self.tag("chats", meta["shard"]))
        return self.rs.get(rel, f"{chat_id}.{part}") if rel else None

    def delete_chat(self, chat_id):
        idx = self.load_index()
        meta = idx["chats"].pop(chat_id, None)
        if meta:
            rel = self.rs.get_release(self.tag("chats", meta.get("shard", 1)))
            if rel:
                for part in PARTS:
                    self.rs.remove(rel, f"{chat_id}.{part}")
        self.save_index(idx)

    def rename_chat(self, chat_id, title):
        idx = self.load_index()
        if chat_id in idx["chats"]:
            idx["chats"][chat_id]["title"] = title[:120]
            idx["chats"][chat_id]["updated"] = int(time.time())
            self.save_index(idx)
            return True
        return False

    # ---- account removal -------------------------------------------------------------------
    def purge_account(self):
        n = 0
        for rel in self.rs.list_releases(f"a.{self.aid}."):
            self.rs.delete_release(rel)
            n += 1
        return n


def _size(path):
    import os
    return os.path.getsize(path)
