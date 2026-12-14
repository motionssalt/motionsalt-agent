package com.motionsalt.agent.ui

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import com.motionsalt.agent.data.AgentApiClient
import com.motionsalt.agent.data.AppPrefs
import com.motionsalt.agent.data.LocalCacheStore
import com.motionsalt.core.QueuedTerminalSend
import com.motionsalt.core.AgentAlert
import com.motionsalt.core.AgentAlertKind
import com.motionsalt.core.AgentNotificationDetector
import com.motionsalt.core.TermControlEvent
import com.motionsalt.core.TerminalKey
import com.motionsalt.core.TerminalKeys
import com.motionsalt.core.TerminalModes
import com.motionsalt.core.TerminalProtocol
import com.motionsalt.core.TerminalSendQueue
import com.motionsalt.core.TerminalTranscriptBuffer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.WebSocket
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.math.min

enum class TerminalConnectionState {
    Offline,
    Connecting,
    Connected,
    Reconnecting,
}

data class TerminalUiState(
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val connectionState: TerminalConnectionState = TerminalConnectionState.Offline,
    val latencyMs: Int? = null,
    val alive: Boolean = false,
    val tmux: Boolean = false,
    val exitedCode: Int? = null,
    val cols: Int = 80,
    val rows: Int = 24,
    val ctrlActive: Boolean = false,
    val altActive: Boolean = false,
    val modes: TerminalModes = TerminalModes(),
    val fontSizeSp: Int = 13,
    val signInUrls: List<String> = emptyList(),
    val dismissedSignInUrls: Set<String> = emptySet(),
    val errorMessage: String? = null,
    val draftText: String = "",
    val directKeyMode: Boolean = false,
    val queuedSends: List<QueuedTerminalSend> = emptyList(),
    val transcriptLines: List<String> = emptyList(),
    val transcriptUpdatedAtMs: Long = 0L,
    val searchQuery: String = "",
    val searchMatchTotal: Int = 0,
    val searchMatchIndex: Int = 0,
    val isAlternateBuffer: Boolean = false,
    val atBottom: Boolean = true,
    val routedViaModel: String = "",
    val agyModel: String = "",
    val historyLoading: Boolean = false,
    val showTranscriptView: Boolean = false,
) {
    val activeSignInUrl: String?
        get() = signInUrls.firstOrNull { it !in dismissedSignInUrls }
}

class TerminalWebViewController(
    private val scope: CoroutineScope,
    private val onOpenUrl: (String) -> Unit,
    private val onNote: (String) -> Unit,
    private val prefs: AppPrefs? = null,
    private val cacheStore: LocalCacheStore? = null,
    private val onAgentAlert: (AgentAlert) -> Unit = {},
    private val agentLabelProvider: () -> String = { "Agent" },
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val sendQueue = TerminalSendQueue()
    private val transcriptBuffer = TerminalTranscriptBuffer(maxLines = 5000)
    private val alertDetector = AgentNotificationDetector()

    private val _state = MutableStateFlow(
        TerminalUiState(
            draftText = prefs?.terminalDraft.orEmpty(),
            directKeyMode = prefs?.terminalDirectKeyMode ?: false,
        ),
    )
    val state: StateFlow<TerminalUiState> = _state.asStateFlow()

    private var webView: WebView? = null
    private var layoutListener: View.OnLayoutChangeListener? = null
    private var webReady = false
    private var isDarkTheme = true

    private var activeAccountId: String = "default"
    private var activeClient: AgentApiClient? = null
    private var webSocket: WebSocket? = null
    private var reconnectJob: Job? = null
    private var pingJob: Job? = null
    private var persistJob: Job? = null
    private var alertTickJob: Job? = null
    private var reconnectAttempts = 0
    private var lastSeq: Long = -1L
    private var compressedProtocol = false
    private var pendingResetOnHello = false
    private var wroteCachedScrollback = false

    private val writeLock = Any()
    private val pendingBytes = ByteArrayOutputStream()
    private var flushScheduled = false

    private val scrollbackLock = Any()
    private val localRawScrollback = ByteArrayOutputStream()

    init {
        val savedQueue = prefs?.terminalSendQueueJson.orEmpty()
        if (savedQueue.isNotBlank()) {
            sendQueue.loadJson(savedQueue)
            _state.update { it.copy(queuedSends = sendQueue.snapshot()) }
        }
    }

    private fun themeBgInt(dark: Boolean): Int =
        if (dark) 0xFF0A0E14.toInt() else 0xFFFAFBFD.toInt()

    fun bindAccount(accountId: String) {
        activeAccountId = accountId.ifBlank { "default" }
        val store = cacheStore ?: return
        scope.launch(Dispatchers.IO) {
            val cachedT = store.loadTranscriptJson(activeAccountId)
            val cachedRaw = store.loadRawScrollback(activeAccountId)
            if (cachedT != null) {
                transcriptBuffer.loadJson(cachedT.value)
            } else {
                transcriptBuffer.clear()
            }
            synchronized(scrollbackLock) {
                localRawScrollback.reset()
                if (cachedRaw.isNotEmpty()) {
                    localRawScrollback.write(cachedRaw)
                }
            }
            _state.update {
                it.copy(
                    transcriptLines = transcriptBuffer.snapshotLines(),
                    transcriptUpdatedAtMs = cachedT?.updatedAtMs ?: 0L,
                )
            }
            if (cachedRaw.isNotEmpty() && activeClient == null && !wroteCachedScrollback) {
                mainHandler.post {
                    if (webReady && activeClient == null && !wroteCachedScrollback) {
                        wroteCachedScrollback = true
                        enqueueOutput(cachedRaw)
                    }
                }
            }
        }
    }

    fun acquireWebView(ctx: Context, dark: Boolean): WebView {
        val existing = webView
        if (existing != null) {
            (existing.parent as? ViewGroup)?.removeView(existing)
            setDark(dark)
            if (webReady) {
                evalJs("window.msaTerm&&window.msaTerm.flushNow&&window.msaTerm.flushNow();window.msaTerm&&window.msaTerm.fit()")
            }
            return existing
        }
        val created = WebView(ctx).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        attachWebView(created, dark)
        return created
    }

    /** Detach from Compose ViewGroup on route switch without destroying WebView, scrollback, or WS. */
    fun releaseHostOnly(wv: WebView) {
        if (webView === wv) {
            (wv.parent as? ViewGroup)?.removeView(wv)
        }
    }

    fun destroyWebView() {
        val wv = webView ?: return
        detachWebView(wv)
        (wv.parent as? ViewGroup)?.removeView(wv)
        wv.stopLoading()
        wv.removeJavascriptInterface("Android")
        wv.destroy()
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun attachWebView(wv: WebView, dark: Boolean) {
        if (webView === wv) {
            setDark(dark)
            return
        }
        isDarkTheme = dark
        webView = wv
        webReady = false
        wroteCachedScrollback = false
        if (wv.layoutParams == null) {
            wv.layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        wv.setBackgroundColor(themeBgInt(dark))
        wv.isVerticalScrollBarEnabled = false
        wv.isHorizontalScrollBarEnabled = false
        wv.overScrollMode = View.OVER_SCROLL_NEVER
        wv.isFocusable = true
        wv.isFocusableInTouchMode = true
        wv.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE ->
                    v.parent?.requestDisallowInterceptTouchEvent(true)
            }
            false
        }
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            allowContentAccess = false
            builtInZoomControls = false
            displayZoomControls = false
            useWideViewPort = false
            loadWithOverviewMode = false
            textZoom = 100
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                isAlgorithmicDarkeningAllowed = false
            }
        }
        val listener = View.OnLayoutChangeListener { v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val w = right - left
            val h = bottom - top
            val ow = oldRight - oldLeft
            val oh = oldBottom - oldTop
            if (w > 0 && h > 0 && (w != ow || h != oh)) {
                v.post { evalJs("window.msaTerm&&window.msaTerm.fit()") }
            }
        }
        layoutListener = listener
        wv.addOnLayoutChangeListener(listener)
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url?.toString() ?: return true
                if (u.startsWith("file:///android_asset/terminal/")) return false
                if (TerminalKeys.isSafeExternalUrl(u)) {
                    mainHandler.post { onOpenUrl(u) }
                }
                return true
            }
        }
        wv.addJavascriptInterface(Bridge(), "Android")
        wv.loadUrl("file:///android_asset/terminal/terminal.html")
    }

    fun detachWebView(wv: WebView) {
        if (webView !== wv) return
        layoutListener?.let { wv.removeOnLayoutChangeListener(it) }
        layoutListener = null
        webView = null
        webReady = false
        closeSocketOnly()
    }

    fun setDark(dark: Boolean) {
        isDarkTheme = dark
        webView?.setBackgroundColor(themeBgInt(dark))
        if (webReady) {
            evalJs("window.msaTerm&&window.msaTerm.setDark(${if (dark) "true" else "false"})")
        }
    }

    fun attachClient(client: AgentApiClient) {
        if (activeClient !== client) {
            lastSeq = -1L
            reconnectAttempts = 0
            pendingResetOnHello = false
            _state.update {
                it.copy(
                    connected = false,
                    connecting = true,
                    connectionState = TerminalConnectionState.Connecting,
                    exitedCode = null,
                    errorMessage = null,
                    signInUrls = emptyList(),
                    dismissedSignInUrls = emptySet(),
                )
            }
        }
        activeClient = client
        if (webReady) {
            openSocket(useSince = lastSeq >= 0)
        }
    }

    fun disconnect() {
        activeClient = null
        lastSeq = -1L
        reconnectAttempts = 0
        closeSocketOnly()
        sendQueue.resetSendingToQueued()
        persistQueue()
        _state.update {
            it.copy(
                connected = false,
                connecting = false,
                connectionState = TerminalConnectionState.Offline,
                latencyMs = null,
                alive = false,
                exitedCode = null,
                ctrlActive = false,
                altActive = false,
                signInUrls = emptyList(),
                errorMessage = null,
                queuedSends = sendQueue.snapshot(),
            )
        }
    }

    fun reconnectNow() {
        val client = activeClient ?: return
        reconnectAttempts = 0
        _state.update {
            it.copy(
                connecting = true,
                connectionState = TerminalConnectionState.Connecting,
                errorMessage = null,
            )
        }
        if (webReady) {
            openSocket(useSince = lastSeq >= 0)
        } else {
            attachClient(client)
        }
    }

    fun restartProcess(agent: String? = null) {
        val client = activeClient ?: return
        _state.update {
            it.copy(
                connecting = true,
                connectionState = TerminalConnectionState.Connecting,
                errorMessage = null,
                exitedCode = null,
            )
        }
        scope.launch(Dispatchers.IO) {
            runCatching {
                val s = _state.value
                client.termStart(s.cols, s.rows, restart = true, agent = agent)
            }.onSuccess {
                lastSeq = -1L
                pendingResetOnHello = true
                mainHandler.post {
                    if (webReady) evalJs("window.msaTerm&&window.msaTerm.reset()")
                    openSocket(useSince = false)
                }
            }.onFailure { e ->
                _state.update { it.copy(connecting = false, errorMessage = e.message ?: "Could not restart agy") }
            }
        }
    }

    // ---- A2: Local compose, drafts, direct-key toggle, offline send queue ----
    fun updateDraft(text: String) {
        prefs?.terminalDraft = text
        _state.update { it.copy(draftText = text) }
    }

    fun setDirectKeyMode(enabled: Boolean) {
        prefs?.terminalDirectKeyMode = enabled
        _state.update { it.copy(directKeyMode = enabled) }
        if (enabled) focusTerminal()
    }

    fun submitComposeText(overrideText: String? = null) {
        val raw = overrideText ?: _state.value.draftText
        if (raw.isBlank()) return
        if (overrideText == null) {
            prefs?.terminalDraft = ""
        }
        transcriptBuffer.appendUserPrompt(raw)
        val item = sendQueue.enqueue(raw)
        persistQueue()
        _state.update {
            it.copy(
                draftText = if (overrideText == null) "" else it.draftText,
                queuedSends = sendQueue.snapshot(),
                transcriptLines = transcriptBuffer.snapshotLines(),
                transcriptUpdatedAtMs = System.currentTimeMillis(),
            )
        }
        schedulePersistLocal()
        drainSendQueue()
    }

    fun cancelQueuedSend(id: String) {
        if (sendQueue.cancel(id)) {
            persistQueue()
            _state.update { it.copy(queuedSends = sendQueue.snapshot()) }
        }
    }

    private fun drainSendQueue() {
        val ws = webSocket
        if (!_state.value.connected || ws == null) return
        val next = sendQueue.nextPending() ?: return
        if (!sendQueue.markSending(next.id)) return
        _state.update { it.copy(queuedSends = sendQueue.snapshot()) }
        val submit = TerminalKeys.encodeComposeSubmit(next.text, bracketedPaste = true)
        val sent = ws.send(TerminalProtocol.inputWithIdJson(next.id, submit.pastePayload, enter = true))
        if (!sent) {
            sendQueue.resetSendingToQueued()
            _state.update { it.copy(queuedSends = sendQueue.snapshot()) }
        }
    }

    private fun persistQueue() {
        prefs?.terminalSendQueueJson = sendQueue.toJson()
    }

    // ---- Keys & terminal controls ----
    fun toggleCtrl() {
        _state.update { it.copy(ctrlActive = !it.ctrlActive) }
    }

    fun toggleAlt() {
        _state.update { it.copy(altActive = !it.altActive) }
    }

    fun pressKey(key: TerminalKey) {
        val s = _state.value
        val seq = TerminalKeys.encodeKey(key, s.modes, ctrl = s.ctrlActive, alt = s.altActive)
        if (s.ctrlActive || s.altActive) {
            _state.update { it.copy(ctrlActive = false, altActive = false) }
        }
        sendInput(seq)
        if (s.directKeyMode) focusTerminal()
    }

    fun pressCtrlC() {
        _state.update { it.copy(ctrlActive = false, altActive = false) }
        sendInput("\u0003")
        if (_state.value.directKeyMode) focusTerminal()
    }

    fun pasteText(rawText: String) {
        if (rawText.isEmpty()) return
        if (!_state.value.directKeyMode) {
            val current = _state.value.draftText
            updateDraft(if (current.isEmpty()) rawText else "$current$rawText")
            return
        }
        val encoded = TerminalKeys.encodePaste(rawText, _state.value.modes.bracketedPaste)
        sendInput(encoded)
        focusTerminal()
    }

    fun sendRawText(text: String) {
        if (text.isEmpty()) return
        if (!_state.value.directKeyMode && webSocket == null) {
            val cur = _state.value.draftText
            updateDraft(if (cur.isEmpty()) text else "$cur $text")
            return
        }
        sendInput(text)
    }

    fun dismissSignInUrl(url: String) {
        _state.update { it.copy(dismissedSignInUrls = it.dismissedSignInUrls + url) }
    }

    fun changeFontSize(delta: Int) {
        val next = (_state.value.fontSizeSp + delta).coerceIn(9, 22)
        _state.update { it.copy(fontSizeSp = next) }
        if (webReady) {
            evalJs("window.msaTerm&&window.msaTerm.setFontSize($next)")
        }
    }

    fun scrollToBottom() {
        if (webReady) {
            evalJs("window.msaTerm&&window.msaTerm.toBottom()")
        }
    }

    fun searchTerminal(query: String, dir: Int = 1) {
        _state.update { it.copy(searchQuery = query) }
        val wv = webView ?: return
        val quoted = JSONObject.quote(query)
        mainHandler.post {
            wv.evaluateJavascript("window.msaTerm?window.msaTerm.search($quoted,$dir):'{}'") { raw ->
                val obj = runCatching { JSONObject(decodeJsString(raw)) }.getOrNull() ?: return@evaluateJavascript
                _state.update {
                    it.copy(
                        searchMatchTotal = obj.optInt("total", 0),
                        searchMatchIndex = obj.optInt("index", 0),
                    )
                }
            }
        }
    }

    fun clearSearch() {
        _state.update { it.copy(searchQuery = "", searchMatchTotal = 0, searchMatchIndex = 0) }
        if (webReady) evalJs("window.msaTerm&&window.msaTerm.clearSearch()")
    }

    fun copySelection(onResult: (String) -> Unit) {
        val wv = webView ?: return onResult("")
        mainHandler.post {
            wv.evaluateJavascript("window.msaTerm?window.msaTerm.selection():''") { raw ->
                onResult(decodeJsString(raw))
            }
        }
    }

    fun transcriptText(): String = transcriptBuffer.text()

    fun searchTranscript(query: String): List<Int> = transcriptBuffer.search(query)

    fun setTranscriptViewVisible(visible: Boolean) {
        _state.update { it.copy(showTranscriptView = visible) }
    }

    fun hasAttachedWebView(): Boolean = webView != null

    fun updateModelInfo(routedVia: String, agyModel: String) {
        _state.update {
            it.copy(
                routedViaModel = routedVia.ifBlank { it.routedViaModel },
                agyModel = agyModel.ifBlank { it.agyModel },
            )
        }
    }

    /** A4: Fetch tmux pane scrollback history and merge into local readable transcript. */
    fun loadRemoteHistory(lines: Int = 2000) {
        val client = activeClient ?: return
        if (_state.value.historyLoading) return
        _state.update { it.copy(historyLoading = true) }
        scope.launch(Dispatchers.IO) {
            runCatching { client.termHistory(lines) }
                .onSuccess { remote ->
                    if (remote.isNotEmpty()) {
                        transcriptBuffer.mergeHistoryLines(remote)
                        val snap = transcriptBuffer.snapshotLines()
                        val now = System.currentTimeMillis()
                        cacheStore?.saveTranscriptJson(activeAccountId, transcriptBuffer.toJson(), now)
                        _state.update {
                            it.copy(
                                transcriptLines = snap,
                                transcriptUpdatedAtMs = now,
                                historyLoading = false,
                            )
                        }
                    } else {
                        _state.update { it.copy(historyLoading = false) }
                    }
                }
                .onFailure {
                    _state.update { it.copy(historyLoading = false) }
                }
        }
    }

    fun focusTerminal() {
        val wv = webView ?: return
        mainHandler.post {
            wv.requestFocus()
            if (webReady) evalJs("window.msaTerm&&window.msaTerm.focus()")
            val imm = wv.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(wv, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    // ---- WebSocket & incremental sync ----
    private fun closeSocketOnly() {
        reconnectJob?.cancel()
        reconnectJob = null
        pingJob?.cancel()
        pingJob = null
        alertTickJob?.cancel()
        alertTickJob = null
        webSocket?.close(1000, "detach")
        webSocket = null
    }

    private fun openSocket(useSince: Boolean) {
        val client = activeClient ?: return
        closeSocketOnly()
        val s = _state.value
        val sinceArg = if (useSince && lastSeq >= 0L) lastSeq else null
        _state.update {
            it.copy(
                connecting = true,
                connectionState = if (reconnectAttempts > 0) TerminalConnectionState.Reconnecting else TerminalConnectionState.Connecting,
                errorMessage = null,
            )
        }
        onNote("terminal ws connecting cols=${s.cols} rows=${s.rows} since=$sinceArg")
        webSocket = client.connectTerminalWebSocket(
            cols = s.cols,
            rows = s.rows,
            since = sinceArg,
            compress = true,
            onBytes = { bytes ->
                val raw = TerminalProtocol.decodeFrame(bytes, compressedProtocol)
                if (raw.isNotEmpty()) {
                    if (lastSeq >= 0) lastSeq += raw.size
                    appendLocalScrollback(raw)
                    transcriptBuffer.appendOutput(raw)
                    alertDetector.onOutput(raw, System.currentTimeMillis(), agentLabelProvider())?.let { onAgentAlert(it) }
                    enqueueOutput(raw)
                    schedulePersistLocal()
                }
            },
            onText = { text -> handleControl(client, text) },
            onClosed = { reason ->
                if (activeClient === client && webView != null) {
                    sendQueue.resetSendingToQueued()
                    persistQueue()
                    pingJob?.cancel()
                    _state.update {
                        it.copy(
                            connected = false,
                            connecting = true,
                            connectionState = TerminalConnectionState.Reconnecting,
                            queuedSends = sendQueue.snapshot(),
                        )
                    }
                    scheduleReconnect(client, reason)
                }
            },
        )
    }

    private fun handleControl(client: AgentApiClient, text: String) {
        if (activeClient !== client) return
        when (val ev = TerminalProtocol.parseControl(text)) {
            is TermControlEvent.Hello -> {
                compressedProtocol = ev.z
                reconnectAttempts = 0
                lastSeq = (ev.seq - ev.replayBytes).coerceAtLeast(0L)
                if (pendingResetOnHello || (!ev.partial && wroteCachedScrollback)) {
                    pendingResetOnHello = false
                    wroteCachedScrollback = false
                    synchronized(writeLock) { pendingBytes.reset() }
                    mainHandler.post { evalJs("window.msaTerm&&window.msaTerm.reset()") }
                }
                _state.update {
                    it.copy(
                        connected = true,
                        connecting = false,
                        connectionState = TerminalConnectionState.Connected,
                        alive = ev.alive,
                        tmux = ev.tmux,
                        exitedCode = null,
                        errorMessage = null,
                    )
                }
                mainHandler.post { evalJs("window.msaTerm&&window.msaTerm.fit()") }
                startPingLoop(client)
                startAlertTickLoop(client)
                drainSendQueue()
            }
            is TermControlEvent.Ack -> {
                if (ev.id.isNotBlank()) {
                    sendQueue.markAcked(ev.id)
                    persistQueue()
                    _state.update { it.copy(queuedSends = sendQueue.snapshot()) }
                    drainSendQueue()
                }
            }
            is TermControlEvent.Pong -> {
                val ts = ev.ts ?: return
                val rtt = (System.currentTimeMillis() - ts).toInt().coerceIn(0, 60_000)
                _state.update { it.copy(latencyMs = rtt) }
            }
            is TermControlEvent.Model -> {
                _state.update {
                    it.copy(
                        routedViaModel = ev.routedVia.ifBlank { it.routedViaModel },
                        agyModel = ev.agyModel.ifBlank { it.agyModel },
                    )
                }
            }
            is TermControlEvent.Exit -> {
                alertDetector.reset()
                _state.update { it.copy(alive = false, exitedCode = ev.code) }
                onAgentAlert(
                    AgentAlert(
                        AgentAlertKind.RuntimeEnded,
                        "${agentLabelProvider()} stopped",
                        "Process exited (code ${ev.code}). Tap to open the terminal.",
                    ),
                )
            }
            is TermControlEvent.Error -> {
                _state.update {
                    it.copy(
                        connecting = false,
                        connectionState = TerminalConnectionState.Offline,
                        errorMessage = ev.message,
                    )
                }
            }
            is TermControlEvent.Overflow -> {
                lastSeq = -1L
                pendingResetOnHello = true
                mainHandler.post { openSocket(useSince = false) }
            }
            is TermControlEvent.Ping, null -> Unit
        }
    }

    private fun startAlertTickLoop(client: AgentApiClient) {
        alertTickJob?.cancel()
        alertTickJob = scope.launch(Dispatchers.IO) {
            while (isActive && activeClient === client && _state.value.connected) {
                delay(1_000)
                alertDetector.onTick(System.currentTimeMillis(), agentLabelProvider())?.let { onAgentAlert(it) }
            }
        }
    }

    private fun startPingLoop(client: AgentApiClient) {
        pingJob?.cancel()
        pingJob = scope.launch(Dispatchers.IO) {
            while (isActive && activeClient === client && _state.value.connected) {
                webSocket?.send(TerminalProtocol.pingJson(System.currentTimeMillis()))
                delay(10_000)
            }
        }
    }

    private fun scheduleReconnect(client: AgentApiClient, reason: String?) {
        reconnectJob?.cancel()
        reconnectAttempts++
        val backoffMs = min(15_000L, 1000L * (1L shl (reconnectAttempts - 1).coerceAtMost(4)))
        reconnectJob = scope.launch(Dispatchers.IO) {
            delay(backoffMs)
            if (activeClient !== client || webView == null || !webReady) return@launch
            onNote("terminal ws reconnect attempt=$reconnectAttempts (${reason ?: "closed"})")
            mainHandler.post { openSocket(useSince = lastSeq >= 0) }
        }
    }

    private fun enqueueOutput(bytes: ByteArray) {
        synchronized(writeLock) {
            pendingBytes.write(bytes)
            if (flushScheduled) return
            flushScheduled = true
        }
        mainHandler.postDelayed({ flushOutput() }, 16)
    }

    private fun flushOutput() {
        val chunk: ByteArray
        synchronized(writeLock) {
            flushScheduled = false
            if (pendingBytes.size() == 0) return
            chunk = pendingBytes.toByteArray()
            pendingBytes.reset()
        }
        val b64 = Base64.encodeToString(chunk, Base64.NO_WRAP)
        evalJs("window.msaTerm&&window.msaTerm.write('$b64')")
    }

    private fun appendLocalScrollback(bytes: ByteArray) {
        synchronized(scrollbackLock) {
            localRawScrollback.write(bytes)
            if (localRawScrollback.size() > LocalCacheStore.MAX_SCROLLBACK_BYTES + 128 * 1024) {
                val arr = localRawScrollback.toByteArray()
                localRawScrollback.reset()
                localRawScrollback.write(arr, arr.size - LocalCacheStore.MAX_SCROLLBACK_BYTES, LocalCacheStore.MAX_SCROLLBACK_BYTES)
            }
        }
    }

    private fun schedulePersistLocal() {
        val store = cacheStore ?: return
        val acct = activeAccountId
        if (persistJob?.isActive == true) return
        persistJob = scope.launch(Dispatchers.IO) {
            delay(400)
            val now = System.currentTimeMillis()
            val lines = transcriptBuffer.snapshotLines()
            val json = transcriptBuffer.toJson()
            store.saveTranscriptJson(acct, json, now)
            val raw = synchronized(scrollbackLock) { localRawScrollback.toByteArray() }
            if (raw.isNotEmpty()) {
                store.saveRawScrollback(acct, raw)
            }
            _state.update { it.copy(transcriptLines = lines, transcriptUpdatedAtMs = now) }
        }
    }

    private fun sendInput(data: String) {
        val ws = webSocket ?: return
        ws.send(TerminalProtocol.inputJson(data))
    }

    private fun evalJs(js: String) {
        val wv = webView ?: return
        mainHandler.post { wv.evaluateJavascript(js, null) }
    }

    private fun decodeJsString(raw: String?): String {
        if (raw == null || raw == "null") return ""
        val trimmed = raw.trim()
        if (trimmed.length >= 2 && trimmed.startsWith('"') && trimmed.endsWith('"')) {
            return runCatching {
                org.json.JSONTokener(trimmed).nextValue() as? String ?: ""
            }.getOrDefault("")
        }
        return trimmed
    }

    private inner class Bridge {
        @JavascriptInterface
        fun onReady(cols: Int, rows: Int) {
            mainHandler.post {
                webReady = true
                _state.update { it.copy(cols = cols.coerceIn(10, 400), rows = rows.coerceIn(3, 200)) }
                evalJs("window.msaTerm&&window.msaTerm.setDark(${if (isDarkTheme) "true" else "false"})")
                evalJs("window.msaTerm&&window.msaTerm.setFontSize(${_state.value.fontSizeSp})")
                if (activeClient != null) {
                    openSocket(useSince = lastSeq >= 0)
                } else {
                    val cached = synchronized(scrollbackLock) { localRawScrollback.toByteArray() }
                    if (cached.isNotEmpty() && !wroteCachedScrollback) {
                        wroteCachedScrollback = true
                        enqueueOutput(cached)
                    }
                }
            }
        }

        @JavascriptInterface
        fun onInput(data: String) {
            val s = _state.value
            val out = TerminalKeys.applyModifiers(data, ctrl = s.ctrlActive, alt = s.altActive)
            if (s.ctrlActive || s.altActive) {
                _state.update { it.copy(ctrlActive = false, altActive = false) }
            }
            sendInput(out)
        }

        @JavascriptInterface
        fun onResize(cols: Int, rows: Int) {
            val c = cols.coerceIn(10, 400)
            val r = rows.coerceIn(3, 200)
            val prev = _state.value
            if (c == prev.cols && r == prev.rows) return
            _state.update { it.copy(cols = c, rows = r) }
            webSocket?.send(TerminalProtocol.resizeJson(c, r))
        }

        @JavascriptInterface
        fun onLink(url: String) {
            if (TerminalKeys.isSafeExternalUrl(url)) {
                mainHandler.post { onOpenUrl(url) }
            }
        }

        @JavascriptInterface
        fun onModes(applicationCursor: Boolean, bracketedPaste: Boolean) {
            _state.update { it.copy(modes = TerminalModes(applicationCursor, bracketedPaste)) }
        }

        @JavascriptInterface
        fun onSignIn(urlsJson: String) {
            val urls = TerminalKeys.extractSignInUrls(urlsJson)
            _state.update { it.copy(signInUrls = urls) }
        }

        @JavascriptInterface
        fun onScrollState(isAlt: Boolean, atBottom: Boolean, baseY: Int, viewportY: Int) {
            _state.update { it.copy(isAlternateBuffer = isAlt, atBottom = atBottom) }
        }

        @JavascriptInterface
        fun onNotify(title: String, body: String) {
            if (title == "bell" && body.isBlank()) {
                alertDetector.onOscNotify("", "Needs your attention in terminal.", System.currentTimeMillis(), agentLabelProvider())
                    ?.let { onAgentAlert(it) }
            } else {
                alertDetector.onOscNotify(title, body, System.currentTimeMillis(), agentLabelProvider())
                    ?.let { onAgentAlert(it) }
            }
        }
    }
}
