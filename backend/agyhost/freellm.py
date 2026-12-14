"""FreeLLMAPI (v0.16.72, MIT) service manager bound strictly to 127.0.0.1 in Colab.

Never bound to 0.0.0.0, never exposed through the tunnel, never stores keys inside workdir,
and enables ONLY explicit API-key providers (no keyless or borrowed-login providers).
"""
from __future__ import annotations

import io
import json
import os
import platform
import re
import secrets
import shutil
import socket
import sqlite3
import subprocess
import tarfile
import tempfile
import threading
import time
import http.client
import http.server
import urllib.request
from pathlib import Path
from typing import Any, Callable, Mapping, Optional

from . import providers

FREELLM_TAG = "v0.16.72"
FREELLM_COMMIT = "dc8228cd45f498ffe37f20920af480207cc3745e"
FREELLM_TARBALL_URL = f"https://codeload.github.com/tashfeenahmed/freellmapi/tar.gz/{FREELLM_COMMIT}"
NODE_VERSION = "22.14.0"
DEFAULT_INSTALL_DIR = "/tmp/msa-freellm"


def _free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return int(s.getsockname()[1])


def _require_loopback(host: str) -> str:
    h = (host or "").strip()
    if h != "127.0.0.1":
        raise ValueError(f"FreeLLMAPI must bind strictly to 127.0.0.1 (refused host={h!r})")
    return h


def filter_allowed_keys(keys: Mapping[str, str] | None) -> dict[str, str]:
    """Keep only supported explicit API-key providers; drop keyless/login-borrowing platforms."""
    out: dict[str, str] = {}
    for pid, val in (keys or {}).items():
        if pid in providers.ALLOWED_IDS and isinstance(val, str) and val.strip():
            out[pid] = val.strip()
    return out


def _parse_node_version(raw: str) -> tuple[int, int, int] | None:
    m = re.match(r"v?(\d+)\.(\d+)\.(\d+)", (raw or "").strip())
    if not m:
        return None
    return int(m.group(1)), int(m.group(2)), int(m.group(3))


def _node_ok(node_bin: str) -> bool:
    try:
        r = subprocess.run([node_bin, "--version"], capture_output=True, text=True, timeout=10)
        ver = _parse_node_version(r.stdout)
        return ver is not None and (20, 18, 0) <= ver < (25, 0, 0)
    except Exception:
        return False


def _npm_for_node(node_bin: str) -> str:
    cand = Path(node_bin).parent / "npm"
    if cand.exists():
        return str(cand)
    return shutil.which("npm") or "npm"


def ensure_node(install_dir: str | Path = DEFAULT_INSTALL_DIR, timeout: int = 180) -> str:
    """Return path to Node >=20.18 <25, downloading Node 22 binary into install_dir if needed."""
    cached = Path(install_dir) / "node" / "bin" / "node"
    if cached.exists() and _node_ok(str(cached)):
        return str(cached)
    sys_node = shutil.which("node")
    if sys_node and _node_ok(sys_node):
        return sys_node
    mach = platform.machine().lower()
    if mach in ("x86_64", "amd64"):
        arch = "x64"
    elif mach in ("aarch64", "arm64"):
        arch = "arm64"
    else:
        raise RuntimeError(f"Unsupported architecture for Node download: {mach}")
    url = f"https://nodejs.org/dist/v{NODE_VERSION}/node-v{NODE_VERSION}-linux-{arch}.tar.xz"
    target = Path(install_dir) / "node"
    target.mkdir(parents=True, exist_ok=True)
    tmp_dir = Path(tempfile.mkdtemp(prefix="msa-node-"))
    try:
        req = urllib.request.Request(url, headers={"User-Agent": "MOTIONSALT-Agent/1.0"})
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            blob = resp.read(120_000_000)
        with tarfile.open(fileobj=io.BytesIO(blob), mode="r:xz") as tf:
            for m in tf:
                if not (m.isfile() or m.isdir() or m.issym()):
                    continue
                parts = Path(m.name).parts[1:]
                if not parts or ".." in parts:
                    continue
                dest = (tmp_dir / Path(*parts)).resolve()
                if not str(dest).startswith(str(tmp_dir.resolve())):
                    continue
                if m.isdir():
                    dest.mkdir(parents=True, exist_ok=True)
                elif m.issym():
                    dest.parent.mkdir(parents=True, exist_ok=True)
                    if dest.exists() or dest.is_symlink():
                        dest.unlink()
                    os.symlink(m.linkname, dest)
                else:
                    dest.parent.mkdir(parents=True, exist_ok=True)
                    with tf.extractfile(m) as src, open(dest, "wb") as dst:
                        dst.write(src.read())
                    os.chmod(dest, (m.mode & 0o777) or 0o644)
        shutil.rmtree(target, ignore_errors=True)
        shutil.move(str(tmp_dir), str(target))
    finally:
        shutil.rmtree(tmp_dir, ignore_errors=True)
    if not _node_ok(str(cached)):
        raise RuntimeError("Node 22 download completed but node binary could not run.")
    return str(cached)


def _safe_extract_tar_gz(blob: bytes, dest_dir: Path) -> None:
    dest_root = dest_dir.resolve()
    dest_root.mkdir(parents=True, exist_ok=True)
    with tarfile.open(fileobj=io.BytesIO(blob), mode="r:gz") as tf:
        for m in tf:
            if not (m.isfile() or m.isdir()):
                continue
            parts = Path(m.name).parts[1:]
            if not parts or ".." in parts:
                continue
            target = (dest_root / Path(*parts)).resolve()
            if not str(target).startswith(str(dest_root) + os.sep) and target != dest_root:
                continue
            if m.isdir():
                target.mkdir(parents=True, exist_ok=True)
                continue
            target.parent.mkdir(parents=True, exist_ok=True)
            with tf.extractfile(m) as src, open(target, "wb") as dst:
                dst.write(src.read())
            os.chmod(target, (m.mode & 0o777) or 0o644)


def ensure_freellm_built(
    install_dir: str | Path = DEFAULT_INSTALL_DIR,
    *,
    source_dir: str | Path | None = None,
    log: Callable[[str, str], None] = lambda m, lvl="INFO": None,
    timeout: int = 300,
) -> tuple[str, Path]:
    """Ensure pinned FreeLLMAPI (v0.16.72) server/dist/index.js and Node >=20.18 exist.

    Returns (node_bin, entry_js_path).
    """
    inst = Path(install_dir)
    node_bin = ensure_node(inst)
    entry = inst / "src" / "server" / "dist" / "index.js"
    if source_dir is not None:
        sd = Path(source_dir)
        dist_entry = sd / "server" / "dist" / "index.js"
        if dist_entry.exists():
            return node_bin, dist_entry
        src_root = sd
    else:
        if entry.exists() and (inst / "src" / "node_modules" / "better-sqlite3").exists():
            return node_bin, entry
        src_root = inst / "src"
        if not (src_root / "server" / "package.json").exists():
            log(f"Downloading FreeLLMAPI {FREELLM_TAG}...", "INFO")
            tmp = Path(tempfile.mkdtemp(prefix="msa-flm-src-"))
            try:
                req = urllib.request.Request(FREELLM_TARBALL_URL, headers={"User-Agent": "MOTIONSALT-Agent/1.0"})
                with urllib.request.urlopen(req, timeout=120) as resp:
                    blob = resp.read(120_000_000)
                _safe_extract_tar_gz(blob, tmp)
                shutil.rmtree(src_root, ignore_errors=True)
                src_root.parent.mkdir(parents=True, exist_ok=True)
                shutil.move(str(tmp), str(src_root))
            finally:
                shutil.rmtree(tmp, ignore_errors=True)
        entry = src_root / "server" / "dist" / "index.js"

    npm_bin = _npm_for_node(node_bin)
    env = {
        **os.environ,
        "PATH": f"{Path(node_bin).parent}:{os.environ.get('PATH', '')}",
        "npm_config_update_notifier": "false",
    }
    if not (src_root / "node_modules" / "better-sqlite3").exists():
        log("Installing FreeLLMAPI server dependencies...", "INFO")
        r = subprocess.run(
            [npm_bin, "ci", "--workspace=shared", "--workspace=server", "--include-workspace-root=false",
             "--no-audit", "--no-fund"],
            cwd=str(src_root), env=env, capture_output=True, text=True, timeout=timeout,
        )
        if r.returncode != 0:
            raise RuntimeError("FreeLLMAPI npm ci failed: " + (r.stderr or r.stdout)[-400:])
    if not entry.exists():
        log("Building FreeLLMAPI server...", "INFO")
        r2 = subprocess.run(
            [npm_bin, "run", "build", "-w", "server"],
            cwd=str(src_root), env=env, capture_output=True, text=True, timeout=timeout,
        )
        if r2.returncode != 0 or not entry.exists():
            raise RuntimeError("FreeLLMAPI build failed: " + (r2.stderr or r2.stdout)[-400:])
    return node_bin, entry


def _http_json(url: str, *, method: str = "GET", body: dict | None = None,
               headers: Mapping[str, str] | None = None, timeout: float = 10.0) -> tuple[int, Any]:
    hdrs = {"Accept": "application/json", **(dict(headers) if headers else {})}
    data = None
    if body is not None:
        data = json.dumps(body).encode("utf-8")
        hdrs["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, headers=hdrs, method=method)
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        raw = resp.read().decode("utf-8", "replace")
        return resp.status, json.loads(raw) if raw else {}



_IGNORED_ROUTED_VIA = {"", "cache", "idempotency"}


class RoutedViaProxy:
    """Loopback-only streaming reverse proxy capturing FreeLLMAPI's X-Routed-Via header (A7)."""

    def __init__(
        self,
        upstream_host: str,
        upstream_port: int,
        *,
        on_routed_via: Callable[[str], None] = lambda v: None,
    ):
        self.upstream_host = _require_loopback(upstream_host)
        self.upstream_port = int(upstream_port)
        self.on_routed_via = on_routed_via
        self._lock = threading.RLock()
        self.last_routed_via: str = ""
        self.last_routed_at: float = 0.0
        self._server: Optional[http.server.ThreadingHTTPServer] = None
        self._thread: Optional[threading.Thread] = None
        self.port: int = 0

    def _record(self, value: str) -> None:
        clean = (value or "").strip()
        if clean.lower() in _IGNORED_ROUTED_VIA:
            return
        changed = False
        with self._lock:
            self.last_routed_at = time.time()
            if clean != self.last_routed_via:
                self.last_routed_via = clean
                changed = True
        if changed:
            try:
                self.on_routed_via(clean)
            except Exception:  # noqa: BLE001
                pass

    def snapshot(self) -> tuple[str, float]:
        with self._lock:
            return self.last_routed_via, self.last_routed_at

    def start(self) -> int:
        proxy = self

        class _Handler(http.server.BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def log_message(self, fmt, *args):  # noqa: A002
                return

            def _forward(self) -> None:
                length = int(self.headers.get("Content-Length") or "0")
                body = self.rfile.read(length) if length > 0 else None
                fwd_headers = {}
                for k, v in self.headers.items():
                    if k.lower() in ("host", "connection", "transfer-encoding", "keep-alive", "content-length"):
                        continue
                    fwd_headers[k] = v
                fwd_headers["Host"] = f"{proxy.upstream_host}:{proxy.upstream_port}"
                fwd_headers["Connection"] = "close"
                if body is not None:
                    fwd_headers["Content-Length"] = str(len(body))
                conn = http.client.HTTPConnection(proxy.upstream_host, proxy.upstream_port, timeout=180)
                try:
                    conn.request(self.command, self.path, body=body, headers=fwd_headers)
                    resp = conn.getresponse()
                    routed = resp.getheader("X-Routed-Via") or ""
                    if routed:
                        proxy._record(routed)
                    self.send_response(resp.status, resp.reason)
                    is_sse = "text/event-stream" in (resp.getheader("Content-Type") or "").lower()
                    sent_len = False
                    for hk, hv in resp.getheaders():
                        kl = hk.lower()
                        if kl in ("transfer-encoding", "connection", "keep-alive"):
                            continue
                        if is_sse and kl == "content-length":
                            continue
                        if kl == "content-length":
                            sent_len = True
                        self.send_header(hk, hv)
                    if not sent_len:
                        self.send_header("Connection", "close")
                        self.close_connection = True
                    self.end_headers()
                    while True:
                        chunk = resp.read(4096) if not is_sse else resp.readline()
                        if not chunk:
                            break
                        self.wfile.write(chunk)
                        self.wfile.flush()
                except Exception as exc:  # noqa: BLE001
                    msg = f'{{"error":{{"message":"proxy error: {type(exc).__name__}"}}}}'.encode("utf-8")
                    try:
                        self.send_response(502)
                        self.send_header("Content-Type", "application/json")
                        self.send_header("Content-Length", str(len(msg)))
                        self.send_header("Connection", "close")
                        self.end_headers()
                        self.wfile.write(msg)
                    except Exception:  # noqa: BLE001
                        pass
                finally:
                    try:
                        conn.close()
                    except Exception:  # noqa: BLE001
                        pass

            do_GET = _forward
            do_POST = _forward
            do_PUT = _forward
            do_DELETE = _forward
            do_PATCH = _forward
            do_OPTIONS = _forward

        srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), _Handler)
        srv.daemon_threads = True
        self._server = srv
        self.port = int(srv.server_address[1])
        t = threading.Thread(target=srv.serve_forever, daemon=True, name="msa-freellm-routed-proxy")
        t.start()
        self._thread = t
        return self.port

    def stop(self) -> None:
        srv = self._server
        self._server = None
        if srv is not None:
            try:
                srv.shutdown()
            except Exception:  # noqa: BLE001
                pass
            try:
                srv.server_close()
            except Exception:  # noqa: BLE001
                pass
        self.port = 0


class FreeLLMService:
    """Manages a single local FreeLLMAPI daemon bound strictly to 127.0.0.1."""

    def __init__(
        self,
        state_dir: str | Path | None = None,
        *,
        host: str = "127.0.0.1",
        port: int = 0,
        install_dir: str | Path = DEFAULT_INSTALL_DIR,
        source_dir: str | Path | None = None,
        log: Callable[[str, str], None] = lambda m, lvl="INFO": None,
        add_secret: Callable[[str], None] = lambda s: None,
    ):
        self.host = _require_loopback(host)
        self.port = int(port) if port else _free_port()
        self.install_dir = Path(install_dir)
        self.source_dir = Path(source_dir) if source_dir else None
        self.state_dir = Path(state_dir) if state_dir else (self.install_dir / "state")
        self.db_path = self.state_dir / "freeapi.db"
        self.log = log
        self.add_secret = add_secret
        self._admin_email = "local@motionsalt.invalid"
        self._admin_password = secrets.token_urlsafe(24)
        self._enc_key = self._load_or_create_enc_key()
        self.add_secret(self._admin_password)
        self.add_secret(self._enc_key)

        self._lock = threading.RLock()
        self._proc: Optional[subprocess.Popen] = None
        self._node_bin: str = ""
        self._entry_js: Optional[Path] = None
        self._session_token: str = ""
        self._unified_key: str = ""
        self._applied_keys: dict[str, str] = {}
        self._allow_custom: bool = False
        self._tail: list[str] = []
        self._routed_proxy: Optional[RoutedViaProxy] = None
        self._on_routed_via: Optional[Callable[[str], None]] = None

    def _load_or_create_enc_key(self) -> str:
        self.state_dir.mkdir(parents=True, exist_ok=True)
        os.chmod(self.state_dir, 0o700)
        key_file = self.state_dir / ".enc_key"
        if key_file.exists():
            raw = key_file.read_text().strip()
            if len(raw) == 64:
                return raw
        raw = secrets.token_hex(32)
        fd = os.open(key_file, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        try:
            os.write(fd, raw.encode("ascii"))
        finally:
            os.close(fd)
        return raw

    @property
    def base_url(self) -> str:
        return f"http://{self.host}:{self.port}"

    @property
    def openai_base_url(self) -> str:
        with self._lock:
            p = self._routed_proxy
            if p is not None and p.port > 0:
                return f"http://{self.host}:{p.port}/v1"
        return f"http://{self.host}:{self.port}/v1"

    def set_routed_via_callback(self, cb: Optional[Callable[[str], None]]) -> None:
        with self._lock:
            self._on_routed_via = cb

    @property
    def last_routed_via(self) -> str:
        with self._lock:
            return self._routed_proxy.last_routed_via if self._routed_proxy else ""

    @property
    def unified_key(self) -> str:
        with self._lock:
            return self._unified_key

    @property
    def running(self) -> bool:
        with self._lock:
            return self._proc is not None and self._proc.poll() is None

    def ensure_built(self) -> tuple[str, Path]:
        with self._lock:
            if self._node_bin and self._entry_js and self._entry_js.exists():
                return self._node_bin, self._entry_js
        node_bin, entry_js = ensure_freellm_built(
            self.install_dir, source_dir=self.source_dir, log=self.log,
        )
        with self._lock:
            self._node_bin, self._entry_js = node_bin, entry_js
        return node_bin, entry_js

    def _enforce_api_keys_only(self) -> None:
        """Disable FreeLLMAPI auto keyless defaults and strip non-API-key rows from SQLite."""
        if not self.db_path.exists():
            return
        conn = sqlite3.connect(str(self.db_path))
        try:
            conn.execute("INSERT OR REPLACE INTO settings (key, value) VALUES ('keyless_defaults', 'skip')")
            allowed = set(providers.ALLOWED_IDS)
            if self._allow_custom:
                allowed.add("custom")
            rows = conn.execute("SELECT id, platform FROM api_keys").fetchall()
            bad_ids = [r[0] for r in rows if r[1] not in allowed]
            if bad_ids:
                placeholders = ",".join("?" for _ in bad_ids)
                conn.execute(f"DELETE FROM api_keys WHERE id IN ({placeholders})", bad_ids)
            conn.commit()
        finally:
            conn.close()

    def _login_and_fetch_unified_key(self) -> tuple[str, str]:
        _, login_res = _http_json(
            f"{self.base_url}/api/auth/login",
            method="POST",
            body={"email": self._admin_email, "password": self._admin_password},
            timeout=10.0,
        )
        tok = str(login_res.get("token") or "")
        if not tok:
            raise RuntimeError("FreeLLMAPI login did not return a session token.")
        self.add_secret(tok)
        _, key_res = _http_json(
            f"{self.base_url}/api/settings/api-key",
            headers={"Authorization": f"Bearer {tok}"},
            timeout=10.0,
        )
        ukey = str(key_res.get("apiKey") or "")
        if not ukey:
            raise RuntimeError("FreeLLMAPI did not return a unified API key.")
        self.add_secret(ukey)
        return tok, ukey

    def start(
        self,
        provider_keys: Mapping[str, str] | None = None,
        *,
        custom_providers: list[dict[str, Any]] | None = None,
        fallback: list[dict[str, Any]] | None = None,
        routing: dict[str, Any] | None = None,
        startup_timeout: float = 30.0,
    ) -> str:
        """Start FreeLLMAPI on 127.0.0.1 and return its unified API key."""
        _require_loopback(self.host)
        clean_keys = filter_allowed_keys(provider_keys)
        for v in clean_keys.values():
            self.add_secret(v)
        node_bin, entry_js = self.ensure_built()

        with self._lock:
            self.stop()
            self._allow_custom = bool(custom_providers)
            self.state_dir.mkdir(parents=True, exist_ok=True)
            os.chmod(self.state_dir, 0o700)

            decl: dict[str, Any] = {
                "admin": {"email": self._admin_email, "password": self._admin_password},
                "keys": [{"platform": pid, "key": val, "label": "team", "enabled": True}
                         for pid, val in sorted(clean_keys.items())],
            }
            if custom_providers:
                decl["customProviders"] = custom_providers
            if fallback:
                decl["fallback"] = fallback
            if routing:
                decl["routing"] = routing

            env = {
                "PATH": f"{Path(node_bin).parent}:{os.environ.get('PATH', '')}",
                "HOME": os.environ.get("HOME", str(self.install_dir)),
                "NODE_ENV": "production",
                "HOST": self.host,
                "PORT": str(self.port),
                "ENCRYPTION_KEY": self._enc_key,
                "FREEAPI_DB_PATH": str(self.db_path),
                "FREEAPI_CONFIG_JSON": json.dumps(decl),
            }
            self._tail.clear()
            proc = subprocess.Popen(
                [node_bin, str(entry_js)],
                cwd=str(entry_js.parent.parent),
                env=env,
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
                text=True,
                bufsize=1,
            )
            self._proc = proc

            def _drain():
                assert proc.stdout is not None
                for line in proc.stdout:
                    self._tail.append(line.rstrip("\r\n")[:240])
                    if len(self._tail) > 40:
                        del self._tail[:len(self._tail) - 40]

            threading.Thread(target=_drain, daemon=True, name="msa-freellm-io").start()

        deadline = time.monotonic() + startup_timeout
        while time.monotonic() < deadline:
            if proc.poll() is not None:
                raise RuntimeError("FreeLLMAPI exited early: " + " | ".join(self._tail[-6:]))
            try:
                status, _ = _http_json(f"{self.base_url}/api/ping", timeout=1.0)
                if status == 200:
                    break
            except Exception:
                time.sleep(0.2)
        else:
            self.stop()
            raise RuntimeError("FreeLLMAPI did not respond on 127.0.0.1 within timeout.")

        self._enforce_api_keys_only()
        tok, ukey = self._login_and_fetch_unified_key()
        with self._lock:
            self._session_token = tok
            self._unified_key = ukey
            self._applied_keys = dict(clean_keys)
        proxy = RoutedViaProxy(
            self.host,
            self.port,
            on_routed_via=lambda val: (self._on_routed_via(val) if self._on_routed_via else None),
        )
        proxy.start()
        with self._lock:
            self._routed_proxy = proxy
        self.log(f"FreeLLMAPI {FREELLM_TAG} ready on 127.0.0.1:{self.port} (proxy :{proxy.port}, {len(clean_keys)} provider keys)", "INFO")
        return ukey

    def sync_keys(self, provider_keys: Mapping[str, str] | None) -> int:
        """Update running FreeLLMAPI with latest API-key providers (starts daemon if needed)."""
        clean = filter_allowed_keys(provider_keys)
        for v in clean.values():
            self.add_secret(v)
        with self._lock:
            if not self.running:
                if not clean:
                    self._applied_keys = {}
                    return 0
                self.start(clean)
                return len(clean)
            if clean == self._applied_keys:
                return len(clean)
            tok = self._session_token

        headers = {"Authorization": f"Bearer {tok}"}
        try:
            _, listed = _http_json(f"{self.base_url}/api/keys", headers=headers, timeout=10.0)
        except Exception:
            tok, _ = self._login_and_fetch_unified_key()
            with self._lock:
                self._session_token = tok
            headers = {"Authorization": f"Bearer {tok}"}
            _, listed = _http_json(f"{self.base_url}/api/keys", headers=headers, timeout=10.0)

        rows = listed.get("keys") if isinstance(listed, dict) else listed
        rows = rows if isinstance(rows, list) else []
        with self._lock:
            prev = dict(self._applied_keys)
            allow_custom = self._allow_custom

        for r in rows:
            if not isinstance(r, dict):
                continue
            plat = str(r.get("platform") or "")
            rid = r.get("id")
            if rid is None:
                continue
            if plat == "custom" and allow_custom:
                continue
            if plat not in providers.ALLOWED_IDS or plat not in clean or clean.get(plat) != prev.get(plat):
                _http_json(f"{self.base_url}/api/keys/{rid}", method="DELETE", headers=headers, timeout=10.0)

        for pid, val in sorted(clean.items()):
            if prev.get(pid) != val or not any(
                isinstance(r, dict) and r.get("platform") == pid for r in rows
            ):
                _http_json(
                    f"{self.base_url}/api/keys",
                    method="POST",
                    body={"platform": pid, "key": val, "label": "team"},
                    headers=headers,
                    timeout=10.0,
                )

        self._enforce_api_keys_only()
        with self._lock:
            self._applied_keys = dict(clean)
        return len(clean)

    def stop(self) -> None:
        with self._lock:
            proxy = self._routed_proxy
            self._routed_proxy = None
            proc = self._proc
            self._proc = None
        if proxy is not None:
            proxy.stop()
        if proc is not None and proc.poll() is None:
            proc.terminate()
            try:
                proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait(timeout=2)

    def status(self) -> dict[str, Any]:
        with self._lock:
            return {
                "version": FREELLM_TAG,
                "running": self._proc is not None and self._proc.poll() is None,
                "host": self.host,
                "port": self.port,
                "base_url": self.openai_base_url,
                "providers": sorted(self._applied_keys.keys()),
                "has_unified_key": bool(self._unified_key),
                "last_routed_via": self._routed_proxy.last_routed_via if self._routed_proxy else "",
                "last_routed_at": self._routed_proxy.last_routed_at if self._routed_proxy else 0.0,
            }
