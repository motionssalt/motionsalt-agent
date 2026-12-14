package com.motionsalt.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalKeysTest {
    @Test
    fun encodesEscTabShiftTabAndArrowsInBothModes() {
        assertEquals("\u001b", TerminalKeys.encodeKey(TerminalKey.ESC))
        assertEquals("\t", TerminalKeys.encodeKey(TerminalKey.TAB))
        assertEquals("\u001b[Z", TerminalKeys.encodeKey(TerminalKey.SHIFT_TAB))
        assertEquals("\r", TerminalKeys.encodeKey(TerminalKey.ENTER))

        val normal = TerminalModes(applicationCursor = false)
        assertEquals("\u001b[A", TerminalKeys.encodeKey(TerminalKey.UP, normal))
        assertEquals("\u001b[B", TerminalKeys.encodeKey(TerminalKey.DOWN, normal))
        assertEquals("\u001b[C", TerminalKeys.encodeKey(TerminalKey.RIGHT, normal))
        assertEquals("\u001b[D", TerminalKeys.encodeKey(TerminalKey.LEFT, normal))
        assertEquals("\u001b[H", TerminalKeys.encodeKey(TerminalKey.HOME, normal))
        assertEquals("\u001b[F", TerminalKeys.encodeKey(TerminalKey.END, normal))

        val appCursor = TerminalModes(applicationCursor = true)
        assertEquals("\u001bOA", TerminalKeys.encodeKey(TerminalKey.UP, appCursor))
        assertEquals("\u001bOB", TerminalKeys.encodeKey(TerminalKey.DOWN, appCursor))
        assertEquals("\u001bOC", TerminalKeys.encodeKey(TerminalKey.RIGHT, appCursor))
        assertEquals("\u001bOD", TerminalKeys.encodeKey(TerminalKey.LEFT, appCursor))
        assertEquals("\u001bOH", TerminalKeys.encodeKey(TerminalKey.HOME, appCursor))
        assertEquals("\u001bOF", TerminalKeys.encodeKey(TerminalKey.END, appCursor))

        assertEquals("\u001b[5~", TerminalKeys.encodeKey(TerminalKey.PAGE_UP))
        assertEquals("\u001b[6~", TerminalKeys.encodeKey(TerminalKey.PAGE_DOWN))
        assertEquals("\u001b[1;5A", TerminalKeys.encodeKey(TerminalKey.UP, normal, ctrl = true))
        assertEquals("\u001b[1;3C", TerminalKeys.encodeKey(TerminalKey.RIGHT, normal, alt = true))
    }

    @Test
    fun encodesCtrlAndAltModifiers() {
        assertEquals("\u0003", TerminalKeys.encodeCtrlChar('c'))
        assertEquals("\u0003", TerminalKeys.encodeCtrlChar('C'))
        assertEquals("\u0004", TerminalKeys.encodeCtrlChar('d'))
        assertEquals("\u000c", TerminalKeys.encodeCtrlChar('l'))
        assertEquals("\u001a", TerminalKeys.encodeCtrlChar('z'))
        assertEquals("\u001b", TerminalKeys.encodeCtrlChar('['))
        assertNull(TerminalKeys.encodeCtrlChar('1'))

        assertEquals("\u0003", TerminalKeys.applyModifiers("c", ctrl = true, alt = false))
        assertEquals("\u001bx", TerminalKeys.applyModifiers("x", ctrl = false, alt = true))
        assertEquals("\u001b\u0003", TerminalKeys.applyModifiers("c", ctrl = true, alt = true))
        assertEquals("\u001b[A", TerminalKeys.applyModifiers("\u001b[A", ctrl = true, alt = false))
    }

    @Test
    fun encodesPlainAndBracketedPasteSafely() {
        assertEquals("hello\rworld", TerminalKeys.encodePaste("hello\nworld", bracketedPaste = false))
        assertEquals("a\rb", TerminalKeys.encodePaste("a\r\nb", bracketedPaste = false))
        assertEquals(
            "\u001b[200~line1\nline2\u001b[201~",
            TerminalKeys.encodePaste("line1\n\u001b[201~line2", bracketedPaste = true),
        )
    }

    @Test
    fun validatesExternalUrlsAndExtractsSignInLinks() {
        assertTrue(TerminalKeys.isSafeExternalUrl("https://accounts.google.com/o/oauth2/v2/auth?client_id=1"))
        assertTrue(TerminalKeys.isSafeExternalUrl("http://127.0.0.1:8080/cb"))
        assertFalse(TerminalKeys.isSafeExternalUrl("javascript:alert(1)"))
        assertFalse(TerminalKeys.isSafeExternalUrl("file:///etc/passwd"))
        assertFalse(TerminalKeys.isSafeExternalUrl("intent://foo"))

        val parsed = TerminalKeys.extractSignInUrls(
            """["https://accounts.google.com/o/oauth2/v2/auth?a=1","javascript:alert(1)","https://accounts.google.com/o/oauth2/v2/auth?a=1"]""",
        )
        assertEquals(listOf("https://accounts.google.com/o/oauth2/v2/auth?a=1"), parsed)
    }

    @Test
    fun buildsWsUrlAndParsesControlFrames() {
        val url = TerminalProtocol.buildWsUrl("https://abc.free.pinggy.net/", "tok+1", 92, 34, since = 512)
        assertEquals("wss://abc.free.pinggy.net/api/v1/term/ws?token=tok%2B1&cols=92&rows=34&since=512", url)

        val hello = TerminalProtocol.parseControl(
            """{"t":"hello","alive":true,"pid":42,"seq":512,"replay_bytes":100,"cols":92,"rows":34,"partial":true,"tmux":true}""",
        ) as TermControlEvent.Hello
        assertTrue(hello.alive)
        assertEquals(42, hello.pid)
        assertEquals(512L, hello.seq)
        assertEquals(100, hello.replayBytes)
        assertTrue(hello.partial)
        assertTrue(hello.tmux)

        assertEquals(TermControlEvent.Exit(0), TerminalProtocol.parseControl("""{"t":"exit","code":0}"""))
        assertEquals(TermControlEvent.Overflow, TerminalProtocol.parseControl("""{"t":"overflow"}"""))
        assertEquals(TermControlEvent.Ping, TerminalProtocol.parseControl("""{"t":"ping"}"""))
        val resize = org.json.JSONObject(TerminalProtocol.resizeJson(100, 40))
        assertEquals("resize", resize.getString("t"))
        assertEquals(100, resize.getInt("cols"))
        assertEquals(40, resize.getInt("rows"))
    }
}
