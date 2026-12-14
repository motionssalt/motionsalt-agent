package com.motionsalt.agent.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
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

    MsaTheme(choice = ui.themeChoice) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Box(modifier = Modifier.fillMaxSize()) {
                when (ui.route) {
                    AppRoute.Home -> HomeScreen(ui = ui, vm = vm)
                    AppRoute.Chat -> ChatScreen(
                        ui = ui,
                        vm = vm,
                        onPickAttachments = onPickAttachments,
                        onOpenLoginUrl = onOpenLoginUrl,
                        onExportFile = onExportFile,
                    )
                    AppRoute.Settings -> SettingsScreen(ui = ui, vm = vm)
                }

                if (ui.colab.isBrowserVisible) {
                    ColabBrowserScreen(
                        state = ui.colab,
                        manager = vm.colabHost,
                        onManualCode = { code -> vm.connectWithCode(code) },
                    )
                }
            }
        }
    }
}
