package com.motionsalt.agent.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import com.motionsalt.core.ApiProviders
import com.motionsalt.core.ProviderKeyRecord
import com.motionsalt.core.Redaction

class ApiKeysKeystoreStorage(
    private val prefs: SharedPreferences,
    private val crypto: KeystoreCrypto = AndroidKeystoreCrypto(alias = KEY_ALIAS),
) {
    constructor(context: Context) : this(
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    )

    fun loadRecords(): Map<String, ProviderKeyRecord> {
        val ivB64 = prefs.getString(KEY_IV, null) ?: return emptyMap()
        val ctB64 = prefs.getString(KEY_CT, null) ?: return emptyMap()
        val raw = runCatching {
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            val ct = Base64.decode(ctB64, Base64.NO_WRAP)
            crypto.decrypt(iv, ct)
        }.getOrNull() ?: return emptyMap()
        val map = ApiProviders.parseRecordsJson(raw)
        map.values.forEach { if (!it.deleted && it.apiKey.isNotBlank()) Redaction.registerSecret(it.apiKey) }
        return map
    }

    fun saveRecords(records: Map<String, ProviderKeyRecord>) {
        val filtered = records.filterKeys { it in ApiProviders.ALLOWED_IDS }
        if (filtered.isEmpty()) {
            prefs.edit().remove(KEY_IV).remove(KEY_CT).commit()
            return
        }
        filtered.values.forEach { if (!it.deleted && it.apiKey.isNotBlank()) Redaction.registerSecret(it.apiKey) }
        val json = ApiProviders.encodeRecordsJson(filtered)
        val (iv, ct) = crypto.encrypt(json)
        prefs.edit()
            .putString(KEY_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
            .putString(KEY_CT, Base64.encodeToString(ct, Base64.NO_WRAP))
            .commit()
    }

    fun activeKeys(): Map<String, String> =
        loadRecords()
            .filterValues { !it.deleted && it.apiKey.isNotBlank() }
            .mapValues { it.value.apiKey }

    fun upsertKey(providerId: String, rawKey: String, nowMs: Long = System.currentTimeMillis()): Map<String, ProviderKeyRecord> {
        require(providerId in ApiProviders.ALLOWED_IDS) { "Unsupported provider: $providerId" }
        val trimmed = rawKey.trim()
        require(trimmed.isNotEmpty()) { "API key cannot be empty" }
        Redaction.registerSecret(trimmed)
        val cur = loadRecords().toMutableMap()
        cur[providerId] = ProviderKeyRecord(providerId, trimmed, nowMs, deleted = false)
        saveRecords(cur)
        return cur
    }

    fun deleteKey(providerId: String, nowMs: Long = System.currentTimeMillis()): Map<String, ProviderKeyRecord> {
        val cur = loadRecords().toMutableMap()
        cur[providerId] = ProviderKeyRecord(providerId, "", nowMs, deleted = true)
        saveRecords(cur)
        return cur
    }

    companion object {
        const val PREFS_NAME = "msa_api_keys_keystore_prefs"
        private const val KEY_ALIAS = "motionsalt_agent_api_keys_v1"
        private const val KEY_IV = "api_keys_iv_v1"
        private const val KEY_CT = "api_keys_ct_v1"
    }
}
