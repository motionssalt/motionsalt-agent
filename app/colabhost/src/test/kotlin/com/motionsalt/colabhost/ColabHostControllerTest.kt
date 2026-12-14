package com.motionsalt.colabhost

import android.content.Context
import android.net.Uri
import android.webkit.ConsoleMessage
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebViewClient
import androidx.test.core.app.ApplicationProvider
import com.motionsalt.core.ColabAllowMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ColabHostControllerTest {
    @Test
    fun mainFrameFailureSurvivesPageFinishedAndClearsOnRetry() {
        val controller = signInController()
        val view = requireNotNull(controller.webView)
        val client = view.webViewClient
        val error = object : WebResourceError() {
            override fun getErrorCode() = WebViewClient.ERROR_CONNECT
            override fun getDescription() = "private-description"
        }
        client.onReceivedError(view, request(main = false), error)
        assertNull(controller.snapshot.value.loadFailure)
        client.onReceivedError(view, request(main = true), error)
        client.onPageFinished(view, ColabHostController.GOOGLE_SIGNIN_URL)
        view.webChromeClient!!.onProgressChanged(view, 98)
        assertFalse(controller.snapshot.value.isLoading)
        assertEquals(ColabLoadFailure.NETWORK, controller.snapshot.value.loadFailure)
        controller.reload()
        assertNull(controller.snapshot.value.loadFailure)
        assertTrue(controller.snapshot.value.isLoading)
        client.onReceivedHttpError(view, request(main = true), WebResourceResponse("text/plain", "UTF-8", 503, "Unavailable", emptyMap(), null))
        assertEquals(ColabLoadFailure.HTTP, controller.snapshot.value.loadFailure)
        controller.stopSession()
        assertNull(controller.snapshot.value.loadFailure)
    }

    @Test
    fun logsOnlySanitizedConsoleAndLoadDetails() {
        val controller = signInController()
        val view = requireNotNull(controller.webView)
        assertTrue(view.webChromeClient!!.onConsoleMessage(ConsoleMessage("Uncaught: demo-secret", "https://example.test/?token=demo-secret", 12, ConsoleMessage.MessageLevel.ERROR)))
        view.webViewClient.onReceivedHttpError(view, request(main = false), WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), null))
        val logs = ShadowLog.getLogsForTag("ColabHost").joinToString("\n") { it.msg }
        assertTrue(logs.contains("level=ERROR category=javascript line=12"))
        assertTrue(logs.contains("type=HTTP code=404 frame=subresource"))
        assertFalse(logs.contains("demo-secret"))
        controller.stopSession()
    }

    private fun signInController(): ColabHostController =
        ColabHostController(ApplicationProvider.getApplicationContext<Context>()).apply {
            openSignIn(ColabAccount("id1", "Victor", "msa_profile_id1", 1L, 1L))
        }

    private fun request(main: Boolean): WebResourceRequest = object : WebResourceRequest {
        override fun getUrl() = Uri.parse("https://example.test/?token=demo-secret")
        override fun isForMainFrame() = main
        override fun isRedirect() = false
        override fun hasGesture() = false
        override fun getMethod() = "GET"
        override fun getRequestHeaders(): Map<String, String> = emptyMap()
    }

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
