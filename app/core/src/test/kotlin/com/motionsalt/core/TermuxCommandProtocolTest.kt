package com.motionsalt.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TermuxCommandProtocolTest {
    @Test
    fun parsesValidMsaCodeFromStdout() {
        val p = Pairing("http://127.0.0.1:8765", "tok_local_1234", "termux-abcd1234")
        val code = Protocol.encode(p)
        val out = TermuxCommandProtocol.parseRunResult(
            exitCode = 0,
            stdout = "Starting host...\n$code\n",
            stderr = "",
            errCode = 0,
            errMsg = null,
        )
        assertEquals(code, out.code)
        assertNull(out.errorMessage)
        assertTrue(TermuxCommandProtocol.isLoopbackUrl(code))
        assertTrue(TermuxCommandProtocol.isLoopbackUrl("http://127.0.0.1:8765"))
        assertTrue(TermuxCommandProtocol.isLoopbackUrl("http://localhost:8000"))
        assertFalse(TermuxCommandProtocol.isLoopbackUrl("https://abc.trycloudflare.com"))
    }

    @Test
    fun surfacesStderrAndErrMsgOnFailure() {
        val errOut = TermuxCommandProtocol.parseRunResult(
            exitCode = 1,
            stdout = "",
            stderr = "pkg: unable to locate package",
            errCode = 0,
            errMsg = null,
        )
        assertNull(errOut.code)
        assertTrue(errOut.errorMessage!!.contains("exit 1"))
        assertTrue(errOut.errorMessage!!.contains("unable to locate package"))

        val pluginErr = TermuxCommandProtocol.parseRunResult(
            exitCode = 0,
            stdout = "",
            stderr = "",
            errCode = 2,
            errMsg = "allow-external-apps property is not set to true",
        )
        assertNull(pluginErr.code)
        assertTrue(pluginErr.errorMessage!!.contains("allow-external-apps"))
    }

    @Test
    fun buildRunHostScriptCoversQuickStartAndUpdate() {
        val quick = TermuxCommandProtocol.buildRunHostScript(update = false)
        assertTrue(quick.contains("agyhost.local_host"))
        assertTrue(quick.contains("termux_start.sh"))
        assertTrue(quick.contains("--no-open"))

        val upd = TermuxCommandProtocol.buildRunHostScript(update = true)
        assertTrue(upd.contains("--update --no-open"))
    }
}
