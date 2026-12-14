package com.motionsalt.agent.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Web
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.motionsalt.agent.data.AgentEngine
import com.motionsalt.agent.data.ThemeChoice
import com.motionsalt.agent.ui.theme.MsaTheme
import com.motionsalt.core.AgentNotificationDetector
import com.motionsalt.core.BackOutcome
import com.motionsalt.core.SessionNavigation

@Composable
fun AppRoot(
    vm: AgentViewModel,
    onPickAttachments: () -> Unit,
    onOpenLoginUrl: (String) -> Unit,
    onExportFile: (String) -> Unit,
    onMoveTaskToBack: () -> Unit = {},
    onDarkBars: (lightBars: Boolean) -> Unit,
) {
    val ui by vm.ui.collectAsState()
    val term by vm.terminal.state.collectAsState()
    val systemDark = isSystemInDarkTheme()
    val isDark = when (ui.themeChoice) {
        ThemeChoice.Dark -> true
        ThemeChoice.Light -> false
        ThemeChoice.System -> systemDark
    }

    LaunchedEffect(isDark) {
        onDarkBars(!isDark)
        vm.terminal.setDark(isDark)
        vm.syncThemeToBackend(isDark)
    }
    LaunchedEffect(onOpenLoginUrl) {
        vm.onOpenExternalUrl = onOpenLoginUrl
    }

    // A1: Unified fallback Back handling — never exits unexpectedly; Home leaves session running.
    BackHandler(enabled = !ui.colab.isBrowserVisible) {
        when (
            SessionNavigation.resolveBack(
                hasOpenOverlay = false,
                browserVisible = false,
                browserHasPopup = false,
                browserCanGoBack = false,
                browserIsSignIn = false,
                isHomeRoute = ui.route == AppRoute.Home,
            )
        ) {
            BackOutcome.PopRoute -> vm.goBackRoute()
            BackOutcome.MoveTaskToBack -> onMoveTaskToBack()
            else -> Unit
        }
    }

    MsaTheme(choice = ui.themeChoice) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(modifier = Modifier.fillMaxSize()) {
                // A2: Keep the Colab WebView mounted permanently at non-zero size so hiding/switching never reloads it.
                if (ui.colab.hasWebView) {
                    val colabShown = ui.colab.isBrowserVisible
                    Surface(
                        modifier = Modifier
                            .fillMaxSize()
                            .zIndex(if (colabShown) 3f else 0f)
                            .alpha(if (colabShown) 1f else 0f),
                        color = MaterialTheme.colorScheme.surface,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .then(if (colabShown) Modifier.windowInsetsPadding(WindowInsets.safeDrawing) else Modifier),
                        ) {
                            if (colabShown) {
                                ColabBrowserChromeAndBanners(
                                    state = ui.colab,
                                    manager = vm.colabHost,
                                    onManualCode = { code -> vm.connectWithCode(code) },
                                )
                            }
                            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                ColabHostWebViewHost(state = ui.colab, manager = vm.colabHost)
                                if (colabShown) {
                                    ColabHostPopupOverlay(state = ui.colab, manager = vm.colabHost)
                                }
                            }
                        }
                    }
                }

                // Non-browser app surface with persistent minimized bars (A3).
                if (!ui.colab.isBrowserVisible) {
                    val showMinColab = SessionNavigation.showMinimizedColabBar(
                        hasColabWebView = ui.colab.hasWebView,
                        browserVisible = ui.colab.isBrowserVisible,
                    )
                    val showMinTerm = SessionNavigation.showMinimizedTerminalBar(
                        hasLiveTerminal = ui.liveSession || term.connected || vm.terminal.hasAttachedWebView(),
                        terminalRouteVisible = ui.route == AppRoute.Terminal,
                        browserVisible = ui.colab.isBrowserVisible,
                    )
                    val keepTerminalMounted = (ui.liveSession || vm.terminal.hasAttachedWebView()) && ui.route != AppRoute.Terminal

                    Surface(
                        modifier = Modifier.fillMaxSize().zIndex(2f),
                        color = MaterialTheme.colorScheme.background,
                    ) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            // A2: Keep TerminalWebView mounted invisibly behind the current route so scroll,
                            // drafts, and WS never detach or reload when minimizing/switching screens.
                            if (keepTerminalMounted) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .zIndex(0f)
                                        .alpha(0f),
                                ) {
                                    TerminalWebViewHost(
                                        controller = vm.terminal,
                                        isDark = isDark,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }

                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .zIndex(1f),
                            ) {
                                Surface(
                                    modifier = Modifier.weight(1f).fillMaxWidth(),
                                    color = MaterialTheme.colorScheme.background,
                                ) {
                                    when (ui.route) {
                                        AppRoute.Home -> HomeScreen(ui = ui, vm = vm)
                                        AppRoute.Terminal -> TerminalScreen(
                                            ui = ui,
                                            vm = vm,
                                            onPickAttachments = onPickAttachments,
                                            onOpenExternalUrl = onOpenLoginUrl,
                                            onExportFile = onExportFile,
                                        )
                                        AppRoute.Chat -> ChatScreen(
                                            ui = ui,
                                            vm = vm,
                                            onPickAttachments = onPickAttachments,
                                            onOpenLoginUrl = onOpenLoginUrl,
                                            onExportFile = onExportFile,
                                        )
                                        AppRoute.Settings -> SettingsScreen(ui = ui, vm = vm, onOpenUrl = onOpenLoginUrl)
                                    }
                                }

                                if (showMinColab || showMinTerm) {
                                    MinimizedSessionBar(
                                        showColab = showMinColab,
                                        colabLabel = ui.colab.activeAccount?.nickname?.let { "Colab · $it" } ?: "Colab running",
                                        showTerminal = showMinTerm,
                                        terminalLabel = buildString {
                                            append(if (ui.selectedAgent == AgentEngine.OpenCode.id) "OpenCode" else "agy")
                                            append(if (term.connected) " · Live" else " · Minimized")
                                            val model = AgentNotificationDetector.modelDisplayLabel(
                                                ui.selectedAgent,
                                                term.routedViaModel,
                                                term.agyModel.ifBlank { ui.selectedModelId },
                                            )
                                            append(" · $model")
                                        },
                                        onRestoreColab = { vm.showColab() },
                                        onRestoreTerminal = { vm.restoreTerminal() },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun MinimizedSessionBar(
    showColab: Boolean,
    colabLabel: String,
    showTerminal: Boolean,
    terminalLabel: String,
    onRestoreColab: () -> Unit,
    onRestoreTerminal: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 4.dp,
        modifier = Modifier.fillMaxWidth().navigationBarsPadding(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showTerminal) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clickable(onClick = onRestoreTerminal)
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                        Text(
                            text = terminalLabel,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(Icons.Default.OpenInFull, contentDescription = "Restore terminal", modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                    }
                }
                if (showColab) {
                    TextButton(onClick = onRestoreColab) {
                        Icon(Icons.Default.Web, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(
                            text = if (showTerminal) "Colab" else "$colabLabel · Restore",
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }
                }
            }
        }
    }
}
