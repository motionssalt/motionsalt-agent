package com.motionsalt.agent.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.motionsalt.agent.MsaApp
import com.motionsalt.agent.SessionService
import com.motionsalt.agent.colab.ColabHostManager
import com.motionsalt.agent.colab.ColabHostState
import com.motionsalt.agent.data.AgentApiClient
import com.motionsalt.agent.data.AgentEngine
import com.motionsalt.agent.data.ApiException
import com.motionsalt.agent.data.GitHubDataRepoClient
import com.motionsalt.agent.data.LocalCacheStore
import com.motionsalt.agent.data.ProviderKeyTester
import com.motionsalt.agent.data.TerminalFileItem
import com.motionsalt.agent.data.TerminalFilePreview
import com.motionsalt.agent.data.TerminalSessionResult
import com.motionsalt.agent.data.ThemeChoice
import com.motionsalt.agent.data.TransferItem
import com.motionsalt.agent.data.TransferStatus
import com.motionsalt.colabhost.ColabAccount
import com.motionsalt.core.AgentAlert
import com.motionsalt.core.AgentAlertKind
import com.motionsalt.core.AgentEvent
import com.motionsalt.core.ApiProviders
import com.motionsalt.core.ProviderKeyRecord
import com.motionsalt.core.ChatSummary
import com.motionsalt.core.ConnectionPhase
import com.motionsalt.core.DEFAULT_DATA_REPO
import com.motionsalt.core.ColabLaunch
import com.motionsalt.core.ErrorMessages
import com.motionsalt.core.OpenChatsAction
import com.motionsalt.core.SendAction
import com.motionsalt.core.SessionNavigation
import com.motionsalt.core.ShowColabAction
import com.motionsalt.agent.BuildConfig
import com.motionsalt.core.ModelInfo
import com.motionsalt.core.ProjectFileEntry
import com.motionsalt.core.Protocol
import com.motionsalt.core.Redaction
import com.motionsalt.core.TimelineItem
import com.motionsalt.core.TimelineReducer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.WebSocket
import java.io.OutputStream

data class PendingAttachment(
    val uri: Uri,
    val name: String,
    val sizeBytes: Long,
    val mimeType: String,
)

enum class AppRoute {
    Home,
    Terminal,
    Chat,
    Settings,
}

data class AgentUiState(
    val route: AppRoute = AppRoute.Home,
    val themeChoice: ThemeChoice = ThemeChoice.Dark,
    val termsAccepted: Boolean = false,
    val hasPat: Boolean = false,
    val patMasked: String = "Not configured",
    val dataRepo: String = DEFAULT_DATA_REPO,
    val repoTestStatus: String? = null,
    val repoTesting: Boolean = false,
    val phase: ConnectionPhase = ConnectionPhase.Disconnected,
    val statusText: String = "",
    val errorText: String? = null,
    val agyVersion: String = "",
    val colab: ColabHostState = ColabHostState(),
    val loginUrl: String? = null,
    val loginSubmitting: Boolean = false,
    val loginError: String? = null,
    val models: List<ModelInfo> = emptyList(),
    val selectedModelId: String = "",
    val chats: List<ChatSummary> = emptyList(),
    val loadingChats: Boolean = false,
    val currentChatId: String? = null,
    val currentChatTitle: String = "New chat",
    val timeline: List<TimelineItem> = emptyList(),
    val isStreaming: Boolean = false,
    val saveStatusText: String = "",
    val pendingAttachments: List<PendingAttachment> = emptyList(),
    val workspaceFiles: List<ProjectFileEntry> = emptyList(),
    val showFilesSheet: Boolean = false,
    val statusBanner: String? = null,
    val liveSession: Boolean = false,
    val liveAccountId: String? = null,
    val offline: Boolean = false,
    val connectOffer: Boolean = false,
    val pendingDraft: String = "",
    val terminalFiles: List<TerminalFileItem> = emptyList(),
    val terminalFilesPath: String = "",
    val terminalFilesRoot: String = "",
    val filesUpdatedAtMs: Long = 0L,
    val openedFilePreview: TerminalFilePreview? = null,
    val openedFileUpdatedAtMs: Long = 0L,
    val loadingFilePreview: Boolean = false,
    val loadingFiles: Boolean = false,
    val uploadingFiles: Boolean = false,
    val transfers: List<TransferItem> = emptyList(),
    val termSessionStatus: TerminalSessionResult? = null,
    val termSettingsUpdatedAtMs: Long = 0L,
    val chatsUpdatedAtMs: Long = 0L,
    val modelsUpdatedAtMs: Long = 0L,
    val runWithoutAsking: Boolean = true,
    val selectedAgent: String = AgentEngine.Antigravity.id,
    val apiKeyMasks: Map<String, String> = emptyMap(),
    val apiKeyTestingId: String? = null,
    val apiKeyTestMessages: Map<String, Pair<Boolean, String>> = emptyMap(),
    val apiKeysSyncStatus: String? = null,
    val apiKeysSyncing: Boolean = false,
)

class AgentViewModel(app: Application) : AndroidViewModel(app) {
    private val msaApp = app as MsaApp
    private val prefs = msaApp.prefs
    private val patStorage = msaApp.patStorage
    private val apiKeysStorage = msaApp.apiKeysStorage
    private val cacheStore = msaApp.cacheStore
    private val transferManager = msaApp.transferManager
    private val ghClient = GitHubDataRepoClient()
    private val keyTester = ProviderKeyTester()

    private val _ui = MutableStateFlow(
        AgentUiState(
            themeChoice = prefs.theme,
            termsAccepted = prefs.termsNoticeAccepted,
            hasPat = patStorage.hasPat(),
            patMasked = patStorage.maskedSummary(),
            dataRepo = prefs.dataRepo,
            selectedModelId = prefs.selectedModelId.orEmpty(),
            pendingDraft = prefs.chatDraft,
            runWithoutAsking = prefs.runWithoutAsking,
            selectedAgent = prefs.selectedAgent,
            apiKeyMasks = msaApp.apiKeysStorage.activeKeys().mapValues { ApiProviders.maskKey(it.value) },
        ),
    )
    val ui: StateFlow<AgentUiState> = _ui.asStateFlow()

    val colabHost = ColabHostManager(
        app = app,
        onPairingCode = { code -> connectWithCode(code) },
        onDisconnectAlert = { reason, _ ->
            api = null
            transferManager.setClient(null)
            terminal.disconnect()
            _ui.update { it.copy(errorText = "Colab disconnected: $reason", phase = ConnectionPhase.Disconnected, liveSession = false, liveAccountId = null) }
        },
    )

    private var api: AgentApiClient? = null
    private var webSocket: WebSocket? = null
    private var wsReconnectJob: Job? = null
    private var peersPollJob: Job? = null
    private var activeAccountId: String? = prefs.selectedAccountId
    private val diagNotes = ArrayDeque<String>()

    var onOpenExternalUrl: ((String) -> Unit)? = null
    private val routeBackStack = ArrayDeque<AppRoute>()
    @Volatile
    private var appInForeground: Boolean = true
    @Volatile
    private var lastSyncedDark: Boolean? = null

    fun setAppInForeground(foreground: Boolean) {
        appInForeground = foreground
    }

    private fun currentAgentLabel(): String =
        if (_ui.value.selectedAgent == AgentEngine.OpenCode.id) "OpenCode" else "Antigravity"

    private fun currentAccountNickname(): String? {
        val cs = colabHost.state.value
        return cs.activeAccount?.nickname
            ?: cs.accounts.firstOrNull { it.id == activeAccountId }?.nickname
    }

    private fun handleAgentAlert(alert: AgentAlert) {
        val cur = _ui.value
        val watchingTerminal = appInForeground && cur.route == AppRoute.Terminal && !cur.colab.isBrowserVisible
        when (alert.kind) {
            AgentAlertKind.Connected -> SessionService.postConnectedAlert(getApplication(), currentAgentLabel(), currentAccountNickname())
            AgentAlertKind.Disconnected, AgentAlertKind.RuntimeEnded ->
                SessionService.postDisconnectAlert(getApplication(), alert.body, currentAccountNickname())
            AgentAlertKind.WaitingForInput, AgentAlertKind.AgentFinished -> {
                if (!watchingTerminal) {
                    SessionService.postAgentAlert(getApplication(), alert.title, alert.body)
                }
            }
        }
    }

    val terminal = TerminalWebViewController(
        scope = viewModelScope,
        onOpenUrl = { url -> onOpenExternalUrl?.invoke(url) },
        onNote = { msg -> note(msg) },
        prefs = prefs,
        cacheStore = cacheStore,
        onAgentAlert = { alert -> handleAgentAlert(alert) },
        agentLabelProvider = { currentAgentLabel() },
    )

    private fun note(msg: String) {
        synchronized(diagNotes) {
            diagNotes.addLast("${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())} $msg")
            while (diagNotes.size > 120) diagNotes.removeFirst()
        }
    }

    private fun friendly(exc: Throwable): String =
        Redaction.redact(if (exc is ApiException) exc.message.orEmpty() else ErrorMessages.fromNetwork(exc.message))

    /** With no live session, try the last known address once so the report says what the tunnel returns right now. */
    private fun probeLastBackend(): String {
        val code = prefs.lastCode
        if (code.isNullOrBlank()) return "(not connected to a backend, and no earlier connection code is stored)"
        val pairing = runCatching { Protocol.parse(code) }.getOrNull() ?: return "(not connected; the stored connection code could not be read)"
        val probe = AgentApiClient(pairing) { note("probe: $it") }
        val health = runCatching { probe.health().toString() }.getOrElse { "health failed: ${friendly(it)}" }
        val log = runCatching { probe.backendLog() }.getOrElse { "backend log unavailable: ${friendly(it)}" }
        return "(not connected) live probe of ${runCatching { java.net.URI(pairing.url).host }.getOrNull()}:\nhealth: $health\n$log"
    }

    /** Builds a redacted report (app state, recent app events, backend log if reachable) for the Copy log button. */
    fun collectDiagnostics(onReady: (String) -> Unit) {
        val client = api
        val snapshot = _ui.value
        viewModelScope.launch(Dispatchers.IO) {
            val backend = if (client != null) {
                runCatching { client.backendLog() }.getOrElse { "(backend log unavailable: ${friendly(it)})" }
            } else {
                probeLastBackend()
            }
            val notes = synchronized(diagNotes) { diagNotes.joinToString("\n") }
            val text = buildString {
                appendLine("MOTIONSALT Agent diagnostics")
                appendLine("app ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                appendLine("phase=${snapshot.phase} live=${snapshot.liveSession} offline=${snapshot.offline} route=${snapshot.route}")
                appendLine("status=${snapshot.statusText}")
                appendLine("error=${snapshot.errorText.orEmpty()}")
                appendLine("--- app events ---")
                appendLine(notes)
                appendLine("--- backend log ---")
                appendLine(backend)
            }
            val clean = Redaction.redact(text)
            withContext(Dispatchers.Main) { onReady(clean) }
        }
    }

    init {
        viewModelScope.launch {
            colabHost.state.collect { cs ->
                _ui.update { it.copy(colab = cs) }
            }
        }
        viewModelScope.launch {
            transferManager.transfers.collect { list ->
                val busy = list.any { it.status == TransferStatus.Queued || it.status == TransferStatus.Running || it.status == TransferStatus.Retrying }
                _ui.update { it.copy(transfers = list, uploadingFiles = busy) }
            }
        }
        SessionService.onStopRequested = {
            viewModelScope.launch { disconnectAll(stopColab = true) }
        }
        colabHost.refreshAccounts()
        val accounts = colabHost.state.value.accounts
        val sel = activeAccountId?.takeIf { id -> accounts.any { it.id == id } } ?: accounts.firstOrNull()?.id
        if (sel != null) {
            activeAccountId = sel
            colabHost.selectAccount(sel)
        }
        loadAccountCaches(sel ?: "default")
        if (patStorage.hasPat()) {
            syncProviderKeys(silent = true)
        }
    }

    private fun currentAccountKey(): String = activeAccountId?.ifBlank { "default" } ?: "default"

    private fun loadAccountCaches(accountId: String) {
        val acct = accountId.ifBlank { "default" }
        terminal.bindAccount(acct)
        viewModelScope.launch(Dispatchers.IO) {
            val cachedFiles = cacheStore.loadFileListing(acct, "")
            val cachedChats = cacheStore.loadChatList(acct)
            val cachedModels = cacheStore.loadModels(acct)
            val cachedSettings = cacheStore.loadTermSettings(acct)
            _ui.update { cur ->
                cur.copy(
                    terminalFiles = if (cur.terminalFiles.isEmpty() && cachedFiles != null) cachedFiles.value.items else cur.terminalFiles,
                    terminalFilesRoot = if (cur.terminalFilesRoot.isBlank() && cachedFiles != null) cachedFiles.value.root else cur.terminalFilesRoot,
                    filesUpdatedAtMs = if (cur.filesUpdatedAtMs == 0L && cachedFiles != null) cachedFiles.updatedAtMs else cur.filesUpdatedAtMs,
                    chats = if (cur.chats.isEmpty() && cachedChats != null) cachedChats.value else cur.chats,
                    chatsUpdatedAtMs = if (cur.chatsUpdatedAtMs == 0L && cachedChats != null) cachedChats.updatedAtMs else cur.chatsUpdatedAtMs,
                    models = if (cur.models.isEmpty() && cachedModels != null) cachedModels.models else cur.models,
                    selectedModelId = if (cur.selectedModelId.isBlank() && cachedModels != null) cachedModels.selectedModelId else cur.selectedModelId,
                    modelsUpdatedAtMs = if (cur.modelsUpdatedAtMs == 0L && cachedModels != null) cachedModels.updatedAtMs else cur.modelsUpdatedAtMs,
                    termSessionStatus = cur.termSessionStatus ?: cachedSettings?.value,
                    termSettingsUpdatedAtMs = if (cur.termSettingsUpdatedAtMs == 0L && cachedSettings != null) cachedSettings.updatedAtMs else cur.termSettingsUpdatedAtMs,
                )
            }
        }
    }

    fun openOfflineTerminalCache(account: ColabAccount) {
        activeAccountId = account.id
        prefs.selectedAccountId = account.id
        colabHost.selectAccount(account.id)
        loadAccountCaches(account.id)
        _ui.update {
            it.copy(
                route = AppRoute.Terminal,
                offline = true,
                errorText = null,
                statusBanner = "Offline cache for ${account.nickname}. Prompts typed here will queue until Colab connects.",
            )
        }
    }

    override fun onCleared() {
        terminal.destroyWebView()
        super.onCleared()
    }

    fun navigate(route: AppRoute) {
        val cur = _ui.value.route
        if (cur != route) {
            if (route == AppRoute.Home) {
                routeBackStack.clear()
            } else if (routeBackStack.lastOrNull() != cur) {
                routeBackStack.addLast(cur)
                while (routeBackStack.size > 16) routeBackStack.removeFirst()
            }
        }
        _ui.update { it.copy(route = route) }
    }

    /** A1: Pop back to the previous screen (never exits app unexpectedly). */
    fun goBackRoute(): Boolean {
        val cur = _ui.value.route
        if (cur == AppRoute.Home) return false
        val target = if (routeBackStack.isNotEmpty()) routeBackStack.removeLast() else AppRoute.Home
        _ui.update { it.copy(route = if (target == cur) AppRoute.Home else target) }
        return true
    }

    /** A3: Minimize terminal while keeping WebView, buffer, draft & WS alive. */
    fun minimizeTerminal() {
        val prev = routeBackStack.lastOrNull()?.takeIf { it != AppRoute.Terminal } ?: AppRoute.Home
        routeBackStack.remove(prev)
        _ui.update { it.copy(route = prev) }
    }

    /** A3: Restore terminal without reloading. */
    fun restoreTerminal() {
        colabHost.hideBrowser()
        navigate(AppRoute.Terminal)
    }

    /** A8: Push live light/dark theme to backend (OpenCode tui.json/kv.json + COLORFGBG). */
    fun syncThemeToBackend(isDark: Boolean) {
        lastSyncedDark = isDark
        val client = api ?: return
        val mode = if (isDark) "dark" else "light"
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { client.updateTerminalConfig(theme = mode) }
        }
    }

    fun acceptTermsNotice() {
        prefs.termsNoticeAccepted = true
        _ui.update { it.copy(termsAccepted = true) }
    }

    fun setTheme(choice: ThemeChoice) {
        prefs.theme = choice
        _ui.update { it.copy(themeChoice = choice) }
    }

    fun setRunWithoutAsking(enabled: Boolean) {
        prefs.runWithoutAsking = enabled
        _ui.update { it.copy(runWithoutAsking = enabled) }
        val client = api ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { client.updateTerminalConfig(runWithoutAsking = enabled) }
        }
    }

    fun setSelectedAgent(agentId: String, restartIfLive: Boolean = true) {
        val clean = if (agentId == AgentEngine.OpenCode.id) AgentEngine.OpenCode.id else AgentEngine.Antigravity.id
        val changed = clean != _ui.value.selectedAgent
        prefs.selectedAgent = clean
        _ui.update { it.copy(selectedAgent = clean) }
        val client = api ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { client.updateTerminalConfig(agent = clean) }
            if (restartIfLive && changed) {
                withContext(Dispatchers.Main) {
                    terminal.restartProcess(agent = clean)
                }
            }
        }
    }

    private fun refreshKeyMasks(records: Map<String, ProviderKeyRecord> = apiKeysStorage.loadRecords()) {
        val masks = records
            .filterValues { !it.deleted && it.apiKey.isNotBlank() }
            .mapValues { ApiProviders.maskKey(it.value.apiKey) }
        _ui.update { it.copy(apiKeyMasks = masks) }
    }

    fun saveProviderKey(providerId: String, rawKey: String) {
        val trimmed = rawKey.trim()
        if (trimmed.isEmpty()) return
        Redaction.registerSecret(trimmed)
        runCatching {
            val updated = apiKeysStorage.upsertKey(providerId, trimmed)
            refreshKeyMasks(updated)
        }.onSuccess {
            val active = apiKeysStorage.activeKeys()
            api?.let { c -> viewModelScope.launch(Dispatchers.IO) { runCatching { c.pushProviderKeysToBackend(active) } } }
            syncProviderKeys(silent = false)
        }.onFailure { e ->
            _ui.update { it.copy(apiKeysSyncStatus = Redaction.redact(e.message ?: "Could not save key.")) }
        }
    }

    fun deleteProviderKey(providerId: String) {
        val updated = apiKeysStorage.deleteKey(providerId)
        refreshKeyMasks(updated)
        _ui.update { it.copy(apiKeyTestMessages = it.apiKeyTestMessages - providerId) }
        val active = apiKeysStorage.activeKeys()
        api?.let { c -> viewModelScope.launch(Dispatchers.IO) { runCatching { c.pushProviderKeysToBackend(active) } } }
        syncProviderKeys(silent = false)
    }

    fun testProviderKey(providerId: String) {
        val key = apiKeysStorage.activeKeys()[providerId]
        if (key.isNullOrBlank()) {
            _ui.update {
                it.copy(apiKeyTestMessages = it.apiKeyTestMessages + (providerId to (false to "Add an API key first.")))
            }
            return
        }
        _ui.update { it.copy(apiKeyTestingId = providerId) }
        viewModelScope.launch(Dispatchers.IO) {
            val client = api
            val res = if (client != null) {
                runCatching { client.testProviderKeyOnBackend(providerId, key) }
                    .getOrElse { keyTester.testKey(providerId, key) }
            } else {
                keyTester.testKey(providerId, key)
            }
            _ui.update {
                it.copy(
                    apiKeyTestingId = null,
                    apiKeyTestMessages = it.apiKeyTestMessages + (providerId to (res.ok to Redaction.redact(res.message))),
                )
            }
        }
    }

    fun syncProviderKeys(silent: Boolean = false) {
        val pat = patStorage.loadPat()
        val repo = _ui.value.dataRepo
        if (pat.isNullOrBlank()) {
            if (!silent) {
                _ui.update { it.copy(apiKeysSyncStatus = "Saved locally. Configure a GitHub PAT to sync keys with teammates.") }
            }
            return
        }
        _ui.update { it.copy(apiKeysSyncing = true, apiKeysSyncStatus = if (silent) it.apiKeysSyncStatus else "Syncing keys...") }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val local = apiKeysStorage.loadRecords()
                val merged = ghClient.syncProviderKeys(pat, repo, local)
                apiKeysStorage.saveRecords(merged)
                val active = apiKeysStorage.activeKeys()
                api?.let { c -> runCatching { c.pushProviderKeysToBackend(active) } }
                merged
            }.onSuccess { merged ->
                refreshKeyMasks(merged)
                val activeCount = merged.values.count { !it.deleted && it.apiKey.isNotBlank() }
                _ui.update {
                    it.copy(
                        apiKeysSyncing = false,
                        apiKeysSyncStatus = if (silent && activeCount == 0) it.apiKeysSyncStatus
                        else "Synced $activeCount active key(s) with $repo.",
                    )
                }
            }.onFailure { e ->
                _ui.update {
                    it.copy(
                        apiKeysSyncing = false,
                        apiKeysSyncStatus = if (silent) it.apiKeysSyncStatus else Redaction.redact(e.message ?: "Key sync failed."),
                    )
                }
            }
        }
    }

    fun savePatAndRepo(rawPat: String, rawRepo: String) {
        val cleanRepo = rawRepo.trim().ifEmpty { DEFAULT_DATA_REPO }
        if (cleanRepo.equals("motionssalt/motionsalt-agent", ignoreCase = true)) {
            _ui.update { it.copy(repoTestStatus = "Refused: cannot store user data in the public app repository.") }
            return
        }
        prefs.dataRepo = cleanRepo
        if (rawPat.isNotBlank()) {
            patStorage.savePat(rawPat.trim())
        }
        _ui.update {
            it.copy(
                hasPat = patStorage.hasPat(),
                patMasked = patStorage.maskedSummary(),
                dataRepo = prefs.dataRepo,
                repoTestStatus = null,
            )
        }
        testPrivateRepo()
    }

    fun clearPat() {
        patStorage.clearPat()
        _ui.update {
            it.copy(
                hasPat = false,
                patMasked = patStorage.maskedSummary(),
                repoTestStatus = "GitHub PAT removed from Keystore.",
            )
        }
    }

    fun testPrivateRepo() {
        val pat = patStorage.loadPat()
        val repo = _ui.value.dataRepo
        if (pat.isNullOrBlank()) {
            _ui.update { it.copy(repoTestStatus = "Enter a GitHub PAT first.") }
            return
        }
        _ui.update { it.copy(repoTesting = true, repoTestStatus = "Checking private repository...") }
        viewModelScope.launch(Dispatchers.IO) {
            val msg = runCatching {
                val res = ghClient.verifyPrivateDataRepo(pat, repo)
                if (res.canPush) {
                    "Verified private repository (${res.repo}) with write access."
                } else {
                    "Repository is private, but PAT lacks write permission."
                }
            }.getOrElse { it.message ?: "Verification failed." }
            _ui.update { it.copy(repoTesting = false, repoTestStatus = msg) }
        }
    }

    fun startAddAccount(nickname: String) {
        if (!patStorage.hasPat()) {
            _ui.update { it.copy(errorText = "Please save your GitHub PAT in Settings before connecting.", route = AppRoute.Settings) }
            return
        }
        colabHost.startAddAccount(nickname)
    }

    fun openAccountColab(account: ColabAccount) {
        if (!patStorage.hasPat()) {
            _ui.update { it.copy(errorText = "Please save your GitHub PAT in Settings before connecting.", route = AppRoute.Settings) }
            return
        }
        if (SessionNavigation.colabLaunch(api != null, colabHost.state.value.isSessionActive) == ColabLaunch.ReturnToLiveSession && api != null) {
            note("openAccountColab ignored: a live session exists")
            _ui.update { it.copy(route = AppRoute.Terminal, statusBanner = "A session is already running, so you were taken back to it. Stop it first to start a new one.") }
            return
        }
        activeAccountId = account.id
        prefs.selectedAccountId = account.id
        _ui.update {
            it.copy(
                phase = ConnectionPhase.OpeningColab,
                statusText = "Loading Colab for ${account.nickname}...",
                errorText = null,
            )
        }
        colabHost.openColabFor(account)
    }

    fun deleteAccount(account: ColabAccount) {
        viewModelScope.launch(Dispatchers.IO) {
            val pat = patStorage.loadPat()
            val repo = _ui.value.dataRepo
            var remoteNote = ""
            if (!pat.isNullOrBlank()) {
                runCatching {
                    val removed = ghClient.purgeAccountData(pat, repo, account.id)
                    remoteNote = " Removed $removed saved release(s) from private data repo."
                }.onFailure {
                    remoteNote = " Could not remove remote data: ${it.message}"
                }
            }
            withContext(Dispatchers.Main) {
                colabHost.deleteAccount(account.id)
                if (activeAccountId == account.id) {
                    activeAccountId = colabHost.state.value.accounts.firstOrNull()?.id
                    prefs.selectedAccountId = activeAccountId
                }
                _ui.update { it.copy(statusBanner = "Deleted account ${account.nickname}.$remoteNote") }
            }
        }
    }

    fun connectWithCode(rawCode: String) {
        val pat = patStorage.loadPat()
        if (pat.isNullOrBlank()) {
            _ui.update { it.copy(errorText = "Please enter your GitHub PAT in Settings first.", route = AppRoute.Settings) }
            return
        }
        val pairing = runCatching { Protocol.parse(rawCode) }.getOrElse { e ->
            _ui.update { it.copy(errorText = e.message ?: "Invalid connection code") }
            return
        }
        val acctId = activeAccountId
            ?: colabHost.state.value.activeAccount?.id
            ?: colabHost.state.value.accounts.firstOrNull()?.id
            ?: "default"
        activeAccountId = acctId
        prefs.selectedAccountId = acctId
        prefs.lastCode = Protocol.encode(pairing)
        prefs.sessionActive = true
        loadAccountCaches(acctId)

        _ui.update {
            it.copy(
                phase = ConnectionPhase.ConnectingBackend,
                statusText = "Connecting to Colab backend...",
                errorText = null,
                route = AppRoute.Terminal,
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val client = AgentApiClient(pairing) { note(it) }
                note("connecting to backend at ${runCatching { java.net.URI(pairing.url).host }.getOrNull()}")
                val h = client.health()
                val agyVer = h.optString("agy_version", "unknown")
                transferManager.setClient(client)
                _ui.update { it.copy(phase = ConnectionPhase.RestoringAuth, statusText = "Restoring account login & workspace...") }
                val teammateName = colabHost.state.value.accounts.firstOrNull { it.id == acctId }?.nickname ?: acctId
                val termSess = client.openTerminalSession(
                    pat,
                    acctId,
                    _ui.value.dataRepo,
                    runWithoutAsking = _ui.value.runWithoutAsking,
                    agent = _ui.value.selectedAgent,
                    teammate = teammateName,
                    theme = if (lastSyncedDark == false) "light" else "dark",
                )
                note("term/session ok: creds=${termSess.hasCredentials} restored=${termSess.restored} peers=${termSess.peers.size}")
                api = client
                val localKeys = apiKeysStorage.activeKeys()
                if (localKeys.isNotEmpty()) {
                    runCatching { client.pushProviderKeysToBackend(localKeys) }
                }
                val now = System.currentTimeMillis()
                cacheStore.saveTermSettings(acctId, termSess, now)
                val restoredSummary = buildList {
                    if ((termSess.restored["auth"] ?: 0) > 0) add("credentials")
                    if ((termSess.restored["conv"] ?: 0) > 0) add("conversations")
                    if ((termSess.restored["work"] ?: 0) > 0) add("workspace")
                }
                val banner = when {
                    termSess.conflicts.isNotEmpty() ->
                        "Synced with teammates — both copies kept for: ${termSess.conflicts.joinToString(", ")}"
                    restoredSummary.isNotEmpty() ->
                        "Restored ${restoredSummary.joinToString(", ")} from your private data repo."
                    !termSess.hasCredentials ->
                        "No saved Antigravity login yet. Use the sign-in menu or link in the terminal."
                    else -> null
                }
                _ui.update {
                    it.copy(
                        phase = ConnectionPhase.Ready,
                        statusText = "Connected",
                        agyVersion = agyVer,
                        liveSession = true,
                        liveAccountId = acctId,
                        offline = false,
                        termSessionStatus = termSess,
                        termSettingsUpdatedAtMs = now,
                        terminalFilesRoot = termSess.workdir,
                        statusBanner = banner,
                    )
                }
                val agentLabel = currentAgentLabel()
                SessionService.update(getApplication(), "MOTIONSALT Agent · $agentLabel", "Connected to $teammateName")
                SessionService.postConnectedAlert(getApplication(), agentLabel, teammateName)
                withContext(Dispatchers.Main) {
                    terminal.attachClient(client)
                }
                startPeersPolling(client, acctId)
                refreshTerminalFiles("")
            }.onFailure { exc ->
                val msg = friendly(exc)
                note("connect failed: $msg")
                api = null
                transferManager.setClient(null)
                _ui.update {
                    it.copy(
                        phase = ConnectionPhase.Error,
                        errorText = msg,
                        statusText = "Connection failed",
                        liveSession = false,
                        liveAccountId = null,
                    )
                }
            }
        }
    }

    private suspend fun finishConnectedSetup(
        client: AgentApiClient,
        initModels: List<ModelInfo>,
        agyVersion: String,
        restoredAuth: Boolean,
    ) {
        val chats = runCatching { client.listChats() }.getOrDefault(emptyList())
        val models = initModels.ifEmpty { runCatching { client.listModels(refresh = true) }.getOrDefault(emptyList()) }
        val chosenModel = _ui.value.selectedModelId.takeIf { id -> models.any { it.id == id } }
            ?: models.firstOrNull()?.id.orEmpty()
        prefs.selectedModelId = chosenModel
        val now = System.currentTimeMillis()
        val acct = currentAccountKey()
        cacheStore.saveChatList(acct, chats, now)
        cacheStore.saveModels(acct, models, chosenModel, now)

        _ui.update {
            it.copy(
                phase = ConnectionPhase.Ready,
                statusText = if (restoredAuth) "Login restored" else "Connected",
                agyVersion = agyVersion,
                models = models,
                selectedModelId = chosenModel,
                modelsUpdatedAtMs = now,
                chats = chats,
                chatsUpdatedAtMs = now,
                loginUrl = null,
                loginSubmitting = false,
                loginError = null,
                offline = false,
                connectOffer = false,
            )
        }

        val currentId = _ui.value.currentChatId
        if (currentId != null && chats.any { it.id == currentId }) {
            openChatInternal(client, currentId)
        } else if (chats.isEmpty()) {
            createChatInternal(client)
        } else {
            openChatInternal(client, chats.first().id)
        }
        val draft = _ui.value.pendingDraft
        if (draft.isNotBlank()) {
            _ui.update { it.copy(pendingDraft = "") }
            sendMessage(draft)
        }
    }

    /** Antigravity said the saved login has no license: clear it on the runtime and run the sign-in flow again. */
    fun signInAgain() {
        val client = api ?: run {
            _ui.update { it.copy(connectOffer = true, errorText = "Connect to Colab first, then tap Sign in again.") }
            return
        }
        note("user: sign in again (logout + new sign-in)")
        _ui.update {
            it.copy(
                phase = ConnectionPhase.NeedsAntigravitySignIn,
                statusText = "Signing out of Antigravity...",
                loginUrl = null,
                loginError = null,
                errorText = null,
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { client.logout() }.onFailure { note("logout failed: ${it.message}") }
            runCatching { client.startLogin() }
                .onSuccess { url -> _ui.update { it.copy(loginUrl = url, statusText = "Antigravity sign-in required") } }
                .onFailure { e -> _ui.update { it.copy(loginError = friendly(e)) } }
        }
    }

    fun refreshLoginUrl() {
        val client = api ?: return
        _ui.update { it.copy(loginError = null, statusText = "Generating sign-in link...") }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { client.startLogin() }
                .onSuccess { url -> _ui.update { it.copy(loginUrl = url) } }
                .onFailure { e -> _ui.update { it.copy(loginError = friendly(e)) } }
        }
    }

    fun submitAntigravityCode(codeOrUrl: String) {
        val client = api ?: return
        if (codeOrUrl.isBlank()) {
            _ui.update { it.copy(loginError = "Paste the authorization code or callback URL first.") }
            return
        }
        _ui.update { it.copy(loginSubmitting = true, loginError = null) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val (ok, err) = client.submitLogin(codeOrUrl.trim())
                if (!ok) {
                    _ui.update { it.copy(loginSubmitting = false, loginError = err ?: "Sign-in failed.") }
                    return@launch
                }
                note("antigravity sign-in confirmed; login saved by backend")
                val models = runCatching { client.listModels(refresh = true) }.getOrDefault(emptyList())
                finishConnectedSetup(client, models, _ui.value.agyVersion, restoredAuth = false)
                _ui.update { it.copy(statusBanner = "Signed in to Antigravity. Your login is saved for next time.") }
            }.onFailure { exc ->
                note("sign-in failed: ${friendly(exc)}")
                _ui.update { it.copy(loginSubmitting = false, loginError = friendly(exc)) }
            }
        }
    }

    fun reconnectLastOrColab() {
        val saved = prefs.lastCode
        if (!saved.isNullOrBlank()) {
            connectWithCode(saved)
        } else {
            val acct = colabHost.state.value.activeAccount
                ?: colabHost.state.value.accounts.firstOrNull { it.id == activeAccountId }
                ?: colabHost.state.value.accounts.firstOrNull()
            if (acct != null) {
                openAccountColab(acct)
            } else {
                _ui.update { it.copy(route = AppRoute.Home, errorText = "Add or pick an account first.") }
            }
        }
    }

    /** Live-only actions offer to connect instead of silently doing nothing. */
    private fun liveClient(): AgentApiClient? {
        val c = api
        if (c == null || _ui.value.offline) {
            _ui.update { it.copy(connectOffer = true) }
            return null
        }
        return c
    }

    fun createNewChat() {
        val client = liveClient() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { createChatInternal(client) }
                .onFailure { e -> _ui.update { it.copy(errorText = e.message ?: "Could not create chat") } }
        }
    }

    private fun createChatInternal(client: AgentApiClient) {
        _ui.update { it.copy(loadingChats = true) }
        val res = client.createChat(title = "New chat", model = _ui.value.selectedModelId)
        val chats = runCatching { client.listChats() }.getOrDefault(_ui.value.chats)
        val mergedModels = res.models.ifEmpty { _ui.value.models }
        val chosen = _ui.value.selectedModelId.ifBlank { res.model }.ifBlank { mergedModels.firstOrNull()?.id.orEmpty() }
        _ui.update {
            it.copy(
                loadingChats = false,
                currentChatId = res.chatId,
                currentChatTitle = res.title,
                timeline = TimelineReducer.fromEvents(res.events),
                models = mergedModels,
                selectedModelId = chosen,
                workspaceFiles = res.files,
                chats = chats,
                saveStatusText = "",
                isStreaming = false,
            )
        }
    }

    fun openChat(chatId: String) {
        val client = api
        _ui.update { it.copy(loadingChats = true, errorText = null) }
        if (client == null || _ui.value.offline) {
            val summary = _ui.value.chats.firstOrNull { it.id == chatId }
            if (summary == null) {
                _ui.update { it.copy(loadingChats = false) }
                return
            }
            viewModelScope.launch(Dispatchers.IO) { loadOfflineChat(summary) }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { openChatInternal(client, chatId) }
                .onFailure { e -> _ui.update { it.copy(loadingChats = false, errorText = friendly(e)) } }
        }
    }

    // ---- G3: way back to chats ------------------------------------------------------------

    /** "Return to chat": a live session exists, so just show it. */
    fun returnToChat() {
        _ui.update { it.copy(route = AppRoute.Chat) }
    }

    fun returnToTerminal() {
        _ui.update { it.copy(route = AppRoute.Terminal) }
    }

    fun uploadTerminalAttachments(uris: List<Uri>) {
        if (api == null) {
            _ui.update { it.copy(errorText = "Connect to Colab first before attaching files.") }
            return
        }
        val cr = msaApp.contentResolver
        for (uri in uris) {
            var name = "upload"
            var size = -1L
            runCatching {
                cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val si = c.getColumnIndex(OpenableColumns.SIZE)
                        if (ni >= 0) name = c.getString(ni) ?: name
                        if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                    }
                }
            }
            transferManager.startUpload(
                filename = name,
                totalBytes = size,
                openStream = { runCatching { cr.openInputStream(uri) }.getOrNull() },
                typePath = true,
                onComplete = { res ->
                    _ui.update { it.copy(statusBanner = "Uploaded ${res.name} and typed path into terminal.") }
                    if (_ui.value.showFilesSheet) {
                        refreshTerminalFiles(_ui.value.terminalFilesPath)
                    }
                },
            )
        }
    }

    fun openTerminalFilesSheet() {
        _ui.update { it.copy(showFilesSheet = true) }
        refreshTerminalFiles(_ui.value.terminalFilesPath)
    }

    fun refreshTerminalFiles(relPath: String = "") {
        val acct = currentAccountKey()
        val cached = cacheStore.loadFileListing(acct, relPath)
        if (cached != null) {
            _ui.update {
                it.copy(
                    terminalFilesRoot = cached.value.root,
                    terminalFilesPath = cached.value.path,
                    terminalFiles = cached.value.items,
                    filesUpdatedAtMs = cached.updatedAtMs,
                )
            }
        } else {
            _ui.update { it.copy(terminalFilesPath = relPath) }
        }
        val client = api ?: run {
            _ui.update { it.copy(loadingFiles = false) }
            return
        }
        _ui.update { it.copy(loadingFiles = true) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { client.listTerminalFiles(relPath) }
                .onSuccess { listing ->
                    val now = System.currentTimeMillis()
                    cacheStore.saveFileListing(acct, listing, now)
                    _ui.update {
                        it.copy(
                            loadingFiles = false,
                            terminalFilesRoot = listing.root,
                            terminalFilesPath = listing.path,
                            terminalFiles = listing.items,
                            filesUpdatedAtMs = now,
                        )
                    }
                }
                .onFailure { e ->
                    _ui.update { it.copy(loadingFiles = false, errorText = friendly(e)) }
                }
        }
    }

    fun openTerminalFilePreview(relPath: String) {
        val acct = currentAccountKey()
        val cached = cacheStore.loadOpenedFile(acct, relPath)
        if (cached != null) {
            _ui.update {
                it.copy(
                    openedFilePreview = cached.value,
                    openedFileUpdatedAtMs = cached.updatedAtMs,
                    loadingFilePreview = api != null,
                )
            }
        } else {
            _ui.update {
                it.copy(
                    openedFilePreview = TerminalFilePreview(
                        path = relPath,
                        name = relPath.substringAfterLast('/'),
                        sizeBytes = 0L,
                        mtimeSec = 0L,
                        truncated = false,
                        content = "",
                    ),
                    openedFileUpdatedAtMs = 0L,
                    loadingFilePreview = api != null,
                )
            }
        }
        val client = api ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { client.readTerminalFile(relPath) }
                .onSuccess { preview ->
                    val now = System.currentTimeMillis()
                    cacheStore.saveOpenedFile(acct, preview, now)
                    _ui.update {
                        if (it.openedFilePreview?.path == relPath) {
                            it.copy(
                                openedFilePreview = preview,
                                openedFileUpdatedAtMs = now,
                                loadingFilePreview = false,
                            )
                        } else {
                            it
                        }
                    }
                }
                .onFailure { e ->
                    _ui.update {
                        it.copy(
                            loadingFilePreview = false,
                            errorText = if (cached == null) friendly(e) else it.errorText,
                        )
                    }
                }
        }
    }

    fun closeOpenedFilePreview() {
        _ui.update { it.copy(openedFilePreview = null, loadingFilePreview = false) }
    }

    fun insertTerminalPath(relPath: String) {
        val rootDir = _ui.value.terminalFilesRoot.trimEnd('/')
        val full = if (rootDir.isNotEmpty()) "$rootDir/$relPath" else relPath
        val quoted = if (Regex("[A-Za-z0-9._/@:+=,-]+").matches(full)) {
            full
        } else {
            "'" + full.replace("'", "'\\''") + "'"
        }
        terminal.sendRawText("$quoted ")
        terminal.focusTerminal()
    }

    fun downloadTerminalFileToUri(relPath: String, openDestination: () -> OutputStream?, onDone: (Boolean, String) -> Unit) {
        if (api == null) {
            onDone(false, "Not connected")
            return
        }
        val displayName = relPath.substringAfterLast('/')
        transferManager.startDownload(
            relPath = relPath,
            displayName = displayName,
            openDestination = openDestination,
            onComplete = { ok, msg ->
                viewModelScope.launch(Dispatchers.Main) {
                    onDone(ok, msg)
                }
            },
        )
    }

    fun cancelTransfer(id: String) = transferManager.cancel(id)
    fun dismissTransfer(id: String) = transferManager.dismiss(id)

    fun downloadTerminalFileTo(relPath: String, out: OutputStream, onDone: (Boolean, String) -> Unit) {
        val client = api ?: return onDone(false, "Not connected")
        viewModelScope.launch(Dispatchers.IO) {
            val res = runCatching {
                out.use { stream -> client.downloadTerminalFileTo(relPath, stream) }
            }
            withContext(Dispatchers.Main) {
                if (res.isSuccess) {
                    onDone(true, "Saved $relPath")
                } else {
                    onDone(false, res.exceptionOrNull()?.message ?: "Save failed")
                }
            }
        }
    }

    private fun startPeersPolling(client: AgentApiClient, acctId: String) {
        peersPollJob?.cancel()
        peersPollJob = viewModelScope.launch(Dispatchers.IO) {
            while (api === client) {
                kotlinx.coroutines.delay(30_000L)
                if (api !== client) break
                runCatching { client.termPersistStatus(refresh = true) }.onSuccess { st ->
                    val prevConflicts = _ui.value.termSessionStatus?.conflicts.orEmpty().toSet()
                    val newConflicts = st.conflicts.filter { it !in prevConflicts }
                    val now = System.currentTimeMillis()
                    cacheStore.saveTermSettings(acctId, st, now)
                    _ui.update { cur ->
                        cur.copy(
                            termSessionStatus = st,
                            termSettingsUpdatedAtMs = now,
                            statusBanner = if (newConflicts.isNotEmpty()) {
                                "Synced with teammates — both copies kept for: ${newConflicts.joinToString(", ")}"
                            } else cur.statusBanner,
                        )
                    }
                }
                runCatching { client.termStatus() }.onSuccess { ts ->
                    val routed = ts.optString("routed_via", "")
                    val agyMod = ts.optString("agy_model", "")
                    if (routed.isNotBlank() || agyMod.isNotBlank()) {
                        terminal.updateModelInfo(routed, agyMod)
                    }
                }
            }
        }
    }

    fun refreshTerminalPersistence() {
        val client = api ?: return
        val acct = currentAccountKey()
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { client.termPersistStatus(refresh = true) }
                .onSuccess { st ->
                    val now = System.currentTimeMillis()
                    cacheStore.saveTermSettings(acct, st, now)
                    _ui.update { it.copy(termSessionStatus = st, termSettingsUpdatedAtMs = now) }
                }
        }
    }

    fun saveTerminalStateNow() {
        val client = api ?: return
        val acct = currentAccountKey()
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val saved = client.saveTerminalStateNow()
                val st = client.termPersistStatus(refresh = true)
                val now = System.currentTimeMillis()
                cacheStore.saveTermSettings(acct, st, now)
                val banner = when {
                    st.conflicts.isNotEmpty() ->
                        "Saved (${saved.keys.joinToString(", ")}). Both copies kept for: ${st.conflicts.joinToString(", ")}"
                    saved.isEmpty() -> "Everything is already up to date."
                    else -> "Saved: ${saved.keys.joinToString(", ")}."
                }
                _ui.update {
                    it.copy(
                        termSessionStatus = st,
                        termSettingsUpdatedAtMs = now,
                        statusBanner = banner,
                    )
                }
            }.onFailure { e ->
                _ui.update { it.copy(errorText = friendly(e)) }
            }
        }
    }

    /** "Open chats" on an account: live session if it is this account's, otherwise history read from the data repo. */
    fun openChatsFor(account: ColabAccount) {
        val pat = patStorage.loadPat()
        when (SessionNavigation.openChats(api != null, _ui.value.liveAccountId, account.id, !pat.isNullOrBlank())) {
            OpenChatsAction.ShowLive -> _ui.update { it.copy(route = AppRoute.Chat, offline = false) }
            OpenChatsAction.NeedsPat -> _ui.update {
                it.copy(errorText = "Save your GitHub PAT in Settings to read saved chats.", route = AppRoute.Settings)
            }
            OpenChatsAction.ShowOffline -> {
                activeAccountId = account.id
                prefs.selectedAccountId = account.id
                note("opening saved chats for ${account.nickname} without Colab")
                val cachedList = cacheStore.loadChatList(account.id)
                val firstCached = cachedList?.value?.firstOrNull()?.let { cacheStore.loadChatDetail(account.id, it.id) }
                _ui.update {
                    it.copy(
                        route = AppRoute.Chat,
                        offline = true,
                        loadingChats = cachedList == null,
                        errorText = null,
                        chats = cachedList?.value ?: emptyList(),
                        chatsUpdatedAtMs = cachedList?.updatedAtMs ?: 0L,
                        timeline = firstCached?.let { c -> TimelineReducer.fromEvents(c.value.events) } ?: emptyList(),
                        currentChatId = firstCached?.value?.chatId,
                        currentChatTitle = firstCached?.value?.title ?: "Saved chats",
                        statusText = if (cachedList == null) "Reading saved chats from your data repo..." else "",
                    )
                }
                val repo = _ui.value.dataRepo
                viewModelScope.launch(Dispatchers.IO) {
                    runCatching {
                        val list = ghClient.fetchChatList(pat!!, repo, account.id)
                        val now = System.currentTimeMillis()
                        cacheStore.saveChatList(account.id, list, now)
                        _ui.update { it.copy(chats = list, chatsUpdatedAtMs = now, loadingChats = list.isNotEmpty(), statusText = "") }
                        if (list.isNotEmpty()) loadOfflineChat(list.first())
                        else _ui.update { it.copy(loadingChats = false, statusBanner = "No saved chats for ${account.nickname} yet. Connect to start one.") }
                    }.onFailure { e ->
                        note("offline chat list failed: ${e.message}")
                        _ui.update {
                            it.copy(
                                loadingChats = false,
                                statusText = "",
                                errorText = if (cachedList == null) Redaction.redact(e.message ?: "Could not read saved chats.") else it.errorText,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun loadOfflineChat(summary: ChatSummary) {
        val pat = patStorage.loadPat() ?: return
        val acct = activeAccountId ?: return
        val cached = cacheStore.loadChatDetail(acct, summary.id)
        if (cached != null) {
            _ui.update {
                it.copy(
                    loadingChats = false,
                    currentChatId = summary.id,
                    currentChatTitle = cached.value.title.ifBlank { summary.title },
                    timeline = TimelineReducer.fromEvents(cached.value.events),
                    saveStatusText = "Cached (${LocalCacheStore.formatUpdatedAgo(cached.updatedAtMs)})",
                    isStreaming = false,
                )
            }
        }
        runCatching {
            val stored = ghClient.fetchChat(pat, _ui.value.dataRepo, acct, summary)
            val now = System.currentTimeMillis()
            cacheStore.saveChatEvents(acct, summary.id, stored.title.ifBlank { summary.title }, stored.model, stored.events, now)
            _ui.update {
                it.copy(
                    loadingChats = false,
                    currentChatId = summary.id,
                    currentChatTitle = stored.title.ifBlank { summary.title },
                    timeline = TimelineReducer.fromEvents(stored.events),
                    saveStatusText = "Saved history (offline)",
                    isStreaming = false,
                )
            }
        }.onFailure { e ->
            note("offline chat failed: ${e.message}")
            _ui.update {
                it.copy(
                    loadingChats = false,
                    errorText = if (cached == null) Redaction.redact(e.message ?: "Could not read this chat.") else it.errorText,
                )
            }
        }
    }

    /** User accepted the "connect to send" offer. Reuses a live session; otherwise reconnects or opens Colab, never both. */
    fun confirmConnectOffer() {
        _ui.update { it.copy(connectOffer = false) }
        if (api != null && _ui.value.liveAccountId == activeAccountId) {
            _ui.update { it.copy(offline = false) }
            finishOfflineToLive()
            return
        }
        if (api != null) {
            _ui.update { it.copy(statusBanner = "Another account's session is running. Stop it first to connect this one.") }
            return
        }
        reconnectLastOrColab()
    }

    private fun finishOfflineToLive() {
        val client = api ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { finishConnectedSetup(client, _ui.value.models, _ui.value.agyVersion, restoredAuth = true) }
                .onFailure { e -> _ui.update { it.copy(errorText = friendly(e)) } }
        }
    }

    fun dismissConnectOffer() {
        _ui.update { it.copy(connectOffer = false, pendingDraft = "") }
    }

    private fun openChatInternal(client: AgentApiClient, chatId: String) {
        val acct = currentAccountKey()
        val cached = cacheStore.loadChatDetail(acct, chatId)
        if (cached != null) {
            _ui.update {
                it.copy(
                    loadingChats = false,
                    currentChatId = cached.value.chatId,
                    currentChatTitle = cached.value.title,
                    timeline = TimelineReducer.fromEvents(cached.value.events),
                    saveStatusText = "Cached (${LocalCacheStore.formatUpdatedAgo(cached.updatedAtMs)})",
                )
            }
        }
        val res = client.openChat(chatId)
        val mergedModels = res.models.ifEmpty { _ui.value.models }
        val chosen = res.model.ifBlank { _ui.value.selectedModelId }.ifBlank { mergedModels.firstOrNull()?.id.orEmpty() }
        val now = System.currentTimeMillis()
        cacheStore.saveChatEvents(acct, res.chatId, res.title, chosen, res.events, now)
        cacheStore.saveModels(acct, mergedModels, chosen, now)
        _ui.update {
            it.copy(
                loadingChats = false,
                currentChatId = res.chatId,
                currentChatTitle = res.title,
                timeline = TimelineReducer.fromEvents(res.events),
                models = mergedModels,
                selectedModelId = chosen,
                modelsUpdatedAtMs = now,
                workspaceFiles = res.files,
                saveStatusText = "Restored",
                isStreaming = false,
            )
        }
    }

    fun renameChat(chatId: String, newTitle: String) {
        val client = liveClient() ?: return
        if (newTitle.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                client.renameChat(chatId, newTitle.trim())
                val chats = client.listChats()
                _ui.update {
                    it.copy(
                        chats = chats,
                        currentChatTitle = if (it.currentChatId == chatId) newTitle.trim() else it.currentChatTitle,
                    )
                }
            }.onFailure { e -> _ui.update { it.copy(errorText = e.message ?: "Could not rename chat") } }
        }
    }

    fun deleteChat(chatId: String) {
        val client = liveClient() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                client.deleteChat(chatId)
                val chats = client.listChats()
                val wasCurrent = _ui.value.currentChatId == chatId
                _ui.update { it.copy(chats = chats) }
                if (wasCurrent) {
                    if (chats.isNotEmpty()) openChatInternal(client, chats.first().id) else createChatInternal(client)
                }
            }.onFailure { e -> _ui.update { it.copy(errorText = e.message ?: "Could not delete chat") } }
        }
    }

    fun selectModel(modelId: String) {
        prefs.selectedModelId = modelId
        _ui.update { it.copy(selectedModelId = modelId) }
        val client = api ?: return
        val cid = _ui.value.currentChatId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { client.setModel(cid, modelId) }
        }
    }

    fun addAttachments(uris: List<Uri>) {
        val cr = msaApp.contentResolver
        val added = uris.mapNotNull { uri ->
            var name = "file"
            var size = 0L
            runCatching {
                cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val si = c.getColumnIndex(OpenableColumns.SIZE)
                        if (ni >= 0) name = c.getString(ni) ?: name
                        if (si >= 0) size = c.getLong(si)
                    }
                }
            }
            val mime = cr.getType(uri) ?: "application/octet-stream"
            PendingAttachment(uri, name, size, mime)
        }
        _ui.update { it.copy(pendingAttachments = (it.pendingAttachments + added).distinctBy { a -> a.uri }) }
    }

    fun removeAttachment(uri: Uri) {
        _ui.update { it.copy(pendingAttachments = it.pendingAttachments.filterNot { a -> a.uri == uri }) }
    }

    fun sendMessage(text: String) {
        val liveForThisChat = api != null && !_ui.value.offline && _ui.value.phase == ConnectionPhase.Ready
        if (SessionNavigation.sendAction(liveForThisChat) == SendAction.OfferConnect) {
            if (text.isNotBlank()) _ui.update { it.copy(connectOffer = true, pendingDraft = text.trim()) }
            return
        }
        val client = api ?: return
        val cid = _ui.value.currentChatId ?: return
        val trimmed = text.trim()
        val atts = _ui.value.pendingAttachments
        if (trimmed.isEmpty() && atts.isEmpty()) return

        _ui.update { it.copy(isStreaming = true, saveStatusText = "", errorText = null, pendingAttachments = emptyList()) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val uploadedNames = mutableListOf<String>()
                for (att in atts) {
                    val bytes = msaApp.contentResolver.openInputStream(att.uri)?.use { it.readBytes() } ?: continue
                    uploadedNames += client.uploadAttachment(cid, att.name, bytes, att.mimeType)
                }
                client.startTurn(cid, trimmed.ifEmpty { "Please inspect the attached files." }, _ui.value.selectedModelId, uploadedNames)
            }.onFailure { exc ->
                _ui.update {
                    it.copy(
                        isStreaming = false,
                        errorText = friendly(exc),
                    )
                }
            }
        }
    }

    fun stopStreaming() {
        val client = api ?: return
        val cid = _ui.value.currentChatId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { client.stopTurn(cid) }
        }
    }

    fun answerPermission(reqId: String, optionId: String?, optionName: String) {
        val client = api ?: return
        val cid = _ui.value.currentChatId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { client.answerPermission(cid, reqId, optionId, optionName) }
                .onFailure { e -> _ui.update { it.copy(errorText = e.message ?: "Could not send permission choice") } }
        }
    }

    fun openWorkspaceFilesSheet() {
        _ui.update { it.copy(showFilesSheet = true) }
        refreshWorkspaceFiles()
    }

    fun closeWorkspaceFilesSheet() {
        _ui.update { it.copy(showFilesSheet = false) }
    }

    fun refreshWorkspaceFiles() {
        val client = api ?: return
        val cid = _ui.value.currentChatId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { client.listFiles(cid) }
                .onSuccess { files -> _ui.update { it.copy(workspaceFiles = files) } }
        }
    }

    fun saveWorkspaceFileToStream(relPath: String, out: OutputStream, onDone: (Boolean, String) -> Unit) {
        val client = api ?: return onDone(false, "Not connected")
        val cid = _ui.value.currentChatId ?: return onDone(false, "No active chat")
        viewModelScope.launch(Dispatchers.IO) {
            val res = runCatching {
                out.use { stream -> client.downloadFileTo(cid, relPath, stream) }
            }
            withContext(Dispatchers.Main) {
                if (res.isSuccess) {
                    onDone(true, "Saved $relPath")
                } else {
                    onDone(false, res.exceptionOrNull()?.message ?: "Save failed")
                }
            }
        }
    }

    fun dismissError() {
        _ui.update { it.copy(errorText = null, statusBanner = null) }
    }

    /** Show the Colab browser. Works with no backend connection (e.g. after "connect failed"). */
    fun showColab() {
        val cs = colabHost.state.value
        when (SessionNavigation.showColabAction(colabHost.webView != null)) {
            ShowColabAction.RevealBrowser -> colabHost.showBrowser()
            ShowColabAction.ReopenForAccount -> {
                val acct = cs.activeAccount
                    ?: cs.accounts.firstOrNull { it.id == activeAccountId }
                    ?: cs.accounts.firstOrNull()
                if (acct == null) {
                    _ui.update { it.copy(errorText = "No Colab account yet. Add one on the home screen first.") }
                } else {
                    note("showColab: reopening Colab for ${acct.nickname}")
                    colabHost.openColabFor(acct)
                }
            }
        }
    }

    /** Disconnect and stop runtime: best-effort backend shutdown, then tear down the Colab tab. Needs no backend. */
    fun disconnectAndStopRuntime() {
        note("user: disconnect and stop runtime (live=${api != null})")
        disconnectAll(stopColab = true)
        _ui.update { it.copy(errorText = null, statusBanner = "Disconnected. The Colab tab was closed and the runtime will be released.") }
    }

    fun disconnectAll(stopColab: Boolean) {
        wsReconnectJob?.cancel()
        peersPollJob?.cancel()
        webSocket?.close(1000, "user_disconnect")
        terminal.disconnect()
        webSocket = null
        val client = api
        api = null
        transferManager.setClient(null)
        prefs.sessionActive = false
        if (stopColab) {
            prefs.lastCode = null
            viewModelScope.launch(Dispatchers.IO) { client?.shutdown() }
            colabHost.stopSession()
            SessionService.stop(getApplication())
        }
        routeBackStack.clear()
        _ui.update {
            it.copy(
                phase = ConnectionPhase.Disconnected,
                isStreaming = false,
                statusText = "",
                route = AppRoute.Home,
                liveSession = false,
                liveAccountId = null,
            )
        }
    }

    private fun openWebSocket(client: AgentApiClient) {
        wsReconnectJob?.cancel()
        webSocket?.close(1000, "reopen")
        webSocket = client.connectWebSocket(
            onEvent = { ev -> handleStreamEvent(ev) },
            onClosed = { reason ->
                if (api === client && _ui.value.phase == ConnectionPhase.Ready) {
                    scheduleWsReconnect(client, reason)
                }
            },
        )
    }

    private fun scheduleWsReconnect(client: AgentApiClient, reason: String?) {
        wsReconnectJob?.cancel()
        wsReconnectJob = viewModelScope.launch(Dispatchers.IO) {
            _ui.update { it.copy(statusText = "Reconnecting stream...") }
            delay(2000)
            if (api !== client) return@launch
            val healthy = runCatching { client.health(); true }.getOrDefault(false)
            if (healthy) {
                openWebSocket(client)
                _ui.update { it.copy(statusText = "Connected") }
            } else {
                note("backend unreachable after stream closed: ${reason ?: "unreachable"}")
                api = null
                _ui.update {
                    it.copy(
                        phase = ConnectionPhase.Disconnected,
                        isStreaming = false,
                        liveSession = false,
                        liveAccountId = null,
                        errorText = "Connection lost (${ErrorMessages.fromNetwork(reason)}) Your chats are still readable; tap Reconnect to resume.",
                    )
                }
                SessionService.postDisconnectAlert(
                    getApplication(),
                    "Connection lost (${ErrorMessages.fromNetwork(reason)})",
                    currentAccountNickname(),
                )
            }
        }
    }

    private fun handleStreamEvent(ev: AgentEvent) {
        when (ev) {
            is AgentEvent.TurnEnd -> {
                _ui.update { it.copy(isStreaming = false) }
                refreshWorkspaceFiles()
                viewModelScope.launch(Dispatchers.IO) {
                    val client = api ?: return@launch
                    val chats = runCatching { client.listChats() }.getOrNull()
                    if (chats != null) {
                        val cid = _ui.value.currentChatId
                        val title = chats.firstOrNull { it.id == cid }?.title ?: _ui.value.currentChatTitle
                        _ui.update { it.copy(chats = chats, currentChatTitle = title) }
                    }
                }
            }
            is AgentEvent.SaveStatus -> {
                _ui.update {
                    it.copy(saveStatusText = if (ev.saved) "Saved" else ev.detail)
                }
            }
            else -> {
                _ui.update { it.copy(timeline = TimelineReducer.reduce(it.timeline, ev)) }
            }
        }
    }
}
