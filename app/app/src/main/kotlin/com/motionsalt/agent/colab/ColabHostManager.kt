package com.motionsalt.agent.colab

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.webkit.WebView
import com.motionsalt.agent.SessionService
import com.motionsalt.colabhost.BlockedNavEvent
import com.motionsalt.colabhost.ColabAccount
import com.motionsalt.colabhost.ColabAccountStore
import com.motionsalt.colabhost.ColabHostController
import com.motionsalt.colabhost.ColabHostWebView
import com.motionsalt.colabhost.PendingNavChoice
import com.motionsalt.colabhost.ColabLoadFailure
import com.motionsalt.core.COLAB_NOTEBOOK
import com.motionsalt.core.ColabCardAndStatusDetector
import com.motionsalt.core.ColabPageSignal
import com.motionsalt.core.Protocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class ColabHostMode {
    SIGN_IN,
    COLAB,
}

data class ColabHostState(
    val accounts: List<ColabAccount> = emptyList(),
    val activeAccount: ColabAccount? = null,
    val selectedAccountId: String? = null,
    val mode: ColabHostMode = ColabHostMode.COLAB,
    val isBrowserVisible: Boolean = false,
    val isSessionActive: Boolean = false,
    val hasWebView: Boolean = false,
    val currentUrl: String = "",
    val pageTitle: String = "",
    val progress: Int = 0,
    val isLoading: Boolean = false,
    val loadFailure: ColabLoadFailure? = null,
    val hasPopup: Boolean = false,
    val multiProfileSupported: Boolean = true,
    val usageLimitReason: String? = null,
    val runtimeDisconnectedReason: String? = null,
    val lastDetectedCode: String? = null,
    val pendingExternalChoice: PendingNavChoice? = null,
)

class ColabHostManager(
    private val app: Application,
    private val onPairingCode: (String) -> Unit,
    private val onDisconnectAlert: (String, String?) -> Unit = { _, _ -> },
) {
    private val store = ColabAccountStore(app)
    private var draftAccount: ColabAccount? = null
    private var lastAutoPairedId: String? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(ColabHostState(accounts = store.listAccounts()))
    val state: StateFlow<ColabHostState> = _state.asStateFlow()

    val controller = ColabHostController(
        context = app,
        callbacks = ColabHostController.Callbacks(
            onPairingDetected = ::handlePairingDetected,
            onSignals = ::handleSignals,
            onExternalChoiceRequested = { choice ->
                _state.update { it.copy(pendingExternalChoice = choice) }
            },
            onSignInCompleted = {
                val draft = draftAccount
                if (draft != null) {
                    val saved = store.commitDraft(draft)
                    draftAccount = null
                    _state.update {
                        it.copy(
                            accounts = store.listAccounts(),
                            activeAccount = saved,
                            selectedAccountId = saved.id,
                            mode = ColabHostMode.COLAB,
                            isSessionActive = true,
                        )
                    }
                    openColabFor(saved)
                }
            },
            onKeepAliveChanged = { active ->
                _state.update { it.copy(isSessionActive = active) }
                if (active) {
                    val nick = _state.value.activeAccount?.nickname ?: "Colab"
                    SessionService.update(app, "MOTIONSALT Agent", "Keeping $nick Colab session connected")
                } else {
                    SessionService.stop(app)
                }
            },
        ),
    )

    init {
        scope.launch {
            controller.snapshot.collect { snap ->
                _state.update {
                    it.copy(
                        hasWebView = controller.webView != null,
                        currentUrl = snap.currentUrl,
                        pageTitle = snap.pageTitle,
                        progress = snap.progress,
                        isLoading = snap.isLoading,
                        loadFailure = snap.loadFailure,
                        hasPopup = snap.hasPopup,
                        multiProfileSupported = snap.multiProfileSupported,
                        isSessionActive = snap.keepAliveActive,
                    )
                }
            }
        }
    }

    var filePickerLauncher: ((Intent, (Array<Uri>?) -> Unit) -> Boolean)?
        get() = controller.launchFilePicker
        set(value) {
            controller.launchFilePicker = value
        }

    val webView: ColabHostWebView? get() = controller.webView
    val popupWebView: WebView? get() = controller.activePopupWebView

    fun refreshAccounts() {
        _state.update { it.copy(accounts = store.listAccounts()) }
    }

    fun selectAccount(id: String) {
        _state.update { it.copy(selectedAccountId = id) }
    }

    fun startAddAccount(nickname: String) {
        val draft = store.createDraft(nickname)
        draftAccount = draft
        _state.update {
            it.copy(
                activeAccount = draft,
                mode = ColabHostMode.SIGN_IN,
                isBrowserVisible = true,
                usageLimitReason = null,
                runtimeDisconnectedReason = null,
            )
        }
        controller.openSignIn(draft)
    }

    fun finishSignInEarlyAndOpenColab() {
        val draft = draftAccount
        val acct = if (draft != null) {
            draftAccount = null
            store.commitDraft(draft)
        } else {
            _state.value.activeAccount ?: return
        }
        openColabFor(acct)
    }

    fun cancelAddAccount() {
        val draft = draftAccount ?: return
        draftAccount = null
        controller.stopSession()
        store.discardDraft(draft)
        _state.update {
            it.copy(
                accounts = store.listAccounts(),
                activeAccount = null,
                isBrowserVisible = false,
                isSessionActive = false,
            )
        }
    }

    fun openColabFor(account: ColabAccount) {
        val used = store.markUsed(account.id) ?: account
        lastAutoPairedId = null
        _state.update {
            it.copy(
                accounts = store.listAccounts(),
                activeAccount = used,
                selectedAccountId = used.id,
                mode = ColabHostMode.COLAB,
                isBrowserVisible = true,
                isSessionActive = true,
                usageLimitReason = null,
                runtimeDisconnectedReason = null,
            )
        }
        controller.openColab(used, COLAB_NOTEBOOK)
    }

    fun showBrowser() {
        _state.update { it.copy(isBrowserVisible = true) }
    }

    fun hideBrowser() {
        _state.update { it.copy(isBrowserVisible = false) }
    }

    fun reload() {
        controller.reload()
    }

    fun goBack(): Boolean = controller.goBack()

    fun closePopup() = controller.closePopup()

    fun stopSession() {
        draftAccount?.let {
            draftAccount = null
            store.discardDraft(it)
        }
        controller.stopSession()
        SessionService.stop(app)
        _state.update {
            it.copy(
                hasWebView = controller.webView != null,
                isBrowserVisible = false,
                isSessionActive = false,
                currentUrl = "",
                pageTitle = "",
                progress = 0,
                isLoading = false,
                loadFailure = null,
            )
        }
    }

    fun deleteAccount(id: String): ColabAccount? {
        if (_state.value.activeAccount?.id == id) {
            stopSession()
        }
        val removed = store.removeAccount(id)
        if (removed != null) {
            controller.clearAccountProfile(removed)
        }
        refreshAccounts()
        return removed
    }

    fun allowPendingExternalHostOnce() {
        val choice = _state.value.pendingExternalChoice ?: return
        _state.update { it.copy(pendingExternalChoice = null) }
        controller.allowHostOnceAndLoad(choice.host, choice.uri)
    }

    fun openPendingExternalInSystemBrowser() {
        val choice = _state.value.pendingExternalChoice ?: return
        _state.update { it.copy(pendingExternalChoice = null) }
        runCatching {
            app.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(choice.uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    fun dismissPendingExternalChoice() {
        _state.update { it.copy(pendingExternalChoice = null) }
    }

    fun syncControllerSnapshot() {
        val snap = controller.snapshot.value
        _state.update {
            it.copy(
                currentUrl = snap.currentUrl,
                pageTitle = snap.pageTitle,
                progress = snap.progress,
                isLoading = snap.isLoading,
                loadFailure = snap.loadFailure,
                hasPopup = snap.hasPopup,
                multiProfileSupported = snap.multiProfileSupported,
                hasWebView = controller.webView != null,
                isSessionActive = snap.keepAliveActive,
            )
        }
    }

    private fun handlePairingDetected(rawCodeOrUri: String) {
        val pairing = ColabCardAndStatusDetector.extractPairingCode(rawCodeOrUri) ?: return
        if (lastAutoPairedId == pairing.id) return
        lastAutoPairedId = pairing.id
        val encoded = Protocol.encode(pairing)
        _state.update {
            it.copy(
                lastDetectedCode = encoded,
                isBrowserVisible = false,
                runtimeDisconnectedReason = null,
            )
        }
        onPairingCode(encoded)
    }

    private fun handleSignals(signals: List<ColabPageSignal>) {
        for (s in signals) {
            when (s) {
                is ColabPageSignal.PairingDetected -> handlePairingDetected(s.code)
                is ColabPageSignal.UsageLimitReached -> _state.update { it.copy(usageLimitReason = s.snippet) }
                is ColabPageSignal.RuntimeDisconnected -> {
                    val already = _state.value.runtimeDisconnectedReason != null
                    _state.update { it.copy(runtimeDisconnectedReason = s.snippet) }
                    if (!already) {
                        val nick = _state.value.activeAccount?.nickname
                        SessionService.postDisconnectAlert(app, s.snippet, nick)
                        onDisconnectAlert(s.snippet, nick)
                    }
                }
                ColabPageSignal.CardStopped -> {
                    val reason = "The Colab notebook cell stopped."
                    val already = _state.value.runtimeDisconnectedReason != null
                    _state.update { it.copy(runtimeDisconnectedReason = reason) }
                    if (!already) {
                        val nick = _state.value.activeAccount?.nickname
                        SessionService.postDisconnectAlert(app, reason, nick)
                        onDisconnectAlert(reason, nick)
                    }
                }
            }
        }
    }
}
