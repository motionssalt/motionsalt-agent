package com.motionsalt.agent.ui

import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.motionsalt.agent.colab.ColabHostManager
import com.motionsalt.agent.colab.ColabHostMode
import com.motionsalt.agent.colab.ColabHostState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ColabBrowserScreen(
    state: ColabHostState,
    manager: ColabHostManager,
    onManualCode: (String) -> Unit,
) {
    var showPasteDialog by remember { mutableStateOf(false) }
    var pastedCode by remember { mutableStateOf("") }

    BackHandler {
        if (!manager.goBack()) {
            if (state.mode == ColabHostMode.SIGN_IN) manager.cancelAddAccount() else manager.hideBrowser()
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = {
                            if (state.mode == ColabHostMode.SIGN_IN) manager.cancelAddAccount() else manager.hideBrowser()
                        }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close browser")
                        }
                    },
                    title = {
                        Column {
                            Text(
                                text = if (state.mode == ColabHostMode.SIGN_IN) "Sign in to Google" else "Colab Session",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = state.activeAccount?.nickname ?: "Account",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    actions = {
                        if (state.mode == ColabHostMode.SIGN_IN) {
                            TextButton(onClick = { manager.finishSignInEarlyAndOpenColab() }) {
                                Text("Open Colab")
                            }
                        } else {
                            IconButton(onClick = { showPasteDialog = true }) {
                                Icon(Icons.Default.Key, contentDescription = "Paste connection code")
                            }
                        }
                        IconButton(onClick = { manager.reload() }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Reload")
                        }
                    },
                )
                if (state.isLoading && state.progress in 1..99) {
                    LinearProgressIndicator(
                        progress = { state.progress / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (state.usageLimitReason != null) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Colab reported a usage limit: ${state.usageLimitReason}",
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            } else if (state.mode == ColabHostMode.COLAB) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Tap the Play button on the notebook cell. The app connects automatically when the card turns Connected.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                val mainWv = manager.webView
                if (mainWv != null) {
                    WebViewHostContainer(mainWv, modifier = Modifier.fillMaxSize())
                }
                val popup = manager.popupWebView
                if (state.hasPopup && popup != null) {
                    Surface(modifier = Modifier.fillMaxSize()) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(8.dp),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                IconButton(onClick = { manager.closePopup() }) {
                                    Icon(Icons.Default.Close, contentDescription = "Close popup")
                                }
                            }
                            WebViewHostContainer(popup, modifier = Modifier.weight(1f).fillMaxWidth())
                        }
                    }
                }
            }
        }
    }

    state.pendingExternalChoice?.let { choice ->
        AlertDialog(
            onDismissRequest = { manager.dismissPendingExternalChoice() },
            title = { Text("External link") },
            text = { Text("Colab tried to open ${choice.host}. Open it in your system browser or allow once?") },
            confirmButton = {
                Button(onClick = { manager.openPendingExternalInSystemBrowser() }) {
                    Text("Open browser")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { manager.dismissPendingExternalChoice() }) { Text("Cancel") }
                    OutlinedButton(onClick = { manager.allowPendingExternalHostOnce() }) { Text("Allow once") }
                }
            },
        )
    }

    if (showPasteDialog) {
        AlertDialog(
            onDismissRequest = { showPasteDialog = false },
            title = { Text("Paste connection code") },
            text = {
                OutlinedTextField(
                    value = pastedCode,
                    onValueChange = { pastedCode = it },
                    label = { Text("MSA1. code") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(onClick = {
                    val code = pastedCode.trim()
                    showPasteDialog = false
                    pastedCode = ""
                    if (code.isNotEmpty()) {
                        manager.hideBrowser()
                        onManualCode(code)
                    }
                }) {
                    Text("Connect")
                }
            },
            dismissButton = {
                TextButton(onClick = { showPasteDialog = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun WebViewHostContainer(webView: WebView, modifier: Modifier = Modifier) {
    AndroidView(
        factory = {
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView
        },
        update = { wv ->
            if (wv !== webView) {
                (webView.parent as? ViewGroup)?.removeView(webView)
            }
        },
        modifier = modifier,
    )
}
