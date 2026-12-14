package com.motionsalt.agent.ui

import android.webkit.WebView
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Minimize
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Web
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.motionsalt.agent.data.AgentEngine
import com.motionsalt.agent.data.LocalCacheStore
import com.motionsalt.agent.data.ThemeChoice
import com.motionsalt.agent.data.TransferDirection
import com.motionsalt.agent.data.TransferItem
import com.motionsalt.agent.data.TransferStatus
import com.motionsalt.agent.ui.theme.MsaMono
import com.motionsalt.core.AgentNotificationDetector
import com.motionsalt.core.ConnectionPhase
import com.motionsalt.core.QueuedTerminalSend
import com.motionsalt.core.SendQueueState
import com.motionsalt.core.TerminalKey
import kotlinx.coroutines.launch

@Composable
fun TerminalScreen(
    ui: AgentUiState,
    vm: AgentViewModel,
    onPickAttachments: () -> Unit,
    onOpenExternalUrl: (String) -> Unit,
    onExportFile: (String) -> Unit,
) {
    val term by vm.terminal.state.collectAsState()
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val systemDark = isSystemInDarkTheme()
    val isDark = when (ui.themeChoice) {
        ThemeChoice.Dark -> true
        ThemeChoice.Light -> false
        ThemeChoice.System -> systemDark
    }
    LaunchedEffect(isDark) {
        vm.terminal.setDark(isDark)
    }

    var showSearchBar by remember { mutableStateOf(false) }
    var showTranscriptSheet by remember { mutableStateOf(false) }

    TerminalScreenContent(
        ui = ui,
        term = term,
        onBackToAccounts = { vm.minimizeTerminal() },
        onPickAttachments = onPickAttachments,
        onOpenFiles = { vm.openTerminalFilesSheet() },
        onShowColab = { vm.showColab() },
        onDisconnect = { vm.disconnectAndStopRuntime() },
        onReconnect = {
            if (ui.liveSession) vm.terminal.reconnectNow() else vm.reconnectLastOrColab()
        },
        onRestartProcess = { vm.terminal.restartProcess(agent = ui.selectedAgent) },
        onSwitchAgent = { vm.setSelectedAgent(it, restartIfLive = true) },
        onSaveStateNow = { vm.saveTerminalStateNow() },
        onOpenSettings = { vm.navigate(AppRoute.Settings) },
        onDismissError = { vm.dismissError() },
        onCopyLog = { vm.collectDiagnostics { txt -> copyToClipboard(ctx, "MOTIONSALT Agent log", txt) } },
        onCopySelection = {
            vm.terminal.copySelection { sel ->
                if (sel.isNotEmpty()) {
                    copyToClipboard(ctx, "Terminal selection", sel)
                }
            }
        },
        onFontDelta = { d -> vm.terminal.changeFontSize(d) },
        onScrollBottom = { vm.terminal.scrollToBottom() },
        onFocusKeyboard = { vm.terminal.focusTerminal() },
        onOpenLink = onOpenExternalUrl,
        onDismissSignIn = { u -> vm.terminal.dismissSignInUrl(u) },
        onKey = { k -> vm.terminal.pressKey(k) },
        onToggleCtrl = { vm.terminal.toggleCtrl() },
        onToggleAlt = { vm.terminal.toggleAlt() },
        onCtrlC = { vm.terminal.pressCtrlC() },
        onPaste = {
            val txt = clipboard.getText()?.text.orEmpty()
            if (txt.isNotEmpty()) vm.terminal.pasteText(txt)
        },
        onDraftChange = { vm.terminal.updateDraft(it) },
        onSendCompose = { vm.terminal.submitComposeText() },
        onCancelQueued = { id -> vm.terminal.cancelQueuedSend(id) },
        onToggleDirectKeys = { vm.terminal.setDirectKeyMode(!term.directKeyMode) },
        showSearch = showSearchBar,
        onToggleSearch = {
            showSearchBar = !showSearchBar
            if (!showSearchBar) vm.terminal.clearSearch()
        },
        onSearchQuery = { q, dir -> vm.terminal.searchTerminal(q, dir) },
        onOpenTranscript = { showTranscriptSheet = true },
        onToggleTranscriptView = {
            val next = !term.showTranscriptView
            vm.terminal.setTranscriptViewVisible(next)
            if (next && ui.liveSession) vm.terminal.loadRemoteHistory()
        },
        onLoadRemoteHistory = { vm.terminal.loadRemoteHistory() },
        onCopyAllTranscript = { copyToClipboard(ctx, "Terminal transcript", vm.terminal.transcriptText()) },
        onCancelTransfer = { id -> vm.cancelTransfer(id) },
        onDismissTransfer = { id -> vm.dismissTransfer(id) },
        terminalViewport = { modifier ->
            TerminalWebViewHost(
                controller = vm.terminal,
                isDark = isDark,
                modifier = modifier,
            )
        },
        filesSheetContent = {
            if (ui.showFilesSheet) {
                TerminalFilesSheet(
                    ui = ui,
                    onRefresh = { vm.refreshTerminalFiles(ui.terminalFilesPath) },
                    onNavigateDir = { dir -> vm.refreshTerminalFiles(dir) },
                    onOpenFile = { path -> vm.openTerminalFilePreview(path) },
                    onInsertPath = { fullOrRel ->
                        vm.insertTerminalPath(fullOrRel)
                        vm.closeWorkspaceFilesSheet()
                    },
                    onDownload = onExportFile,
                    onDismissOpenedFile = { vm.closeOpenedFilePreview() },
                    onDismiss = { vm.closeWorkspaceFilesSheet() },
                )
            }
            if (showTranscriptSheet) {
                LocalTranscriptSheet(
                    lines = term.transcriptLines,
                    updatedAtMs = term.transcriptUpdatedAtMs,
                    onCopyAll = { copyToClipboard(ctx, "Terminal transcript", vm.terminal.transcriptText()) },
                    onDismiss = { showTranscriptSheet = false },
                )
            }
        },
    )
}

@Composable
internal fun TerminalWebViewHost(
    controller: TerminalWebViewController,
    isDark: Boolean,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val webView = remember(controller) { controller.acquireWebView(ctx, isDark) }
    DisposableEffect(webView) {
        onDispose {
            // Keep WebView, xterm scrollback, and WS alive when switching to Home/Settings/Colab.
            controller.releaseHostOnly(webView)
        }
    }
    AndroidView(
        factory = { webView },
        update = { controller.setDark(isDark) },
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalScreenContent(
    ui: AgentUiState,
    term: TerminalUiState,
    onBackToAccounts: () -> Unit,
    onPickAttachments: () -> Unit,
    onOpenFiles: () -> Unit,
    onShowColab: () -> Unit,
    onDisconnect: () -> Unit,
    onReconnect: () -> Unit,
    onRestartProcess: () -> Unit,
    onSwitchAgent: (String) -> Unit = {},
    onSaveStateNow: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismissError: () -> Unit,
    onCopyLog: () -> Unit,
    onCopySelection: () -> Unit,
    onFontDelta: (Int) -> Unit,
    onScrollBottom: () -> Unit,
    onFocusKeyboard: () -> Unit,
    onOpenLink: (String) -> Unit,
    onDismissSignIn: (String) -> Unit,
    onKey: (TerminalKey) -> Unit,
    onToggleCtrl: () -> Unit,
    onToggleAlt: () -> Unit,
    onCtrlC: () -> Unit,
    onPaste: () -> Unit,
    onDraftChange: (String) -> Unit = {},
    onSendCompose: () -> Unit = {},
    onCancelQueued: (String) -> Unit = {},
    onToggleDirectKeys: () -> Unit = {},
    showSearch: Boolean = false,
    onToggleSearch: () -> Unit = {},
    onSearchQuery: (String, Int) -> Unit = { _, _ -> },
    onOpenTranscript: () -> Unit = {},
    onToggleTranscriptView: () -> Unit = onOpenTranscript,
    onLoadRemoteHistory: () -> Unit = {},
    onCopyAllTranscript: () -> Unit = {},
    onCancelTransfer: (String) -> Unit = {},
    onDismissTransfer: (String) -> Unit = {},
    terminalViewport: @Composable (Modifier) -> Unit,
    filesSheetContent: @Composable () -> Unit = {},
) {
    var showMenu by remember { mutableStateOf(false) }

    BackHandler(enabled = showMenu || showSearch || term.showTranscriptView || ui.showFilesSheet) {
        when {
            showMenu -> showMenu = false
            showSearch -> onToggleSearch()
            term.showTranscriptView -> onToggleTranscriptView()
            ui.showFilesSheet -> onOpenFiles()
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = onBackToAccounts) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Accounts")
                        }
                    },
                    title = {
                        Column {
                            Text(
                                text = "MOTIONSALT Terminal",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium,
                            )
                            val sub = when {
                                term.errorMessage != null -> term.errorMessage
                                ui.phase == ConnectionPhase.ConnectingBackend || ui.phase == ConnectionPhase.RestoringAuth -> ui.statusText
                                term.exitedCode != null -> "${if (ui.selectedAgent == AgentEngine.OpenCode.id) "OpenCode" else "agy"} exited (${term.exitedCode}) - tap Restart"
                                term.connectionState == TerminalConnectionState.Reconnecting -> "Reconnecting automatically..."
                                term.connecting -> "Connecting terminal..."
                                term.connected -> buildString {
                                    append(if (ui.selectedAgent == AgentEngine.OpenCode.id) "OpenCode" else "agy")
                                    append(" · Connected")
                                    if (term.latencyMs != null) append(" · ${term.latencyMs} ms")
                                    if (ui.selectedAgent != AgentEngine.OpenCode.id && ui.agyVersion.isNotBlank() && ui.agyVersion != "unknown") {
                                        append(" · ${ui.agyVersion}")
                                    }
                                    if (term.tmux) append(" · tmux")
                                }
                                else -> ui.statusText.ifBlank { "Offline · local cache" }
                            }
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (term.errorMessage != null || term.exitedCode != null) {
                                    MaterialTheme.colorScheme.error
                                } else if (term.connectionState == TerminalConnectionState.Reconnecting) {
                                    MaterialTheme.colorScheme.secondary
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    actions = {
                        IconButton(onClick = onToggleSearch) {
                            Icon(Icons.Default.Search, contentDescription = "Search scrollback")
                        }
                        IconButton(onClick = onToggleTranscriptView) {
                            Icon(
                                Icons.Default.Description,
                                contentDescription = if (term.showTranscriptView) "Live terminal" else "Scrollable history",
                                tint = if (term.showTranscriptView) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        IconButton(onClick = onPickAttachments, enabled = ui.liveSession) {
                            Icon(Icons.Default.AttachFile, contentDescription = "Attach file")
                        }
                        IconButton(onClick = onOpenFiles) {
                            Icon(Icons.Default.Folder, contentDescription = "Working folder")
                        }
                        IconButton(onClick = onShowColab) {
                            Icon(Icons.Default.Web, contentDescription = "Show Colab")
                        }
                        IconButton(onClick = onBackToAccounts) {
                            Icon(Icons.Default.Minimize, contentDescription = "Minimize terminal")
                        }
                        Box {
                            IconButton(onClick = { showMenu = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = "More options")
                            }
                            DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text(if (term.directKeyMode) "Switch to Compose box" else "Direct key mode") },
                                    onClick = { showMenu = false; onToggleDirectKeys() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Keyboard") },
                                    onClick = { showMenu = false; onFocusKeyboard() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Copy selection") },
                                    onClick = { showMenu = false; onCopySelection() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Readable transcript") },
                                    onClick = { showMenu = false; onOpenTranscript() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Scroll to bottom") },
                                    onClick = { showMenu = false; onScrollBottom() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Larger text") },
                                    onClick = { showMenu = false; onFontDelta(1) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Smaller text") },
                                    onClick = { showMenu = false; onFontDelta(-1) },
                                )
                                if (ui.liveSession) {
                                    DropdownMenuItem(
                                        text = { Text("Save state now") },
                                        onClick = { showMenu = false; onSaveStateNow() },
                                    )
                                    val nextEngine = if (ui.selectedAgent == AgentEngine.OpenCode.id) {
                                        AgentEngine.Antigravity
                                    } else {
                                        AgentEngine.OpenCode
                                    }
                                    DropdownMenuItem(
                                        text = { Text("Switch to ${nextEngine.label}") },
                                        onClick = { showMenu = false; onSwitchAgent(nextEngine.id) },
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                if (ui.selectedAgent == AgentEngine.OpenCode.id) "Restart OpenCode"
                                                else "Restart agy"
                                            )
                                        },
                                        onClick = { showMenu = false; onRestartProcess() },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Copy diagnostics log") },
                                    onClick = { showMenu = false; onCopyLog() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Disconnect and stop runtime") },
                                    onClick = { showMenu = false; onDisconnect() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Settings & About") },
                                    onClick = { showMenu = false; onOpenSettings() },
                                )
                            }
                        }
                    },
                )

                if (ui.phase == ConnectionPhase.ConnectingBackend ||
                    ui.phase == ConnectionPhase.RestoringAuth ||
                    (ui.liveSession && term.connecting && term.connectionState == TerminalConnectionState.Connecting)
                ) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                if (showSearch) {
                    TerminalLocalSearchBar(
                        query = term.searchQuery,
                        matchIndex = term.searchMatchIndex,
                        matchTotal = term.searchMatchTotal,
                        onQueryChange = { onSearchQuery(it, 1) },
                        onPrev = { onSearchQuery(term.searchQuery, -1) },
                        onNext = { onSearchQuery(term.searchQuery, 1) },
                        onClose = onToggleSearch,
                    )
                }

                val activePeers = ui.termSessionStatus?.peers.orEmpty()
                if (activePeers.isNotEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Active teammates: ${activePeers.joinToString(", ") { it.who }}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        )
                    }
                }
                if (ui.transfers.isNotEmpty()) {
                    TransfersProgressStrip(
                        transfers = ui.transfers,
                        onCancel = onCancelTransfer,
                        onDismiss = onDismissTransfer,
                    )
                }

                if (ui.statusBanner != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(ui.statusBanner, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            TextButton(onClick = onDismissError) { Text("OK") }
                        }
                    }
                }

                if (ui.errorText != null || ui.phase == ConnectionPhase.Error) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = ui.errorText ?: ui.statusText.ifBlank { "Not connected." },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = onReconnect, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                                    Text("Reconnect")
                                }
                                OutlinedButton(onClick = onCopyLog, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                                    Text("Copy log")
                                }
                            }
                        }
                    }
                    SessionControlsRow(onShowColab = onShowColab, onDisconnect = onDisconnect)
                }

                val signInUrl = term.activeSignInUrl
                if (signInUrl != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                Icons.Default.OpenInBrowser,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = "Sign-in link ready",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.weight(1f),
                            )
                            Button(
                                onClick = { onOpenLink(signInUrl) },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text("Open sign-in")
                            }
                            TextButton(onClick = { onDismissSignIn(signInUrl) }) {
                                Text("Dismiss")
                            }
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding()
                .imePadding(),
        ) {
            val modelLabel = AgentNotificationDetector.modelDisplayLabel(
                selectedAgent = ui.selectedAgent,
                routedVia = term.routedViaModel,
                agyModel = term.agyModel.ifBlank { ui.selectedModelId },
            )
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = modelLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (term.isAlternateBuffer && !term.showTranscriptView) {
                        TextButton(
                            onClick = onToggleTranscriptView,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) {
                            Text("History view", style = MaterialTheme.typography.labelSmall)
                        }
                    } else if (term.showTranscriptView) {
                        TextButton(
                            onClick = onToggleTranscriptView,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) {
                            Text("Back to live", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                terminalViewport(Modifier.fillMaxSize())
                if (term.showTranscriptView) {
                    InlineTranscriptHistoryView(
                        lines = term.transcriptLines,
                        updatedAtMs = term.transcriptUpdatedAtMs,
                        loading = term.historyLoading,
                        canLoadRemote = ui.liveSession,
                        onLoadRemote = onLoadRemoteHistory,
                        onCopyAll = onCopyAllTranscript,
                        onClose = onToggleTranscriptView,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else if (!term.atBottom) {
                    SmallFloatingActionButton(
                        onClick = onScrollBottom,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(12.dp),
                    ) {
                        Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Jump to bottom")
                    }
                }
            }

            if (term.queuedSends.isNotEmpty()) {
                QueuedSendsStrip(
                    queued = term.queuedSends,
                    connected = term.connected,
                    onCancel = onCancelQueued,
                )
            }

            HorizontalDivider()

            TerminalComposeOrKeysBar(
                draftText = term.draftText,
                directKeyMode = term.directKeyMode,
                connected = term.connected,
                onDraftChange = onDraftChange,
                onSend = onSendCompose,
                onToggleDirectKeys = onToggleDirectKeys,
            )

            TerminalExtraKeysBar(
                ctrlActive = term.ctrlActive,
                altActive = term.altActive,
                onKey = onKey,
                onToggleCtrl = onToggleCtrl,
                onToggleAlt = onToggleAlt,
                onCtrlC = onCtrlC,
                onPaste = onPaste,
                onFocusKeyboard = onFocusKeyboard,
            )
        }
    }

    filesSheetContent()
}

@Composable
private fun TerminalLocalSearchBar(
    query: String,
    matchIndex: Int,
    matchTotal: Int,
    onQueryChange: (String) -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text("Find in scrollback (local)") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (query.isBlank()) "" else "$matchIndex/$matchTotal",
                style = MaterialTheme.typography.labelMedium,
            )
            IconButton(onClick = onPrev, enabled = matchTotal > 0, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Previous match")
            }
            IconButton(onClick = onNext, enabled = matchTotal > 0, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Next match")
            }
            IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.Close, contentDescription = "Close search")
            }
        }
    }
}

@Composable
private fun TransfersProgressStrip(
    transfers: List<TransferItem>,
    onCancel: (String) -> Unit,
    onDismiss: (String) -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            transfers.takeLast(3).forEach { t ->
                val verb = if (t.direction == TransferDirection.Upload) "Upload" else "Download"
                val detail = when (t.status) {
                    TransferStatus.Queued -> "Queued"
                    TransferStatus.Running -> {
                        val sizePart = if (t.totalBytes > 0L) "${formatBytes(t.bytesDone)} / ${formatBytes(t.totalBytes)}" else formatBytes(t.bytesDone)
                        "$verb · $sizePart"
                    }
                    TransferStatus.Retrying -> t.errorMessage ?: "Resuming..."
                    TransferStatus.Completed -> "$verb complete"
                    TransferStatus.Failed -> t.errorMessage ?: "$verb failed"
                    TransferStatus.Cancelled -> "Cancelled"
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("${t.name} · $detail", style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (t.status == TransferStatus.Running || t.status == TransferStatus.Retrying) {
                            val frac = t.progressFraction
                            if (frac != null) {
                                LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth().padding(top = 2.dp))
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 2.dp))
                            }
                        }
                    }
                    if (t.status == TransferStatus.Running || t.status == TransferStatus.Queued || t.status == TransferStatus.Retrying) {
                        TextButton(onClick = { onCancel(t.id) }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)) {
                            Text("Cancel")
                        }
                    } else {
                        IconButton(onClick = { onDismiss(t.id) }, modifier = Modifier.size(24.dp)) {
                            Icon(Icons.Default.Close, contentDescription = "Dismiss transfer", modifier = Modifier.size(14.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QueuedSendsStrip(
    queued: List<QueuedTerminalSend>,
    connected: Boolean,
    onCancel: (String) -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            queued.forEach { q ->
                val statusLabel = when {
                    q.state == SendQueueState.Sending -> "Sending"
                    !connected -> "Queued (offline)"
                    else -> "Queued"
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "$statusLabel: ${q.text.replace('\n', ' ')}",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { onCancel(q.id) }, modifier = Modifier.size(24.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Cancel queued prompt", modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

@Composable
fun TerminalComposeOrKeysBar(
    draftText: String,
    directKeyMode: Boolean,
    connected: Boolean,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onToggleDirectKeys: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
        if (directKeyMode) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "Direct key mode (menus & raw keys)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = onToggleDirectKeys,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    modifier = Modifier.height(32.dp),
                ) {
                    Text("Compose box", style = MaterialTheme.typography.labelMedium)
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedButton(
                    onClick = onToggleDirectKeys,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.height(38.dp),
                ) {
                    Text("Keys", style = MaterialTheme.typography.labelMedium)
                }
                OutlinedTextField(
                    value = draftText,
                    onValueChange = onDraftChange,
                    placeholder = {
                        Text(if (connected) "Type prompt locally..." else "Draft prompt (queues offline)...")
                    },
                    maxLines = 4,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { if (draftText.isNotBlank()) onSend() }),
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = onSend,
                    enabled = draftText.isNotBlank(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send prompt", modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalTranscriptSheet(
    lines: List<String>,
    updatedAtMs: Long,
    onCopyAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(lines, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) lines else lines.filter { it.lowercase().contains(q) }
    }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Readable transcript (local)", style = MaterialTheme.typography.titleMedium)
                    val stamp = if (updatedAtMs > 0L) "Updated ${LocalCacheStore.formatUpdatedAgo(updatedAtMs)}" else "Offline buffer"
                    Text(stamp, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                OutlinedButton(onClick = onCopyAll) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Copy all")
                }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search transcript (offline)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (filtered.isEmpty()) {
                Text(
                    "No transcript lines matching filter.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 24.dp),
                )
            } else {
                SelectionContainer {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 160.dp, max = 380.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        itemsIndexed(filtered) { _, line ->
                            Text(line, style = MsaMono)
                        }
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = {
                        scope.launch {
                            if (filtered.isNotEmpty()) listState.scrollToItem(filtered.lastIndex)
                        }
                    }) {
                        Text("Jump to bottom")
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
fun TerminalExtraKeysBar(
    ctrlActive: Boolean,
    altActive: Boolean,
    onKey: (TerminalKey) -> Unit,
    onToggleCtrl: () -> Unit,
    onToggleAlt: () -> Unit,
    onCtrlC: () -> Unit,
    onPaste: () -> Unit,
    onFocusKeyboard: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 6.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            KeyChip("Esc") { onKey(TerminalKey.ESC) }
            KeyChip("Tab") { onKey(TerminalKey.TAB) }
            KeyChip("S-Tab") { onKey(TerminalKey.SHIFT_TAB) }
            ToggleKeyChip("Ctrl", active = ctrlActive, onClick = onToggleCtrl)
            ToggleKeyChip("Alt", active = altActive, onClick = onToggleAlt)
            KeyChip("←", desc = "Left arrow") { onKey(TerminalKey.LEFT) }
            KeyChip("↓", desc = "Down arrow") { onKey(TerminalKey.DOWN) }
            KeyChip("↑", desc = "Up arrow") { onKey(TerminalKey.UP) }
            KeyChip("→", desc = "Right arrow") { onKey(TerminalKey.RIGHT) }
            FilledTonalButton(
                onClick = onPaste,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.height(34.dp),
            ) {
                Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("Paste", style = MaterialTheme.typography.labelMedium)
            }
            KeyChip("Ctrl+C") { onCtrlC() }
            KeyChip("Enter") { onKey(TerminalKey.ENTER) }
            KeyChip("Home") { onKey(TerminalKey.HOME) }
            KeyChip("End") { onKey(TerminalKey.END) }
            KeyChip("PgUp") { onKey(TerminalKey.PAGE_UP) }
            KeyChip("PgDn") { onKey(TerminalKey.PAGE_DOWN) }
            IconButton(onClick = onFocusKeyboard, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Default.Keyboard, contentDescription = "Show keyboard", modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun KeyChip(label: String, desc: String = label, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
        modifier = Modifier.height(34.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun ToggleKeyChip(label: String, active: Boolean, onClick: () -> Unit) {
    if (active) {
        Button(
            onClick = onClick,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            modifier = Modifier.height(34.dp),
        ) {
            Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
        }
    } else {
        OutlinedButton(
            onClick = onClick,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            modifier = Modifier.height(34.dp),
        ) {
            Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
        }
    }
}


/** A4: Full-height, native Compose touch-scrollable history view when a TUI redraws its own screen. */
@Composable
fun InlineTranscriptHistoryView(
    lines: List<String>,
    updatedAtMs: Long,
    loading: Boolean,
    canLoadRemote: Boolean,
    onLoadRemote: () -> Unit,
    onCopyAll: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(lines, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) lines else lines.filter { it.lowercase().contains(q) }
    }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(filtered.size) {
        if (filtered.isNotEmpty() && query.isBlank()) {
            listState.scrollToItem(filtered.lastIndex)
        }
    }
    Surface(color = MaterialTheme.colorScheme.background, modifier = modifier) {
        Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Scrollable history (local)", style = MaterialTheme.typography.titleSmall)
                    val stamp = if (updatedAtMs > 0L) "Updated ${LocalCacheStore.formatUpdatedAgo(updatedAtMs)}" else "${lines.size} lines"
                    Text(stamp, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (canLoadRemote) {
                    TextButton(onClick = onLoadRemote, enabled = !loading) {
                        if (loading) CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        else Text("Load tmux history")
                    }
                }
                IconButton(onClick = onCopyAll) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "Copy history")
                }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Filter history") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (filtered.isEmpty()) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (lines.isEmpty()) "No history captured yet." else "No lines match your filter.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                SelectionContainer(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        itemsIndexed(filtered) { _, line ->
                            Text(line, style = MsaMono)
                        }
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                OutlinedButton(onClick = onClose) { Text("Back to live") }
                if (filtered.isNotEmpty()) {
                    TextButton(onClick = { scope.launch { listState.scrollToItem(filtered.lastIndex) } }) {
                        Text("Jump to bottom")
                    }
                }
            }
        }
    }
}
