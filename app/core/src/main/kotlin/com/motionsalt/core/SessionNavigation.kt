package com.motionsalt.core

enum class OpenChatsAction { ShowLive, ShowOffline, NeedsPat }
enum class SendAction { Send, OfferConnect }
enum class ColabLaunch { Allowed, ReturnToLiveSession }
enum class ShowColabAction { RevealBrowser, ReopenForAccount }

sealed class BackOutcome {
    data object CloseOverlay : BackOutcome()
    data object ClosePopup : BackOutcome()
    data object BrowserGoBack : BackOutcome()
    data object CancelSignIn : BackOutcome()
    data object MinimizeBrowser : BackOutcome()
    data object PopRoute : BackOutcome()
    data object MoveTaskToBack : BackOutcome()
}

/** Pure navigation rules so they can be unit-tested without Android. */
object SessionNavigation {
    /** "Open chats" on an account row. A live session on the same account is used; everything else reads history from the data repo. */
    fun openChats(hasLiveSession: Boolean, liveAccountId: String?, targetAccountId: String, hasPat: Boolean): OpenChatsAction = when {
        hasLiveSession && liveAccountId == targetAccountId -> OpenChatsAction.ShowLive
        !hasPat -> OpenChatsAction.NeedsPat
        else -> OpenChatsAction.ShowOffline
    }

    /** Sending needs the backend; without it the app offers to connect instead of failing. */
    fun sendAction(hasLiveSession: Boolean): SendAction = if (hasLiveSession) SendAction.Send else SendAction.OfferConnect

    /** Never start a second runtime while one is alive. */
    fun colabLaunch(hasLiveSession: Boolean, colabSessionActive: Boolean): ColabLaunch =
        if (hasLiveSession || colabSessionActive) ColabLaunch.ReturnToLiveSession else ColabLaunch.Allowed

    /** The "Return to terminal" button is shown whenever a live session exists. */
    fun showReturnToTerminal(hasLiveSession: Boolean): Boolean = hasLiveSession

    /** Legacy alias kept for existing unit tests. */
    fun showReturnToChat(hasLiveSession: Boolean): Boolean = showReturnToTerminal(hasLiveSession)

    /**
     * Show Colab / Disconnect controls must be reachable whenever anything of a session exists, including a failed
     * connect (no backend, no live session), so the person is never stuck.
     */
    fun showSessionControls(
        hasLiveSession: Boolean,
        colabSessionActive: Boolean,
        hasColabWebView: Boolean,
        phaseIsIdle: Boolean,
        hasError: Boolean = false,
    ): Boolean = hasLiveSession || colabSessionActive || hasColabWebView || !phaseIsIdle || hasError

    /** "Show Colab" reveals the existing browser, or reopens Colab for the account when the WebView is gone. */
    fun showColabAction(hasColabWebView: Boolean): ShowColabAction =
        if (hasColabWebView) ShowColabAction.RevealBrowser else ShowColabAction.ReopenForAccount

    /**
     * A1: Back button rules across every screen and overlay.
     * Never unexpectedly exits the app; at Home, moves the task to back so the session keeps running.
     */
    fun resolveBack(
        hasOpenOverlay: Boolean,
        browserVisible: Boolean,
        browserHasPopup: Boolean,
        browserCanGoBack: Boolean,
        browserIsSignIn: Boolean,
        isHomeRoute: Boolean,
    ): BackOutcome = when {
        browserVisible && browserHasPopup -> BackOutcome.ClosePopup
        browserVisible && browserCanGoBack -> BackOutcome.BrowserGoBack
        browserVisible && browserIsSignIn -> BackOutcome.CancelSignIn
        browserVisible -> BackOutcome.MinimizeBrowser
        hasOpenOverlay -> BackOutcome.CloseOverlay
        !isHomeRoute -> BackOutcome.PopRoute
        else -> BackOutcome.MoveTaskToBack
    }

    /** A3: Show a compact "Restore Colab" bar whenever the Colab WebView is alive and minimized. */
    fun showMinimizedColabBar(hasColabWebView: Boolean, browserVisible: Boolean): Boolean =
        hasColabWebView && !browserVisible

    /** A3: Show a compact "Restore Terminal" bar whenever a live terminal exists and isn't currently on screen. */
    fun showMinimizedTerminalBar(
        hasLiveTerminal: Boolean,
        terminalRouteVisible: Boolean,
        browserVisible: Boolean,
    ): Boolean = hasLiveTerminal && (!terminalRouteVisible || browserVisible)
}
