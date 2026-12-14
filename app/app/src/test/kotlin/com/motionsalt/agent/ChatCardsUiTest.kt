package com.motionsalt.agent

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.motionsalt.agent.data.ThemeChoice
import com.motionsalt.agent.ui.TimelineItemView
import com.motionsalt.agent.ui.theme.MsaTheme
import com.motionsalt.core.DiffFile
import com.motionsalt.core.PermissionOption
import com.motionsalt.core.PlanEntry
import com.motionsalt.core.TimelineItem
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-mdpi", application = Application::class)
class ChatCardsUiTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun rendersAllTimelineCardTypesAndInteractiveControls() {
        var chosenOption: Pair<String?, String>? = null

        rule.setContent {
            MsaTheme(choice = ThemeChoice.Dark) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    TimelineItemView(
                        item = TimelineItem.UserBubble("u1", "Fix tests", listOf("spec.md")),
                        onPermissionChoice = { _, _, _ -> },
                    )
                    TimelineItemView(
                        item = TimelineItem.ThoughtBlock("th1", "Checking module graph"),
                        onPermissionChoice = { _, _, _ -> },
                    )
                    TimelineItemView(
                        item = TimelineItem.PlanCard(
                            "p1",
                            listOf(
                                PlanEntry("Inspect build", "completed"),
                                PlanEntry("Run unit tests", "in_progress"),
                            ),
                        ),
                        onPermissionChoice = { _, _, _ -> },
                    )
                    TimelineItemView(
                        item = TimelineItem.ToolCard(
                            key = "tool_tc1",
                            id = "tc1",
                            kind = "execute",
                            title = "Run pytest",
                            status = "completed",
                            command = "pytest -q",
                            output = "5 passed",
                            exitCode = 0,
                        ),
                        onPermissionChoice = { _, _, _ -> },
                    )
                    TimelineItemView(
                        item = TimelineItem.ToolCard(
                            key = "tool_tc2",
                            id = "tc2",
                            kind = "edit",
                            title = "Edit App.kt",
                            status = "completed",
                            files = listOf(DiffFile("App.kt", "@@ -1 +1 @@\n-old\n+new", 1, 1)),
                        ),
                        onPermissionChoice = { _, _, _ -> },
                    )
                    TimelineItemView(
                        item = TimelineItem.PermissionCard(
                            key = "perm_1",
                            id = "perm1",
                            toolId = "tc1",
                            title = "Allow shell command?",
                            options = listOf(PermissionOption("allow", "Allow once", "allow_once")),
                        ),
                        onPermissionChoice = { _, optId, optName -> chosenOption = optId to optName },
                    )
                    TimelineItemView(
                        item = TimelineItem.AssistantBubble("a1", "Everything passed."),
                        onPermissionChoice = { _, _, _ -> },
                    )
                    TimelineItemView(
                        item = TimelineItem.ErrorBanner("e1", "Tunnel lost"),
                        onPermissionChoice = { _, _, _ -> },
                    )
                }
            }
        }

        rule.onNodeWithText("Fix tests").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Attached: spec.md").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Reasoning").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Plan").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Run unit tests").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("pytest -q").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("App.kt").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("+1 -1").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Allow shell command?").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Everything passed.").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Tunnel lost").performScrollTo().assertIsDisplayed()

        // Expand Reasoning card & Execute Tool card
        rule.onNodeWithText("Reasoning").performScrollTo().performClick()
        rule.onNodeWithText("Checking module graph").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("pytest -q").performScrollTo().performClick()
        rule.onNodeWithText("5 passed").performScrollTo().assertIsDisplayed()

        // Scroll outer column to PermissionCard before tapping option button inside horizontalScroll Row
        rule.onNodeWithText("Deny").performScrollTo()
        rule.onNodeWithText("Allow once").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals("allow" to "Allow once", chosenOption)
    }
}
