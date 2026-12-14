package com.motionsalt.agent.data

import com.motionsalt.core.ApiProviders
import com.motionsalt.core.ChatSummary
import com.motionsalt.core.DataRepoGuard
import com.motionsalt.core.OfflineHistory
import com.motionsalt.core.ProviderKeyRecord
import com.motionsalt.core.Redaction
import com.motionsalt.core.StoredChat
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class RepoCheckResult(
    val repo: String,
    val isPrivate: Boolean,
    val canPush: Boolean,
)

class GitHubDataRepoClient(
    private val apiBaseUrl: String = "https://api.github.com",
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build(),
) {
    private val base = apiBaseUrl.trimEnd('/')
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val binMedia = "application/octet-stream".toMediaType()

    private fun request(pat: String, path: String, method: String = "GET", body: RequestBody? = null): Request {
        return Request.Builder()
            .url("$base$path")
            .method(method, body)
            .header("Authorization", "Bearer ${pat.trim()}")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "motionsalt-agent-android")
            .build()
    }

    fun verifyPrivateDataRepo(pat: String, repoSlug: String): RepoCheckResult {
        val clean = repoSlug.trim()
        http.newCall(request(pat, "/repos/$clean")).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("GitHub returned HTTP ${resp.code} for $clean. Check PAT permissions.")
            }
            val obj = JSONObject(raw)
            val isPrivate = obj.optBoolean("private", false)
            DataRepoGuard.requirePrivateTarget(clean, isPrivate)
            val perms = obj.optJSONObject("permissions")
            val canPush = perms?.optBoolean("push", true) ?: true
            return RepoCheckResult(clean, isPrivate, canPush)
        }
    }

    fun purgeAccountData(pat: String, repoSlug: String, accountId: String): Int {
        verifyPrivateDataRepo(pat, repoSlug)
        val acctSlug = slug(accountId)
        val prefix = "a.$acctSlug."
        var deleted = 0
        var page = 1
        val matching = mutableListOf<Pair<Long, String>>()
        while (true) {
            http.newCall(request(pat, "/repos/$repoSlug/releases?per_page=100&page=$page")).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("Could not list releases (HTTP ${resp.code})")
                val arr = JSONArray(resp.body?.string().orEmpty())
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val tag = o.optString("tag_name")
                    if (tag.startsWith(prefix)) {
                        matching += o.optLong("id") to tag
                    }
                }
                if (arr.length() < 100) break
                page++
            }
        }
        for ((id, tag) in matching) {
            http.newCall(request(pat, "/repos/$repoSlug/releases/$id", method = "DELETE")).execute().use { r ->
                if (r.isSuccessful || r.code == 404) deleted++
            }
            http.newCall(request(pat, "/repos/$repoSlug/git/refs/tags/$tag", method = "DELETE")).execute().close()
        }
        return deleted
    }

    /** Reads the saved chat list straight from the private data repo; no Colab needed. */
    fun fetchChatList(pat: String, repoSlug: String, accountId: String): List<ChatSummary> {
        val raw = readAsset(pat, repoSlug, OfflineHistory.metaTag(accountId), "index.json") ?: return emptyList()
        return OfflineHistory.parseIndex(raw)
    }

    fun fetchChat(pat: String, repoSlug: String, accountId: String, chat: ChatSummary): StoredChat {
        val raw = readAsset(pat, repoSlug, OfflineHistory.chatsTag(accountId, chat.shard), "${chat.id}.chat.json")
            ?: throw IOException("This chat's saved history was not found in the data repository.")
        return OfflineHistory.parseChat(raw)
    }

    /** Reads team-shared API keys from `team.keys` release in the private data repo. */
    fun fetchProviderKeys(pat: String, repoSlug: String): Map<String, ProviderKeyRecord> {
        verifyPrivateDataRepo(pat, repoSlug)
        val raw = readAsset(pat, repoSlug, TEAM_KEYS_TAG, TEAM_KEYS_ASSET) ?: return emptyMap()
        val parsed = ApiProviders.parseRecordsJson(raw)
        parsed.values.forEach { if (!it.deleted && it.apiKey.isNotBlank()) Redaction.registerSecret(it.apiKey) }
        return parsed
    }

    /**
     * Merges local API key records with the private data repo's `team.keys` release
     * and writes back safely using `.new` / `.prev` replacement if anything changed.
     */
    fun syncProviderKeys(
        pat: String,
        repoSlug: String,
        local: Map<String, ProviderKeyRecord>,
    ): Map<String, ProviderKeyRecord> {
        verifyPrivateDataRepo(pat, repoSlug)
        val remoteRaw = readAsset(pat, repoSlug, TEAM_KEYS_TAG, TEAM_KEYS_ASSET)
        val remote = ApiProviders.parseRecordsJson(remoteRaw)
        remote.values.forEach { if (!it.deleted && it.apiKey.isNotBlank()) Redaction.registerSecret(it.apiKey) }
        val merged = ApiProviders.mergeRecords(local, remote)
        if (merged != remote) {
            val payload = ApiProviders.encodeRecordsJson(merged).toByteArray(Charsets.UTF_8)
            putAssetSafe(pat, repoSlug, TEAM_KEYS_TAG, TEAM_KEYS_ASSET, payload)
        }
        return merged
    }

    private fun getOrCreateRelease(pat: String, repoSlug: String, tag: String): JSONObject {
        http.newCall(request(pat, "/repos/$repoSlug/releases/tags/$tag")).execute().use { resp ->
            if (resp.isSuccessful) return JSONObject(resp.body?.string().orEmpty())
            if (resp.code != 404) throw IOException("GitHub returned HTTP ${resp.code} checking release $tag.")
        }
        val body = JSONObject()
            .put("tag_name", tag)
            .put("name", tag)
            .put("body", "MOTIONSALT Agent team keys. Managed by the app.")
            .put("draft", false)
            .put("prerelease", false)
            .toString()
            .toRequestBody(jsonMedia)
        http.newCall(request(pat, "/repos/$repoSlug/releases", method = "POST", body = body)).execute().use { resp ->
            if (resp.isSuccessful) return JSONObject(resp.body?.string().orEmpty())
            if (resp.code == 422) {
                http.newCall(request(pat, "/repos/$repoSlug/releases/tags/$tag")).execute().use { r2 ->
                    if (r2.isSuccessful) return JSONObject(r2.body?.string().orEmpty())
                }
            }
            throw IOException("GitHub returned HTTP ${resp.code} creating release $tag.")
        }
    }

    private fun listAssetsByName(pat: String, repoSlug: String, relId: Long): Map<String, Long> {
        http.newCall(request(pat, "/repos/$repoSlug/releases/$relId/assets?per_page=100")).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("GitHub returned HTTP ${resp.code} listing assets.")
            val arr = JSONArray(resp.body?.string().orEmpty())
            val byName = HashMap<String, Long>()
            for (i in 0 until arr.length()) {
                val a = arr.optJSONObject(i) ?: continue
                if (a.optString("state", "uploaded") == "uploaded") {
                    byName[a.optString("name")] = a.optLong("id")
                }
            }
            return byName
        }
    }

    private fun uploadAsset(pat: String, uploadUrlTemplate: String, name: String, data: ByteArray): Long {
        val cleanUrl = uploadUrlTemplate.substringBefore("{") + "?name=" + URLEncoder.encode(name, "UTF-8")
        val req = Request.Builder()
            .url(cleanUrl)
            .post(data.toRequestBody(binMedia))
            .header("Authorization", "Bearer ${pat.trim()}")
            .header("Accept", "application/vnd.github+json")
            .header("Content-Type", "application/octet-stream")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "motionsalt-agent-android")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("GitHub returned HTTP ${resp.code} uploading $name.")
            return JSONObject(resp.body?.string().orEmpty()).optLong("id")
        }
    }

    private fun renameAsset(pat: String, repoSlug: String, assetId: Long, newName: String) {
        val body = JSONObject().put("name", newName).toString().toRequestBody(jsonMedia)
        http.newCall(request(pat, "/repos/$repoSlug/releases/assets/$assetId", method = "PATCH", body = body)).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("GitHub returned HTTP ${resp.code} renaming asset to $newName.")
        }
    }

    private fun deleteAsset(pat: String, repoSlug: String, assetId: Long) {
        http.newCall(request(pat, "/repos/$repoSlug/releases/assets/$assetId", method = "DELETE")).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 404) {
                throw IOException("GitHub returned HTTP ${resp.code} deleting stale asset.")
            }
        }
    }

    private fun putAssetSafe(pat: String, repoSlug: String, tag: String, name: String, data: ByteArray) {
        val rel = getOrCreateRelease(pat, repoSlug, tag)
        val relId = rel.getLong("id")
        val uploadUrl = rel.getString("upload_url")
        val byName = listAssetsByName(pat, repoSlug, relId)
        byName["$name.new"]?.let { deleteAsset(pat, repoSlug, it) }
        val newId = uploadAsset(pat, uploadUrl, "$name.new", data)
        if (name in byName) {
            byName["$name.prev"]?.let { deleteAsset(pat, repoSlug, it) }
            renameAsset(pat, repoSlug, byName.getValue(name), "$name.prev")
        }
        renameAsset(pat, repoSlug, newId, name)
        listAssetsByName(pat, repoSlug, relId)["$name.prev"]?.let { deleteAsset(pat, repoSlug, it) }
    }

    private fun readAsset(pat: String, repoSlug: String, tag: String, baseName: String): String? {
        val rel = http.newCall(request(pat, "/repos/$repoSlug/releases/tags/$tag")).execute().use { resp ->
            if (resp.code == 404) return null
            if (!resp.isSuccessful) throw IOException("GitHub returned HTTP ${resp.code} while reading saved data.")
            JSONObject(resp.body?.string().orEmpty())
        }
        val assets = rel.optJSONArray("assets") ?: return null
        val byName = HashMap<String, Long>()
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            if (a.optString("state", "uploaded") == "uploaded") byName[a.optString("name")] = a.optLong("id")
        }
        val name = OfflineHistory.pickAsset(byName.keys, baseName) ?: return null
        val req = request(pat, "/repos/$repoSlug/releases/assets/${byName[name]}")
            .newBuilder().header("Accept", "application/octet-stream").build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("GitHub returned HTTP ${resp.code} while reading saved data.")
            return resp.body?.string().orEmpty()
        }
    }

    companion object {
        const val TEAM_KEYS_TAG = "team.keys"
        const val TEAM_KEYS_ASSET = "api_keys.json"

        fun slug(label: String): String {
            val s = label.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40)
            return s.ifEmpty { "account" }
        }
    }
}
