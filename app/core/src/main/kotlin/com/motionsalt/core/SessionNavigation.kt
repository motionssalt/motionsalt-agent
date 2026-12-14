package com.motionsalt.core

enum class OpenChatsAction { ShowLive, ShowOffline, NeedsPat }

enum class SendAction { Send, OfferConnect }

enum class ColabLaunch { Allowed, ReturnToLiveSession }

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

    /** The "Return to chat" button is shown whenever a live session exists. */
    fun showReturnToChat(hasLiveSession: Boolean): Boolean = hasLiveSession
}
