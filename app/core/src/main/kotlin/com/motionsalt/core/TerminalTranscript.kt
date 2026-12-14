package com.motionsalt.core

import org.json.JSONArray

/**
 * Strips ANSI/CSI/OSC/control escape sequences and deduplicates full-screen TUI redraw lines
 * into a clean, searchable local transcript stored on the phone.
 */
class TerminalTranscriptBuffer(
    private val maxLines: Int = 5000,
) {
    private val lines = ArrayDeque<String>()
    private val currentLine = StringBuilder()

    @Synchronized
    fun appendUserPrompt(text: String) {
        flushCurrentIfNotBlank()
        val clean = text.trim()
        if (clean.isEmpty()) return
        for (part in clean.lines()) {
            appendLineInternal("[You] $part")
        }
    }

    @Synchronized
    fun appendOutput(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val text = stripAnsiAndNormalize(bytes.toString(Charsets.UTF_8))
        for (ch in text) {
            when (ch) {
                '\n' -> flushCurrentIfNotBlank()
                '\r' -> currentLine.clear()
                else -> currentLine.append(ch)
            }
        }
    }

    @Synchronized
    fun snapshotLines(): List<String> {
        val out = lines.toMutableList()
        val cur = currentLine.toString().trimEnd()
        if (cur.isNotBlank() && !isNoiseOnly(cur) && out.lastOrNull() != cur) {
            out.add(cur)
        }
        return out
    }

    @Synchronized
    fun text(): String = snapshotLines().joinToString("\n")

    @Synchronized
    fun search(query: String): List<Int> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val snap = snapshotLines()
        val matches = ArrayList<Int>()
        for (i in snap.indices) {
            if (snap[i].lowercase().contains(q)) {
                matches.add(i)
            }
        }
        return matches
    }

    @Synchronized
    fun mergeHistoryLines(historyLines: List<String>) {
        if (historyLines.isEmpty()) return
        val cleaned = historyLines
            .map { stripAnsiAndNormalize(it).trimEnd() }
            .filter { it.isNotBlank() && !isNoiseOnly(it) }
        if (cleaned.isEmpty()) return
        val merged = ArrayDeque<String>()
        for (line in cleaned) {
            if (merged.lastOrNull() != line) merged.addLast(line)
        }
        for (line in lines) {
            val tailCount = minOf(8, merged.size)
            var dup = false
            val start = merged.size - tailCount
            var i = 0
            for (m in merged) {
                if (i >= start && m == line) { dup = true; break }
                i++
            }
            if (!dup) merged.addLast(line)
        }
        lines.clear()
        while (merged.size > maxLines) merged.removeFirst()
        lines.addAll(merged)
    }

    fun clear() {
        lines.clear()
        currentLine.clear()
    }

    @Synchronized
    fun toJson(): String = JSONArray(snapshotLines()).toString()

    @Synchronized
    fun loadJson(raw: String) {
        lines.clear()
        currentLine.clear()
        if (raw.isBlank()) return
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return
        for (i in 0 until arr.length()) {
            val line = arr.optString(i, "")
            if (line.isNotBlank()) appendLineInternal(line)
        }
    }

    private fun flushCurrentIfNotBlank() {
        val s = currentLine.toString().trimEnd()
        currentLine.clear()
        if (s.isNotBlank() && !isNoiseOnly(s)) {
            appendLineInternal(s)
        }
    }

    private fun appendLineInternal(line: String) {
        // Deduplicate immediate identical redraws or repeated recent frame headers.
        val tailCount = minOf(8, lines.size)
        for (idx in (lines.size - tailCount) until lines.size) {
            if (lines[idx] == line) return
        }
        if (lines.size >= maxLines) {
            lines.removeFirst()
        }
        lines.addLast(line)
    }

    companion object {
        private val OSC_REGEX = Regex("""\u001b\][^\u0007\u001b]*(?:\u0007|\u001b\\)""")
        private val CSI_CURSOR_MOVE = Regex("""\u001b\[(?:\d*(?:;\d*)?[HfGdABEF]|\?1049[hl]|\?47[hl]|2J|3J|K)""")
        private val CSI_REGEX = Regex("""\u001b\[[0-9;?]*[ -/]*[@-~]""")
        private val ESC_OTHER = Regex("""\u001b[@-_]|\u001b\([A-Z0-9]""")
        private val BOX_OR_SPINNER = Regex("""^[\s─│┌┐└┘├┤┬┴┼━┃┏┓┗┛╭╮╯╰═║╔╗╚╝⠋⠙⠹⠸⠼⠴⠦⠧⠇⠏·•\-_=|*]+$""")

        fun stripAnsiAndNormalize(input: String): String {
            var s = input.replace("\r\n", "\n")
            s = OSC_REGEX.replace(s, "")
            // Turn full-screen cursor positioning into line breaks so TUI columns don't mash together.
            s = CSI_CURSOR_MOVE.replace(s, "\n")
            s = CSI_REGEX.replace(s, "")
            s = ESC_OTHER.replace(s, "")
            val sb = StringBuilder(s.length)
            for (c in s) {
                when {
                    c == '\n' || c == '\r' || c == '\t' -> sb.append(c)
                    c.code >= 0x20 && c.code != 0x7f -> sb.append(c)
                }
            }
            return sb.toString()
        }

        private fun isNoiseOnly(line: String): Boolean =
            line.trim().let { it.isEmpty() || BOX_OR_SPINNER.matches(it) }
    }
}
