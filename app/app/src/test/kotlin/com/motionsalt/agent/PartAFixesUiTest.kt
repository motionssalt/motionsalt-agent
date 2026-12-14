package com.motionsalt.agent

import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.motionsalt.agent.data.AgentEngine
import com.motionsalt.agent.data.ThemeChoice
import com.motionsalt.agent.ui.AgentUiState
import com.motionsalt.agent.ui.InlineTranscriptHistoryView
import com.motionsalt.agent.ui.MinimizedSessionBar
import com.motionsalt.agent.ui.SettingsScreenContent
import com.motionsalt.agent.ui.TerminalScreenContent
import com.motionsalt.agent.ui.TerminalUiState
import com.motionsalt.agent.ui.batteryExemptionIntent
import com.motionsalt.agent.ui.theme.MsaTheme
import com.motionsalt.core.ConnectionPhase
import com.motionsalt.core.NotifChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PartAFixesUiTest {

    @get:Rule
    val rule = createComposeRule()

    // A3: Minimized bars restore both Colab and Terminal cleanly
    @Test
    fun a3_minimizedBarRestoresBothColabAndTerminal() {
        var colabRestored = false
        var termRestored = false
        rule.setContent {
            MsaTheme(choice = ThemeChoice.Dark) {
                MinimizedSessionBar(
                    showColab = true,
                    colabLabel = "Colab · Work",
                    showTerminal = true,
                    terminalLabel = "OpenCode · Live · Now using: groq/llama-3.3-70b-versatile",
                    onRestoreColab = { colabRestored = true },
                    onRestoreTerminal = { termRestored = true },
                )
            }
        }
        rule.onNodeWithText("OpenCode · Live · Now using: groq/llama-3.3-70b-versatile").performClick()
        rule.onNodeWithText("Colab").performClick()
        assertTrue(termRestored)
        assertTrue(colabRestored)
    }

    // A4: Full-height local history view filters & loads tmux history
    @Test
    fun a4_inlineTranscriptHistoryFiltersAndLoadsRemote() {
        var loadedRemote = false
        var closed = false
        rule.setContent {
            MsaTheme(choice = ThemeChoice.Light) {
                InlineTranscriptHistoryView(
                    lines = listOf("first command", "error: timeout on api", "build succeeded"),
                    updatedAtMs = System.currentTimeMillis(),
                    loading = false,
                    canLoadRemote = true,
                    onLoadRemote = { loadedRemote = true },
                    onCopyAll = {},
                    onClose = { closed = true },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        rule.onNodeWithText("Load tmux history").performClick()
        assertTrue(loadedRemote)
        rule.onNodeWithText("Filter history").performTextInput("timeout")
        rule.onNodeWithText("error: timeout on api").assertIsDisplayed()
        rule.onNodeWithText("Back to live").performClick()
        assertTrue(closed)
    }

    // A5: Battery exemption uses direct Android system dialog (not App Details Settings)
    @Test
    fun a5_batteryIntentUsesDirectSystemPopupAndSettingsShowsPermissionControls() {
        val intent = batteryExemptionIntent("com.motionsalt.agent")
        assertEquals(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, intent.action)
        assertEquals(Uri.parse("package:com.motionsalt.agent"), intent.data)

        rule.setContent {
            MsaTheme(choice = ThemeChoice.Light) {
                SettingsScreenContent(
                    ui = AgentUiState(themeChoice = ThemeChoice.Light),
                    onBack = {},
                    onSavePatAndRepo = { _, _ -> },
                    onClearPat = {},
                    onSetTheme = {},
                    onSetRunWithoutAsking = {},
                    onSaveTerminalStateNow = {},
                    onRefreshTerminalPersistence = {},
                )
            }
        }
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Permissions & Keep-Alive"))
        rule.onNodeWithText("Permissions & Keep-Alive").assertIsDisplayed()
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Notifications"))
        rule.onNodeWithText("Notifications").assertIsDisplayed()
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Battery optimization"))
        rule.onNodeWithText("Battery optimization").assertIsDisplayed()
    }

    // A6: Distinct notification channels and IDs exist
    @Test
    fun a6_sessionServiceCreatesAllChannels() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        SessionService.ensureChannels(ctx)
        val mgr = ctx.getSystemService(NotificationManager::class.java)
        assertNotNull(mgr.getNotificationChannel(NotifChannel.Idle.id))
        assertNotNull(mgr.getNotificationChannel(NotifChannel.Progress.id))
        assertNotNull(mgr.getNotificationChannel(NotifChannel.Alert.id))
        assertTrue(setOf(SessionService.ID, SessionService.ID_CONNECTED, SessionService.ID_AGENT_EVENT, SessionService.ID_DISCONNECT).size == 4)
    }

    // A7 & A3: TerminalScreenContent shows "Now using: provider/model" for OpenCode and Minimize button
    @Test
    fun a7_terminalShowsRoutedViaModelAndMinimizeButton() {
        var minimized = false
        rule.setContent {
            MsaTheme(choice = ThemeChoice.Light) {
                TerminalScreenContent(
                    ui = AgentUiState(
                        phase = ConnectionPhase.Ready,
                        liveSession = true,
                        selectedAgent = AgentEngine.OpenCode.id,
                        themeChoice = ThemeChoice.Light,
                    ),
                    term = TerminalUiState(
                        connected = true,
                        routedViaModel = "groq/llama-3.3-70b-versatile",
                        isAlternateBuffer = true,
                        atBottom = false,
                    ),
                    onBackToAccounts = { minimized = true },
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
                    terminalViewport = { m -> Box(m) { Text("TERM") } },
                    filesSheetContent = {},
                )
            }
        }
        rule.onNodeWithText("Now using: groq/llama-3.3-70b-versatile").assertIsDisplayed()
        rule.onNodeWithText("History view").assertIsDisplayed()
        rule.onNodeWithContentDescription("Jump to bottom").assertIsDisplayed()
        rule.onNodeWithContentDescription("Minimize terminal").performClick()
        assertTrue(minimized)
    }

    // A1: System Back closes open transcript view before minimizing/exiting
    @Test
    fun a1_backClosesTranscriptViewBeforeLeavingTerminal() {
        var minimized = false
        var transcriptClosed = false
        rule.setContent {
            MsaTheme(choice = ThemeChoice.Dark) {
                TerminalScreenContent(
                    ui = AgentUiState(phase = ConnectionPhase.Ready, liveSession = true),
                    term = TerminalUiState(connected = true, showTranscriptView = true),
                    onBackToAccounts = { minimized = true },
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
                    onToggleTranscriptView = { transcriptClosed = true },
                    terminalViewport = { m -> Box(m) { Text("TERM") } },
                    filesSheetContent = {},
                )
            }
        }
        rule.runOnUiThread {
            (rule as? androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>)
                ?.activity?.onBackPressedDispatcher?.onBackPressed()
        }
        rule.waitForIdle()
        assertTrue(transcriptClosed)
        assertTrue(!minimized)
    }
}
