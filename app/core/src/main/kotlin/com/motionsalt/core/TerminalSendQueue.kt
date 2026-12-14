package com.motionsalt.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class SendQueueState {
    Queued,
    Sending,
}

data class QueuedTerminalSend(
    val id: String,
    val text: String,
    val createdAtMs: Long,
    val state: SendQueueState = SendQueueState.Queued,
)

/**
 * Persistent FIFO queue for compose-box submissions with idempotent message IDs.
 * Never sends two items concurrently and never re-sends an already acknowledged ID.
 */
class TerminalSendQueue {
    private val items = mutableListOf<QueuedTerminalSend>()
    private val ackedRing = ArrayDeque<String>()
    private val ackedSet = HashSet<String>()

    @Synchronized
    fun enqueue(text: String, nowMs: Long = System.currentTimeMillis(), id: String = UUID.randomUUID().toString()): QueuedTerminalSend {
        val item = QueuedTerminalSend(id = id, text = text, createdAtMs = nowMs, state = SendQueueState.Queued)
        items.add(item)
        return item
    }

    @Synchronized
    fun snapshot(): List<QueuedTerminalSend> = items.toList()

    @Synchronized
    fun nextPending(): QueuedTerminalSend? {
        if (items.any { it.state == SendQueueState.Sending }) return null
        return items.firstOrNull { it.state == SendQueueState.Queued && it.id !in ackedSet }
    }

    @Synchronized
    fun markSending(id: String): Boolean {
        val idx = items.indexOfFirst { it.id == id }
        if (idx < 0) return false
        items[idx] = items[idx].copy(state = SendQueueState.Sending)
        return true
    }

    @Synchronized
    fun markAcked(id: String): Boolean {
        val removed = items.removeAll { it.id == id }
        if (id.isNotBlank() && id !in ackedSet) {
            if (ackedRing.size >= 512) {
                val old = ackedRing.removeFirst()
                ackedSet.remove(old)
            }
            ackedRing.addLast(id)
            ackedSet.add(id)
        }
        return removed
    }

    @Synchronized
    fun wasAcked(id: String): Boolean = id in ackedSet

    @Synchronized
    fun resetSendingToQueued() {
        for (i in items.indices) {
            if (items[i].state == SendQueueState.Sending) {
                items[i] = items[i].copy(state = SendQueueState.Queued)
            }
        }
    }

    @Synchronized
    fun cancel(id: String): Boolean = items.removeAll { it.id == id }

    @Synchronized
    fun toJson(): String {
        val root = JSONObject()
        val arr = JSONArray()
        for (it in items) {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("text", it.text)
                    .put("created", it.createdAtMs),
            )
        }
        root.put("items", arr)
        root.put("acked", JSONArray(ackedRing.toList()))
        return root.toString()
    }

    @Synchronized
    fun loadJson(raw: String) {
        items.clear()
        ackedRing.clear()
        ackedSet.clear()
        if (raw.isBlank()) return
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val ackArr = root.optJSONArray("acked")
        if (ackArr != null) {
            for (i in 0 until ackArr.length()) {
                val id = ackArr.optString(i, "")
                if (id.isNotBlank() && id !in ackedSet) {
                    ackedRing.addLast(id)
                    ackedSet.add(id)
                }
            }
        }
        val arr = root.optJSONArray("items") ?: return
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id", "")
            val text = o.optString("text", "")
            val created = o.optLong("created", 0L)
            if (id.isNotBlank() && id !in ackedSet) {
                items.add(QueuedTerminalSend(id = id, text = text, createdAtMs = created, state = SendQueueState.Queued))
            }
        }
    }
}
