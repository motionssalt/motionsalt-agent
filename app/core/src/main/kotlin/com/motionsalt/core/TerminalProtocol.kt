package com.motionsalt.core

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.util.zip.Inflater

sealed class TermControlEvent {
    data class Hello(
        val alive: Boolean,
        val pid: Int?,
        val seq: Long,
        val replayBytes: Int,
        val cols: Int,
        val rows: Int,
        val partial: Boolean,
        val tmux: Boolean,
        val z: Boolean = false,
    ) : TermControlEvent()

    data class Exit(val code: Int) : TermControlEvent()
    data class Error(val message: String) : TermControlEvent()
    data class Ack(val id: String) : TermControlEvent()
    data object Overflow : TermControlEvent()
    data object Ping : TermControlEvent()
    data class Pong(val ts: Long? = null) : TermControlEvent()
    data class Model(val agent: String, val routedVia: String, val agyModel: String) : TermControlEvent()
}

object TerminalProtocol {
    fun buildWsUrl(
        baseUrl: String,
        token: String,
        cols: Int,
        rows: Int,
        since: Long? = null,
        compress: Boolean = false,
    ): String {
        val wsBase = baseUrl.trimEnd('/')
            .replaceFirst("https://", "wss://")
            .replaceFirst("http://", "ws://")
        val encTok = URLEncoder.encode(token, "UTF-8")
        val safeCols = cols.coerceIn(10, 400)
        val safeRows = rows.coerceIn(3, 200)
        val sincePart = if (since != null && since >= 0) "&since=$since" else ""
        val zPart = if (compress) "&z=1" else ""
        return "$wsBase/api/v1/term/ws?token=$encTok&cols=$safeCols&rows=$safeRows$sincePart$zPart"
    }

    fun decodeFrame(frame: ByteArray, compressedProtocol: Boolean): ByteArray {
        if (!compressedProtocol || frame.isEmpty()) return frame
        return when (frame[0].toInt() and 0xFF) {
            0 -> frame.copyOfRange(1, frame.size)
            1 -> {
                val inf = Inflater()
                try {
                    inf.setInput(frame, 1, frame.size - 1)
                    val out = ByteArrayOutputStream(frame.size * 2)
                    val buf = ByteArray(4096)
                    while (!inf.finished()) {
                        val n = inf.inflate(buf)
                        if (n == 0) {
                            if (inf.needsInput() || inf.needsDictionary()) break
                        } else {
                            out.write(buf, 0, n)
                        }
                    }
                    out.toByteArray()
                } finally {
                    inf.end()
                }
            }
            else -> frame
        }
    }

    fun parseControl(text: String): TermControlEvent? {
        val obj = runCatching { JSONObject(text) }.getOrNull() ?: return null
        return when (obj.optString("t")) {
            "hello" -> TermControlEvent.Hello(
                alive = obj.optBoolean("alive", false),
                pid = if (obj.has("pid") && !obj.isNull("pid")) obj.optInt("pid") else null,
                seq = obj.optLong("seq", 0L),
                replayBytes = obj.optInt("replay_bytes", 0),
                cols = obj.optInt("cols", 80),
                rows = obj.optInt("rows", 24),
                partial = obj.optBoolean("partial", false),
                tmux = obj.optBoolean("tmux", false),
                z = obj.optBoolean("z", false),
            )
            "exit" -> TermControlEvent.Exit(obj.optInt("code", -1))
            "error" -> TermControlEvent.Error(obj.optString("message", "Terminal error"))
            "ack" -> TermControlEvent.Ack(obj.optString("id", ""))
            "overflow" -> TermControlEvent.Overflow
            "ping" -> TermControlEvent.Ping
            "model" -> TermControlEvent.Model(
                agent = obj.optString("agent", "agy"),
                routedVia = obj.optString("routed_via", ""),
                agyModel = obj.optString("agy_model", ""),
            )
            "pong" -> TermControlEvent.Pong(
                ts = if (obj.has("ts") && !obj.isNull("ts")) obj.optLong("ts") else null,
            )
            else -> null
        }
    }

    fun resizeJson(cols: Int, rows: Int): String =
        JSONObject()
            .put("t", "resize")
            .put("cols", cols.coerceIn(10, 400))
            .put("rows", rows.coerceIn(3, 200))
            .toString()

    fun inputJson(data: String): String =
        JSONObject()
            .put("t", "in")
            .put("d", data)
            .toString()

    fun inputWithIdJson(id: String, data: String, enter: Boolean = false): String =
        JSONObject()
            .put("t", "in")
            .put("id", id)
            .put("d", data)
            .put("enter", enter)
            .toString()

    fun pingJson(tsMs: Long): String =
        JSONObject()
            .put("t", "ping")
            .put("ts", tsMs)
            .toString()
}
