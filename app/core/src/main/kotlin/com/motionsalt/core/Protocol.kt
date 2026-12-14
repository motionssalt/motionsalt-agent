package com.motionsalt.core

import org.json.JSONObject
import java.net.URI
import java.util.Base64

const val COLAB_NOTEBOOK =
    "https://colab.research.google.com/github/motionssalt/motionsalt-agent/blob/main/notebooks/MotionSalt_Agent_App.ipynb"

const val PUBLIC_CODE_REPO = "motionssalt/motionsalt-agent"
const val DEFAULT_DATA_REPO = "motionssalt/motionsalt-agent-data"

data class Pairing(
    val url: String,
    val token: String,
    val id: String,
)

class PairingException(message: String) : IllegalArgumentException(message)

object Protocol {
    const val PREFIX = "MSA1."
    private val CODE_RE = Regex("MSA1\\.[A-Za-z0-9_\\-]{8,}")

    fun extractCode(rawText: String): String {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) throw PairingException("Empty connection code")
        val noWs = trimmed.replace(Regex("\\s+"), "")
        for (candidate in listOf(trimmed, noWs)) {
            val match = CODE_RE.find(candidate)
            if (match != null) return match.value
        }
        if (trimmed.startsWith("motionsalt-agent://", ignoreCase = true) ||
            trimmed.startsWith("intent://", ignoreCase = true)
        ) {
            val uri = runCatching { URI(trimmed) }.getOrNull()
            val query = uri?.rawQuery.orEmpty()
            for (pair in query.split('&')) {
                val idx = pair.indexOf('=')
                if (idx > 0 && pair.substring(0, idx) == "code") {
                    val v = java.net.URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                    val m = CODE_RE.find(v)
                    if (m != null) return m.value
                }
            }
        }
        throw PairingException("No MSA1 connection code found")
    }

    fun parse(rawTextOrUri: String): Pairing {
        val code = extractCode(rawTextOrUri)
        val payloadB64 = code.removePrefix(PREFIX)
        val decoded = runCatching {
            val pad = (4 - payloadB64.length % 4) % 4
            val padded = payloadB64 + "=".repeat(pad)
            String(Base64.getUrlDecoder().decode(padded), Charsets.UTF_8)
        }.getOrElse { throw PairingException("Connection code is not valid base64: ${it.message}") }

        val obj = runCatching { JSONObject(decoded) }
            .getOrElse { throw PairingException("Connection code is not valid JSON") }
        if (obj.optInt("v", -1) != 1) throw PairingException("Unsupported connection code version")
        val url = obj.optString("url", "").trim().trimEnd('/')
        val token = obj.optString("token", "").trim()
        val id = obj.optString("id", "").trim()
        if (url.isEmpty() || token.isEmpty() || id.isEmpty()) {
            throw PairingException("Connection code is missing required fields")
        }
        if (!url.startsWith("https://", ignoreCase = true) && !url.startsWith("http://", ignoreCase = true)) {
            throw PairingException("Connection URL must be http or https")
        }
        return Pairing(url = url, token = token, id = id)
    }

    fun encode(pairing: Pairing): String {
        val obj = JSONObject()
            .put("v", 1)
            .put("url", pairing.url.trimEnd('/'))
            .put("token", pairing.token)
            .put("id", pairing.id)
        val b64 = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(obj.toString().toByteArray(Charsets.UTF_8))
        return PREFIX + b64
    }
}

object DataRepoGuard {
    fun requirePrivateTarget(repoSlug: String, isPrivate: Boolean) {
        val clean = repoSlug.trim()
        if (clean.isEmpty()) throw IllegalArgumentException("Data repository name cannot be empty.")
        if (!clean.contains('/')) throw IllegalArgumentException("Repository must be in owner/name format.")
        if (clean.equals(PUBLIC_CODE_REPO, ignoreCase = true)) {
            throw IllegalStateException("Refusing to write user data to public app repository ($PUBLIC_CODE_REPO).")
        }
        if (!isPrivate) {
            throw IllegalStateException("Refusing to write user data to public repository ($clean). Data repository must be private.")
        }
    }
}
