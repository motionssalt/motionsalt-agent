package com.motionsalt.core

import org.json.JSONArray
import java.net.URI

enum class TerminalKey {
    ESC,
    TAB,
    SHIFT_TAB,
    UP,
    DOWN,
    LEFT,
    RIGHT,
    HOME,
    END,
    PAGE_UP,
    PAGE_DOWN,
    ENTER,
}

data class TerminalModes(
    val applicationCursor: Boolean = false,
    val bracketedPaste: Boolean = false,
)

object TerminalKeys {
    fun encodeKey(
        key: TerminalKey,
        modes: TerminalModes = TerminalModes(),
        ctrl: Boolean = false,
        alt: Boolean = false,
    ): String {
        val modCode = when {
            ctrl && alt -> 7
            ctrl -> 5
            alt -> 3
            else -> 0
        }
        val base = when (key) {
            TerminalKey.ESC -> "\u001b"
            TerminalKey.TAB -> if (alt) "\u001b\t" else "\t"
            TerminalKey.SHIFT_TAB -> "\u001b[Z"
            TerminalKey.ENTER -> if (alt) "\u001b\r" else "\r"
            TerminalKey.UP -> cursorKey("A", modes.applicationCursor, modCode)
            TerminalKey.DOWN -> cursorKey("B", modes.applicationCursor, modCode)
            TerminalKey.RIGHT -> cursorKey("C", modes.applicationCursor, modCode)
            TerminalKey.LEFT -> cursorKey("D", modes.applicationCursor, modCode)
            TerminalKey.HOME -> cursorKey("H", modes.applicationCursor, modCode)
            TerminalKey.END -> cursorKey("F", modes.applicationCursor, modCode)
            TerminalKey.PAGE_UP -> tildeKey(5, modCode)
            TerminalKey.PAGE_DOWN -> tildeKey(6, modCode)
        }
        return if (alt && key == TerminalKey.ESC) "\u001b\u001b" else base
    }

    private fun cursorKey(letter: String, appCursor: Boolean, modCode: Int): String {
        if (modCode > 0) return "\u001b[1;${modCode}$letter"
        return if (appCursor) "\u001bO$letter" else "\u001b[$letter"
    }

    private fun tildeKey(num: Int, modCode: Int): String {
        return if (modCode > 0) "\u001b[${num};${modCode}~" else "\u001b[${num}~"
    }

    fun encodeCtrlChar(ch: Char): String? {
        return when (ch) {
            in 'a'..'z' -> ((ch.code - 'a'.code) + 1).toChar().toString()
            in 'A'..'Z' -> ((ch.code - 'A'.code) + 1).toChar().toString()
            ' ', '@' -> "\u0000"
            '[' -> "\u001b"
            '\\' -> "\u001c"
            ']' -> "\u001d"
            '^' -> "\u001e"
            '_', '/' -> "\u001f"
            '?' -> "\u007f"
            else -> null
        }
    }

    /** Apply sticky Ctrl / Alt modifiers to input arriving from the soft keyboard or quick keys. */
    fun applyModifiers(input: String, ctrl: Boolean, alt: Boolean): String {
        if (input.isEmpty() || (!ctrl && !alt)) return input
        if (input.length == 1) {
            val ch = input[0]
            val afterCtrl = if (ctrl) (encodeCtrlChar(ch) ?: input) else input
            return if (alt) "\u001b$afterCtrl" else afterCtrl
        }
        return if (alt && !input.startsWith("\u001b")) "\u001b$input" else input
    }

    fun encodePaste(rawText: String, bracketedPaste: Boolean): String {
        if (rawText.isEmpty()) return ""
        val sanitized = rawText.replace("\u001b[201~", "").replace("\u001b[200~", "")
        return if (bracketedPaste) {
            "\u001b[200~${sanitized}\u001b[201~"
        } else {
            sanitized.replace("\r\n", "\r").replace("\n", "\r")
        }
    }

    data class ComposeSubmit(val pastePayload: String, val enterPayload: String)

    /**
     * Encode a compose-box submission as one piece (bracketed paste when enabled, then Enter).
     */
    fun encodeComposeSubmit(rawText: String, bracketedPaste: Boolean = true): ComposeSubmit {
        val paste = encodePaste(rawText, bracketedPaste)
        return ComposeSubmit(pastePayload = paste, enterPayload = "\r")
    }

    fun isSafeExternalUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false
        return !uri.host.isNullOrBlank()
    }

    fun extractSignInUrls(jsonArrayText: String): List<String> {
        val arr = runCatching { JSONArray(jsonArrayText) }.getOrNull() ?: return emptyList()
        val seen = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            val u = arr.optString(i, "").trim()
            if (u.isNotEmpty() && isSafeExternalUrl(u)) {
                seen.add(u)
            }
        }
        return seen.toList()
    }
}
