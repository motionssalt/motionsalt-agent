"""Files for terminal mode: upload into the working folder, list, download (folders as zip)."""
from __future__ import annotations

import os
import re
import shutil
import tempfile
import zipfile
from pathlib import Path

MAX_UPLOAD = 100 * 1024 * 1024
MAX_ZIP = 300 * 1024 * 1024
_BAD = re.compile(r"[^A-Za-z0-9._-]+")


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
