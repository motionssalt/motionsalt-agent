package com.motionsalt.agent.data

import com.motionsalt.core.ChatSummary
import com.motionsalt.core.DataRepoGuard
import com.motionsalt.core.OfflineHistory
import com.motionsalt.core.StoredChat
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class RepoCheckResult(
    val repo: String,
    val isPrivate: Boolean,
    val canPush: Boolean,
)

class GitHubDataRepoClient {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private fun request(pat: String, path: String, method: String = "GET"): Request {
        return Request.Builder()
            .url("https://api.github.com$path")
            .method(method, null)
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

    private fun readAsset(pat: String, repoSlug: String, tag: String, base: String): String? {
        val rel = http.newCall(request(pat, "/repos/$repoSlug/releases/tags/$tag")).execute().use { resp ->
            if (resp.code == 404) return null
            if (!resp.isSuccessful) throw IOException("GitHub returned HTTP ${resp.code} while reading saved chats.")
            JSONObject(resp.body?.string().orEmpty())
        }
        val assets = rel.optJSONArray("assets") ?: return null
        val byName = HashMap<String, Long>()
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            if (a.optString("state", "uploaded") == "uploaded") byName[a.optString("name")] = a.optLong("id")
        }
        val name = OfflineHistory.pickAsset(byName.keys, base) ?: return null
        val req = request(pat, "/repos/$repoSlug/releases/assets/${byName[name]}")
            .newBuilder().header("Accept", "application/octet-stream").build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("GitHub returned HTTP ${resp.code} while reading saved chats.")
            return resp.body?.string().orEmpty()
        }
    }

    companion object {
        fun slug(label: String): String {
            val s = label.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40)
            return s.ifEmpty { "account" }
        }
    }
}
