"""Snapshots: agy login files, agy conversation files, project archives. Safe tar extraction."""
import hashlib
import os
import re
import tarfile
import tempfile
from pathlib import Path

SKIP_DIRS = {"node_modules", ".cache", "__pycache__", ".venv", "venv", ".gradle", ".npm", ".pnpm-store",
             ".next", ".nuxt", ".tox", ".mypy_cache", ".pytest_cache", ".ruff_cache", "target", ".idea",
             "site-packages", ".parcel-cache", ".turbo", ".yarn", ".m2", ".pub-cache"}
AUTH_NAME_RE = re.compile(r"(oauth|token|cred|account|installation_id|settings\.json|jetski_state|config\.json|user_id)", re.I)
AUTH_SKIP_DIRS = {"builtin", "log", "logs", "crashes", "updater", "cache", "conversations", "implicit", "brain",
                  "plugins", "skills", "contrib", "tmp"}


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def _tar(paths, arcnames, out):
    with tarfile.open(out, "w:gz", compresslevel=6) as tf:
        for p, a in zip(paths, arcnames):
            tf.add(p, arcname=a, recursive=False)
    return out


def _new_tmp(suffix=".tgz"):
    fd, out = tempfile.mkstemp(suffix=suffix, prefix="agy-")
    os.close(fd)
    return out


def auth_files(home):
    """Files under ~/.gemini that carry agy's own login/identity (no logs, caches, builtin plugins)."""
    root = Path(home) / ".gemini"
    found = []
    if not root.exists():
        return found
    for dirpath, dirnames, filenames in os.walk(root):
        rel = Path(dirpath).relative_to(root)
        if len(rel.parts) >= 3:
            dirnames[:] = []
            continue
        dirnames[:] = [d for d in dirnames if d not in AUTH_SKIP_DIRS]
        for fn in filenames:
            if AUTH_NAME_RE.search(fn) and not fn.endswith((".log", ".db", ".db-wal", ".db-shm", ".pb")):
                p = Path(dirpath) / fn
                if p.is_file() and p.stat().st_size < 1_000_000:
                    found.append(p)
    return sorted(found)


def auth_fingerprint(home):
    h = hashlib.sha256()
    for p in auth_files(home):
        h.update(str(p).encode())
        h.update(p.read_bytes())
    return h.hexdigest()


def make_auth_tgz(home):
    files = auth_files(home)
    if not files:
        return None
    root = Path(home)
    out = _new_tmp()
    _tar(files, [str(p.relative_to(root)) for p in files], out)
    return out


def conversation_files(home, session_id):
    """Everything agy keeps for one conversation: any path under ~/.gemini that contains the id."""
    root = Path(home) / ".gemini"
    res = []
    if not session_id or not root.exists():
        return res
    for dirpath, dirnames, filenames in os.walk(root):
        rel = Path(dirpath).relative_to(root)
        if rel.parts and rel.parts[-1] in ("builtin", "log", "crashes", "updater", "plugins"):
            dirnames[:] = []
            continue
        inside = session_id in str(rel)
        for fn in filenames:
            if inside or session_id in fn:
                res.append(Path(dirpath) / fn)
    return sorted(res)


def make_conversation_tgz(home, session_id):
    files = conversation_files(home, session_id)
    if not files:
        return None
    root = Path(home)
    out = _new_tmp()
    _tar(files, [str(p.relative_to(root)) for p in files], out)
    return out


def project_files(workdir):
    root = Path(workdir)
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = [d for d in dirnames if d not in SKIP_DIRS and d != ".git"]
        for fn in filenames:
            p = Path(dirpath) / fn
            if p.is_file() and not p.is_symlink():
                yield p


def project_fingerprint(workdir):
    h = hashlib.sha256()
    n = 0
    for p in sorted(project_files(workdir)):
        st = p.stat()
        h.update(f"{p.relative_to(workdir)}|{st.st_size}|{int(st.st_mtime)}".encode())
        n += 1
    return h.hexdigest() if n else ""


def make_project_tgz(workdir):
    files = sorted(project_files(workdir))
    if not files:
        return None
    root = Path(workdir)
    out = _new_tmp()
    _tar(files, [str(p.relative_to(root)) for p in files], out)
    return out


def safe_extract(tgz_path, dest):
    """Extract regular files/dirs only; reject absolute paths, '..' and links."""
    dest = Path(dest).resolve()
    dest.mkdir(parents=True, exist_ok=True)
    n = 0
    with tarfile.open(tgz_path, "r:gz") as tf:
        for m in tf:
            if not (m.isfile() or m.isdir()):
                continue
            target = (dest / m.name).resolve()
            if not str(target).startswith(str(dest) + os.sep) and target != dest:
                raise ValueError("unsafe path in archive: " + m.name)
            if m.isdir():
                target.mkdir(parents=True, exist_ok=True)
                continue
            target.parent.mkdir(parents=True, exist_ok=True)
            with tf.extractfile(m) as src, open(target, "wb") as dst:
                dst.write(src.read())
            os.chmod(target, 0o600 if "oauth" in m.name or "token" in m.name else (m.mode & 0o777) or 0o644)
            n += 1
    return n


def safe_extract_new_only(tgz_path, dest):
    """Extract only files that do not already exist at dest (merges concurrent additions without clobbering)."""
    dest = Path(dest).resolve()
    dest.mkdir(parents=True, exist_ok=True)
    n = 0
    with tarfile.open(tgz_path, "r:gz") as tf:
        for m in tf:
            if not (m.isfile() or m.isdir()):
                continue
            target = (dest / m.name).resolve()
            if not str(target).startswith(str(dest) + os.sep) and target != dest:
                raise ValueError("unsafe path in archive: " + m.name)
            if m.isdir():
                target.mkdir(parents=True, exist_ok=True)
                continue
            if target.exists():
                continue
            target.parent.mkdir(parents=True, exist_ok=True)
            with tf.extractfile(m) as src, open(target, "wb") as dst:
                dst.write(src.read())
            os.chmod(target, 0o600 if "oauth" in m.name or "token" in m.name else (m.mode & 0o777) or 0o644)
            n += 1
    return n


# ---- terminal mode: everything the interactive agy keeps -----------------------------------------
STATE_SKIP_DIRS = {"builtin", "log", "logs", "crashes", "updater", "cache", "tmp", "plugins", "node_modules", ".cache"}
CONV_MAX_FILE = 200 * 1024 * 1024


def extra_state_roots(home):
    """Other places a CLI might keep its own credentials on Linux (not scanned for conversations)."""
    h = Path(home)
    roots = []
    for base in (h / ".config", h / ".local" / "share", h):
        if base.is_dir():
            roots += [p for p in base.iterdir() if p.is_dir() and re.match(r"\.?(antigravity|agy|jetski)", p.name, re.I)]
    return roots


def terminal_credential_files(home):
    """agy's own credential/identity files: the known ~/.gemini ones plus any antigravity/agy/jetski dir."""
    found = list(auth_files(home))
    for root in extra_state_roots(home):
        for dirpath, dirnames, filenames in os.walk(root):
            dirnames[:] = [d for d in dirnames if d not in STATE_SKIP_DIRS]
            for fn in filenames:
                p = Path(dirpath) / fn
                if AUTH_NAME_RE.search(fn) and p.is_file() and not p.is_symlink() and p.stat().st_size < 1_000_000:
                    found.append(p)
    return sorted(set(found))


def terminal_conversation_files(home):
    """Conversation data: ~/.gemini plus OpenCode session/state dirs (excluding credentials, logs, caches)."""
    h = Path(home)
    roots = [
        h / ".gemini",
        h / ".local" / "share" / "opencode",
        h / ".local" / "state" / "opencode",
        h / ".config" / "opencode",
    ]
    creds = set(terminal_credential_files(home))
    res = []
    for root in roots:
        if not root.exists():
            continue
        for dirpath, dirnames, filenames in os.walk(root):
            dirnames[:] = [d for d in dirnames if d not in STATE_SKIP_DIRS]
            for fn in filenames:
                p = Path(dirpath) / fn
                if p in creds or p.is_symlink() or not p.is_file() or fn.endswith((".log", ".lock", ".sock")):
                    continue
                if p.stat().st_size <= CONV_MAX_FILE:
                    res.append(p)
    return sorted(res)


def files_fingerprint(files, content=False):
    h = hashlib.sha256()
    n = 0
    for p in files:
        try:
            st = p.stat()
        except OSError:
            continue
        h.update(f"{p}|{st.st_size}|{int(st.st_mtime)}".encode())
        if content:
            h.update(p.read_bytes())
        n += 1
    return h.hexdigest() if n else ""


def make_tgz_of(files, root):
    if not files:
        return None
    out = _new_tmp()
    _tar(files, [str(Path(p).relative_to(root)) for p in files], out)
    return out
