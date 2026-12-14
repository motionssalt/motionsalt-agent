"""Files for terminal mode: upload into the working folder, list, download (folders as zip)."""
from __future__ import annotations

import os
import re
import shutil
import tempfile
import zipfile
from pathlib import Path
from typing import Optional

MAX_UPLOAD = 100 * 1024 * 1024
MAX_ZIP = 300 * 1024 * 1024
MAX_PREVIEW = 512 * 1024
_BAD = re.compile(r"[^A-Za-z0-9._-]+")
_UID_RE = re.compile(r"^[A-Za-z0-9_-]{1,80}$")


class PathEscape(ValueError):
    pass


def safe_name(name: str) -> str:
    """One path component made of [A-Za-z0-9._-], so the typed path never needs quoting."""
    base = os.path.basename((name or "").replace("\\", "/")) or "upload"
    base = re.sub(r"_+\.", ".", _BAD.sub("_", base)).strip("._") or "upload"
    return base[:120]


def unique_path(folder: Path, name: str) -> Path:
    cand = folder / name
    if not cand.exists():
        return cand
    stem, dot, ext = name.rpartition(".")
    if not dot:
        stem, ext = name, ""
    for i in range(1, 1000):
        cand = folder / (f"{stem}-{i}.{ext}" if ext else f"{stem}-{i}")
        if not cand.exists():
            return cand
    raise FileExistsError(name)


def resolve_inside(root: str | Path, rel: str) -> Path:
    """Resolve `rel` (relative to root, or absolute but inside it); symlinks cannot lead outside."""
    root_p = Path(root).resolve()
    target = (root_p / (rel or ".")).resolve()
    if target != root_p and root_p not in target.parents:
        raise PathEscape("That path is outside the working folder.")
    return target


def save_upload(root: str | Path, filename: str, chunks, *, subdir: str = "uploads", limit: int = MAX_UPLOAD) -> Path:
    """Write an upload (iterable of bytes chunks) to <root>/<subdir>/<safe name>; never overwrites."""
    folder = resolve_inside(root, subdir)
    folder.mkdir(parents=True, exist_ok=True)
    dest = unique_path(folder, safe_name(filename))
    total = 0
    tmp = dest.with_name(dest.name + ".part")
    try:
        with open(tmp, "wb") as f:
            for chunk in chunks:
                total += len(chunk)
                if total > limit:
                    raise ValueError(f"File is larger than {limit // (1024 * 1024)} MB.")
                f.write(chunk)
        os.replace(tmp, dest)
    finally:
        tmp.unlink(missing_ok=True)
    return dest


def list_dir(root: str | Path, rel: str = "") -> dict:
    root_p = Path(root).resolve()
    target = resolve_inside(root_p, rel)
    if not target.is_dir():
        raise FileNotFoundError(rel)
    items = []
    for p in sorted(target.iterdir(), key=lambda x: (not x.is_dir(), x.name.lower())):
        try:
            st = p.stat()
        except OSError:
            continue
        items.append({"name": p.name, "dir": p.is_dir(), "size": 0 if p.is_dir() else st.st_size,
                      "mtime": int(st.st_mtime), "path": str(p.relative_to(root_p))})
    return {"root": str(root_p), "path": "" if target == root_p else str(target.relative_to(root_p)), "items": items[:2000]}


def zip_dir(folder: Path, limit: int = MAX_ZIP) -> str:
    """Zip a folder to a temp file and return its path (caller deletes it). Skips symlinks."""
    fd, out = tempfile.mkstemp(suffix=".zip", prefix="msa-dl-")
    os.close(fd)
    total = 0
    try:
        with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as zf:
            for dirpath, dirnames, filenames in os.walk(folder):
                dirnames[:] = [d for d in dirnames if not os.path.islink(os.path.join(dirpath, d))]
                for fn in filenames:
                    p = Path(dirpath) / fn
                    if p.is_symlink() or not p.is_file():
                        continue
                    total += p.stat().st_size
                    if total > limit:
                        raise ValueError("Folder is too large to download as one zip.")
                    zf.write(p, p.relative_to(folder.parent))
    except BaseException:
        Path(out).unlink(missing_ok=True)
        raise
    return out


def quote_for_terminal(path: str) -> str:
    """What gets typed into the terminal: plain path when safe, otherwise single-quoted."""
    return path if re.fullmatch(r"[A-Za-z0-9._/@:+=,-]+", path) else "'" + path.replace("'", "'\\''") + "'"


def safe_upload_id(upload_id: str) -> str:
    uid = (upload_id or "").strip()
    if not _UID_RE.fullmatch(uid):
        raise PathEscape("Invalid upload_id.")
    return uid


def _part_path(root: str | Path, upload_id: str, subdir: str = "uploads") -> Path:
    uid = safe_upload_id(upload_id)
    folder = resolve_inside(root, f"{subdir}/.part")
    folder.mkdir(parents=True, exist_ok=True)
    return folder / f"{uid}.part"


def upload_status(root: str | Path, upload_id: str, *, subdir: str = "uploads") -> int:
    uid = safe_upload_id(upload_id)
    folder = resolve_inside(root, subdir)
    p = folder / ".part" / f"{uid}.part"
    return p.stat().st_size if p.is_file() else 0


def save_upload_chunk(
    root: str | Path,
    upload_id: str,
    filename: str,
    offset: int,
    total: int,
    data: bytes,
    *,
    subdir: str = "uploads",
    limit: int = MAX_UPLOAD,
) -> tuple[int, Optional[Path]]:
    """Append/write a chunk at `offset` for resumable uploads. Returns (received_bytes, final_dest_or_None)."""
    if total < 0 or total > limit:
        raise ValueError(f"File is larger than {limit // (1024 * 1024)} MB.")
    if offset < 0 or offset + len(data) > total:
        raise ValueError("Invalid upload byte range.")
    part = _part_path(root, upload_id, subdir=subdir)
    cur = part.stat().st_size if part.is_file() else 0
    if offset > cur:
        raise ValueError(f"Upload offset {offset} exceeds received bytes {cur}.")
    if total == 0:
        folder = resolve_inside(root, subdir)
        folder.mkdir(parents=True, exist_ok=True)
        dest = unique_path(folder, safe_name(filename))
        dest.write_bytes(b"")
        part.unlink(missing_ok=True)
        return 0, dest
    if offset + len(data) > cur:
        mode = "r+b" if part.exists() else "wb"
        with open(part, mode) as f:
            f.seek(offset)
            f.write(data)
    new_size = part.stat().st_size
    if new_size >= total:
        folder = resolve_inside(root, subdir)
        folder.mkdir(parents=True, exist_ok=True)
        dest = unique_path(folder, safe_name(filename))
        os.replace(part, dest)
        return total, dest
    return new_size, None


def parse_range_header(range_header: Optional[str], file_size: int) -> Optional[tuple[int, int]]:
    """Parse HTTP `Range: bytes=start-[end]` into inclusive `(start, end)`, or None if absent/invalid."""
    if not range_header or file_size <= 0:
        return None
    m = re.fullmatch(r"\s*bytes=(\d+)-(\d*)\s*", range_header)
    if not m:
        return None
    start = int(m.group(1))
    end = int(m.group(2)) if m.group(2) else (file_size - 1)
    if start >= file_size or end < start:
        return None
    return start, min(end, file_size - 1)


def read_preview(root: str | Path, rel: str, limit: int = MAX_PREVIEW) -> dict:
    target = resolve_inside(root, rel)
    if not target.is_file():
        raise FileNotFoundError(rel)
    st = target.stat()
    with open(target, "rb") as f:
        raw = f.read(limit + 1)
    truncated = len(raw) > limit
    if truncated:
        raw = raw[:limit]
    text = raw.decode("utf-8", errors="replace")
    return {
        "path": str(target.relative_to(Path(root).resolve())),
        "name": target.name,
        "size": st.st_size,
        "mtime": int(st.st_mtime),
        "truncated": truncated,
        "content": text,
    }
