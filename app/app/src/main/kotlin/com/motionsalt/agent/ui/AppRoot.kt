package com.motionsalt.agent.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import com.motionsalt.agent.data.ThemeChoice
import com.motionsalt.agent.ui.theme.MsaTheme

@Composable
fun AppRoot(
    vm: AgentViewModel,
    onPickAttachments: () -> Unit,
    onOpenLoginUrl: (String) -> Unit,
    onExportFile: (String) -> Unit,
    onRequestStartTermux: (update: Boolean) -> Unit = {},
    onDarkBars: (lightBars: Boolean) -> Unit,
) {
    val ui by vm.ui.collectAsState()
    val systemDark = isSystemInDarkTheme()
    val isDark = when (ui.themeChoice) {
        ThemeChoice.Dark -> true
        ThemeChoice.Light -> false
        ThemeChoice.System -> systemDark
    }
    LaunchedEffect(isDark) {
        onDarkBars(!isDark)
    }
    LaunchedEffect(onOpenLoginUrl) {
        vm.onOpenExternalUrl = onOpenLoginUrl
    }

    MsaTheme(choice = ui.themeChoice) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Keep the WebView mounted permanently at non-zero size so hiding it never detaches it.
                if (ui.colab.hasWebView) {
                    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .then(if (ui.colab.isBrowserVisible) Modifier.windowInsetsPadding(WindowInsets.safeDrawing) else Modifier),
                        ) {
                            if (ui.colab.isBrowserVisible) {
                                ColabBrowserChromeAndBanners(
                                    state = ui.colab,
                                    manager = vm.colabHost,
                                    onManualCode = { code -> vm.connectWithCode(code) },
                                )
                            }
                            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                ColabHostWebViewHost(state = ui.colab, manager = vm.colabHost)
                                if (ui.colab.isBrowserVisible) {
                                    ColabHostPopupOverlay(state = ui.colab, manager = vm.colabHost)
                                }
                            }
                        }
                    }
                }

                if (!ui.colab.isBrowserVisible) {
                    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        when (ui.route) {
                            AppRoute.Home -> HomeScreen(ui = ui, vm = vm, onStartTermux = onRequestStartTermux)
                            AppRoute.Terminal -> TerminalScreen(
                                ui = ui,
                                vm = vm,
                                onPickAttachments = onPickAttachments,
                                onOpenExternalUrl = onOpenLoginUrl,
                                onExportFile = onExportFile,
                                onStartTermux = onRequestStartTermux,
                            )
                            AppRoute.Chat -> ChatScreen(
                                ui = ui,
                                vm = vm,
                                onPickAttachments = onPickAttachments,
                                onOpenLoginUrl = onOpenLoginUrl,
                                onExportFile = onExportFile,
                            )
                            AppRoute.Settings -> SettingsScreen(ui = ui, vm = vm)
                        }
                    }
                }
            }
        }
    }
}
