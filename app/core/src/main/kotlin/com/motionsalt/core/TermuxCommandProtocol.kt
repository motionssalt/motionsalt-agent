package com.motionsalt.core

import java.net.URI

data class TermuxCommandOutcome(
    val code: String?,
    val errorMessage: String?,
)

object TermuxCommandProtocol {
    const val TERMUX_PACKAGE = "com.termux"
    const val TERMUX_RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService"
    const val TERMUX_RUN_COMMAND_ACTION = "com.termux.RUN_COMMAND"
    const val TERMUX_RUN_COMMAND_PERMISSION = "com.termux.permission.RUN_COMMAND"
    const val TERMUX_BASH_PATH = "/data/data/com.termux/files/usr/bin/bash"
    const val TERMUX_HOME_DIR = "/data/data/com.termux/files/home"

    const val EXTRA_COMMAND_PATH = "com.termux.RUN_COMMAND_PATH"
    const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
    const val EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
    const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
    const val EXTRA_SESSION_ACTION = "com.termux.RUN_COMMAND_SESSION_ACTION"
    const val EXTRA_PENDING_INTENT = "com.termux.RUN_COMMAND_PENDING_INTENT"

    const val START_SCRIPT_URL =
        "https://raw.githubusercontent.com/motionssalt/motionsalt-agent/main/scripts/termux_start.sh"

    const val TERMUX_BOOTSTRAP_CMD =
        "pkg update -y && pkg install -y curl && curl -fsSL $START_SCRIPT_URL | bash"

    const val WALLENTX_INSTALL_CMD =
        "pkg update -y && pkg install -y curl && curl -fsSL https://raw.githubusercontent.com/wallentx/antigravity-cli-termux/dev/install.sh | bash"

    fun buildRunHostScript(update: Boolean = false): String {
        if (!update) {
            return (
                "if [ -x \"\$HOME/.local/share/motionsalt-agent/venv/bin/python\" ] && " +
                    "[ -d \"\$HOME/.local/share/motionsalt-agent/app/backend/agyhost\" ]; then " +
                    "PYTHONPATH=\"\$HOME/.local/share/motionsalt-agent/app/backend\" " +
                    "\"\$HOME/.local/share/motionsalt-agent/venv/bin/python\" -m agyhost.local_host " +
                    "--daemon --state-dir \"\${MSA_STATE_DIR:-\$HOME/.config/motionsalt-agent}\"; " +
                    "else curl -fsSL $START_SCRIPT_URL | bash -s -- --no-open; fi"
                )
        }
        return "curl -fsSL $START_SCRIPT_URL | bash -s -- --update --no-open"
    }

    fun isLoopbackUrl(urlOrCode: String?): Boolean {
        val raw = urlOrCode?.trim().orEmpty()
        if (raw.isEmpty()) return false
        val targetUrl = if (raw.startsWith(Protocol.PREFIX) || raw.startsWith("motionsalt-agent://", ignoreCase = true)) {
            runCatching { Protocol.parse(raw).url }.getOrDefault("")
        } else {
            raw
        }
        val host = runCatching { URI(targetUrl).host.orEmpty() }.getOrDefault("").lowercase()
        return host == "127.0.0.1" || host == "localhost" || host == "::1"
    }

    fun parseRunResult(
        exitCode: Int,
        stdout: String?,
        stderr: String?,
        errCode: Int,
        errMsg: String?,
    ): TermuxCommandOutcome {
        val out = stdout.orEmpty()
        val err = stderr.orEmpty()
        val extracted = runCatching { Protocol.extractCode(out) }.getOrNull()
        if (extracted != null && exitCode == 0 && errCode <= 0) {
            return TermuxCommandOutcome(code = extracted, errorMessage = null)
        }
        if (extracted != null && exitCode == 0 && errMsg.isNullOrBlank()) {
            return TermuxCommandOutcome(code = extracted, errorMessage = null)
        }
        val msg = when {
            !errMsg.isNullOrBlank() -> "Termux could not run the host command: ${errMsg.trim()}"
            err.isNotBlank() -> {
                val tail = err.trim().lineSequence().lastOrNull().orEmpty().take(240)
                "Termux command failed (exit $exitCode): $tail"
            }
            out.isNotBlank() -> {
                val tail = out.trim().lineSequence().lastOrNull().orEmpty().take(240)
                "Termux command exited ($exitCode) without an MSA1 code: $tail"
            }
            else -> "Termux command failed (exit $exitCode). Run the setup command in Termux first."
        }
        return TermuxCommandOutcome(code = null, errorMessage = msg)
    }
}
