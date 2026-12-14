package com.motionsalt.agent.data

import com.motionsalt.core.ApiProviderSpec
import com.motionsalt.core.ApiProviders
import com.motionsalt.core.Redaction
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

data class KeyTestResult(
    val ok: Boolean,
    val message: String,
)

class ProviderKeyTester(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build(),
) {
    fun testKey(providerId: String, rawKey: String, overrideUrl: String? = null): KeyTestResult {
        val spec = ApiProviders.find(providerId) ?: return KeyTestResult(false, "Unknown provider.")
        val trimmed = rawKey.trim()
        if (trimmed.isEmpty()) return KeyTestResult(false, "Enter an API key first.")
        Redaction.registerSecret(trimmed)

        val token = if (spec.id == "cloudflare") {
            val parts = trimmed.split(":", limit = 2)
            if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) {
                return KeyTestResult(false, "Cloudflare key must be formatted as account_id:api_token.")
            }
            parts[1].trim()
        } else {
            trimmed
        }

        val url = overrideUrl ?: spec.testUrl
        val req = Request.Builder()
            .url(url)
            .get()
            .header(spec.authHeader, "${spec.authPrefix}$token")
            .header("Accept", "application/json")
            .header("User-Agent", "MOTIONSALT-Agent/1.0")
            .build()

        return try {
            http.newCall(req).execute().use { resp ->
                when {
                    resp.isSuccessful -> KeyTestResult(true, "${spec.name}: key accepted (HTTP ${resp.code}).")
                    resp.code == 401 || resp.code == 403 ->
                        KeyTestResult(false, "${spec.name}: key rejected (HTTP ${resp.code}).")
                    resp.code == 429 ->
                        KeyTestResult(true, "${spec.name}: key recognized, currently rate-limited (HTTP 429).")
                    else ->
                        KeyTestResult(false, "${spec.name}: returned HTTP ${resp.code}.")
                }
            }
        } catch (e: IOException) {
            KeyTestResult(false, Redaction.redact("Network error testing ${spec.name}: ${e.message ?: "unreachable"}"))
        }
    }
}
