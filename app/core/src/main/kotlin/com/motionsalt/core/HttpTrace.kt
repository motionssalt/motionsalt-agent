package com.motionsalt.core

/** One-line, redaction-safe summaries of HTTP exchanges for the diagnostics log (works with no backend reachable). */
object HttpTrace {
    private val TAGS = Regex("<[^>]*>")
    private val WS = Regex("\\s+")
    private val CF_CODE = Regex("(?i)error code[:\\s]*([0-9]{3,4})")

    fun response(method: String, path: String, code: Int, protocol: String, headers: Map<String, String>, body: String, ms: Long): String {
        val h = headers.mapKeys { it.key.lowercase() }
        val parts = mutableListOf("$method ${path.substringBefore('?')} -> $code $protocol ${ms}ms")
        h["server"]?.let { parts += "server=$it" }
        h["cf-ray"]?.let { parts += "cf-ray=$it" }
        h["content-type"]?.let { parts += "type=${it.substringBefore(';')}" }
        CF_CODE.find(body)?.let { parts += "cloudflare-error=${it.groupValues[1]}" }
        val text = WS.replace(TAGS.replace(body, " "), " ").trim()
        if (code !in 200..299 || !body.trimStart().startsWith("{")) parts += "body=\"${text.take(200)}\""
        return Redaction.redact(parts.joinToString(" "))
    }

    fun failure(method: String, path: String, t: Throwable, ms: Long): String =
        Redaction.redact("$method ${path.substringBefore('?')} failed after ${ms}ms: ${t.javaClass.simpleName}: ${t.message.orEmpty().take(200)}")
}
