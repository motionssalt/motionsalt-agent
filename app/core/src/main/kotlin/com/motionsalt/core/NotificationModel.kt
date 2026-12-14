package com.motionsalt.core

enum class NotifChannel(val id: String) {
    Idle("agent_session_idle"),
    Progress("agent_session_progress"),
    Alert("agent_session_alert"),
}

enum class NotifAction {
    Open,
    OpenColab,
    StopColab,
}

enum class AlertTarget(val wire: String) {
    ColabHost("colab_host"),
    ConfirmStop("confirm_stop"),
    Chat("chat"),
    Terminal("terminal");

    fun encode(): String = wire

    companion object {
        fun decode(raw: String?): AlertTarget? = entries.firstOrNull { it.wire == raw }
    }
}

data class NotificationSpec(
    val channel: NotifChannel,
    val title: String,
    val text: String,
    val bigText: String? = null,
    val indeterminate: Boolean = false,
    val actions: List<NotifAction> = listOf(NotifAction.Open, NotifAction.OpenColab),
)
