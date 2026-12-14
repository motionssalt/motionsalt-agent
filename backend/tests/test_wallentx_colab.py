"""Tests for running unofficial wallentx/antigravity-cli-termux inside Colab Linux."""
from __future__ import annotations

import io
import json
import shutil
import tarfile
from pathlib import Path

import sys

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from agyhost import runner


def _make_fake_tarball_bytes() -> bytes:
    buf = io.BytesIO()
    with tarfile.open(fileobj=buf, mode="w:gz") as tf:
        payload = b"#!/usr/bin/env bash\necho wallentx-va39 $@\n"
        ti = tarfile.TarInfo("agy.va39")
        ti.size = len(payload)
        ti.mode = 0o755
        tf.addfile(ti, io.BytesIO(payload))
    return buf.getvalue()


def test_ensure_agy_installed_wraps_wallentx_va39_with_qemu_on_x86_64(tmp_path, monkeypatch):
    monkeypatch.delenv("TERMUX_VERSION", raising=False)
    monkeypatch.delenv("PREFIX", raising=False)
    monkeypatch.setattr(runner.Path, "home", lambda: tmp_path)
    monkeypatch.setattr(runner.platform, "machine", lambda: "x86_64")

    real_which = shutil.which

    def fake_which(name):
        if name == "agy":
            return None
        if name == "qemu-aarch64-static":
            return "/usr/bin/qemu-aarch64-static"
        return real_which(name)

    monkeypatch.setattr(runner.shutil, "which", fake_which)
    fake_loader = tmp_path / "ld-linux-aarch64.so.1"
    fake_loader.write_text("loader")
    monkeypatch.setattr(runner, "_ARM64_LOADER", fake_loader)

    tgz_bytes = _make_fake_tarball_bytes()

    class FakeResp(io.BytesIO):
        def __enter__(self):
            return self
        def __exit__(self, *args):
            self.close()

    monkeypatch.setattr(runner.urllib.request, "urlopen", lambda req, timeout=120: FakeResp(tgz_bytes))

    out_path = runner.ensure_agy_installed()
    assert out_path == str(tmp_path / ".local/bin/agy")
    wrapper_text = Path(out_path).read_text(encoding="utf-8")
    assert "/usr/bin/qemu-aarch64-static -L /usr/aarch64-linux-gnu" in wrapper_text
    assert str(tmp_path / ".local/share/wallentx-agy/agy.va39") in wrapper_text
    assert "$HOME" not in wrapper_text  # must survive per-account HOME overrides in agy_env()


def test_ensure_agy_installed_runs_termux_installer_inside_termux(tmp_path, monkeypatch):
    monkeypatch.setenv("TERMUX_VERSION", "0.118.1")
    monkeypatch.setenv("PREFIX", str(tmp_path / "usr"))
    monkeypatch.setattr(runner.Path, "home", lambda: tmp_path)
    monkeypatch.setattr(runner.shutil, "which", lambda name: None)

    calls = []

    def fake_run(cmd, *, capture_output, text, timeout):
        calls.append(cmd)
        bin_dir = tmp_path / ".local/bin"
        bin_dir.mkdir(parents=True, exist_ok=True)
        agy = bin_dir / "agy"
        agy.write_text("#!/bin/sh\necho 1.5.30\n")
        agy.chmod(0o755)
        return runner.subprocess.CompletedProcess(cmd, 0, stdout="ok", stderr="")

    monkeypatch.setattr(runner.subprocess, "run", fake_run)
    assert runner.ensure_agy_installed() == str(tmp_path / ".local/bin/agy")
    assert "wallentx/antigravity-cli-termux/dev/install.sh" in calls[0][2]
    assert "AGY_INSTALL_SKIP_LAUNCH=1" in calls[0][2]


def test_colab_notebook_valid_and_preinstalls_qemu_and_cross_glibc():
    nb_path = Path(__file__).resolve().parents[2] / "notebooks/MotionSalt_Agent_App.ipynb"
    nb = json.loads(nb_path.read_text(encoding="utf-8"))
    src = "".join(nb["cells"][0]["source"])
    assert "wallentx/antigravity-cli-termux" in src
    assert "qemu-user-static" in src
    assert "libc6-arm64-cross" in src
    assert "tmux" in src
