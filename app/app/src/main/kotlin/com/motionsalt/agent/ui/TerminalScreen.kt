package com.motionsalt.agent.ui

import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Web
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.motionsalt.agent.data.ThemeChoice
import com.motionsalt.core.ConnectionPhase
import com.motionsalt.core.TerminalKey

@Composable
fun TerminalScreen(
    ui: AgentUiState,
    vm: AgentViewModel,
    onPickAttachments: () -> Unit,
    onOpenExternalUrl: (String) -> Unit,
    onExportFile: (String) -> Unit,
    onStartTermux: (update: Boolean) -> Unit = { u -> vm.startTermuxHost(u) },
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

    TerminalScreenContent(
        ui = ui,
        term = term,
        onBackToAccounts = { vm.navigate(AppRoute.Home) },
        onPickAttachments = onPickAttachments,
        onOpenFiles = { vm.openTerminalFilesSheet() },
        onShowColab = { vm.showColab() },
        onDisconnect = { vm.disconnectAndStopRuntime() },
        onReconnect = {
            when {
                ui.liveSession -> vm.terminal.reconnectNow()
                ui.isLocalTermux -> onStartTermux(false)
                else -> vm.reconnectLastOrColab()
            }
        },
        onRestartProcess = { vm.terminal.restartProcess() },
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
                    onInsertPath = { fullOrRel ->
                        vm.insertTerminalPath(fullOrRel)
                        vm.closeWorkspaceFilesSheet()
                    },
                    onDownload = onExportFile,
                    onDismiss = { vm.closeWorkspaceFilesSheet() },
                )
            }
        },
    )
}

@Composable
private fun TerminalWebViewHost(
    controller: TerminalWebViewController,
    isDark: Boolean,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val webView = remember(ctx) {
        WebView(ctx).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
    }
    DisposableEffect(webView) {
        controller.attachWebView(webView, isDark)
        onDispose {
            controller.detachWebView(webView)
            webView.stopLoading()
            webView.removeJavascriptInterface("Android")
            webView.destroy()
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
    terminalViewport: @Composable (Modifier) -> Unit,
    filesSheetContent: @Composable () -> Unit = {},
) {
    var showMenu by remember { mutableStateOf(false) }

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
                                term.exitedCode != null -> "agy exited (${term.exitedCode}) - tap Restart"
                                term.connecting -> "Connecting terminal..."
                                term.connected -> buildString {
                                    append("Connected")
                                    if (ui.agyVersion.isNotBlank() && ui.agyVersion != "unknown") {
                                        append(" · agy ${ui.agyVersion}")
                                    }
                                    if (term.tmux) append(" · tmux")
                                }
                                else -> ui.statusText.ifBlank { "Disconnected" }
                            }
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (term.errorMessage != null || term.exitedCode != null) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    actions = {
                        IconButton(onClick = onPickAttachments, enabled = ui.liveSession) {
                            Icon(Icons.Default.AttachFile, contentDescription = "Attach file")
                        }
                        IconButton(onClick = onOpenFiles, enabled = ui.liveSession) {
                            Icon(Icons.Default.Folder, contentDescription = "Working folder")
                        }
                        if (!ui.isLocalTermux || ui.colab.hasWebView) {
                            IconButton(onClick = onShowColab) {
                                Icon(Icons.Default.Web, contentDescription = "Show Colab")
                            }
                        }
                        Box {
                            IconButton(onClick = { showMenu = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = "More options")
                            }
                            DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text("Keyboard") },
                                    onClick = { showMenu = false; onFocusKeyboard() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Copy selection") },
                                    onClick = { showMenu = false; onCopySelection() },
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
                                    DropdownMenuItem(
                                        text = { Text("Restart agy") },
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
                    (ui.liveSession && term.connecting)
                ) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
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

                if (ui.errorText != null || ui.phase == ConnectionPhase.Error || ui.phase == ConnectionPhase.Disconnected) {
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
                    if (ui.isLocalTermux && !ui.colab.hasWebView) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(onClick = onBackToAccounts, modifier = Modifier.weight(1f)) { Text("Home / Setup") }
                            OutlinedButton(onClick = onDisconnect, modifier = Modifier.weight(1f)) { Text("Disconnect and stop") }
                        }
                    } else {
                        SessionControlsRow(onShowColab = onShowColab, onDisconnect = onDisconnect)
                    }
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
            terminalViewport(Modifier.weight(1f).fillMaxWidth())

            HorizontalDivider()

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
