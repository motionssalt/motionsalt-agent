package com.motionsalt.agent

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.motionsalt.agent.ui.ColabLoadFailureBanner
import com.motionsalt.colabhost.ColabLoadFailure
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ColabLoadFailureUiTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun failedLoadShowsMessageAndRetryInvokesCallback() {
        var retries = 0
        composeRule.setContent {
            MaterialTheme { ColabLoadFailureBanner(ColabLoadFailure.NETWORK) { retries++ } }
        }
        composeRule.onNodeWithText("Couldn't load the page. Check your connection and retry.").assertExists()
        composeRule.onNodeWithText("Retry").performClick()
        composeRule.runOnIdle { assertEquals(1, retries) }
    }
}
