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
import com.motionsalt.agent.data.ApiException
import com.motionsalt.agent.data.GitHubDataRepoClient
import com.motionsalt.agent.data.ThemeChoice
import com.motionsalt.colabhost.ColabAccount
import com.motionsalt.core.AgentEvent
import com.motionsalt.core.ChatSummary
import com.motionsalt.core.ConnectionPhase
import com.motionsalt.core.DEFAULT_DATA_REPO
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
)

class AgentViewModel(app: Application) : AndroidViewModel(app) {
    private val msaApp = app as MsaApp
    private val prefs = msaApp.prefs
    private val patStorage = msaApp.patStorage
    private val ghClient = GitHubDataRepoClient()

    private val _ui = MutableStateFlow(
        AgentUiState(
            themeChoice = prefs.theme,
            termsAccepted = prefs.termsNoticeAccepted,
            hasPat = patStorage.hasPat(),
            patMasked = patStorage.maskedSummary(),
            dataRepo = prefs.dataRepo,
            selectedModelId = prefs.selectedModelId.orEmpty(),
        ),
    )
    val ui: StateFlow<AgentUiState> = _ui.asStateFlow()

    val colabHost = ColabHostManager(
        app = app,
        onPairingCode = { code -> connectWithCode(code) },
        onDisconnectAlert = { reason, _ ->
            _ui.update { it.copy(errorText = "Colab disconnected: $reason", phase = ConnectionPhase.Disconnected) }
        },
    )

    private var api: AgentApiClient? = null
    private var webSocket: WebSocket? = null
    private var wsReconnectJob: Job? = null
    private var activeAccountId: String? = prefs.selectedAccountId

    init {
        viewModelScope.launch {
            colabHost.state.collect { cs ->
                _ui.update { it.copy(colab = cs) }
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
    }

    fun navigate(route: AppRoute) {
        _ui.update { it.copy(route = route) }
    }

    fun acceptTermsNotice() {
        prefs.termsNoticeAccepted = true
        _ui.update { it.copy(termsAccepted = true) }
    }

    fun setTheme(choice: ThemeChoice) {
        prefs.theme = choice
        _ui.update { it.copy(themeChoice = choice) }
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

        _ui.update {
            it.copy(
                phase = ConnectionPhase.ConnectingBackend,
                statusText = "Connecting to Colab backend...",
                errorText = null,
                route = AppRoute.Chat,
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val client = AgentApiClient(pairing)
                client.health()
                _ui.update { it.copy(phase = ConnectionPhase.RestoringAuth, statusText = "Restoring account login...") }
                val init = client.initSession(pat, acctId, _ui.value.dataRepo)
                api = client
                openWebSocket(client)

                if (!init.signedIn) {
                    val loginUrl = client.startLogin()
                    _ui.update {
                        it.copy(
                            phase = ConnectionPhase.NeedsAntigravitySignIn,
                            statusText = "Antigravity sign-in required",
                            agyVersion = init.agyVersion,
                            loginUrl = loginUrl,
                            loginError = null,
                        )
                    }
                } else {
                    finishConnectedSetup(client, init.models, init.agyVersion, init.restoredAuth)
                }
            }.onFailure { exc ->
                val msg = Redaction.redact(exc.message ?: "Could not connect to backend")
                _ui.update {
                    it.copy(
                        phase = ConnectionPhase.Error,
                        errorText = msg,
                        statusText = "Connection failed",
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

        _ui.update {
            it.copy(
                phase = ConnectionPhase.Ready,
                statusText = if (restoredAuth) "Login restored" else "Connected",
                agyVersion = agyVersion,
                models = models,
                selectedModelId = chosenModel,
                chats = chats,
                loginUrl = null,
                loginSubmitting = false,
                loginError = null,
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
    }

    fun refreshLoginUrl() {
        val client = api ?: return
        _ui.update { it.copy(loginError = null, statusText = "Generating sign-in link...") }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { client.startLogin() }
                .onSuccess { url -> _ui.update { it.copy(loginUrl = url) } }
                .onFailure { e -> _ui.update { it.copy(loginError = e.message ?: "Could not start sign-in") } }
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
                val models = runCatching { client.listModels(refresh = true) }.getOrDefault(emptyList())
                finishConnectedSetup(client, models, _ui.value.agyVersion, restoredAuth = false)
            }.onFailure { exc ->
                _ui.update { it.copy(loginSubmitting = false, loginError = exc.message ?: "Sign-in failed") }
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

    fun createNewChat() {
        val client = api ?: return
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
        val client = api ?: return
        _ui.update { it.copy(loadingChats = true, errorText = null) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { openChatInternal(client, chatId) }
                .onFailure { e -> _ui.update { it.copy(loadingChats = false, errorText = e.message ?: "Could not open chat") } }
        }
    }

    private fun openChatInternal(client: AgentApiClient, chatId: String) {
        val res = client.openChat(chatId)
        val mergedModels = res.models.ifEmpty { _ui.value.models }
        val chosen = res.model.ifBlank { _ui.value.selectedModelId }.ifBlank { mergedModels.firstOrNull()?.id.orEmpty() }
        _ui.update {
            it.copy(
                loadingChats = false,
                currentChatId = res.chatId,
                currentChatTitle = res.title,
                timeline = TimelineReducer.fromEvents(res.events),
                models = mergedModels,
                selectedModelId = chosen,
                workspaceFiles = res.files,
                saveStatusText = "Restored",
                isStreaming = false,
            )
        }
    }

    fun renameChat(chatId: String, newTitle: String) {
        val client = api ?: return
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
        val client = api ?: return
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
                        errorText = Redaction.redact(exc.message ?: "Failed to send message"),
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

    fun disconnectAll(stopColab: Boolean) {
        wsReconnectJob?.cancel()
        webSocket?.close(1000, "user_disconnect")
        webSocket = null
        val client = api
        api = null
        prefs.sessionActive = false
        if (stopColab) {
            prefs.lastCode = null
            viewModelScope.launch(Dispatchers.IO) { client?.shutdown() }
            colabHost.stopSession()
        }
        _ui.update {
            it.copy(
                phase = ConnectionPhase.Disconnected,
                isStreaming = false,
                statusText = "",
                route = AppRoute.Home,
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
                _ui.update {
                    it.copy(
                        phase = ConnectionPhase.Disconnected,
                        isStreaming = false,
                        errorText = "Connection lost (${reason ?: "unreachable"}). Tap Reconnect to resume.",
                    )
                }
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
