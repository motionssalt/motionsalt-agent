package com.motionsalt.agent.data

import com.motionsalt.core.AgentEvent
import com.motionsalt.core.AgentEventParser
import com.motionsalt.core.ChatSummary
import com.motionsalt.core.ErrorMessages
import com.motionsalt.core.HttpTrace
import com.motionsalt.core.ModelInfo
import com.motionsalt.core.Pairing
import com.motionsalt.core.ProjectFileEntry
import com.motionsalt.core.TerminalProtocol
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.OutputStream
import okio.ByteString
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class SessionInitResult(
    val signedIn: Boolean,
    val statusMessage: String,
    val restoredAuth: Boolean,
    val models: List<ModelInfo>,
    val agyVersion: String,
)

data class OpenChatResult(
    val chatId: String,
    val title: String,
    val model: String,
    val models: List<ModelInfo>,
    val events: List<AgentEvent>,
    val files: List<ProjectFileEntry>,
)

data class ActivePeer(
    val runtime: String,
    val who: String,
    val status: String = "active",
    val lastSeenSec: Long = 0L,
)

data class TerminalSessionResult(
    val restored: Map<String, Int>,
    val lastSaved: Map<String, Long>,
    val lastError: String,
    val hasCredentials: Boolean,
    val workdir: String,
    val agent: String = "agy",
    val peers: List<ActivePeer> = emptyList(),
    val conflicts: List<String> = emptyList(),
    val syncRev: Int = 0,
    val teammate: String = "",
)

data class TerminalFileItem(
    val name: String,
    val isDir: Boolean,
    val sizeBytes: Long,
    val mtimeSec: Long,
    val path: String,
)

data class TerminalFilesListing(
    val root: String,
    val path: String,
    val items: List<TerminalFileItem>,
)

data class TerminalUploadResult(
    val path: String,
    val name: String,
    val sizeBytes: Long,
    val typed: Boolean,
)

data class TerminalChunkUploadResult(
    val complete: Boolean,
    val received: Long,
    val path: String = "",
    val name: String = "",
    val sizeBytes: Long = 0L,
    val typed: Boolean = false,
)

class ApiException(val statusCode: Int, message: String) : IOException(message)

class AgentApiClient(
    val pairing: Pairing,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .build(),
    private val trace: (String) -> Unit = {},
) {

    private val baseUrl = pairing.url.trimEnd('/')
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private fun reqBuilder(path: String): Request.Builder {
        return Request.Builder()
            .url("$baseUrl$path")
            .header("Authorization", "Bearer ${pairing.token}")
            .header("Accept", "application/json")
    }

    private fun execJson(req: Request): JSONObject {
        val method = req.method
        val path = req.url.encodedPath
        val started = System.currentTimeMillis()
        try {
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val hdrs = resp.headers.names().associateWith { resp.header(it).orEmpty() }
                // Successful JSON replies are not traced; anything else is, so a failure is explained even when no backend log is reachable.
                if (!resp.isSuccessful || !raw.trimStart().startsWith("{")) {
                    trace(HttpTrace.response(method, path, resp.code, resp.protocol.toString(), hdrs, raw, System.currentTimeMillis() - started))
                }
                if (!resp.isSuccessful) {
                    throw ApiException(resp.code, ErrorMessages.fromHttp(resp.code, raw))
                }
                if (raw.isBlank()) return JSONObject()
                return runCatching { JSONObject(raw) }.getOrElse {
                    throw ApiException(resp.code, ErrorMessages.fromHttp(resp.code, raw))
                }
            }
        } catch (e: ApiException) {
            throw e
        } catch (e: IOException) {
            trace(HttpTrace.failure(method, path, e, System.currentTimeMillis() - started))
            throw ApiException(0, ErrorMessages.fromNetwork(e.message))
        }
    }

    /** Recent backend log lines (already redacted by the backend). */
    fun backendLog(): String {
        val res = execJson(reqBuilder("/api/v1/log?lines=200").get().build())
        return res.optString("log")
    }

    fun health(): JSONObject {
        return execJson(reqBuilder("/api/v1/health").get().build())
    }

    fun initSession(pat: String, accountId: String, dataRepo: String): SessionInitResult {
        val body = JSONObject()
            .put("github_pat", pat)
            .put("account_id", accountId)
            .put("data_repo", dataRepo)
            .toString()
            .toRequestBody(jsonMedia)
        val res = execJson(reqBuilder("/api/v1/session/init").post(body).build())
        return SessionInitResult(
            signedIn = res.optBoolean("signed_in", false),
            statusMessage = res.optString("status_message"),
            restoredAuth = res.optBoolean("restored_auth", false),
            models = parseModels(res.optJSONArray("models")),
            agyVersion = res.optString("agy_version", "unknown"),
        )
    }

    fun startLogin(): String {
        val res = execJson(reqBuilder("/api/v1/auth/login/start").post("{}".toRequestBody(jsonMedia)).build())
        return res.getString("url")
    }

    fun logout() {
        execJson(reqBuilder("/api/v1/auth/logout").post("{}".toRequestBody(jsonMedia)).build())
    }

    fun submitLogin(code: String): Pair<Boolean, String?> {
        val body = JSONObject().put("code", code).toString().toRequestBody(jsonMedia)
        val res = execJson(reqBuilder("/api/v1/auth/login/submit").post(body).build())
        val ok = res.optBoolean("ok", false)
        val err = res.optString("error").takeIf { it.isNotBlank() }
        return ok to err
    }

    fun listModels(refresh: Boolean = false): List<ModelInfo> {
        val res = execJson(reqBuilder("/api/v1/models?refresh=$refresh").get().build())
        return parseModels(res.optJSONArray("models"))
    }

    fun listChats(): List<ChatSummary> {
        val res = execJson(reqBuilder("/api/v1/chats").get().build())
        val arr = res.optJSONArray("chats") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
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
    }

    fun createChat(title: String = "New chat", model: String = ""): OpenChatResult {
        val body = JSONObject().put("title", title).put("model", model).toString().toRequestBody(jsonMedia)
        val res = execJson(reqBuilder("/api/v1/chats").post(body).build())
        return parseOpenChat(res)
    }

    fun openChat(chatId: String): OpenChatResult {
        val res = execJson(reqBuilder("/api/v1/chats/$chatId/open").post("{}".toRequestBody(jsonMedia)).build())
        return parseOpenChat(res)
    }

    fun renameChat(chatId: String, title: String) {
        val body = JSONObject().put("title", title).toString().toRequestBody(jsonMedia)
        execJson(reqBuilder("/api/v1/chats/$chatId").patch(body).build())
    }

    fun deleteChat(chatId: String) {
        execJson(reqBuilder("/api/v1/chats/$chatId").delete().build())
    }

    fun setModel(chatId: String, modelId: String) {
        val body = JSONObject().put("model", modelId).toString().toRequestBody(jsonMedia)
        execJson(reqBuilder("/api/v1/chats/$chatId/model").post(body).build())
    }

    fun uploadAttachment(chatId: String, filename: String, bytes: ByteArray, mimeType: String): String {
        val part = bytes.toRequestBody(mimeType.toMediaType())
        val multi = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", filename, part)
            .build()
        val res = execJson(reqBuilder("/api/v1/chats/$chatId/attachments").post(multi).build())
        return res.optString("name", filename)
    }

    fun startTurn(chatId: String, text: String, model: String?, attachments: List<String>) {
        val obj = JSONObject().put("text", text)
        if (!model.isNullOrBlank()) obj.put("model", model)
        obj.put("attachments", JSONArray(attachments))
        execJson(reqBuilder("/api/v1/chats/$chatId/turn").post(obj.toString().toRequestBody(jsonMedia)).build())
    }

    fun stopTurn(chatId: String) {
        execJson(reqBuilder("/api/v1/chats/$chatId/stop").post("{}".toRequestBody(jsonMedia)).build())
    }

    fun answerPermission(chatId: String, reqId: String, optionId: String?, optionName: String) {
        val obj = JSONObject()
            .put("id", reqId)
            .put("option_id", optionId)
            .put("option_name", optionName)
        execJson(reqBuilder("/api/v1/chats/$chatId/permission").post(obj.toString().toRequestBody(jsonMedia)).build())
    }

    fun listFiles(chatId: String): List<ProjectFileEntry> {
        val res = execJson(reqBuilder("/api/v1/chats/$chatId/files").get().build())
        return parseFiles(res.optJSONArray("files"))
    }

    fun downloadFileTo(chatId: String, relPath: String, out: OutputStream) {
        val encoded = URLEncoder.encode(relPath, "UTF-8")
        val req = reqBuilder("/api/v1/chats/$chatId/files/download?path=$encoded").get().build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw ApiException(resp.code, "Could not download file (HTTP ${resp.code})")
            val body = resp.body ?: throw IOException("Empty file response")
            body.byteStream().use { inp -> inp.copyTo(out) }
        }
    }

    fun shutdown() {
        runCatching {
            execJson(reqBuilder("/api/v1/session/shutdown").post("{}".toRequestBody(jsonMedia)).build())
        }
    }

    fun connectWebSocket(
        onEvent: (AgentEvent) -> Unit,
        onClosed: (String?) -> Unit,
    ): WebSocket {
        val wsUrl = baseUrl.replaceFirst("https://", "wss://").replaceFirst("http://", "ws://") +
            "/api/v1/ws?token=${URLEncoder.encode(pairing.token, "UTF-8")}"
        val req = Request.Builder().url(wsUrl).build()
        return http.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val obj = runCatching { JSONObject(text) }.getOrNull() ?: return
                    if (obj.optString("t") == "ping") return
                    AgentEventParser.parseObject(obj)?.let(onEvent)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    onClosed(reason.takeIf { it.isNotBlank() })
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    onClosed(t.message ?: "Connection closed")
                }
            },
        )
    }

    // ---- Terminal Mode API ---------------------------------------------------------------

    fun openTerminalSession(
        pat: String,
        accountId: String,
        dataRepo: String,
        runWithoutAsking: Boolean = true,
        agent: String = "agy",
        teammate: String = "",
        theme: String? = null,
    ): TerminalSessionResult {
        val body = JSONObject()
            .put("github_pat", pat)
            .put("account_id", accountId)
            .put("data_repo", dataRepo)
            .put("run_without_asking", runWithoutAsking)
            .put("agent", agent)
            .put("teammate", teammate)
            .apply { if (theme != null) put("theme", theme) }
            .toString()
            .toRequestBody(jsonMedia)
        val res = execJson(reqBuilder("/api/v1/term/session").post(body).build())
        return parseTerminalSession(res)
    }

    fun testProviderKeyOnBackend(providerId: String, apiKey: String): KeyTestResult {
        val body = JSONObject()
            .put("provider_id", providerId)
            .put("api_key", apiKey)
            .toString()
            .toRequestBody(jsonMedia)
        val res = execJson(reqBuilder("/api/v1/providers/test").post(body).build())
        return KeyTestResult(
            ok = res.optBoolean("ok", false),
            message = res.optString("message", "Tested."),
        )
    }

    fun pushProviderKeysToBackend(keys: Map<String, String>): JSONObject {
        val obj = JSONObject()
        keys.forEach { (k, v) -> obj.put(k, v) }
        val body = JSONObject().put("keys", obj).toString().toRequestBody(jsonMedia)
        return execJson(reqBuilder("/api/v1/term/keys").post(body).build())
    }

    fun updateTerminalConfig(runWithoutAsking: Boolean? = null, agent: String? = null, theme: String? = null): JSONObject {
        val obj = JSONObject()
        if (runWithoutAsking != null) obj.put("run_without_asking", runWithoutAsking)
        if (agent != null) obj.put("agent", agent)
        if (theme != null) obj.put("theme", theme)
        return execJson(reqBuilder("/api/v1/term/config").post(obj.toString().toRequestBody(jsonMedia)).build())
    }

    fun termPersistStatus(refresh: Boolean = false): TerminalSessionResult {
        val path = if (refresh) "/api/v1/term/persist?refresh=true" else "/api/v1/term/persist"
        return parseTerminalSession(execJson(reqBuilder(path).get().build()))
    }

    fun saveTerminalStateNow(): Map<String, String> {
        val res = execJson(reqBuilder("/api/v1/term/persist/save").post("{}".toRequestBody(jsonMedia)).build())
        val saved = res.optJSONObject("saved") ?: return emptyMap()
        return saved.keys().asSequence().associateWith { saved.optString(it) }
    }

    fun termStart(cols: Int, rows: Int, restart: Boolean = false, agent: String? = null): JSONObject {
        val bodyObj = JSONObject()
            .put("cols", cols)
            .put("rows", rows)
            .put("restart", restart)
        if (agent != null) bodyObj.put("agent", agent)
        val body = bodyObj.toString()
            .toRequestBody(jsonMedia)
        return execJson(reqBuilder("/api/v1/term/start").post(body).build())
    }

    fun termStatus(): JSONObject =
        execJson(reqBuilder("/api/v1/term/status").get().build())

    fun freellmStatus(): JSONObject =
        execJson(reqBuilder("/api/v1/freellm/status").get().build())

    fun termHistory(lines: Int = 2000): List<String> {
        val res = execJson(reqBuilder("/api/v1/term/history?lines=$lines").get().build())
        val arr = res.optJSONArray("lines") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optString(it, null) }
    }

    fun termStop() {
        execJson(reqBuilder("/api/v1/term/stop").post("{}".toRequestBody(jsonMedia)).build())
    }

    fun uploadTerminalFile(filename: String, bytes: ByteArray, mimeType: String, typePath: Boolean = true): TerminalUploadResult {
        val part = bytes.toRequestBody(mimeType.toMediaType())
        val multi = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", filename, part)
            .build()
        val res = execJson(reqBuilder("/api/v1/term/upload?type=$typePath").post(multi).build())
        return TerminalUploadResult(
            path = res.optString("path"),
            name = res.optString("name", filename),
            sizeBytes = res.optLong("size", bytes.size.toLong()),
            typed = res.optBoolean("typed", false),
        )
    }

    fun listTerminalFiles(relPath: String = ""): TerminalFilesListing {
        val encoded = URLEncoder.encode(relPath, "UTF-8")
        val res = execJson(reqBuilder("/api/v1/term/files?path=$encoded").get().build())
        val arr = res.optJSONArray("items") ?: JSONArray()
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
        return TerminalFilesListing(
            root = res.optString("root"),
            path = res.optString("path"),
            items = items,
        )
    }

    fun downloadTerminalFileTo(relPath: String, out: OutputStream) {
        val encoded = URLEncoder.encode(relPath, "UTF-8")
        val req = reqBuilder("/api/v1/term/files/download?path=$encoded").get().build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw ApiException(resp.code, "Could not download file (HTTP ${resp.code})")
            val body = resp.body ?: throw IOException("Empty file response")
            body.byteStream().use { inp -> inp.copyTo(out) }
        }
    }

    fun readTerminalFile(relPath: String): TerminalFilePreview {
        val encoded = URLEncoder.encode(relPath, "UTF-8")
        val res = execJson(reqBuilder("/api/v1/term/files/read?path=$encoded").get().build())
        return TerminalFilePreview(
            path = res.optString("path", relPath),
            name = res.optString("name", relPath.substringAfterLast('/')),
            sizeBytes = res.optLong("size", 0L),
            mtimeSec = res.optLong("mtime", 0L),
            truncated = res.optBoolean("truncated", false),
            content = res.optString("content"),
        )
    }

    fun getUploadOffset(uploadId: String): Long {
        val enc = URLEncoder.encode(uploadId, "UTF-8")
        val res = execJson(reqBuilder("/api/v1/term/upload/status?upload_id=$enc").get().build())
        return res.optLong("offset", 0L)
    }

    fun uploadTerminalChunk(
        uploadId: String,
        filename: String,
        offset: Long,
        total: Long,
        chunk: ByteArray,
        length: Int = chunk.size,
        typePath: Boolean = true,
    ): TerminalChunkUploadResult {
        val encId = URLEncoder.encode(uploadId, "UTF-8")
        val encName = URLEncoder.encode(filename, "UTF-8")
        val path = "/api/v1/term/upload/chunk?upload_id=$encId&filename=$encName&offset=$offset&total=$total&type=$typePath"
        val body = chunk.toRequestBody("application/octet-stream".toMediaType(), 0, length)
        val res = execJson(reqBuilder(path).post(body).build())
        return TerminalChunkUploadResult(
            complete = res.optBoolean("complete", false),
            received = res.optLong("received", 0L),
            path = res.optString("path"),
            name = res.optString("name", filename),
            sizeBytes = res.optLong("size", total),
            typed = res.optBoolean("typed", false),
        )
    }

    /**
     * Streams download from `startByte` using HTTP Range when > 0. Returns `(isPartial206, totalExpectedBytesOrMinusOne)`.
     */
    fun downloadTerminalFileRange(
        relPath: String,
        startByte: Long,
        out: OutputStream,
        onBytes: (Int) -> Unit = {},
    ): Pair<Boolean, Long> {
        val encoded = URLEncoder.encode(relPath, "UTF-8")
        val rb = reqBuilder("/api/v1/term/files/download?path=$encoded").get()
        if (startByte > 0L) {
            rb.header("Range", "bytes=$startByte-")
        }
        http.newCall(rb.build()).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 206) {
                throw ApiException(resp.code, "Could not download file (HTTP ${resp.code})")
            }
            val body = resp.body ?: throw IOException("Empty file response")
            val isPartial = resp.code == 206
            val totalBytes = parseContentRangeTotal(resp.header("Content-Range"))
                ?: body.contentLength().takeIf { it >= 0L }?.let { if (isPartial) startByte + it else it }
                ?: -1L
            val buf = ByteArray(64 * 1024)
            body.byteStream().use { inp ->
                while (true) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    if (n > 0) {
                        out.write(buf, 0, n)
                        onBytes(n)
                    }
                }
            }
            return isPartial to totalBytes
        }
    }

    private fun parseContentRangeTotal(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val slash = header.lastIndexOf('/')
        if (slash < 0) return null
        return header.substring(slash + 1).trim().toLongOrNull()
    }

    fun connectTerminalWebSocket(
        cols: Int,
        rows: Int,
        since: Long? = null,
        compress: Boolean = true,
        onBytes: (ByteArray) -> Unit,
        onText: (String) -> Unit,
        onClosed: (String?) -> Unit,
    ): WebSocket {
        val wsUrl = TerminalProtocol.buildWsUrl(baseUrl, pairing.token, cols, rows, since, compress = compress)
        val req = Request.Builder().url(wsUrl).build()
        return http.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    onBytes(bytes.toByteArray())
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    onText(text)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    onClosed(reason.takeIf { it.isNotBlank() })
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    onClosed(t.message ?: "Connection closed")
                }
            },
        )
    }

    private fun parseTerminalSession(res: JSONObject): TerminalSessionResult {
        val restObj = res.optJSONObject("restored") ?: JSONObject()
        val restored = restObj.keys().asSequence().associateWith { restObj.optInt(it, 0) }
        val savedObj = res.optJSONObject("last_saved") ?: JSONObject()
        val lastSaved = savedObj.keys().asSequence().associateWith { savedObj.optLong(it, 0L) }
        val peersArr = res.optJSONArray("peers") ?: JSONArray()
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
        val confArr = res.optJSONArray("conflicts") ?: JSONArray()
        val conflicts = (0 until confArr.length()).mapNotNull { i ->
            confArr.optString(i).takeIf { it.isNotBlank() }
        }
        return TerminalSessionResult(
            restored = restored,
            lastSaved = lastSaved,
            lastError = res.optString("last_error"),
            hasCredentials = res.optBoolean("has_credentials", false),
            workdir = res.optString("workdir"),
            agent = res.optString("agent", "agy").ifBlank { "agy" },
            peers = peers,
            conflicts = conflicts,
            syncRev = res.optInt("sync_rev", 0),
            teammate = res.optString("teammate"),
        )
    }

    private fun parseOpenChat(res: JSONObject): OpenChatResult {
        val evArr = res.optJSONArray("events") ?: JSONArray()
        val evs = (0 until evArr.length()).mapNotNull { i ->
            evArr.optJSONObject(i)?.let { AgentEventParser.parseObject(it) }
        }
        return OpenChatResult(
            chatId = res.getString("chat_id"),
            title = res.optString("title", "New chat"),
            model = res.optString("model"),
            models = parseModels(res.optJSONArray("models")),
            events = evs,
            files = parseFiles(res.optJSONArray("files")),
        )
    }

    private fun parseModels(arr: JSONArray?): List<ModelInfo> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let {
                val id = it.optString("id")
                if (id.isNotBlank()) ModelInfo(id, it.optString("name", id), it.optString("description")) else null
            }
        }
    }

    private fun parseFiles(arr: JSONArray?): List<ProjectFileEntry> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let {
                ProjectFileEntry(it.optString("path"), it.optLong("size", 0L))
            }
        }
    }
}
