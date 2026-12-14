package com.motionsalt.core

import java.util.concurrent.CopyOnWriteArraySet

object Redaction {
    private val PAT_RE = Regex("\\b(github_pat_|ghp_|gho_|ghu_|ghs_)[A-Za-z0-9_]{8,}")
    private val CODE_RE = Regex("\\bMSA1\\.[A-Za-z0-9_\\-]{8,}")
    private val BEARER_RE = Regex("(?i)(bearer\\s+|x-agent-token:\\s*|x-goog-api-key:\\s*)([A-Za-z0-9._\\-:]{8,})")
    private val OAUTH_RE = Regex("\\bya29\\.[A-Za-z0-9._\\-]{8,}")
    private val QUERY_TOK_RE = Regex("([?&](?:token|pat|code|key)=)[^&\\s]+", RegexOption.IGNORE_CASE)
    private val API_KEY_RE = Regex("\\b(AIza[A-Za-z0-9_\\-]{20,}|gsk_[A-Za-z0-9_]{10,}|sk-or-[A-Za-z0-9_\\-]{10,}|nvapi-[A-Za-z0-9_\\-]{10,}|hf_[A-Za-z0-9_]{10,}|csk-[A-Za-z0-9_\\-]{10,}|sk-[A-Za-z0-9_\\-]{20,})")

    private val extraSecrets = CopyOnWriteArraySet<String>()

    fun registerSecret(secret: String?) {
        val s = secret?.trim().orEmpty()
        if (s.length >= 6) extraSecrets.add(s)
    }

    fun clearRegisteredSecrets() {
        extraSecrets.clear()
    }

    fun redact(raw: String): String {
        var out = raw
        for (sec in extraSecrets) {
            if (sec.isNotEmpty() && out.contains(sec)) {
                out = out.replace(sec, "[redacted]")
            }
        }
        out = PAT_RE.replace(out) { "${it.groupValues[1]}[redacted]" }
        out = CODE_RE.replace(out, "MSA1.[redacted]")
        out = BEARER_RE.replace(out) { "${it.groupValues[1]}[redacted]" }
        out = OAUTH_RE.replace(out, "ya29.[redacted]")
        out = QUERY_TOK_RE.replace(out) { "${it.groupValues[1]}[redacted]" }
        out = API_KEY_RE.replace(out, "[redacted-key]")
        return out
    }
}
