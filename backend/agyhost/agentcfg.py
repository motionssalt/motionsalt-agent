"""Agent configuration for auto-run (B1), OpenCode (B4) and a clean agent environment (B5).

Nothing here talks to the network. Settings files are merged, never overwritten, so a restored
login/settings archive keeps every key it already had.
"""
from __future__ import annotations

import json
import os
import re
import shutil
import time
from pathlib import Path
from typing import Mapping

AGY_SETTINGS_REL = Path(".gemini") / "antigravity-cli" / "settings.json"
AGY_AUTO_KEY, AGY_AUTO_VALUE = "toolPermission", "always-proceed"
AGY_SKIP_FLAG = "--dangerously-skip-permissions"


def _read_json(path: Path) -> dict:
    try:
        data = json.loads(path.read_text())
        return data if isinstance(data, dict) else {}
    except (OSError, ValueError):
        return {}


def _atomic_write(path: Path, data: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(path.name + ".tmp")
    tmp.write_text(json.dumps(data, indent=2, sort_keys=True))
    os.replace(tmp, path)


def merge_agy_settings(home: str | Path, run_without_asking: bool = True) -> dict:
    """Set (or clear) agy's persistent auto-approve setting, keeping every other key.

    Call after every credential/settings restore: a restored settings.json would otherwise bring back
    the old value. Returns the merged settings."""
    path = Path(home) / AGY_SETTINGS_REL
    cur = _read_json(path)
    if run_without_asking:
        cur[AGY_AUTO_KEY] = AGY_AUTO_VALUE
    elif cur.get(AGY_AUTO_KEY) == AGY_AUTO_VALUE:
        cur.pop(AGY_AUTO_KEY)
    _atomic_write(path, cur)
    return cur


def agy_argv(agy_bin: str, run_without_asking: bool = True, help_text: str = "") -> list[str]:
    """Interactive agy command. Flags are added only if this agy build lists them in --help
    (an unknown flag would stop agy from starting); the settings file is the primary mechanism and
    --mode accept-edits ensures file edits are auto-accepted as well as commands."""
    argv = [agy_bin]
    ht = help_text or ""
    if run_without_asking:
        if AGY_SKIP_FLAG in ht:
            argv.append(AGY_SKIP_FLAG)
        if "--mode" in ht and "accept-edits" in ht:
            argv.extend(["--mode", "accept-edits"])
    return argv


# ---- B5: what the agent must never see -----------------------------------------------------------
_SECRET_NAME = re.compile(r"(^|_)(GITHUB|GH)(_|$)|PAT$|TOKEN|SECRET|API_?KEY|PASSWORD|FREELLM|FREEAPI", re.I)
_PROVIDER_VARS = {"GOOGLE_API_KEY", "GEMINI_API_KEY", "GROQ_API_KEY", "OPENROUTER_API_KEY", "OPENAI_API_KEY",
                  "ANTHROPIC_API_KEY", "MOTIONSALT_PAT", "GIT_ASKPASS"}
# variables agy itself needs to find its own (file) credentials
_KEEP = {"GEMINI_FORCE_FILE_STORAGE", "AGY_CLI_FORCE_FILE_TOKEN_STORAGE"}


def scrub_env(env: Mapping[str, str], extra_allow: tuple[str, ...] = ()) -> dict[str, str]:
    """Drop GitHub tokens, provider keys and anything secret-looking from an agent environment."""
    out = {}
    for k, v in env.items():
        if k in _KEEP or k in extra_allow:
            out[k] = v
        elif k in _PROVIDER_VARS or _SECRET_NAME.search(k):
            continue
        else:
            out[k] = v
    return out


def find_secrets_in_tree(root: str | Path, secrets: list[str], max_bytes: int = 2_000_000) -> list[str]:
    """Paths under root whose content contains any secret (used by tests and the pre-start check)."""
    hits = []
    secrets = [s for s in secrets if s]
    for p in Path(root).rglob("*"):
        if p.is_file() and p.stat().st_size <= max_bytes:
            try:
                blob = p.read_bytes()
            except OSError:
                continue
            if any(s.encode() in blob for s in secrets):
                hits.append(str(p))
    return hits


def backup_workspace(workdir: str | Path, backup_root: str | Path, keep: int = 5) -> Path | None:
    """Copy the workspace aside before a restore or overwrite. Returns the backup dir (None if empty)."""
    wd = Path(workdir)
    if not wd.exists() or not any(wd.iterdir()):
        return None
    root = Path(backup_root)
    root.mkdir(parents=True, exist_ok=True)
    dest = root / time.strftime("ws-%Y%m%dT%H%M%S", time.gmtime())
    n = 0
    while dest.exists():
        n += 1
        dest = root / (dest.name.split("+")[0] + f"+{n}")
    shutil.copytree(wd, dest, symlinks=True, ignore=shutil.ignore_patterns("node_modules", ".git"))
    olds = sorted(p for p in root.iterdir() if p.is_dir() and p.name.startswith("ws-"))
    for old in olds[:-keep]:
        shutil.rmtree(old, ignore_errors=True)
    return dest


# ---- B4: OpenCode ----------------------------------------------------------------------------------
def opencode_config(base_url: str, model: str = "auto", run_without_asking: bool = True,
                    theme: str = "dark") -> dict:
    """opencode.json pointing OpenCode at the local FreeLLMAPI endpoint, no permission prompts.
    The unified key is NOT written here: it reaches OpenCode through the FREELLM_UNIFIED_KEY variable
    of that one process ({env:...} substitution), never a file in the workspace."""
    return {
        "$schema": "https://opencode.ai/config.json",
        "permission": "allow" if run_without_asking else "ask",
        "autoupdate": False,
        "share": "disabled",
        "theme": "opencode",
        "provider": {
            "freellm": {
                "npm": "@ai-sdk/openai-compatible",
                "name": "FreeLLMAPI (local)",
                "options": {"baseURL": base_url, "apiKey": "{env:FREELLM_UNIFIED_KEY}"},
                "models": {model: {"name": model, "tool_call": True}},
            }
        },
        "model": f"freellm/{model}",
    }


def write_opencode_config(config_dir: str | Path, base_url: str, model: str = "auto",
                          run_without_asking: bool = True, theme: str = "dark") -> Path:
    d = Path(config_dir)
    d.mkdir(parents=True, exist_ok=True)
    p = d / "opencode.json"
    _atomic_write(p, opencode_config(base_url, model, run_without_asking=run_without_asking, theme=theme))
    return p


def probe_agy_help(agy_bin: str, env: Mapping[str, str] | None = None) -> str:
    """Output of `agy --help` ('' if it cannot be run); used to confirm flags against the installed version."""
    import subprocess
    try:
        r = subprocess.run([agy_bin, "--help"], capture_output=True, text=True, timeout=20,
                           env=dict(env) if env else None)
        return (r.stdout or "") + (r.stderr or "")
    except Exception:  # noqa: BLE001
        return ""


def normalize_theme(theme: str | None) -> str:
    """Normalize app theme mode to 'light' or 'dark'."""
    val = (theme or "dark").strip().lower()
    return "light" if val == "light" else "dark"


def colorfgbg_for_theme(theme: str | None) -> str:
    """Standard terminal COLORFGBG hint so TUIs pick readable colors on launch."""
    return "0;15" if normalize_theme(theme) == "light" else "15;0"


def read_agy_model(home: str | Path) -> str:
    """Return the model stored in agy's settings.json, or '' if unset."""
    cur = _read_json(Path(home) / AGY_SETTINGS_REL)
    for k in ("model", "selectedModel", "defaultModel"):
        v = cur.get(k)
        if isinstance(v, str) and v.strip():
            return v.strip()
    return ""


def apply_opencode_theme(home: str | Path, theme: str | None) -> dict:
    """Apply light/dark theme to OpenCode v2.5.1 config & live state files (A8).

    Verified against OpenCode v2.5.1 binary:
      - ~/.config/opencode/tui.json: theme ('opencode' supports light & dark) + theme_mode
      - ~/.local/state/opencode/kv.json: theme_mode ('light' | 'dark')
      - ~/.config/opencode/opencode.json: theme ('opencode') merged if present
    """
    mode = normalize_theme(theme)
    h = Path(home)
    cfg_dir = h / ".config" / "opencode"
    state_dir = h / ".local" / "state" / "opencode"
    tui_path = cfg_dir / "tui.json"
    tui = _read_json(tui_path)
    tui["theme"] = tui.get("theme") if tui.get("theme") in ("opencode", "github") else "opencode"
    tui["theme_mode"] = mode
    _atomic_write(tui_path, tui)

    kv_path = state_dir / "kv.json"
    kv = _read_json(kv_path)
    kv["theme_mode"] = mode
    _atomic_write(kv_path, kv)

    oc_path = cfg_dir / "opencode.json"
    if oc_path.exists():
        oc = _read_json(oc_path)
        oc["theme"] = tui["theme"]
        _atomic_write(oc_path, oc)

    return {"theme": tui["theme"], "theme_mode": mode, "tui_path": str(tui_path), "kv_path": str(kv_path)}
