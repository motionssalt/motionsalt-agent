package com.motionsalt.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater

class PartACoreTest {
    @Test
    fun composeSubmitUsesBracketedPasteThenEnter() {
        val submit = TerminalKeys.encodeComposeSubmit("line1\nline2\u001b[201~", bracketedPaste = true)
        assertEquals("\u001b[200~line1\nline2\u001b[201~", submit.pastePayload)
        assertEquals("\r", submit.enterPayload)
    }

    @Test
    fun compressedFrameDecodingAndControlEventsWork() {
        val url = TerminalProtocol.buildWsUrl("https://host.example", "tok", 80, 24, since = 100L, compress = true)
        assertTrue(url.contains("&since=100&z=1"))

        val raw = "raw output".toByteArray()
        assertEquals("raw output", TerminalProtocol.decodeFrame(byteArrayOf(0) + raw, compressedProtocol = true).toString(Charsets.UTF_8))

        val big = ("hello compressed world! ".repeat(30)).toByteArray()
        val deflater = Deflater()
        deflater.setInput(big)
        deflater.finish()
        val compOut = ByteArrayOutputStream()
        val buf = ByteArray(256)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            compOut.write(buf, 0, n)
        }
        deflater.end()
        val framed = byteArrayOf(1) + compOut.toByteArray()
        assertEquals(big.toString(Charsets.UTF_8), TerminalProtocol.decodeFrame(framed, compressedProtocol = true).toString(Charsets.UTF_8))

        val ack = TerminalProtocol.parseControl("""{"t":"ack","id":"m-123"}""")
        assertEquals(TermControlEvent.Ack("m-123"), ack)

        val pong = TerminalProtocol.parseControl("""{"t":"pong","ts":999888}""")
        assertEquals(TermControlEvent.Pong(999888L), pong)
    }

    @Test
    fun sendQueuePersistsRestoresAndDeduplicates() {
        val q = TerminalSendQueue()
        val a = q.enqueue("first prompt", nowMs = 1000L, id = "id-1")
        val b = q.enqueue("second prompt", nowMs = 2000L, id = "id-2")

        assertEquals(a.id, q.nextPending()?.id)
        assertTrue(q.markSending("id-1"))
        // Single-flight: nothing else starts while id-1 is Sending
        assertNull(q.nextPending())

        // Simulated socket drop resets Sending -> Queued with the SAME id
        q.resetSendingToQueued()
        assertEquals("id-1", q.nextPending()?.id)

        assertTrue(q.markSending("id-1"))
        assertTrue(q.markAcked("id-1"))
        assertTrue(q.wasAcked("id-1"))
        assertEquals("id-2", q.nextPending()?.id)

        // Simulate app restart via JSON serialization
        val saved = q.toJson()
        val restored = TerminalSendQueue()
        restored.loadJson(saved)
        assertTrue(restored.wasAcked("id-1"))
        assertEquals(1, restored.snapshot().size)
        assertEquals(b.id, restored.nextPending()?.id)

        // Cancel remaining
        assertTrue(restored.cancel("id-2"))
        assertNull(restored.nextPending())
    }

    @Test
    fun transcriptBufferStripsAnsiDeduplicatesAndSearchesLocally() {
        val buf = TerminalTranscriptBuffer(maxLines = 100)
        buf.appendUserPrompt("fix the build")
        buf.appendOutput("\u001b[?1049h\u001b[2J\u001b[H\u001b[32mRunning tests...\u001b[0m\r\n".toByteArray())
        // Duplicate redraw frame of same line is deduplicated
        buf.appendOutput("\u001b[H\u001b[32mRunning tests...\u001b[0m\r\n".toByteArray())
        buf.appendOutput("Passed 42 tests\r\n".toByteArray())

        val lines = buf.snapshotLines()
        assertEquals(listOf("[You] fix the build", "Running tests...", "Passed 42 tests"), lines)
        assertEquals(listOf(2), buf.search("42 tests"))

        val reloaded = TerminalTranscriptBuffer()
        reloaded.loadJson(buf.toJson())
        assertEquals(lines, reloaded.snapshotLines())
    }
}
