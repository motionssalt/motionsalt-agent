package com.motionsalt.agent

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.motionsalt.agent.data.AppPrefs
import com.motionsalt.agent.ui.AgentUiState
import com.motionsalt.agent.ui.SettingsScreenContent
import com.motionsalt.agent.ui.theme.MsaTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-mdpi", application = Application::class)
class PartBSettingsUiTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun runCommandsWithoutAskingDefaultsOnAndToggles() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val prefs = AppPrefs(ctx)
        assertTrue(prefs.runWithoutAsking)

        var current = true
        rule.setContent {
            MsaTheme {
                SettingsScreenContent(
                    ui = AgentUiState(runWithoutAsking = current),
                    onBack = {},
                    onSavePatAndRepo = { _, _ -> },
                    onClearPat = {},
                    onSetTheme = {},
                    onSetRunWithoutAsking = {
                        current = it
                        prefs.runWithoutAsking = it
                    },
                    onSaveTerminalStateNow = {},
                    onRefreshTerminalPersistence = {},
                )
            }
        }

        rule.onNodeWithText("Run commands without asking").assertIsDisplayed()
        rule.onNode(isToggleable()).assertIsOn()
        rule.onNode(isToggleable()).performClick()
        assertFalse(current)
        assertFalse(prefs.runWithoutAsking)
    }
}
