#!/usr/bin/env bash
# Termux setup + local host launcher for MOTIONSALT Agent using wallentx/antigravity-cli-termux.
set -Eeuo pipefail

REPO="${MSA_REPO:-motionssalt/motionsalt-agent}"
REF="${MSA_REF:-main}"
AGY_TERMUX_INSTALLER="https://raw.githubusercontent.com/wallentx/antigravity-cli-termux/dev/install.sh"
DATA_DIR="${XDG_DATA_HOME:-$HOME/.local/share}/motionsalt-agent"
STATE_DIR="${MSA_STATE_DIR:-$HOME/.config/motionsalt-agent}"
VENV_DIR="$DATA_DIR/venv"
APP_DIR="$DATA_DIR/app"

DO_OPEN=1
DO_UPDATE=0
PRINT_JSON=0

for arg in "$@"; do
  case "$arg" in
    --no-open) DO_OPEN=0 ;;
    --update) DO_UPDATE=1 ;;
    --json) PRINT_JSON=1 ;;
  esac
done

if [[ -z "${TERMUX_VERSION:-}" || -z "${PREFIX:-}" ]]; then
  echo "[err] Run this script inside Termux on Android." >&2
  exit 1
fi

export PATH="$PREFIX/bin:$HOME/.local/bin:$PATH"

install_missing_pkgs() {
  local pkgs=()
  command -v curl >/dev/null 2>&1 || pkgs+=(curl)
  command -v tar >/dev/null 2>&1 || pkgs+=(tar)
  command -v python3 >/dev/null 2>&1 || pkgs+=(python)
  command -v tmux >/dev/null 2>&1 || pkgs+=(tmux)
  [[ -s "$PREFIX/etc/tls/cert.pem" ]] || pkgs+=(ca-certificates)
  [[ -r "$PREFIX/etc/resolv.conf" ]] || pkgs+=(resolv-conf)

  if [[ ${#pkgs[@]} -gt 0 || "$DO_UPDATE" -eq 1 ]]; then
    pkg update -y
  fi
  if [[ ${#pkgs[@]} -gt 0 ]]; then
    pkg install -y "${pkgs[@]}"
  fi

  if [[ ! -x "$PREFIX/glibc/lib/ld-linux-aarch64.so.1" ]]; then
    pkg install -y glibc-repo
    pkg install -y glibc
  fi

  if ! grep -q "atomics" /proc/cpuinfo 2>/dev/null; then
    if ! command -v qemu-aarch64 >/dev/null 2>&1; then
      pkg install -y qemu-user-aarch64
    fi
  fi
}

install_missing_pkgs

if [[ ! -x "$PREFIX/bin/agy" || "$DO_UPDATE" -eq 1 ]]; then
  curl -fsSL "$AGY_TERMUX_INSTALLER" | AGY_INSTALL_SKIP_LAUNCH=1 bash
fi

enable_external_apps() {
  local props_dir="$HOME/.termux"
  local props_file="$props_dir/termux.properties"
  mkdir -p "$props_dir"
  if [[ ! -f "$props_file" ]] || ! grep -qE '^\s*allow-external-apps\s*=\s*true' "$props_file"; then
    if [[ -f "$props_file" ]] && grep -qE '^\s*#?\s*allow-external-apps\s*=' "$props_file"; then
      sed -i -E 's/^\s*#?\s*allow-external-apps\s*=.*/allow-external-apps = true/' "$props_file"
    else
      printf '\nallow-external-apps = true\n' >> "$props_file"
    fi
    if command -v termux-reload-settings >/dev/null 2>&1; then
      termux-reload-settings || true
    fi
  fi
}

enable_external_apps

sync_backend() {
  mkdir -p "$DATA_DIR" "$STATE_DIR"
  local ref_marker="$DATA_DIR/.ref"
  if [[ ! -d "$APP_DIR/backend/agyhost" || "$DO_UPDATE" -eq 1 || "$(cat "$ref_marker" 2>/dev/null || true)" != "$REF" ]]; then
    local tgz="$DATA_DIR/src.tar.gz"
    local stage="$DATA_DIR/.stage"
    rm -rf "$stage"
    mkdir -p "$stage"
    curl -fsSL "https://codeload.github.com/$REPO/tar.gz/$REF" -o "$tgz"
    tar -xzf "$tgz" -C "$stage" --strip-components=1
    rm -f "$tgz"
    rm -rf "$APP_DIR"
    mv "$stage" "$APP_DIR"
    printf '%s\n' "$REF" > "$ref_marker"
  fi

  if [[ ! -x "$VENV_DIR/bin/python" ]]; then
    python3 -m venv --system-site-packages "$VENV_DIR"
  fi

  if ! "$VENV_DIR/bin/python" -c "import starlette, uvicorn, wsproto, h11, requests, multipart" >/dev/null 2>&1 || [[ "$DO_UPDATE" -eq 1 ]]; then
    "$VENV_DIR/bin/python" -m pip install -q --upgrade pip
    # Pure-Python ASGI + WebSocket wheels (zero Rust/pydantic-core compile required on Termux)
    "$VENV_DIR/bin/python" -m pip install -q "starlette>=0.40" "uvicorn>=0.29" "h11>=0.14" "wsproto>=1.2" "requests>=2.31" "python-multipart>=0.0.9"
  fi
}

sync_backend

export PYTHONPATH="$APP_DIR/backend${PYTHONPATH:+:$PYTHONPATH}"
HOST_OUT="$("$VENV_DIR/bin/python" -m agyhost.local_host --daemon --state-dir "$STATE_DIR" --json)"
CODE="$(printf '%s' "$HOST_OUT" | "$VENV_DIR/bin/python" -c 'import json,sys; print(json.load(sys.stdin)["code"])')"

if [[ "$PRINT_JSON" -eq 1 ]]; then
  printf '%s\n' "$HOST_OUT"
else
  printf '%s\n' "$CODE"
fi

if [[ "$DO_OPEN" -eq 1 && -n "$CODE" ]]; then
  am start --user 0 -a android.intent.action.VIEW -d "motionsalt-agent://connect?code=${CODE}" com.motionsalt.agent >/dev/null 2>&1 || true
fi
