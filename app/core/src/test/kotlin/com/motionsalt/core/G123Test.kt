package com.motionsalt.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class G123Test {
    private val cfPage = "<html><body>The origin web server returned an invalid or incomplete response to Cloudflare.</body></html>"

    @Test fun cloudflareHtml502BecomesPlainLanguage() {
        val m = ErrorMessages.fromHttp(502, cfPage)
        assertTrue(m, "agent host" in m && "Copy log" in m)
        assertFalse("<html>" in m)
    }

    @Test fun jsonDetailWinsAndHtmlGenericIsFriendly() {
        assertEquals("Could not reach your data repository: x", ErrorMessages.fromHttp(424, """{"detail":"Could not reach your data repository: x"}"""))
        assertEquals("boom", ErrorMessages.fromHttp(500, """{"error":{"message":"boom"}}"""))
        assertTrue("web page" in ErrorMessages.fromHttp(404, "<html>nope</html>"))
        assertEquals("Request failed (HTTP 418).", ErrorMessages.fromHttp(418, ""))
    }

    @Test fun networkErrorsAreFriendly() {
        assertTrue("could not be found" in ErrorMessages.fromNetwork("Unable to resolve host \"x.trycloudflare.com\""))
        assertTrue("did not answer in time" in ErrorMessages.fromNetwork("timeout"))
        assertTrue("Could not reach" in ErrorMessages.fromNetwork("Failed to connect to /1.2.3.4:443"))
    }

    // ---- G3 navigation: leaving and returning, connected and not ----
    @Test fun connectedLeaveAndReturn() {
        assertTrue(SessionNavigation.showReturnToChat(true))
        assertEquals(OpenChatsAction.ShowLive, SessionNavigation.openChats(true, "main", "main", true))
        assertEquals(SendAction.Send, SessionNavigation.sendAction(true))
    }

    @Test fun notConnectedReadsHistoryAndOffersConnectOnSend() {
        assertFalse(SessionNavigation.showReturnToChat(false))
        assertEquals(OpenChatsAction.ShowOffline, SessionNavigation.openChats(false, null, "main", true))
        assertEquals(OpenChatsAction.NeedsPat, SessionNavigation.openChats(false, null, "main", false))
        assertEquals(SendAction.OfferConnect, SessionNavigation.sendAction(false))
    }

    @Test fun otherAccountHistoryIsOfflineEvenWhenAnotherIsLive() {
        assertEquals(OpenChatsAction.ShowOffline, SessionNavigation.openChats(true, "main", "second", true))
    }

    @Test fun neverStartSecondRuntime() {
        assertEquals(ColabLaunch.ReturnToLiveSession, SessionNavigation.colabLaunch(true, false))
        assertEquals(ColabLaunch.ReturnToLiveSession, SessionNavigation.colabLaunch(false, true))
        assertEquals(ColabLaunch.Allowed, SessionNavigation.colabLaunch(false, false))
    }

    // ---- offline history parsing matches backend store.py layout ----
    @Test fun parsesIndexNewestFirstAndChatFile() {
        val idx = """{"v":1,"shard":1,"chats":{"c_a":{"title":"Old","created":1,"updated":10,"shard":1},"c_b":{"title":"New","created":2,"updated":20,"model":"m","shard":2}}}"""
        val chats = OfflineHistory.parseIndex(idx)
        assertEquals(listOf("c_b", "c_a"), chats.map { it.id })
        assertEquals(2, chats[0].shard)
        val chat = OfflineHistory.parseChat("""{"v":1,"chat_id":"c_b","title":"New","model":"m","events":[{"t":"user","text":"hi"},{"t":"text","text":"hello"}]}""")
        assertEquals(2, chat.events.size)
        assertEquals("New", chat.title)
    }

    @Test fun tagsAndAssetOrderMatchBackend() {
        assertEquals("a.victor-main.meta", OfflineHistory.metaTag("Victor Main"))
        assertEquals("a.victor-main.chats.3", OfflineHistory.chatsTag("Victor Main", 3))
        assertEquals("index.json.new", OfflineHistory.pickAsset(listOf("index.json", "index.json.new"), "index.json"))
        assertEquals("index.json.prev", OfflineHistory.pickAsset(listOf("index.json.prev"), "index.json"))
        assertNull(OfflineHistory.pickAsset(listOf("other"), "index.json"))
        assertTrue(OfflineHistory.parseIndex("not json").isEmpty())
    }

    @Test fun sessionControlsAreReachableEvenAfterFailedConnect() {
        // failed connect: no live session, WebView still around, phase not idle
        assertTrue(SessionNavigation.showSessionControls(false, true, true, false))
        assertTrue(SessionNavigation.showSessionControls(false, false, true, true))
        assertTrue(SessionNavigation.showSessionControls(false, false, false, false))
        assertFalse(SessionNavigation.showSessionControls(false, false, false, true))
    }

    @Test fun showColabWorksWithOrWithoutWebView() {
        assertEquals(ShowColabAction.RevealBrowser, SessionNavigation.showColabAction(true))
        assertEquals(ShowColabAction.ReopenForAccount, SessionNavigation.showColabAction(false))
    }

    @Test fun licenseErrorIsRecognised() {
        assertTrue(LicenseError.matches("\u26A0 You do not have a valid license of this product. Please contact your administrator (#3501)"))
        assertTrue(LicenseError.matches("error #3501"))
        assertFalse(LicenseError.matches("Hello! How can I help?"))
    }
}
