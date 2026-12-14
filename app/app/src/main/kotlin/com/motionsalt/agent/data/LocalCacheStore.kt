package com.motionsalt.agent.data

import com.motionsalt.core.AgentEvent
import com.motionsalt.core.AgentEventParser
import com.motionsalt.core.ChatSummary
import com.motionsalt.core.ModelInfo
import com.motionsalt.core.StoredChat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

data class CachedValue<T>(
    val value: T,
    val updatedAtMs: Long,
)

data class CachedModels(
    val models: List<ModelInfo>,
    val selectedModelId: String,
    val updatedAtMs: Long,
)

data class TerminalFilePreview(
    val path: String,
    val name: String,
    val sizeBytes: Long,
    val mtimeSec: Long,
    val truncated: Boolean,
    val content: String,
)

/**
 * Atomic disk cache for local-first reads (file lists, opened files, chats, models, settings, transcript, scrollback).
 * All reads are local disk I/O with zero network calls.
 */
class LocalCacheStore(private val rootDir: File) {
    init {
        rootDir.mkdirs()
    }

    private fun accountDir(accountId: String): File {
        val slug = accountId.lowercase().replace(Regex("[^a-z0-9._-]+"), "-").trim('-').ifEmpty { "default" }
        return File(rootDir, slug).apply { mkdirs() }
    }

    private fun hashKey(raw: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }

    private fun writeAtomic(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.${System.nanoTime()}.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
    }

    private fun writeJsonEnvelope(file: File, updatedAtMs: Long, payload: JSONObject) {
        val env = JSONObject().put("updated_at_ms", updatedAtMs).put("data", payload)
        writeAtomic(file, env.toString().toByteArray(Charsets.UTF_8))
    }

    private fun readJsonEnvelope(file: File): Pair<Long, JSONObject>? {
        if (!file.isFile) return null
        return runCatching {
            val env = JSONObject(file.readText(Charsets.UTF_8))
            val ts = env.optLong("updated_at_ms", 0L)
            val data = env.optJSONObject("data") ?: return null
            ts to data
        }.getOrNull()
    }

    // ---- File listings ----
    fun saveFileListing(accountId: String, listing: TerminalFilesListing, nowMs: Long = System.currentTimeMillis()) {
        val arr = JSONArray()
        for (it in listing.items) {
            arr.put(
                JSONObject()
                    .put("name", it.name)
                    .put("dir", it.isDir)
                    .put("size", it.sizeBytes)
                    .put("mtime", it.mtimeSec)
                    .put("path", it.path),
            )
        }
        val payload = JSONObject()
            .put("root", listing.root)
            .put("path", listing.path)
            .put("items", arr)
        val file = File(accountDir(accountId), "files_${hashKey(listing.path)}.json")
        writeJsonEnvelope(file, nowMs, payload)
    }

    fun loadFileListing(accountId: String, relPath: String): CachedValue<TerminalFilesListing>? {
        val file = File(accountDir(accountId), "files_${hashKey(relPath)}.json")
        val (ts, obj) = readJsonEnvelope(file) ?: return null
        val arr = obj.optJSONArray("items") ?: JSONArray()
        val items = (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let {
                TerminalFileItem(
                    name = it.optString("name"),
                    isDir = it.optBoolean("dir", false),
                    sizeBytes = it.optLong("size", 0L),
                    mtimeSec = it.optLong("mtime", 0L),
                    path = it.optString("path"),
                )
            }
        }
        return CachedValue(
            TerminalFilesListing(
                root = obj.optString("root"),
                path = obj.optString("path"),
                items = items,
            ),
            ts,
        )
    }

    // ---- Opened files ----
    fun saveOpenedFile(accountId: String, preview: TerminalFilePreview, nowMs: Long = System.currentTimeMillis()) {
        val payload = JSONObject()
            .put("path", preview.path)
            .put("name", preview.name)
            .put("size", preview.sizeBytes)
            .put("mtime", preview.mtimeSec)
            .put("truncated", preview.truncated)
            .put("content", preview.content)
        val file = File(accountDir(accountId), "opened_${hashKey(preview.path)}.json")
        writeJsonEnvelope(file, nowMs, payload)
    }

    fun loadOpenedFile(accountId: String, relPath: String): CachedValue<TerminalFilePreview>? {
        val file = File(accountDir(accountId), "opened_${hashKey(relPath)}.json")
        val (ts, obj) = readJsonEnvelope(file) ?: return null
        return CachedValue(
            TerminalFilePreview(
                path = obj.optString("path"),
                name = obj.optString("name"),
                sizeBytes = obj.optLong("size", 0L),
                mtimeSec = obj.optLong("mtime", 0L),
                truncated = obj.optBoolean("truncated", false),
                content = obj.optString("content"),
            ),
            ts,
        )
    }

    // ---- Chat list & chat details ----
    fun saveChatList(accountId: String, chats: List<ChatSummary>, nowMs: Long = System.currentTimeMillis()) {
        val arr = JSONArray()
        for (c in chats) {
            arr.put(
                JSONObject()
                    .put("id", c.id)
                    .put("title", c.title)
                    .put("created", c.createdSec)
                    .put("updated", c.updatedSec)
                    .put("model", c.model)
                    .put("shard", c.shard),
            )
        }
        writeJsonEnvelope(File(accountDir(accountId), "chats.json"), nowMs, JSONObject().put("chats", arr))
    }

    fun loadChatList(accountId: String): CachedValue<List<ChatSummary>>? {
        val (ts, obj) = readJsonEnvelope(File(accountDir(accountId), "chats.json")) ?: return null
        val arr = obj.optJSONArray("chats") ?: return CachedValue(emptyList(), ts)
        val list = (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let {
                ChatSummary(
                    id = it.optString("id"),
                    title = it.optString("title", "Chat"),
                    createdSec = it.optLong("created", 0L),
                    updatedSec = it.optLong("updated", 0L),
                    model = it.optString("model"),
                    shard = it.optInt("shard", 1),
                )
            }
        }
        return CachedValue(list, ts)
    }

    fun saveChatDetail(accountId: String, chatId: String, title: String, model: String, rawEventsJson: String, nowMs: Long = System.currentTimeMillis()) {
        val payload = JSONObject()
            .put("id", chatId)
            .put("title", title)
            .put("model", model)
            .put("events_json", rawEventsJson)
        writeJsonEnvelope(File(accountDir(accountId), "chat_${hashKey(chatId)}.json"), nowMs, payload)
    }

    fun saveChatEvents(accountId: String, chatId: String, title: String, model: String, events: List<AgentEvent>, nowMs: Long = System.currentTimeMillis()) {
        val arr = JSONArray()
        for (ev in events) {
            val o = JSONObject()
            when (ev) {
                is AgentEvent.UserMessage -> o.put("t", "user").put("text", ev.text).put("attachments", JSONArray(ev.attachments))
                is AgentEvent.AssistantText -> o.put("t", "text").put("text", ev.text)
                is AgentEvent.ThoughtText -> o.put("t", "thought").put("text", ev.text)
                is AgentEvent.ErrorEvent -> o.put("t", "error").put("text", ev.text)
                is AgentEvent.TurnEnd -> o.put("t", "turn_end").put("reason", ev.reason)
                is AgentEvent.ToolCall -> o.put("t", "tool").put("id", ev.id).put("kind", ev.kind).put("title", ev.title)
                    .put("status", ev.status).put("command", ev.command).put("cwd", ev.cwd).put("output", ev.output)
                else -> continue
            }
            arr.put(o)
        }
        saveChatDetail(accountId, chatId, title, model, arr.toString(), nowMs)
    }

    fun loadChatDetail(accountId: String, chatId: String): CachedValue<StoredChat>? {
        val (ts, obj) = readJsonEnvelope(File(accountDir(accountId), "chat_${hashKey(chatId)}.json")) ?: return null
        val evArr = runCatching { JSONArray(obj.optString("events_json", "[]")) }.getOrElse { JSONArray() }
        val events = (0 until evArr.length()).mapNotNull { i ->
            evArr.optJSONObject(i)?.let { AgentEventParser.parseObject(it) }
        }
        return CachedValue(
            StoredChat(
                chatId = obj.optString("id", chatId),
                title = obj.optString("title", "Chat"),
                model = obj.optString("model"),
                events = events,
            ),
            ts,
        )
    }

    // ---- Models ----
    fun saveModels(accountId: String, models: List<ModelInfo>, selectedModelId: String, nowMs: Long = System.currentTimeMillis()) {
        val arr = JSONArray()
        for (m in models) {
            arr.put(JSONObject().put("id", m.id).put("name", m.name).put("description", m.description))
        }
        val payload = JSONObject().put("models", arr).put("selected", selectedModelId)
        writeJsonEnvelope(File(accountDir(accountId), "models.json"), nowMs, payload)
    }

    fun loadModels(accountId: String): CachedModels? {
        val (ts, obj) = readJsonEnvelope(File(accountDir(accountId), "models.json")) ?: return null
        val arr = obj.optJSONArray("models") ?: JSONArray()
        val list = (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let {
                val id = it.optString("id")
                if (id.isNotBlank()) ModelInfo(id, it.optString("name", id), it.optString("description")) else null
            }
        }
        return CachedModels(list, obj.optString("selected"), ts)
    }

    // ---- Settings / terminal persistence status ----
    fun saveTermSettings(accountId: String, status: TerminalSessionResult, nowMs: Long = System.currentTimeMillis()) {
        val rest = JSONObject()
        status.restored.forEach { (k, v) -> rest.put(k, v) }
        val saved = JSONObject()
        status.lastSaved.forEach { (k, v) -> saved.put(k, v) }
        val peersArr = JSONArray()
        status.peers.forEach { peer ->
            peersArr.put(
                JSONObject()
                    .put("runtime", peer.runtime)
                    .put("who", peer.who)
                    .put("status", peer.status)
                    .put("last_seen", peer.lastSeenSec),
            )
        }
        val confArr = JSONArray()
        status.conflicts.forEach { confArr.put(it) }
        val payload = JSONObject()
            .put("restored", rest)
            .put("last_saved", saved)
            .put("last_error", status.lastError)
            .put("has_credentials", status.hasCredentials)
            .put("workdir", status.workdir)
            .put("agent", status.agent)
            .put("peers", peersArr)
            .put("conflicts", confArr)
            .put("sync_rev", status.syncRev)
            .put("teammate", status.teammate)
        writeJsonEnvelope(File(accountDir(accountId), "term_settings.json"), nowMs, payload)
    }

    fun loadTermSettings(accountId: String): CachedValue<TerminalSessionResult>? {
        val (ts, obj) = readJsonEnvelope(File(accountDir(accountId), "term_settings.json")) ?: return null
        val restObj = obj.optJSONObject("restored") ?: JSONObject()
        val restored = restObj.keys().asSequence().associateWith { restObj.optInt(it, 0) }
        val savedObj = obj.optJSONObject("last_saved") ?: JSONObject()
        val lastSaved = savedObj.keys().asSequence().associateWith { savedObj.optLong(it, 0L) }
        val peersArr = obj.optJSONArray("peers") ?: JSONArray()
        val peers = (0 until peersArr.length()).mapNotNull { i ->
            val o = peersArr.optJSONObject(i) ?: return@mapNotNull null
            val who = o.optString("who").ifBlank { o.optString("runtime") }
            if (who.isBlank()) return@mapNotNull null
            ActivePeer(
                runtime = o.optString("runtime"),
                who = who,
                status = o.optString("status", "active"),
                lastSeenSec = o.optLong("last_seen", 0L),
            )
        }
        val confArr = obj.optJSONArray("conflicts") ?: JSONArray()
        val conflicts = (0 until confArr.length()).mapNotNull { i ->
            confArr.optString(i).takeIf { it.isNotBlank() }
        }
        return CachedValue(
            TerminalSessionResult(
                restored = restored,
                lastSaved = lastSaved,
                lastError = obj.optString("last_error"),
                hasCredentials = obj.optBoolean("has_credentials", false),
                workdir = obj.optString("workdir"),
                agent = obj.optString("agent", "agy").ifBlank { "agy" },
                peers = peers,
                conflicts = conflicts,
                syncRev = obj.optInt("sync_rev", 0),
                teammate = obj.optString("teammate"),
            ),
            ts,
        )
    }

    // ---- Terminal readable transcript & bounded raw scrollback ----
    fun saveTranscriptJson(accountId: String, jsonText: String, nowMs: Long = System.currentTimeMillis()) {
        writeJsonEnvelope(
            File(accountDir(accountId), "transcript.json"),
            nowMs,
            JSONObject().put("lines_json", jsonText),
        )
    }

    fun loadTranscriptJson(accountId: String): CachedValue<String>? {
        val (ts, obj) = readJsonEnvelope(File(accountDir(accountId), "transcript.json")) ?: return null
        return CachedValue(obj.optString("lines_json", "[]"), ts)
    }

    fun saveRawScrollback(accountId: String, bytes: ByteArray) {
        val capped = if (bytes.size > MAX_SCROLLBACK_BYTES) {
            bytes.copyOfRange(bytes.size - MAX_SCROLLBACK_BYTES, bytes.size)
        } else {
            bytes
        }
        writeAtomic(File(accountDir(accountId), "scrollback.bin"), capped)
    }

    fun loadRawScrollback(accountId: String): ByteArray {
        val f = File(accountDir(accountId), "scrollback.bin")
        return if (f.isFile) runCatching { f.readBytes() }.getOrDefault(ByteArray(0)) else ByteArray(0)
    }

    companion object {
        const val MAX_SCROLLBACK_BYTES = 1024 * 1024 // 1 MiB fast local restore

        fun formatUpdatedAgo(updatedAtMs: Long, nowMs: Long = System.currentTimeMillis()): String {
            if (updatedAtMs <= 0L) return "never"
            val diffSec = ((nowMs - updatedAtMs) / 1000L).coerceAtLeast(0L)
            return when {
                diffSec < 10 -> "just now"
                diffSec < 60 -> "${diffSec}s ago"
                diffSec < 3600 -> "${diffSec / 60}m ago"
                diffSec < 86400 -> "${diffSec / 3600}h ago"
                else -> "${diffSec / 86400}d ago"
            }
        }
    }
}
