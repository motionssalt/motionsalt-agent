package com.motionsalt.core

object Redaction {
    private val PAT_RE = Regex("\\b(github_pat_|ghp_|gho_|ghu_|ghs_)[A-Za-z0-9_]{8,}")
    private val CODE_RE = Regex("\\bMSA1\\.[A-Za-z0-9_\\-]{8,}")
    private val BEARER_RE = Regex("(?i)(bearer\\s+|x-agent-token:\\s*)([A-Za-z0-9._\\-]{8,})")
    private val OAUTH_RE = Regex("\\bya29\\.[A-Za-z0-9._\\-]{8,}")
    private val QUERY_TOK_RE = Regex("([?&](?:token|pat|code)=)[^&\\s]+", RegexOption.IGNORE_CASE)

    fun redact(raw: String): String {
        var out = raw
        out = PAT_RE.replace(out) { "${it.groupValues[1]}[redacted]" }
        out = CODE_RE.replace(out, "MSA1.[redacted]")
        out = BEARER_RE.replace(out) { "${it.groupValues[1]}[redacted]" }
        out = OAUTH_RE.replace(out, "ya29.[redacted]")
        out = QUERY_TOK_RE.replace(out) { "${it.groupValues[1]}[redacted]" }
        return out
    }
}
