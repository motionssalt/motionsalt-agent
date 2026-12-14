"""Shared team API keys synced via the private data repo (`team.keys` release)."""
from __future__ import annotations

import json
from typing import Any

from .github_store import ReleaseStore
from .providers import ALLOWED_IDS

TEAM_KEYS_TAG = "team.keys"
TEAM_KEYS_ASSET = "api_keys.json"


def parse_records(raw: bytes | str | None) -> dict[str, dict[str, Any]]:
    if not raw:
        return {}
    text = raw.decode("utf-8", "replace") if isinstance(raw, (bytes, bytearray)) else raw
    try:
        obj = json.loads(text)
    except ValueError:
        return {}
    keys_obj = obj.get("keys")
    if not isinstance(keys_obj, dict):
        return {}
    out: dict[str, dict[str, Any]] = {}
    for pid, rec in keys_obj.items():
        if pid not in ALLOWED_IDS or not isinstance(rec, dict):
            continue
        key = str(rec.get("key") or "").strip()
        updated = int(rec.get("updated_at") or 0)
        deleted = bool(rec.get("deleted", not bool(key)))
        if not deleted and not key:
            continue
        out[pid] = {"key": "" if deleted else key, "updated_at": updated, "deleted": deleted}
    return out


def merge_records(local: dict[str, dict[str, Any]], remote: dict[str, dict[str, Any]]) -> dict[str, dict[str, Any]]:
    out: dict[str, dict[str, Any]] = {}
    for pid in sorted((set(local) | set(remote)) & ALLOWED_IDS):
        l = local.get(pid)
        r = remote.get(pid)
        if l is None and r is not None:
            out[pid] = dict(r)
        elif r is None and l is not None:
            out[pid] = dict(l)
        elif l is not None and r is not None:
            if r["updated_at"] > l["updated_at"]:
                out[pid] = dict(r)
            elif l["updated_at"] > r["updated_at"]:
                out[pid] = dict(l)
            else:
                out[pid] = dict(l if not l["deleted"] else r)
    return out


def active_keys(records: dict[str, dict[str, Any]]) -> dict[str, str]:
    return {
        pid: rec["key"]
        for pid, rec in records.items()
        if pid in ALLOWED_IDS and not rec.get("deleted") and rec.get("key")
    }


def load_team_keys(rs: ReleaseStore) -> dict[str, dict[str, Any]]:
    rel = rs.get_release(TEAM_KEYS_TAG)
    if not rel:
        return {}
    raw = rs.get(rel, TEAM_KEYS_ASSET)
    return parse_records(raw)


def sync_team_keys(rs: ReleaseStore, local: dict[str, dict[str, Any]]) -> dict[str, dict[str, Any]]:
    rs.require_private()
    remote = load_team_keys(rs)
    merged = merge_records(local, remote)
    if merged != remote:
        rel = rs.ensure_release(TEAM_KEYS_TAG, "MOTIONSALT Agent team keys. Managed by the app.")
        payload = json.dumps({"v": 1, "keys": merged}, separators=(",", ":")).encode("utf-8")
        rs.put(rel, TEAM_KEYS_ASSET, payload, size=len(payload))
    return merged
