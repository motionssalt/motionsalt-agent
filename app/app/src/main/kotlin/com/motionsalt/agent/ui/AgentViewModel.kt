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
import com.motionsalt.agent.termux.TermuxHostBridge
import com.motionsalt.agent.termux.TermuxHostState
import com.motionsalt.agent.data.AgentApiClient
import com.motionsalt.agent.data.TerminalFileItem
import com.motionsalt.agent.data.TerminalSessionResult
import com.motionsalt.agent.data.ApiException
import com.motionsalt.agent.data.GitHubDataRepoClient
import com.motionsalt.agent.data.ThemeChoice
import com.motionsalt.colabhost.ColabAccount
import com.motionsalt.core.AgentEvent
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
import com.motionsalt.core.TermuxCommandProtocol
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
    val termux: TermuxHostState = TermuxHostState(),
    val isLocalTermux: Boolean = false,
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
    val loadingFiles: Boolean = false,
    val uploadingFiles: Boolean = false,
    val termSessionStatus: TerminalSessionResult? = null,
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
            api = null
            terminal.disconnect()
            _ui.update { it.copy(errorText = "Colab disconnected: $reason", phase = ConnectionPhase.Disconnected, liveSession = false, liveAccountId = null) }
        },
    )
    val termuxHost = TermuxHostBridge(
        app = app,
        scope = viewModelScope,
        onPairingCode = { code -> connectWithCode(code) },
        onError = { msg ->
            _ui.update { it.copy(errorText = msg, phase = ConnectionPhase.Error, statusText = "Termux start failed") }
        },
        onNote = { msg -> note(msg) },
    )

    private var api: AgentApiClient? = null
    private var webSocket: WebSocket? = null
    private var wsReconnectJob: Job? = null
    private var activeAccountId: String? = prefs.selectedAccountId
    private val diagNotes = ArrayDeque<String>()

    var onOpenExternalUrl: ((String) -> Unit)? = null

    val terminal = TerminalWebViewController(
        scope = viewModelScope,
        onOpenUrl = { url -> onOpenExternalUrl?.invoke(url) },
        onNote = { msg -> note(msg) },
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
            termuxHost.state.collect { ts ->
                _ui.update { it.copy(termux = ts) }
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

    fun refreshTermuxEnvironment() {
        termuxHost.refreshEnvironment()
    }

    fun startTermuxHost(update: Boolean = false) {
        if (api != null && _ui.value.isLocalTermux && !update) {
            _ui.update { it.copy(route = AppRoute.Terminal, statusBanner = "Returned to active Termux terminal.") }
            return
        }
        _ui.update { it.copy(errorText = null, statusBanner = null, isLocalTermux = true, phase = ConnectionPhase.ConnectingBackend, statusText = "Starting Termux host...") }
        termuxHost.startHost(update = update)
    }

    fun openTermuxApp(): Boolean = termuxHost.openTermuxApp()

    fun onTermuxPermissionDenied() {
        val msg = "Termux Run Command permission was denied. Grant it in App Settings or run the setup command directly in Termux."
        _ui.update { it.copy(errorText = msg, phase = ConnectionPhase.Error, statusText = "Permission needed") }
    }

    fun showStatusBanner(msg: String) {
        _ui.update { it.copy(statusBanner = msg) }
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
        val pairing = runCatching { Protocol.parse(rawCode) }.getOrElse { e ->
            _ui.update { it.copy(errorText = e.message ?: "Invalid connection code") }
            return
        }
        val isLocal = TermuxCommandProtocol.isLoopbackUrl(pairing.url)
        val pat = patStorage.loadPat()
        if (pat.isNullOrBlank() && !isLocal) {
            _ui.update { it.copy(errorText = "Please enter your GitHub PAT in Settings first.", route = AppRoute.Settings) }
            return
        }
        val acctId = activeAccountId
            ?: colabHost.state.value.activeAccount?.id
            ?: colabHost.state.value.accounts.firstOrNull()?.id
            ?: if (isLocal) "termux" else "default"
        activeAccountId = acctId
        prefs.selectedAccountId = acctId
        prefs.lastCode = Protocol.encode(pairing)
        prefs.sessionActive = true
        _ui.update {
            it.copy(
                phase = ConnectionPhase.ConnectingBackend,
                statusText = if (isLocal) "Connecting to Termux local host..." else "Connecting to Colab backend...",
                errorText = null,
                isLocalTermux = isLocal,
                route = AppRoute.Terminal,
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val client = AgentApiClient(pairing) { note(it) }
                note("connecting to backend at ${runCatching { java.net.URI(pairing.url).host }.getOrNull()} (local=$isLocal)")
                val h = client.health()
                val agyVer = h.optString("agy_version", "unknown")
                val healthWorkdir = h.optString("workdir", "")
                var termSess: TerminalSessionResult? = null
                val banner: String?
                if (!pat.isNullOrBlank()) {
                    _ui.update { it.copy(phase = ConnectionPhase.RestoringAuth, statusText = "Restoring account login & workspace...") }
                    val ts = client.openTerminalSession(pat, acctId, _ui.value.dataRepo)
                    termSess = ts
                    note("term/session ok: creds=${ts.hasCredentials} restored=${ts.restored}")
                    val restoredSummary = buildList {
                        if ((ts.restored["auth"] ?: 0) > 0) add("credentials")
                        if ((ts.restored["conv"] ?: 0) > 0) add("conversations")
                        if ((ts.restored["work"] ?: 0) > 0) add("workspace")
                    }
                    banner = when {
                        restoredSummary.isNotEmpty() -> "Restored ${restoredSummary.joinToString(", ")} from your private data repo."
                        !ts.hasCredentials -> "No saved Antigravity login yet. Use the sign-in menu or link in the terminal."
                        else -> null
                    }
                } else {
                    note("connected without GitHub PAT (Termux local storage only)")
                    banner = "Connected to Termux local host. Add a GitHub PAT in Settings anytime to back up logins & files."
                }
                if (isLocal) {
                    SessionService.update(msaApp, "MOTIONSALT Agent (Termux)", "Local Termux terminal active")
                }
                _ui.update {
                    it.copy(
                        phase = ConnectionPhase.Ready,
                        statusText = if (isLocal) "Connected (Termux)" else "Connected",
                        agyVersion = agyVer,
                        liveSession = true,
                        liveAccountId = acctId,
                        isLocalTermux = isLocal,
                        offline = false,
                        termSessionStatus = termSess,
                        terminalFilesRoot = termSess?.workdir?.ifBlank { healthWorkdir } ?: healthWorkdir,
                        statusBanner = banner,
                    )
                }
                withContext(Dispatchers.Main) {
                    terminal.attachClient(client)
                }
            }.onFailure { exc ->
                val msg = friendly(exc)
                note("connect failed: $msg")
                api = null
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
            if (TermuxCommandProtocol.isLoopbackUrl(saved) && _ui.value.phase == ConnectionPhase.Error) {
                startTermuxHost(update = false)
            } else {
                connectWithCode(saved)
            }
        } else if (_ui.value.isLocalTermux) {
            startTermuxHost(update = false)
        } else {
            val acct = colabHost.state.value.activeAccount
                ?: colabHost.state.value.accounts.firstOrNull { it.id == activeAccountId }
                ?: colabHost.state.value.accounts.firstOrNull()
            if (acct != null) {
                openAccountColab(acct)
            } else {
                _ui.update { it.copy(route = AppRoute.Home, errorText = "Start Termux local host or add a Colab account first.") }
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
        val client = api ?: run {
            _ui.update { it.copy(errorText = "Connect to Colab first before attaching files.") }
            return
        }
        val cr = msaApp.contentResolver
        _ui.update { it.copy(uploadingFiles = true, statusBanner = "Uploading ${uris.size} file(s)...") }
        viewModelScope.launch(Dispatchers.IO) {
            val uploaded = mutableListOf<String>()
            var lastErr: String? = null
            for (uri in uris) {
                var name = "upload"
                runCatching {
                    cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) {
                            val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (ni >= 0) name = c.getString(ni) ?: name
                        }
                    }
                }
                val mime = cr.getType(uri) ?: "application/octet-stream"
                runCatching {
                    val bytes = cr.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw java.io.IOException("Could not read selected file")
                    val res = client.uploadTerminalFile(name, bytes, mime, typePath = true)
                    uploaded += res.name
                }.onFailure { e ->
                    lastErr = friendly(e)
                }
            }
            val banner = when {
                uploaded.isNotEmpty() && lastErr == null -> "Uploaded ${uploaded.joinToString(", ")} and typed path into terminal."
                uploaded.isNotEmpty() -> "Uploaded ${uploaded.joinToString(", ")}; some failed: $lastErr"
                else -> null
            }
            _ui.update {
                it.copy(
                    uploadingFiles = false,
                    statusBanner = banner,
                    errorText = if (uploaded.isEmpty()) (lastErr ?: "Upload failed") else it.errorText,
                )
            }
            if (_ui.value.showFilesSheet) {
                refreshTerminalFiles(_ui.value.terminalFilesPath)
            }
        }
    }

    fun openTerminalFilesSheet() {
        _ui.update { it.copy(showFilesSheet = true) }
        refreshTerminalFiles(_ui.value.terminalFilesPath)
    }

    fun refreshTerminalFiles(relPath: String = "") {
        val client = api ?: return
        _ui.update { it.copy(loadingFiles = true) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { client.listTerminalFiles(relPath) }
                .onSuccess { listing ->
                    _ui.update {
                        it.copy(
                            loadingFiles = false,
                            terminalFilesRoot = listing.root,
                            terminalFilesPath = listing.path,
                            terminalFiles = listing.items,
                        )
                    }
                }
                .onFailure { e ->
                    _ui.update { it.copy(loadingFiles = false, errorText = friendly(e)) }
                }
        }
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

    fun refreshTerminalPersistence() {
        val client = api ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { client.termPersistStatus() }
                .onSuccess { st -> _ui.update { it.copy(termSessionStatus = st) } }
        }
    }

    fun saveTerminalStateNow() {
        val client = api ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val saved = client.saveTerminalStateNow()
                val st = client.termPersistStatus()
                _ui.update {
                    it.copy(
                        termSessionStatus = st,
                        statusBanner = if (saved.isEmpty()) "Everything is already up to date." else "Saved: ${saved.keys.joinToString(", ")}.",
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
                _ui.update {
                    it.copy(
                        route = AppRoute.Chat,
                        offline = true,
                        loadingChats = true,
                        errorText = null,
                        chats = emptyList(),
                        timeline = emptyList(),
                        currentChatId = null,
                        currentChatTitle = "Saved chats",
                        statusText = "Reading saved chats from your data repo...",
                    )
                }
                val repo = _ui.value.dataRepo
                viewModelScope.launch(Dispatchers.IO) {
                    runCatching {
                        val list = ghClient.fetchChatList(pat!!, repo, account.id)
                        _ui.update { it.copy(chats = list, loadingChats = list.isNotEmpty(), statusText = "") }
                        if (list.isNotEmpty()) loadOfflineChat(list.first())
                        else _ui.update { it.copy(loadingChats = false, statusBanner = "No saved chats for ${account.nickname} yet. Connect to start one.") }
                    }.onFailure { e ->
                        note("offline chat list failed: ${e.message}")
                        _ui.update { it.copy(loadingChats = false, statusText = "", errorText = Redaction.redact(e.message ?: "Could not read saved chats.")) }
                    }
                }
            }
        }
    }

    private fun loadOfflineChat(summary: ChatSummary) {
        val pat = patStorage.loadPat() ?: return
        val acct = activeAccountId ?: return
        runCatching {
            val stored = ghClient.fetchChat(pat, _ui.value.dataRepo, acct, summary)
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
            _ui.update { it.copy(loadingChats = false, errorText = Redaction.redact(e.message ?: "Could not read this chat.")) }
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
        val wasLocal = _ui.value.isLocalTermux && !colabHost.state.value.hasWebView
        note("user: disconnect and stop runtime (live=${api != null}, local=$wasLocal)")
        disconnectAll(stopColab = true)
        val banner = if (wasLocal) {
            "Disconnected and stopped the local Termux host."
        } else {
            "Disconnected. The Colab tab was closed and the runtime will be released."
        }
        _ui.update { it.copy(errorText = null, statusBanner = banner) }
    }

    fun disconnectAll(stopColab: Boolean) {
        wsReconnectJob?.cancel()
        webSocket?.close(1000, "user_disconnect")
        terminal.disconnect()
        webSocket = null
        val client = api
        api = null
        prefs.sessionActive = false
        if (stopColab) {
            prefs.lastCode = null
            viewModelScope.launch(Dispatchers.IO) { client?.shutdown() }
            colabHost.stopSession()
            SessionService.stop(msaApp)
            termuxHost.clearStatus()
        }
        _ui.update {
            it.copy(
                phase = ConnectionPhase.Disconnected,
                isStreaming = false,
                statusText = "",
                route = AppRoute.Home,
                liveSession = false,
                liveAccountId = null,
                isLocalTermux = false,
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
