"""OpenCode (pinned v2.5.1, anomalyco/opencode) installer & Colab launch configuration (B4)."""
from __future__ import annotations

import io
import os
import platform
import shutil
import subprocess
import tarfile
import tempfile
import urllib.request
from pathlib import Path
from typing import Any, Mapping, Optional

from . import agentcfg

OPENCODE_VERSION = "v2.5.1"
DEFAULT_INSTALL_DIR = "/tmp/msa-opencode"
VALID_AGENTS = ("agy", "opencode")


def normalize_agent(agent: str | None) -> str:
    val = (agent or "agy").strip().lower()
    if val not in VALID_AGENTS:
        raise ValueError(f"Unsupported agent: {agent!r} (choose 'agy' or 'opencode')")
    return val


def release_url_for_arch(machine: str | None = None) -> str:
    m = (machine or platform.machine()).lower()
    if m in ("aarch64", "arm64"):
        arch = "arm64"
    elif m in ("x86_64", "amd64"):
        arch = "x64"
    else:
        raise RuntimeError(f"Unsupported architecture for OpenCode: {m}")
    return f"https://github.com/anomalyco/opencode/releases/download/{OPENCODE_VERSION}/opencode-linux-{arch}.tar.gz"


def find_opencode(explicit: Optional[str] = None, install_dir: str | Path = DEFAULT_INSTALL_DIR) -> Optional[str]:
    candidates = [
        explicit,
        os.environ.get("MSA_OPENCODE_BIN"),
        str(Path(install_dir) / "opencode"),
        str(Path.home() / ".local" / "bin" / "opencode"),
        shutil.which("opencode"),
    ]
    for c in candidates:
        if c and Path(c).is_file() and os.access(c, os.X_OK):
            return str(c)
    return None


def ensure_opencode_installed(
    explicit: Optional[str] = None,
    *,
    install_dir: str | Path = DEFAULT_INSTALL_DIR,
    timeout: int = 180,
) -> str:
    existing = find_opencode(explicit, install_dir=install_dir)
    if existing:
        return existing
    target_dir = Path(install_dir)
    target_dir.mkdir(parents=True, exist_ok=True)
    dest = target_dir / "opencode"
    url = release_url_for_arch()
    req = urllib.request.Request(url, headers={"User-Agent": "MOTIONSALT-Agent/1.0"})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        blob = resp.read(350_000_000)
    tmp_fd, tmp_path = tempfile.mkstemp(prefix="opencode-", dir=str(target_dir))
    os.close(tmp_fd)
    tmp_bin = Path(tmp_path)
    found = False
    try:
        with tarfile.open(fileobj=io.BytesIO(blob), mode="r:gz") as tf:
            for m in tf:
                if m.isfile() and os.path.basename(m.name) == "opencode":
                    with tf.extractfile(m) as src, open(tmp_bin, "wb") as dst:
                        shutil.copyfileobj(src, dst)
                    os.chmod(tmp_bin, 0o755)
                    found = True
                    break
        if not found:
            raise RuntimeError("OpenCode release archive did not contain an 'opencode' binary.")
        os.replace(tmp_bin, dest)
    except BaseException:
        tmp_bin.unlink(missing_ok=True)
        raise
    r = subprocess.run([str(dest), "--version"], capture_output=True, text=True, timeout=20)
    if r.returncode != 0:
        raise RuntimeError("Downloaded OpenCode binary failed --version: " + (r.stderr or r.stdout)[-200:])
    return str(dest)


def has_saved_sessions(home_dir: str | Path) -> bool:
    """True when prior OpenCode session database or session files exist under home_dir."""
    data_dir = Path(home_dir) / ".local" / "share" / "opencode"
    db = data_dir / "opencode.db"
    if db.is_file() and db.stat().st_size > 0:
        return True
    sess_dir = data_dir / "storage" / "session"
    if sess_dir.is_dir():
        return any(sess_dir.rglob("*.json"))
    return False


def opencode_argv(opencode_bin: str, *, run_without_asking: bool = True, resume: bool = False) -> list[str]:
    argv = [opencode_bin, "--standalone"]
    if run_without_asking:
        argv.append("--auto")
    if resume:
        argv.append("--continue")
    return argv


def reload_config_best_effort(opencode_bin: Optional[str] = None, env: Mapping[str, str] | None = None) -> bool:
    """Best-effort live `opencode reload` so theme/config edits apply without restarting."""
    b = find_opencode(opencode_bin)
    if not b:
        return False
    try:
        r = subprocess.run([b, "reload"], capture_output=True, text=True, timeout=5, env=dict(env) if env else None)
        return r.returncode == 0
    except Exception:  # noqa: BLE001
        return False


def prepare_launch(
    manager: Any,
    *,
    run_without_asking: bool = True,
    theme: str | None = None,
    opencode_bin: Optional[str] = None,
    install_dir: str | Path = DEFAULT_INSTALL_DIR,
) -> tuple[list[str], dict[str, str]]:
    """Ensure OpenCode + local FreeLLMAPI are ready, write opencode.json outside workdir, return (argv, scrubbed_env)."""
    home = Path(getattr(manager, "home_dir", Path.home()))
    bin_path = ensure_opencode_installed(opencode_bin or getattr(manager, "opencode_bin", None), install_dir=install_dir)

    flm = getattr(manager, "freellm", None)
    if flm is not None:
        keys = getattr(manager, "provider_keys", None) or {}
        if not flm.running:
            flm.start(keys)
        else:
            flm.sync_keys(keys)
        base_url = flm.openai_base_url
        unified_key = flm.unified_key
    else:
        base_url = os.environ.get("MSA_OPENCODE_BASE_URL", "http://127.0.0.1:3001/v1")
        unified_key = os.environ.get("FREELLM_UNIFIED_KEY", "local-unconfigured")

    mode = agentcfg.normalize_theme(theme if theme is not None else getattr(manager, "theme", "dark"))
    cfg_dir = home / ".config" / "opencode"
    cfg_path = agentcfg.write_opencode_config(
        cfg_dir, base_url, model="auto", run_without_asking=run_without_asking, theme=mode,
    )
    agentcfg.apply_opencode_theme(home, mode)
    resume = has_saved_sessions(home)
    argv = opencode_argv(bin_path, run_without_asking=run_without_asking, resume=resume)

    base_env = manager.env() if hasattr(manager, "env") else {}
    raw_env = {
        **base_env,
        "HOME": str(home),
        "XDG_CONFIG_HOME": str(home / ".config"),
        "XDG_DATA_HOME": str(home / ".local" / "share"),
        "XDG_STATE_HOME": str(home / ".local" / "state"),
        "XDG_CACHE_HOME": str(home / ".cache"),
        "OPENCODE_CONFIG": str(cfg_path),
        "COLORFGBG": agentcfg.colorfgbg_for_theme(mode),
        "FREELLM_UNIFIED_KEY": unified_key,
    }
    clean_env = agentcfg.scrub_env(raw_env, extra_allow=("FREELLM_UNIFIED_KEY",))
    return argv, clean_env
