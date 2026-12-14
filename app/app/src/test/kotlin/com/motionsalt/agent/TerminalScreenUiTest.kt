package com.motionsalt.agent

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.motionsalt.agent.data.TerminalFileItem
import com.motionsalt.agent.data.ThemeChoice
import com.motionsalt.agent.ui.AgentUiState
import com.motionsalt.agent.ui.ReturnToTerminalButton
import com.motionsalt.agent.ui.SessionControlsRow
import com.motionsalt.agent.ui.TerminalFilesSheetBody
import com.motionsalt.agent.ui.TerminalScreenContent
import com.motionsalt.agent.ui.TerminalUiState
import com.motionsalt.agent.ui.TerminalWebViewController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import com.motionsalt.agent.ui.theme.MsaTheme
import com.motionsalt.core.ConnectionPhase
import com.motionsalt.core.SessionNavigation
import com.motionsalt.core.TerminalKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-mdpi", application = Application::class)
class TerminalScreenUiTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun extraKeysPasteAndSignInLinkBannerWork() {
        val keysPressed = mutableListOf<TerminalKey>()
        var ctrlToggled = 0
        var altToggled = 0
        var pasted = 0
        val openedUrls = mutableListOf<String>()

        rule.setContent {
            MsaTheme(choice = ThemeChoice.Dark) {
                TerminalScreenContent(
                    ui = AgentUiState(phase = ConnectionPhase.Ready, liveSession = true),
                    term = TerminalUiState(
                        connected = true,
                        alive = true,
                        signInUrls = listOf("https://accounts.google.com/o/oauth2/v2/auth?client_id=test"),
                    ),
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
                    onOpenLink = { openedUrls += it },
                    onDismissSignIn = {},
                    onKey = { keysPressed += it },
                    onToggleCtrl = { ctrlToggled++ },
                    onToggleAlt = { altToggled++ },
                    onCtrlC = {},
                    onPaste = { pasted++ },
                    terminalViewport = { mod -> Box(mod) { Text("terminal-viewport") } },
                )
            }
        }

        rule.onNodeWithText("Esc").performScrollTo().performClick()
        rule.onNodeWithText("Tab").performScrollTo().performClick()
        rule.onNodeWithText("Ctrl").performScrollTo().performClick()
        rule.onNodeWithText("Alt").performScrollTo().performClick()
        rule.onNodeWithText("←").performScrollTo().performClick()
        rule.onNodeWithText("↑").performScrollTo().performClick()
        rule.onNodeWithText("↓").performScrollTo().performClick()
        rule.onNodeWithText("→").performScrollTo().performClick()
        rule.onNodeWithText("Paste").performScrollTo().performClick()

        rule.onNodeWithText("Sign-in link ready").assertIsDisplayed()
        rule.onNodeWithText("Open sign-in").performClick()

        rule.runOnIdle {
            assertEquals(
                listOf(
                    TerminalKey.ESC,
                    TerminalKey.TAB,
                    TerminalKey.LEFT,
                    TerminalKey.UP,
                    TerminalKey.DOWN,
                    TerminalKey.RIGHT,
                ),
                keysPressed,
            )
            assertEquals(1, ctrlToggled)
            assertEquals(1, altToggled)
            assertEquals(1, pasted)
            assertEquals(listOf("https://accounts.google.com/o/oauth2/v2/auth?client_id=test"), openedUrls)
        }
    }

    @Test
    fun filesSheetNavigatesInsertsAndDownloads() {
        val navigated = mutableListOf<String>()
        val inserted = mutableListOf<String>()
        val downloaded = mutableListOf<String>()

        rule.setContent {
            MsaTheme(choice = ThemeChoice.Dark) {
                TerminalFilesSheetBody(
                    rootDir = "/content/work",
                    currentPath = "",
                    items = listOf(
                        TerminalFileItem("src", isDir = true, sizeBytes = 0, mtimeSec = 10, path = "src"),
                        TerminalFileItem("main.py", isDir = false, sizeBytes = 256, mtimeSec = 10, path = "main.py"),
                    ),
                    loading = false,
                    onRefresh = {},
                    onNavigateDir = { navigated += it },
                    onInsertPath = { inserted += it },
                    onDownload = { downloaded += it },
                )
            }
        }

        rule.onNodeWithText("src").performClick()
        rule.onNodeWithText("Type").performClick()
        rule.onNodeWithContentDescription("Download file").performClick()
        rule.onNodeWithContentDescription("Download folder zip").performClick()

        rule.runOnIdle {
            assertEquals(listOf("src"), navigated)
            assertEquals(listOf("main.py"), inserted)
            assertEquals(listOf("main.py", "src"), downloaded)
        }
    }

    @Test
    fun showColabDisconnectAndReturnToTerminalWorkAfterFailure() {
        var colabClicks = 0
        var disconnectClicks = 0
        var returnClicks = 0

        rule.setContent {
            MsaTheme(choice = ThemeChoice.Dark) {
                Column {
                    TerminalScreenContent(
                        ui = AgentUiState(
                            phase = ConnectionPhase.Error,
                            liveSession = false,
                            errorText = "Tunnel dropped",
                        ),
                        term = TerminalUiState(connected = false, connecting = false),
                        onBackToAccounts = {},
                        onPickAttachments = {},
                        onOpenFiles = {},
                        onShowColab = { colabClicks++ },
                        onDisconnect = { disconnectClicks++ },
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
                        terminalViewport = { mod -> Box(mod) },
                    )
                }
            }
        }

        rule.onNodeWithText("Show Colab").performClick()
        rule.onNodeWithText("Disconnect and stop runtime").performClick()
        rule.runOnIdle {
            assertEquals(1, colabClicks)
            assertEquals(1, disconnectClicks)
            assertTrue(SessionNavigation.showReturnToTerminal(true))
            assertTrue(SessionNavigation.showSessionControls(false, false, false, true, hasError = true))
        }
    }

    @Test
    fun returnToTerminalButtonAndSessionControlsInvokeCallbacks() {
        var returned = 0
        var colab = 0
        var stopped = 0

        rule.setContent {
            MsaTheme(choice = ThemeChoice.Dark) {
                Column {
                    ReturnToTerminalButton(onClick = { returned++ })
                    SessionControlsRow(onShowColab = { colab++ }, onDisconnect = { stopped++ })
                }
            }
        }

        rule.onAllNodesWithText("Return to terminal").onFirst().performClick()
        rule.onNodeWithText("Show Colab").performClick()
        rule.onNodeWithText("Disconnect and stop runtime").performClick()
        rule.runOnIdle {
            assertEquals(1, returned)
            assertEquals(1, colab)
            assertEquals(1, stopped)
        }
    }

    @Test
    fun terminalWebViewControllerConfiguresFullSizeScrollbarsAndThemeBackground() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val controller = TerminalWebViewController(
            scope = scope,
            onOpenUrl = {},
            onNote = {},
        )
        val bgColors = mutableListOf<Int>()
        val webView = object : WebView(ctx) {
            override fun setBackgroundColor(color: Int) {
                bgColors += color
                super.setBackgroundColor(color)
            }
        }
        try {
            controller.attachWebView(webView, dark = false)

            assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, webView.layoutParams.width)
            assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, webView.layoutParams.height)
            assertFalse(webView.isVerticalScrollBarEnabled)
            assertFalse(webView.isHorizontalScrollBarEnabled)
            assertEquals(View.OVER_SCROLL_NEVER, webView.overScrollMode)
            assertFalse(webView.settings.useWideViewPort)
            assertFalse(webView.settings.loadWithOverviewMode)
            assertFalse(webView.settings.isAlgorithmicDarkeningAllowed)
            assertEquals(listOf(0xFFFAFBFD.toInt()), bgColors)

            controller.setDark(true)
            assertEquals(listOf(0xFFFAFBFD.toInt(), 0xFF0A0E14.toInt()), bgColors)
        } finally {
            controller.detachWebView(webView)
            scope.cancel()
        }
    }

    @Test
    fun activeTeammatesBannerIsDisplayedWhenPeersAreActive() {
        rule.setContent {
            MsaTheme(choice = ThemeChoice.Dark) {
                TerminalScreenContent(
                    ui = AgentUiState(
                        phase = ConnectionPhase.Ready,
                        liveSession = true,
                        termSessionStatus = com.motionsalt.agent.data.TerminalSessionResult(
                            restored = emptyMap(),
                            lastSaved = emptyMap(),
                            lastError = "",
                            hasCredentials = true,
                            workdir = "/content/work",
                            peers = listOf(
                                com.motionsalt.agent.data.ActivePeer("rt2", "Sarah"),
                                com.motionsalt.agent.data.ActivePeer("rt3", "Cy"),
                            ),
                        ),
                    ),
                    term = TerminalUiState(connected = true, alive = true),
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
                    terminalViewport = { mod -> Box(mod) { Text("terminal-viewport") } },
                )
            }
        }
        rule.onNodeWithText("Active teammates: Sarah, Cy").assertIsDisplayed()
    }
}
