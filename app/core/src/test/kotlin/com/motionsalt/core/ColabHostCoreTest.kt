package com.motionsalt.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ColabHostCoreTest {
    @Test
    fun allowListHandlesCountryGoogleDomainsInSignInMode() {
        val allow = ColabHostAllowList()
        assertEquals(
            NavDecision.Allow,
            allow.evaluate("https://accounts.google.com.ng/signin/v2", isMainFrame = true, hasUserGesture = false, mode = ColabAllowMode.SIGN_IN),
        )
        assertEquals(
            NavDecision.Allow,
            allow.evaluate("https://accounts.google.co.uk/ServiceLogin", isMainFrame = true, hasUserGesture = false, mode = ColabAllowMode.SIGN_IN),
        )
        assertTrue(
            allow.evaluate("https://evilgoogle.com/login", isMainFrame = true, hasUserGesture = false, mode = ColabAllowMode.SIGN_IN) is NavDecision.Block,
        )
    }

    @Test
    fun allowListPermitsColabNotebookAndGoogleApiSubhosts() {
        val allow = ColabHostAllowList()
        assertEquals(
            NavDecision.Allow,
            allow.evaluate(COLAB_NOTEBOOK, isMainFrame = true, hasUserGesture = true, mode = ColabAllowMode.COLAB),
        )
        assertEquals(
            NavDecision.Allow,
            allow.evaluate("https://clients6.google.com/batch", isMainFrame = false, hasUserGesture = false, mode = ColabAllowMode.COLAB),
        )
        assertEquals(
            NavDecision.Allow,
            allow.evaluate("https://colab.clients6.google.com/", isMainFrame = false, hasUserGesture = false, mode = ColabAllowMode.COLAB),
        )
        assertEquals(
            NavDecision.Allow,
            allow.evaluate("https://fonts.google.com/", isMainFrame = false, hasUserGesture = false, mode = ColabAllowMode.COLAB),
        )
    }

    @Test
    fun detectorExtractsMsaCardAndDisconnect() {
        val p = Pairing("https://foo.trycloudflare.com", "tok12345", "id1")
        val code = Protocol.encode(p)
        val html = """<section class="msa-card" data-state="connected"><input aria-label="Connection code" value="$code"></section>"""
        val sigs = ColabCardAndStatusDetector.detectSignalsFromHtml(html)
        assertTrue(sigs.any { it is ColabPageSignal.PairingDetected && it.pairing == p })

        val disc = ColabCardAndStatusDetector.detectSignalsFromText("Runtime disconnected due to inactivity")
        assertTrue(disc.any { it is ColabPageSignal.RuntimeDisconnected })
    }

    @Test
    fun signInCompletionDetectorIgnoresInterstitials() {
        assertFalse(ColabSignInCompletionDetector.isSignInCompleteUrl("https://myaccount.google.com/interstitials/birthday?continue=foo"))
        assertTrue(ColabSignInCompletionDetector.isSignInCompleteUrl("https://myaccount.google.com/"))
        assertTrue(ColabSignInCompletionDetector.isSignInCompleteUrl("https://colab.research.google.com/"))
    }
}
