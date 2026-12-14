package com.motionsalt.agent.data

import android.content.Context
import android.content.SharedPreferences
import com.motionsalt.core.DEFAULT_DATA_REPO

enum class ThemeChoice(val label: String) { Dark("Dark"), Light("Light"), System("System") }

enum class AgentEngine(val id: String, val label: String) {
    Antigravity("agy", "Antigravity"),
    OpenCode("opencode", "OpenCode"),
}

class AppPrefs(ctx: Context) {
    private val sp: SharedPreferences = ctx.applicationContext.getSharedPreferences("msa_private", Context.MODE_PRIVATE)

    var dataRepo: String
        get() = sp.getString("data_repo", DEFAULT_DATA_REPO) ?: DEFAULT_DATA_REPO
        set(v) { sp.edit().putString("data_repo", v.trim().ifEmpty { DEFAULT_DATA_REPO }).apply() }

    var theme: ThemeChoice
        get() = runCatching { ThemeChoice.valueOf(sp.getString("theme", "Dark") ?: "Dark") }.getOrDefault(ThemeChoice.Dark)
        set(v) { sp.edit().putString("theme", v.name).apply() }

    var termsNoticeAccepted: Boolean
        get() = sp.getBoolean("terms_notice_accepted", false)
        set(v) { sp.edit().putBoolean("terms_notice_accepted", v).apply() }

    var lastCode: String?
        get() = sp.getString("last_code", null)
        set(v) { sp.edit().putString("last_code", v).apply() }

    var sessionActive: Boolean
        get() = sp.getBoolean("session_active", false)
        set(v) { sp.edit().putBoolean("session_active", v).apply() }

    var selectedAccountId: String?
        get() = sp.getString("selected_account_id", null)
        set(v) { sp.edit().putString("selected_account_id", v).apply() }

    var selectedModelId: String?
        get() = sp.getString("selected_model_id", null)
        set(v) { sp.edit().putString("selected_model_id", v).apply() }

    var terminalDraft: String
        get() = sp.getString("terminal_draft", "") ?: ""
        set(v) { sp.edit().putString("terminal_draft", v).apply() }

    var terminalDirectKeyMode: Boolean
        get() = sp.getBoolean("terminal_direct_key_mode", false)
        set(v) { sp.edit().putBoolean("terminal_direct_key_mode", v).apply() }

    var terminalSendQueueJson: String
        get() = sp.getString("terminal_send_queue", "") ?: ""
        set(v) { sp.edit().putString("terminal_send_queue", v).apply() }

    var chatDraft: String
        get() = sp.getString("chat_draft", "") ?: ""
        set(v) { sp.edit().putString("chat_draft", v).apply() }
    var runWithoutAsking: Boolean
        get() = sp.getBoolean("run_without_asking", true)
        set(v) { sp.edit().putBoolean("run_without_asking", v).apply() }

    var selectedAgent: String
        get() = sp.getString("selected_agent", AgentEngine.Antigravity.id)
            ?.takeIf { it == AgentEngine.Antigravity.id || it == AgentEngine.OpenCode.id }
            ?: AgentEngine.Antigravity.id
        set(v) { sp.edit().putString("selected_agent", v).apply() }
}
