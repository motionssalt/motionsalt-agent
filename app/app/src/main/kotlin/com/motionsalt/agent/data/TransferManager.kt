package com.motionsalt.agent.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class TransferDirection {
    Upload,
    Download,
}

enum class TransferStatus {
    Queued,
    Running,
    Retrying,
    Completed,
    Failed,
    Cancelled,
}

data class TransferItem(
    val id: String,
    val name: String,
    val direction: TransferDirection,
    val bytesDone: Long = 0L,
    val totalBytes: Long = -1L,
    val status: TransferStatus = TransferStatus.Queued,
    val errorMessage: String? = null,
    val resultPath: String? = null,
) {
    val progressFraction: Float?
        get() = if (totalBytes > 0L) (bytesDone.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else null
}

/**
 * Background resumable upload & download manager.
 * Runs in an application-lifetime IO scope, streams chunks without loading whole files into RAM,
 * resumes from exact server/local byte offsets after network drops, and never blocks the UI.
 */
class TransferManager(
    private val tempDir: File,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val chunkSize: Int = 256 * 1024,
    private val maxAutoRetries: Int = 6,
    private val retryDelayMs: (Int) -> Long = { attempt -> (1000L * (1 shl (attempt - 1).coerceAtMost(4))).coerceAtMost(15000L) },
) {
    private val _transfers = MutableStateFlow<List<TransferItem>>(emptyList())
    val transfers: StateFlow<List<TransferItem>> = _transfers.asStateFlow()

    private val jobs = ConcurrentHashMap<String, Job>()

    @Volatile
    private var currentClient: AgentApiClient? = null

    init {
        tempDir.mkdirs()
    }

    fun setClient(client: AgentApiClient?) {
        currentClient = client
    }

    fun startUpload(
        filename: String,
        totalBytes: Long,
        openStream: () -> InputStream?,
        typePath: Boolean = true,
        onComplete: (TerminalChunkUploadResult) -> Unit = {},
    ): String {
        val id = "up_${UUID.randomUUID().toString().replace("-", "").take(20)}"
        val item = TransferItem(
            id = id,
            name = filename,
            direction = TransferDirection.Upload,
            bytesDone = 0L,
            totalBytes = totalBytes,
            status = TransferStatus.Queued,
        )
        upsert(item)
        val job = scope.launch {
            runUpload(id, filename, totalBytes, openStream, typePath, onComplete)
        }
        jobs[id] = job
        return id
    }

    fun startDownload(
        relPath: String,
        displayName: String,
        openDestination: () -> OutputStream?,
        onComplete: (Boolean, String) -> Unit = { _, _ -> },
    ): String {
        val id = "dl_${UUID.randomUUID().toString().replace("-", "").take(20)}"
        val item = TransferItem(
            id = id,
            name = displayName,
            direction = TransferDirection.Download,
            bytesDone = 0L,
            totalBytes = -1L,
            status = TransferStatus.Queued,
        )
        upsert(item)
        val job = scope.launch {
            runDownload(id, relPath, displayName, openDestination, onComplete)
        }
        jobs[id] = job
        return id
    }

    fun cancel(id: String) {
        jobs.remove(id)?.cancel()
        update(id) { it.copy(status = TransferStatus.Cancelled, errorMessage = "Cancelled") }
    }

    fun dismiss(id: String) {
        jobs.remove(id)?.cancel()
        _transfers.update { list -> list.filterNot { it.id == id } }
    }

    private suspend fun runUpload(
        id: String,
        filename: String,
        totalBytes: Long,
        openStream: () -> InputStream?,
        typePath: Boolean,
        onComplete: (TerminalChunkUploadResult) -> Unit,
    ) {
        var attempt = 0
        var knownTotal = totalBytes
        try {
            while (scope.isActive) {
                val client = currentClient
                if (client == null) {
                    attempt++
                    if (attempt > maxAutoRetries) {
                        update(id) { it.copy(status = TransferStatus.Failed, errorMessage = "Not connected") }
                        return
                    }
                    update(id) { it.copy(status = TransferStatus.Retrying, errorMessage = "Waiting for connection...") }
                    delay(retryDelayMs(attempt))
                    continue
                }
                try {
                    update(id) { it.copy(status = TransferStatus.Running, errorMessage = null) }
                    val serverOffset = runCatching { client.getUploadOffset(id) }.getOrDefault(0L)
                    openStream()?.use { rawStream ->
                        val resolvedTotal = if (knownTotal >= 0L) knownTotal else {
                            // If provider didn't supply size, fall back cleanly by measuring once into temp file.
                            val staged = File(tempDir, "$id.stage")
                            staged.outputStream().use { out -> rawStream.copyTo(out) }
                            knownTotal = staged.length()
                            staged.inputStream().use { stagedIn ->
                                return@use uploadFromStream(id, client, filename, stagedIn, serverOffset, knownTotal, typePath, onComplete)
                            }
                        }
                        if (knownTotal >= 0L) {
                            uploadFromStream(id, client, filename, rawStream, serverOffset, resolvedTotal, typePath, onComplete)
                            return
                        }
                    } ?: throw IOException("Could not open source file")
                    return
                } catch (c: CancellationException) {
                    throw c
                } catch (e: ApiException) {
                    if (e.statusCode in 400..499 && e.statusCode != 408 && e.statusCode != 429) {
                        update(id) { it.copy(status = TransferStatus.Failed, errorMessage = e.message ?: "Upload rejected") }
                        return
                    }
                    attempt++
                    if (attempt > maxAutoRetries) {
                        update(id) { it.copy(status = TransferStatus.Failed, errorMessage = e.message ?: "Upload failed") }
                        return
                    }
                    update(id) { it.copy(status = TransferStatus.Retrying, errorMessage = "Resuming upload...") }
                    delay(retryDelayMs(attempt))
                } catch (e: IOException) {
                    attempt++
                    if (attempt > maxAutoRetries) {
                        update(id) { it.copy(status = TransferStatus.Failed, errorMessage = e.message ?: "Upload failed") }
                        return
                    }
                    update(id) { it.copy(status = TransferStatus.Retrying, errorMessage = "Connection dropped, resuming...") }
                    delay(retryDelayMs(attempt))
                }
            }
        } finally {
            File(tempDir, "$id.stage").delete()
            jobs.remove(id)
        }
    }

    private fun uploadFromStream(
        id: String,
        client: AgentApiClient,
        filename: String,
        stream: InputStream,
        resumeOffset: Long,
        total: Long,
        typePath: Boolean,
        onComplete: (TerminalChunkUploadResult) -> Unit,
    ) {
        update(id) { it.copy(totalBytes = total, bytesDone = resumeOffset) }
        var offset = 0L
        val skipBuf = ByteArray(16 * 1024)
        while (offset < resumeOffset) {
            val need = minOf(skipBuf.size.toLong(), resumeOffset - offset).toInt()
            val n = stream.read(skipBuf, 0, need)
            if (n <= 0) break
            offset += n
        }
        if (total == 0L) {
            val res = client.uploadTerminalChunk(id, filename, 0L, 0L, ByteArray(0), 0, typePath)
            update(id) { it.copy(bytesDone = 0L, totalBytes = 0L, status = TransferStatus.Completed, resultPath = res.path) }
            onComplete(res)
            return
        }
        val buf = ByteArray(chunkSize)
        while (offset < total) {
            val n = stream.read(buf)
            if (n < 0) break
            if (n == 0) continue
            val res = client.uploadTerminalChunk(id, filename, offset, total, buf, n, typePath)
            offset += n
            update(id) { it.copy(bytesDone = offset, status = TransferStatus.Running) }
            if (res.complete) {
                update(id) {
                    it.copy(
                        bytesDone = total,
                        totalBytes = total,
                        status = TransferStatus.Completed,
                        resultPath = res.path,
                        errorMessage = null,
                    )
                }
                onComplete(res)
                return
            }
        }
    }

    private suspend fun runDownload(
        id: String,
        relPath: String,
        displayName: String,
        openDestination: () -> OutputStream?,
        onComplete: (Boolean, String) -> Unit,
    ) {
        val partFile = File(tempDir, "$id.part")
        var attempt = 0
        try {
            while (scope.isActive) {
                val client = currentClient
                if (client == null) {
                    attempt++
                    if (attempt > maxAutoRetries) {
                        update(id) { it.copy(status = TransferStatus.Failed, errorMessage = "Not connected") }
                        onComplete(false, "Not connected")
                        return
                    }
                    update(id) { it.copy(status = TransferStatus.Retrying, errorMessage = "Waiting for connection...") }
                    delay(retryDelayMs(attempt))
                    continue
                }
                try {
                    update(id) { it.copy(status = TransferStatus.Running, errorMessage = null) }
                    val existingBytes = if (partFile.isFile) partFile.length() else 0L
                    var downloaded = existingBytes
                    var appendMode = existingBytes > 0L
                    // If server returns 200 instead of 206, overwrite from byte 0 cleanly.
                    val tempOut = FileOutputStream(partFile, appendMode)
                    try {
                        val (isPartial, total) = client.downloadTerminalFileRange(relPath, existingBytes, tempOut) { n ->
                            downloaded += n
                            update(id) { it.copy(bytesDone = downloaded) }
                        }
                        if (existingBytes > 0L && !isPartial) {
                            // Server ignored Range (e.g. folder zip); partFile still has full stream if truncated first,
                            // but since we opened append=true, retry cleanly from 0 once if needed.
                            tempOut.close()
                            partFile.delete()
                            val freshOut = FileOutputStream(partFile, false)
                            var freshDone = 0L
                            freshOut.use { f ->
                                val (_, t2) = client.downloadTerminalFileRange(relPath, 0L, f) { n ->
                                    freshDone += n
                                    update(id) { it.copy(bytesDone = freshDone) }
                                }
                                if (t2 > 0L) update(id) { it.copy(totalBytes = t2) }
                            }
                        } else if (total > 0L) {
                            update(id) { it.copy(totalBytes = total) }
                        }
                    } finally {
                        runCatching { tempOut.close() }
                    }
                    val dest = openDestination() ?: throw IOException("Could not open destination")
                    dest.use { out ->
                        partFile.inputStream().use { inp -> inp.copyTo(out) }
                    }
                    val finalSize = partFile.length()
                    update(id) {
                        it.copy(
                            bytesDone = finalSize,
                            totalBytes = if (it.totalBytes > 0L) it.totalBytes else finalSize,
                            status = TransferStatus.Completed,
                            errorMessage = null,
                        )
                    }
                    onComplete(true, "Saved $displayName")
                    return
                } catch (c: CancellationException) {
                    throw c
                } catch (e: ApiException) {
                    if (e.statusCode in 400..499 && e.statusCode != 408 && e.statusCode != 429) {
                        update(id) { it.copy(status = TransferStatus.Failed, errorMessage = e.message ?: "Download failed") }
                        onComplete(false, e.message ?: "Download failed")
                        return
                    }
                    attempt++
                    if (attempt > maxAutoRetries) {
                        update(id) { it.copy(status = TransferStatus.Failed, errorMessage = e.message ?: "Download failed") }
                        onComplete(false, e.message ?: "Download failed")
                        return
                    }
                    update(id) { it.copy(status = TransferStatus.Retrying, errorMessage = "Resuming download...") }
                    delay(retryDelayMs(attempt))
                } catch (e: IOException) {
                    attempt++
                    if (attempt > maxAutoRetries) {
                        update(id) { it.copy(status = TransferStatus.Failed, errorMessage = e.message ?: "Download failed") }
                        onComplete(false, e.message ?: "Download failed")
                        return
                    }
                    update(id) { it.copy(status = TransferStatus.Retrying, errorMessage = "Connection dropped, resuming...") }
                    delay(retryDelayMs(attempt))
                }
            }
        } finally {
            partFile.delete()
            jobs.remove(id)
        }
    }

    private fun upsert(item: TransferItem) {
        _transfers.update { list -> list + item }
    }

    private fun update(id: String, transform: (TransferItem) -> TransferItem) {
        _transfers.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }
}
