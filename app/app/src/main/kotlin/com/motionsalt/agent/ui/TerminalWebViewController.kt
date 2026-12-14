package com.motionsalt.agent.ui

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import com.motionsalt.agent.data.AgentApiClient
import com.motionsalt.core.TermControlEvent
import com.motionsalt.core.TerminalKey
import com.motionsalt.core.TerminalKeys
import com.motionsalt.core.TerminalModes
import com.motionsalt.core.TerminalProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.WebSocket
import java.io.ByteArrayOutputStream

data class TerminalUiState(
    val connected: Boolean = false,
    val connecting: Boolean = false,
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
) {
    val activeSignInUrl: String?
        get() = signInUrls.firstOrNull { it !in dismissedSignInUrls }
}

class TerminalWebViewController(
    private val scope: CoroutineScope,
    private val onOpenUrl: (String) -> Unit,
    private val onNote: (String) -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(TerminalUiState())
    val state: StateFlow<TerminalUiState> = _state.asStateFlow()

    private var webView: WebView? = null
    private var layoutListener: View.OnLayoutChangeListener? = null
    private var webReady = false
    private var isDarkTheme = true

    private var activeClient: AgentApiClient? = null
    private var webSocket: WebSocket? = null
    private var reconnectJob: Job? = null
    private var lastSeq: Long = -1L

    private val writeLock = Any()
    private val pendingBytes = ByteArrayOutputStream()
    private var flushScheduled = false

    private fun themeBgInt(dark: Boolean): Int =
        if (dark) 0xFF0A0E14.toInt() else 0xFFFAFBFD.toInt()

    @SuppressLint("SetJavaScriptEnabled")
    fun attachWebView(wv: WebView, dark: Boolean) {
        if (webView === wv) {
            setDark(dark)
            return
        }
        isDarkTheme = dark
        webView = wv
        webReady = false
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
            _state.update {
                it.copy(
                    connected = false,
                    connecting = true,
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
        closeSocketOnly()
        _state.update {
            it.copy(
                connected = false,
                connecting = false,
                alive = false,
                exitedCode = null,
                ctrlActive = false,
                altActive = false,
                signInUrls = emptyList(),
                errorMessage = null,
            )
        }
    }

    fun reconnectNow() {
        val client = activeClient ?: return
        _state.update { it.copy(connecting = true, errorMessage = null) }
        if (webReady) {
            openSocket(useSince = lastSeq >= 0)
        } else {
            attachClient(client)
        }
    }

    fun restartProcess() {
        val client = activeClient ?: return
        _state.update { it.copy(connecting = true, errorMessage = null, exitedCode = null) }
        scope.launch(Dispatchers.IO) {
            runCatching {
                val s = _state.value
                client.termStart(s.cols, s.rows, restart = true)
            }.onSuccess {
                lastSeq = -1L
                mainHandler.post {
                    if (webReady) evalJs("window.msaTerm&&window.msaTerm.reset()")
                    openSocket(useSince = false)
                }
            }.onFailure { e ->
                _state.update { it.copy(connecting = false, errorMessage = e.message ?: "Could not restart agy") }
            }
        }
    }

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
        focusTerminal()
    }

    fun pressCtrlC() {
        _state.update { it.copy(ctrlActive = false, altActive = false) }
        sendInput("\u0003")
        focusTerminal()
    }

    fun pasteText(rawText: String) {
        if (rawText.isEmpty()) return
        val encoded = TerminalKeys.encodePaste(rawText, _state.value.modes.bracketedPaste)
        sendInput(encoded)
        focusTerminal()
    }

    fun sendRawText(text: String) {
        if (text.isEmpty()) return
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

    fun copySelection(onResult: (String) -> Unit) {
        val wv = webView ?: return onResult("")
        mainHandler.post {
            wv.evaluateJavascript("window.msaTerm?window.msaTerm.selection():''") { raw ->
                val cleaned = decodeJsString(raw)
                onResult(cleaned)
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

    private fun closeSocketOnly() {
        reconnectJob?.cancel()
        reconnectJob = null
        webSocket?.close(1000, "detach")
        webSocket = null
    }

    private fun openSocket(useSince: Boolean) {
        val client = activeClient ?: return
        closeSocketOnly()
        val s = _state.value
        val sinceArg = if (useSince && lastSeq >= 0L) lastSeq else null
        _state.update { it.copy(connecting = true, errorMessage = null) }
        onNote("terminal ws connecting cols=${s.cols} rows=${s.rows} since=$sinceArg")
        webSocket = client.connectTerminalWebSocket(
            cols = s.cols,
            rows = s.rows,
            since = sinceArg,
            onBytes = { bytes ->
                if (bytes.isNotEmpty()) {
                    if (lastSeq >= 0) lastSeq += bytes.size
                    enqueueOutput(bytes)
                }
            },
            onText = { text -> handleControl(client, text) },
            onClosed = { reason ->
                if (activeClient === client && webView != null) {
                    _state.update { it.copy(connected = false, connecting = true) }
                    scheduleReconnect(client, reason)
                }
            },
        )
    }

    private fun handleControl(client: AgentApiClient, text: String) {
        if (activeClient !== client) return
        when (val ev = TerminalProtocol.parseControl(text)) {
            is TermControlEvent.Hello -> {
                lastSeq = (ev.seq - ev.replayBytes).coerceAtLeast(0L)
                if (!ev.partial) {
                    synchronized(writeLock) { pendingBytes.reset() }
                    mainHandler.post {
                        evalJs("window.msaTerm&&window.msaTerm.reset()")
                    }
                }
                _state.update {
                    it.copy(
                        connected = true,
                        connecting = false,
                        alive = ev.alive,
                        tmux = ev.tmux,
                        exitedCode = null,
                        errorMessage = null,
                    )
                }
                mainHandler.post {
                    evalJs("window.msaTerm&&window.msaTerm.fit()")
                }
            }
            is TermControlEvent.Exit -> {
                _state.update { it.copy(alive = false, exitedCode = ev.code) }
            }
            is TermControlEvent.Error -> {
                _state.update { it.copy(connecting = false, errorMessage = ev.message) }
            }
            is TermControlEvent.Overflow -> {
                lastSeq = -1L
                mainHandler.post { openSocket(useSince = false) }
            }
            is TermControlEvent.Ping, is TermControlEvent.Pong, null -> Unit
        }
    }

    private fun scheduleReconnect(client: AgentApiClient, reason: String?) {
        reconnectJob?.cancel()
        reconnectJob = scope.launch(Dispatchers.IO) {
            delay(1500)
            if (activeClient !== client || webView == null || !webReady) return@launch
            onNote("terminal ws reconnect (${reason ?: "closed"})")
            mainHandler.post { openSocket(useSince = lastSeq >= 0) }
        }
    }

    private fun enqueueOutput(bytes: ByteArray) {
        synchronized(writeLock) {
            pendingBytes.write(bytes)
            if (flushScheduled) return
            flushScheduled = true
        }
        mainHandler.post { flushOutput() }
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
                    openSocket(useSince = false)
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
    }
}
