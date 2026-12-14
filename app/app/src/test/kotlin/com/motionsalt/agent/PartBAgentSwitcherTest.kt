package com.motionsalt.agent

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.motionsalt.agent.data.AgentApiClient
import com.motionsalt.agent.data.AgentEngine
import com.motionsalt.agent.data.AppPrefs
import com.motionsalt.agent.ui.AgentUiState
import com.motionsalt.agent.ui.TerminalScreenContent
import com.motionsalt.agent.ui.TerminalUiState
import com.motionsalt.agent.ui.theme.MsaTheme
import com.motionsalt.core.Pairing
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-mdpi", application = Application::class)
class PartBAgentSwitcherTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun appPrefsAndApiClientCarryAgentSelection() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val prefs = AppPrefs(ctx)
        assertEquals(AgentEngine.Antigravity.id, prefs.selectedAgent)
        prefs.selectedAgent = AgentEngine.OpenCode.id
        assertEquals(AgentEngine.OpenCode.id, prefs.selectedAgent)

        val bodies = mutableMapOf<String, String>()
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        srv.createContext("/") { ex ->
            bodies[ex.requestURI.path] = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            val b = """{"ok":true,"agent":"opencode","restored":{},"last_saved":{},"workdir":"/content/work"}""".toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        srv.start()
        try {
            val client = AgentApiClient(Pairing("http://127.0.0.1:${srv.address.port}", "tok", "sid"))
            val res = client.openTerminalSession("ghp_pat", "acct", "org/priv", runWithoutAsking = true, agent = "opencode")
            assertEquals("opencode", res.agent)
            assertTrue((bodies["/api/v1/term/session"] ?: "").contains(""""agent":"opencode""""))

            client.updateTerminalConfig(agent = "agy")
            assertTrue((bodies["/api/v1/term/config"] ?: "").contains(""""agent":"agy""""))

            client.termStart(80, 24, restart = true, agent = "opencode")
            assertTrue((bodies["/api/v1/term/start"] ?: "").contains(""""agent":"opencode""""))
        } finally {
            srv.stop(0)
        }
    }

    @Test
    fun terminalMoreMenuSwitchesBetweenAntigravityAndOpenCode() {
        var switchedTo = ""
        rule.setContent {
            MsaTheme {
                TerminalScreenContent(
                    ui = AgentUiState(liveSession = true, selectedAgent = AgentEngine.Antigravity.id),
                    term = TerminalUiState(connected = true),
                    onBackToAccounts = {},
                    onPickAttachments = {},
                    onOpenFiles = {},
                    onShowColab = {},
                    onDisconnect = {},
                    onReconnect = {},
                    onRestartProcess = {},
                    onSaveStateNow = {},
                    onOpenSettings = {},
                    onDismissError = {},
                    onCopyLog = {},
                    onCopySelection = {},
                    onFontDelta = {},
                    onScrollBottom = {},
                    onFocusKeyboard = {},
                    onOpenLink = {},
                    onDismissSignIn = {},
                    onKey = {},
                    onToggleCtrl = {},
                    onToggleAlt = {},
                    onCtrlC = {},
                    onPaste = {},
                    onSwitchAgent = { switchedTo = it },
                    terminalViewport = {},
                )
            }
        }
        rule.onNodeWithContentDescription("More options").performClick()
        rule.onNodeWithText("Switch to OpenCode").assertIsDisplayed().performClick()
        assertEquals(AgentEngine.OpenCode.id, switchedTo)
    }
}
