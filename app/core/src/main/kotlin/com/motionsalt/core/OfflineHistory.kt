package com.motionsalt.core

import org.json.JSONObject

data class StoredChat(val chatId: String, val title: String, val model: String, val events: List<AgentEvent>)

/** Parsers for the chat files the backend stores in the private data repo (see backend store.py). */
object OfflineHistory {
    fun metaTag(accountId: String) = "a.${slug(accountId)}.meta"
    fun chatsTag(accountId: String, shard: Int) = "a.${slug(accountId)}.chats.$shard"

    fun slug(label: String): String {
        val s = label.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40)
        return s.ifEmpty { "account" }
    }

    /** Order in which a replaced asset may be read: a crash mid-replace still leaves one complete copy. */
    fun pickAsset(names: Collection<String>, base: String): String? =
        listOf("$base.new", base, "$base.prev").firstOrNull { it in names }

    fun parseIndex(json: String): List<ChatSummary> {
        val chats = runCatching { JSONObject(json).optJSONObject("chats") }.getOrNull() ?: return emptyList()
        val out = mutableListOf<ChatSummary>()
        for (key in chats.keys()) {
            val o = chats.optJSONObject(key) ?: continue
            out += ChatSummary(
                id = key,
                title = o.optString("title", "Chat"),
                createdSec = o.optLong("created", 0L),
                updatedSec = o.optLong("updated", 0L),
                model = o.optString("model"),
                shard = o.optInt("shard", 1),
            )
        }
        return out.sortedByDescending { it.updatedSec }
    }

    fun parseChat(json: String): StoredChat {
        val o = JSONObject(json)
        val arr = o.optJSONArray("events")
        val events = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { AgentEventParser.parseObject(it) }
        }
        return StoredChat(o.optString("chat_id"), o.optString("title", "Chat"), o.optString("model"), events)
    }
}
