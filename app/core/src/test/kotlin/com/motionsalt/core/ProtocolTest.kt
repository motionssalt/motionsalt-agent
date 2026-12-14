package com.motionsalt.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ProtocolTest {
    @Test
    fun roundTripPairing() {
        val p = Pairing(url = "https://abc.trycloudflare.com", token = "secret1234", id = "sess1")
        val code = Protocol.encode(p)
        val parsed = Protocol.parse("Code: $code")
        assertEquals(p, parsed)
    }

    @Test
    fun deepLinkExtract() {
        val p = Pairing(url = "https://xyz.trycloudflare.com/", token = "tok9999", id = "s2")
        val code = Protocol.encode(p)
        val parsed = Protocol.parse("motionsalt-agent://connect?code=$code")
        assertEquals("https://xyz.trycloudflare.com", parsed.url)
        assertEquals("tok9999", parsed.token)
        assertEquals("s2", parsed.id)
    }

    @Test
    fun refusesPublicRepoForUserData() {
        assertThrows(IllegalStateException::class.java) {
            DataRepoGuard.requirePrivateTarget(PUBLIC_CODE_REPO, isPrivate = false)
        }
        assertThrows(IllegalStateException::class.java) {
            DataRepoGuard.requirePrivateTarget("motionssalt/some-public-repo", isPrivate = false)
        }
        DataRepoGuard.requirePrivateTarget(DEFAULT_DATA_REPO, isPrivate = true)
    }
}
