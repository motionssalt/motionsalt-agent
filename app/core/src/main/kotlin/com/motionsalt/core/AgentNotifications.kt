package com.motionsalt.core

enum class AgentAlertKind {
    Connected,
    WaitingForInput,
    AgentFinished,
    Disconnected,
    RuntimeEnded,
}

data class AgentAlert(
    val kind: AgentAlertKind,
    val title: String,
    val body: String,
)

/**
 * A6: Detects when the terminal agent finishes a turn or is waiting for user input,
 * with cooldown/deduplication so alerts are helpful and never spammy.
 */
class AgentNotificationDetector(
    private val idleFinishMs: Long = 3500L,
    private val cooldownMs: Long = 10_000L,
) {
    private var lastOutputAtMs: Long = 0L
    private var activeOutputBytes: Int = 0
    private var pendingFinishAlert: Boolean = false
    private var lastAlertAtMs: Map<AgentAlertKind, Long> = emptyMap()
    private val recentTail = StringBuilder()

    fun reset() {
        lastOutputAtMs = 0L
        activeOutputBytes = 0
        pendingFinishAlert = false
        recentTail.clear()
    }

    fun onOutput(rawBytes: ByteArray, nowMs: Long, agentLabel: String = "Agent"): AgentAlert? {
        if (rawBytes.isEmpty()) return null
        val text = TerminalTranscriptBuffer.stripAnsiAndNormalize(String(rawBytes, Charsets.UTF_8))
        val compact = text.trim()
        if (compact.isEmpty()) return null

        lastOutputAtMs = nowMs
        activeOutputBytes += compact.length
        if (activeOutputBytes >= 80) {
            pendingFinishAlert = true
        }

        recentTail.append('\n').append(compact)
        if (recentTail.length > 600) {
            recentTail.delete(0, recentTail.length - 600)
        }

        val lastLine = compact.lineSequence().lastOrNull { it.isNotBlank() }?.trim().orEmpty()
        if (WAITING_REGEX.containsMatchIn(lastLine)) {
            pendingFinishAlert = false
            activeOutputBytes = 0
            return maybeEmit(
                AgentAlertKind.WaitingForInput,
                "$agentLabel is waiting for input",
                lastLine.take(140),
                nowMs,
            )
        }
        return null
    }

    /** Call periodically (e.g. every 1s) to fire AgentFinished after sustained output goes quiet. */
    fun onTick(nowMs: Long, agentLabel: String = "Agent"): AgentAlert? {
        if (!pendingFinishAlert || lastOutputAtMs == 0L) return null
        if (nowMs - lastOutputAtMs < idleFinishMs) return null
        pendingFinishAlert = false
        activeOutputBytes = 0
        val snippet = recentTail.toString().lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }.orEmpty()
        return maybeEmit(
            AgentAlertKind.AgentFinished,
            "$agentLabel finished",
            snippet.ifBlank { "Tap to return to the terminal." }.take(140),
            nowMs,
        )
    }

    fun onOscNotify(title: String, body: String, nowMs: Long, agentLabel: String = "Agent"): AgentAlert? {
        pendingFinishAlert = false
        activeOutputBytes = 0
        val combined = "$title $body".lowercase()
        val isWaiting = combined.contains("wait") || combined.contains("approve") ||
            combined.contains("input") || combined.contains("permission") || combined.contains("sign")
        val kind = if (isWaiting) AgentAlertKind.WaitingForInput else AgentAlertKind.AgentFinished
        val finalTitle = title.trim().ifBlank {
            if (isWaiting) "$agentLabel is waiting for input" else "$agentLabel finished"
        }
        val finalBody = body.trim().ifBlank { "Tap to open the terminal." }
        return maybeEmit(kind, finalTitle.take(80), finalBody.take(160), nowMs)
    }

    private fun maybeEmit(kind: AgentAlertKind, title: String, body: String, nowMs: Long): AgentAlert? {
        val prev = lastAlertAtMs[kind] ?: Long.MIN_VALUE
        if (prev != Long.MIN_VALUE && nowMs - prev < cooldownMs) return null
        lastAlertAtMs = lastAlertAtMs + (kind to nowMs)
        return AgentAlert(kind, title, body)
    }

    companion object {
        private val WAITING_REGEX = Regex(
            """(\[y/n\]|\(y/n\)|\[Y/n\]|\[y/N\]|waiting for (your )?input|press enter to continue|enter (your )?choice|approve this|allow this|permission required|sign[- ]?in link ready|paste (the )?(code|url)|accounts\.google\.com/o/oauth2)""",
            RegexOption.IGNORE_CASE,
        )

        fun modelDisplayLabel(selectedAgent: String, routedVia: String, agyModel: String): String {
            return if (selectedAgent.equals("opencode", ignoreCase = true)) {
                val rv = routedVia.trim()
                if (rv.isNotEmpty() && !rv.equals("cache", ignoreCase = true) && !rv.equals("idempotency", ignoreCase = true)) {
                    "Now using: $rv"
                } else {
                    "Now using: FreeLLMAPI (auto)"
                }
            } else {
                val m = agyModel.trim()
                if (m.isNotEmpty()) "Model: $m" else "Model: agy default"
            }
        }
    }
}
