package com.motionsalt.core

import org.json.JSONObject

data class ApiProviderSpec(
    val id: String,
    val name: String,
    val keyUrl: String,
    val testUrl: String,
    val authHeader: String = "Authorization",
    val authPrefix: String = "Bearer ",
    val note: String = "",
    val formatHint: String = "API key",
)

data class ProviderKeyRecord(
    val providerId: String,
    val apiKey: String,
    val updatedAtMs: Long,
    val deleted: Boolean = false,
)

object ApiProviders {
    /**
     * Pure API-key providers supported by FreeLLMAPI (v0.16.72).
     * Excludes keyless/anonymous providers and any provider that borrows subscription or app logins.
     */
    val ALL: List<ApiProviderSpec> = listOf(
        ApiProviderSpec(
            id = "google",
            name = "Google AI Studio",
            keyUrl = "https://aistudio.google.com/apikey",
            testUrl = "https://generativelanguage.googleapis.com/v1beta/models",
            authHeader = "x-goog-api-key",
            authPrefix = "",
            note = "Gemini free tier (RPM/RPD per model)",
            formatHint = "AIza...",
        ),
        ApiProviderSpec(
            id = "groq",
            name = "Groq",
            keyUrl = "https://console.groq.com/keys",
            testUrl = "https://api.groq.com/openai/v1/models",
            note = "Fast Llama/Qwen/DeepSeek free tier",
            formatHint = "gsk_...",
        ),
        ApiProviderSpec(
            id = "openrouter",
            name = "OpenRouter",
            keyUrl = "https://openrouter.ai/keys",
            testUrl = "https://openrouter.ai/api/v1/auth/key",
            note = "Many :free models (daily request caps)",
            formatHint = "sk-or-...",
        ),
        ApiProviderSpec(
            id = "cerebras",
            name = "Cerebras",
            keyUrl = "https://cloud.cerebras.ai",
            testUrl = "https://api.cerebras.ai/v1/models",
            note = "High-speed free inference quota",
            formatHint = "csk-...",
        ),
        ApiProviderSpec(
            id = "mistral",
            name = "Mistral",
            keyUrl = "https://console.mistral.ai/api-keys/",
            testUrl = "https://api.mistral.ai/v1/models",
            note = "Free Experiment tier (rate limited)",
        ),
        ApiProviderSpec(
            id = "nvidia",
            name = "NVIDIA NIM",
            keyUrl = "https://build.nvidia.com/settings/api-keys",
            testUrl = "https://integrate.api.nvidia.com/v1/models",
            note = "Free developer credits / 40 RPM",
            formatHint = "nvapi-...",
        ),
        ApiProviderSpec(
            id = "cohere",
            name = "Cohere",
            keyUrl = "https://dashboard.cohere.com/api-keys",
            testUrl = "https://api.cohere.com/v1/models",
            note = "Trial API key (rate limited)",
        ),
        ApiProviderSpec(
            id = "huggingface",
            name = "HuggingFace Router",
            keyUrl = "https://huggingface.co/settings/tokens",
            testUrl = "https://huggingface.co/api/whoami-v2",
            note = "Inference Providers monthly free credit",
            formatHint = "hf_...",
        ),
        ApiProviderSpec(
            id = "ollama",
            name = "Ollama Cloud",
            keyUrl = "https://ollama.com/settings/keys",
            testUrl = "https://ollama.com/v1/models",
            note = "Free cloud-hosted open models",
        ),
        ApiProviderSpec(
            id = "zhipu",
            name = "Zhipu AI (Z.ai)",
            keyUrl = "https://z.ai/manage-apikey/apikey-list",
            testUrl = "https://api.z.ai/api/paas/v4/models",
            note = "Free GLM Flash models",
        ),
        ApiProviderSpec(
            id = "requesty",
            name = "Requesty",
            keyUrl = "https://www.requesty.ai",
            testUrl = "https://router.requesty.ai/v1/models",
            note = "200 free requests/day across free models",
        ),
        ApiProviderSpec(
            id = "routeway",
            name = "Routeway",
            keyUrl = "https://routeway.ai",
            testUrl = "https://api.routeway.ai/v1/models",
            note = "Free community router pool",
        ),
        ApiProviderSpec(
            id = "sealion",
            name = "SEA-LION",
            keyUrl = "https://sea-lion.ai",
            testUrl = "https://api.sea-lion.ai/v1/models",
            note = "10 RPM recurring free tier",
        ),
        ApiProviderSpec(
            id = "longcat",
            name = "LongCat",
            keyUrl = "https://longcat.chat/platform",
            testUrl = "https://api.longcat.chat/openai/v1/models",
            note = "Daily free token quota",
        ),
        ApiProviderSpec(
            id = "cloudflare",
            name = "Cloudflare Workers AI",
            keyUrl = "https://dash.cloudflare.com",
            testUrl = "https://api.cloudflare.com/client/v4/user/tokens/verify",
            note = "10,000 neurons/day (enter account_id:token)",
            formatHint = "account_id:api_token",
        ),
    )

    val ALLOWED_IDS: Set<String> = ALL.map { it.id }.toSet()

    fun find(id: String): ApiProviderSpec? = ALL.firstOrNull { it.id == id }

    fun maskKey(raw: String?): String {
        val k = raw?.trim().orEmpty()
        if (k.isEmpty()) return "Not configured"
        if (k.length <= 10) return "Configured"
        return "${k.take(4)}...${k.takeLast(4)}"
    }

    fun mergeRecords(
        local: Map<String, ProviderKeyRecord>,
        remote: Map<String, ProviderKeyRecord>,
    ): Map<String, ProviderKeyRecord> {
        val out = LinkedHashMap<String, ProviderKeyRecord>()
        val ids = (local.keys + remote.keys).filter { it in ALLOWED_IDS }
        for (id in ids) {
            val l = local[id]
            val r = remote[id]
            val chosen = when {
                l == null -> r
                r == null -> l
                r.updatedAtMs > l.updatedAtMs -> r
                l.updatedAtMs > r.updatedAtMs -> l
                else -> if (l.deleted == r.deleted) l else if (!l.deleted) l else r
            }
            if (chosen != null) out[id] = chosen
        }
        return out
    }

    fun encodeRecordsJson(records: Map<String, ProviderKeyRecord>): String {
        val keysObj = JSONObject()
        for ((id, rec) in records) {
            if (id !in ALLOWED_IDS) continue
            keysObj.put(
                id,
                JSONObject()
                    .put("key", if (rec.deleted) "" else rec.apiKey)
                    .put("updated_at", rec.updatedAtMs)
                    .put("deleted", rec.deleted),
            )
        }
        return JSONObject().put("v", 1).put("keys", keysObj).toString()
    }

    fun parseRecordsJson(raw: String?): Map<String, ProviderKeyRecord> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            val keysObj = root.optJSONObject("keys") ?: return emptyMap()
            val out = LinkedHashMap<String, ProviderKeyRecord>()
            for (id in keysObj.keys()) {
                if (id !in ALLOWED_IDS) continue
                val item = keysObj.optJSONObject(id) ?: continue
                val key = item.optString("key", "").trim()
                val updated = item.optLong("updated_at", 0L)
                val deleted = item.optBoolean("deleted", key.isEmpty())
                if (!deleted && key.isEmpty()) continue
                out[id] = ProviderKeyRecord(id, if (deleted) "" else key, updated, deleted)
            }
            out
        }.getOrDefault(emptyMap())
    }
}
