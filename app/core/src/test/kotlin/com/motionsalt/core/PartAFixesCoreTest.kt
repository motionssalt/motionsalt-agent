package com.motionsalt.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PartAFixesCoreTest {

    // A1: Back navigation hierarchy
    @Test
    fun resolveBackHandlesOverlaysBrowserHistoryMinimizeAndHome() {
        assertEquals(
            BackOutcome.ClosePopup,
            SessionNavigation.resolveBack(
                hasOpenOverlay = true, browserVisible = true, browserHasPopup = true,
                browserCanGoBack = true, browserIsSignIn = false, isHomeRoute = false,
            ),
        )
        assertEquals(
            BackOutcome.BrowserGoBack,
            SessionNavigation.resolveBack(
                hasOpenOverlay = false, browserVisible = true, browserHasPopup = false,
                browserCanGoBack = true, browserIsSignIn = false, isHomeRoute = false,
            ),
        )
        assertEquals(
            BackOutcome.CancelSignIn,
            SessionNavigation.resolveBack(
                hasOpenOverlay = false, browserVisible = true, browserHasPopup = false,
                browserCanGoBack = false, browserIsSignIn = true, isHomeRoute = true,
            ),
        )
        assertEquals(
            BackOutcome.MinimizeBrowser,
            SessionNavigation.resolveBack(
                hasOpenOverlay = false, browserVisible = true, browserHasPopup = false,
                browserCanGoBack = false, browserIsSignIn = false, isHomeRoute = false,
            ),
        )
        assertEquals(
            BackOutcome.CloseOverlay,
            SessionNavigation.resolveBack(
                hasOpenOverlay = true, browserVisible = false, browserHasPopup = false,
                browserCanGoBack = false, browserIsSignIn = false, isHomeRoute = false,
            ),
        )
        assertEquals(
            BackOutcome.PopRoute,
            SessionNavigation.resolveBack(
                hasOpenOverlay = false, browserVisible = false, browserHasPopup = false,
                browserCanGoBack = false, browserIsSignIn = false, isHomeRoute = false,
            ),
        )
        assertEquals(
            BackOutcome.MoveTaskToBack,
            SessionNavigation.resolveBack(
                hasOpenOverlay = false, browserVisible = false, browserHasPopup = false,
                browserCanGoBack = false, browserIsSignIn = false, isHomeRoute = true,
            ),
        )
    }

    // A3: Minimize/restore bars
    @Test
    fun minimizedBarVisibilityRules() {
        assertTrue(SessionNavigation.showMinimizedColabBar(hasColabWebView = true, browserVisible = false))
        assertFalse(SessionNavigation.showMinimizedColabBar(hasColabWebView = true, browserVisible = true))
        assertFalse(SessionNavigation.showMinimizedColabBar(hasColabWebView = false, browserVisible = false))

        assertTrue(SessionNavigation.showMinimizedTerminalBar(hasLiveTerminal = true, terminalRouteVisible = false, browserVisible = false))
        assertTrue(SessionNavigation.showMinimizedTerminalBar(hasLiveTerminal = true, terminalRouteVisible = true, browserVisible = true))
        assertFalse(SessionNavigation.showMinimizedTerminalBar(hasLiveTerminal = true, terminalRouteVisible = true, browserVisible = false))
        assertFalse(SessionNavigation.showMinimizedTerminalBar(hasLiveTerminal = false, terminalRouteVisible = false, browserVisible = false))
    }

    // A4: Merging remote tmux capture-pane history
    @Test
    fun transcriptMergeHistoryPrependsWithoutDuplicates() {
        val buf = TerminalTranscriptBuffer(maxLines = 500)
        buf.appendOutput("live line 1\nlive line 2\n".toByteArray())
        buf.mergeHistoryLines(listOf("old line 1", "old line 2", "live line 1"))
        val all = buf.snapshotLines()
        assertEquals(listOf("old line 1", "old line 2", "live line 1", "live line 2"), all)
    }

    // A6: Agent finished / waiting for input notifications + AlertTarget.Terminal
    @Test
    fun notificationDetectorEmitsWaitingFinishedAndRespectsCooldown() {
        val det = AgentNotificationDetector(idleFinishMs = 3000L, cooldownMs = 10_000L)
        assertEquals(AlertTarget.Terminal, AlertTarget.decode("terminal"))

        val w = det.onOutput("Do you want to run this command? [y/N]".toByteArray(), nowMs = 1000L, agentLabel = "OpenCode")
        assertNotNull(w)
        assertEquals(AgentAlertKind.WaitingForInput, w!!.kind)
        // Cooldown prevents immediate duplicate
        assertNull(det.onOutput("Proceed? [y/N]".toByteArray(), nowMs = 2000L, agentLabel = "OpenCode"))

        val longOutput = "Writing files and running unit tests across all modules cleanly now. ".repeat(3)
        assertNull(det.onOutput(longOutput.toByteArray(), nowMs = 20_000L, agentLabel = "OpenCode"))
        assertNull(det.onTick(nowMs = 21_500L, agentLabel = "OpenCode"))
        val done = det.onTick(nowMs = 24_000L, agentLabel = "OpenCode")
        assertNotNull(done)
        assertEquals(AgentAlertKind.AgentFinished, done!!.kind)

        val osc = det.onOscNotify("OpenCode", "Waiting for approval", nowMs = 40_000L)
        assertNotNull(osc)
        assertEquals(AgentAlertKind.WaitingForInput, osc!!.kind)
    }

    // A7: Model event parsing & display label
    @Test
    fun modelControlEventAndDisplayLabel() {
        val ev = TerminalProtocol.parseControl("""{"t":"model","agent":"opencode","routed_via":"groq/llama-3.3-70b-versatile","agy_model":"gemini-2.5-pro"}""")
        assertTrue(ev is TermControlEvent.Model)
        val m = ev as TermControlEvent.Model
        assertEquals("opencode", m.agent)
        assertEquals("groq/llama-3.3-70b-versatile", m.routedVia)
        assertEquals("gemini-2.5-pro", m.agyModel)

        assertEquals("Now using: groq/llama-3.3-70b-versatile", AgentNotificationDetector.modelDisplayLabel("opencode", "groq/llama-3.3-70b-versatile", ""))
        assertEquals("Now using: FreeLLMAPI (auto)", AgentNotificationDetector.modelDisplayLabel("opencode", "cache", ""))
        assertEquals("Model: gemini-2.5-pro", AgentNotificationDetector.modelDisplayLabel("agy", "", "gemini-2.5-pro"))
        assertEquals("Model: agy default", AgentNotificationDetector.modelDisplayLabel("agy", "", ""))
    }
}
