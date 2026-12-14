package com.motionsalt.core

import org.json.JSONObject

/** Plain-language messages for failures between the phone, the tunnel and the Colab backend. */
object ErrorMessages {
    private val hijacked: Set<Int> = setOf(502, 504) + (520..529)

    fun fromHttp(code: Int, body: String): String {
        val fromJson = runCatching {
            val o = JSONObject(body)
            o.optString("detail").ifBlank { o.optJSONObject("error")?.optString("message").orEmpty() }
        }.getOrDefault("")
        if (fromJson.isNotBlank()) return fromJson
        val low = body.lowercase()
        if (code in hijacked || "origin web server" in low || "cloudflare" in low) {
            return "The tunnel is open, but the agent host behind it did not answer properly (HTTP $code). " +
                "The Colab runtime may have stopped or restarted. Tap Copy log, then Reconnect."
        }
        if (body.trimStart().startsWith("<")) {
            return "The server sent a web page instead of an answer (HTTP $code). Tap Reconnect; if it keeps happening, tap Copy log."
        }
        return "Request failed (HTTP $code)."
    }

    fun fromNetwork(message: String?): String {
        val m = (message ?: "").lowercase()
        return when {
            "unable to resolve host" in m || "no address associated" in m ->
                "The tunnel address could not be found. The Colab session may have ended. Run the Colab cell again."
            "timeout" in m || "timed out" in m ->
                "The Colab backend did not answer in time. Check that the Colab cell is still running, then Reconnect."
            "failed to connect" in m || "connection refused" in m || "connection reset" in m || "unexpected end of stream" in m ->
                "Could not reach the Colab backend. The session may have stopped. Tap Reconnect or run the Colab cell again."
            m.isBlank() -> "Could not reach the Colab backend."
            else -> message!!
        }
    }
}
