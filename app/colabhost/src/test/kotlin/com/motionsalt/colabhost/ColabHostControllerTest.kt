package com.motionsalt.colabhost

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.motionsalt.core.ColabAllowMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ColabHostControllerTest {
    @Test
    fun enforcesSignInAndColabAllowLists() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        var completedUrl = ""
        val controller = ColabHostController(
            context = ctx,
            callbacks = ColabHostController.Callbacks(
                onSignInCompleted = { completedUrl = it },
            ),
        )
        assertFalse(controller.evaluateNavigationForTest("https://accounts.google.com/ServiceLogin", true, false, ColabAllowMode.SIGN_IN))
        assertTrue(controller.evaluateNavigationForTest("https://evil.example.com", true, false, ColabAllowMode.COLAB))

        val acct = ColabAccount("id1", "Victor", "msa_profile_id1", 1L, 1L)
        controller.openSignIn(acct)
        controller.processUrlChangeForTest("https://myaccount.google.com/")
        assertTrue(completedUrl.startsWith("https://myaccount.google.com"))
    }
}
