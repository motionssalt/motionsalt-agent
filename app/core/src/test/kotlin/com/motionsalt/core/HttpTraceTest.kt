package com.motionsalt.core

import org.junit.Test
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class HttpTraceTest {
    @Test fun cloudflareHtmlErrorIsSummarisedWithCodeAndRay() {
        val html = "<html><head><title>x</title></head><body><h1>Web server returned an unknown error</h1>" +
            "<p>The origin web server returned an invalid or incomplete response to Cloudflare.</p><span>Error code 520</span></body></html>"
        val line = HttpTrace.response("GET", "/api/v1/health", 520, "h2", mapOf("Server" to "cloudflare", "CF-RAY" to "abc-LHR", "Content-Type" to "text/html; charset=UTF-8"), html, 812)
        assertTrue("-> 520 h2 812ms" in line)
        assertTrue("cloudflare-error=520" in line)
        assertTrue("cf-ray=abc-LHR" in line)
        assertTrue("invalid or incomplete response" in line)
        assertFalse("<h1>" in line)
    }

    @Test fun jsonSuccessHasNoBodyAndTokensAreRedacted() {
        val ok = HttpTrace.response("GET", "/api/v1/health?token=secretvalue123", 200, "h2", emptyMap(), "{\"ok\":true}", 5)
        assertFalse("body=" in ok)
        assertFalse("secretvalue123" in ok)
        val failed = HttpTrace.failure("POST", "/api/v1/session/init", java.io.IOException("Bearer abcdefgh12345 reset"), 40)
        assertTrue("IOException" in failed)
        assertFalse("abcdefgh12345" in failed)
    }
}
