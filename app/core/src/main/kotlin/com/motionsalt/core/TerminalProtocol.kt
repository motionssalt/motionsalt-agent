package com.motionsalt.core

import org.json.JSONObject
import java.net.URLEncoder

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
    ) : TermControlEvent()

    data class Exit(val code: Int) : TermControlEvent()
    data class Error(val message: String) : TermControlEvent()
    data object Overflow : TermControlEvent()
    data object Ping : TermControlEvent()
    data object Pong : TermControlEvent()
}

object TerminalProtocol {
    fun buildWsUrl(
        baseUrl: String,
        token: String,
        cols: Int,
        rows: Int,
        since: Long? = null,
    ): String {
        val wsBase = baseUrl.trimEnd('/')
            .replaceFirst("https://", "wss://")
            .replaceFirst("http://", "ws://")
        val encTok = URLEncoder.encode(token, "UTF-8")
        val safeCols = cols.coerceIn(10, 400)
        val safeRows = rows.coerceIn(3, 200)
        val sincePart = if (since != null && since >= 0) "&since=$since" else ""
        return "$wsBase/api/v1/term/ws?token=$encTok&cols=$safeCols&rows=$safeRows$sincePart"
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
            )
            "exit" -> TermControlEvent.Exit(obj.optInt("code", -1))
            "error" -> TermControlEvent.Error(obj.optString("message", "Terminal error"))
            "overflow" -> TermControlEvent.Overflow
            "ping" -> TermControlEvent.Ping
            "pong" -> TermControlEvent.Pong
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
}
