package com.motionsalt.agent.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Minimize
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.motionsalt.agent.colab.ColabHostManager
import com.motionsalt.agent.colab.ColabHostMode
import com.motionsalt.agent.colab.ColabHostState
import com.motionsalt.colabhost.ColabLoadFailure
import com.motionsalt.colabhost.ScreenSecurity

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
fun ColabHostWebViewHost(
    state: ColabHostState,
    manager: ColabHostManager,
) {
    val ctx = LocalContext.current
    val activity = remember(ctx) { ctx.findActivity() }
    val wv = if (state.hasWebView) manager.webView else null

    LaunchedEffect(activity, state.isBrowserVisible) {
        if (activity != null) {
            ScreenSecurity.setSecure(activity, state.isBrowserVisible)
        }
    }
    DisposableEffect(activity) {
        onDispose {
            if (activity != null) ScreenSecurity.clear(activity)
        }
    }

    if (wv != null) {
        key(wv) {
            AndroidView(
                factory = {
                    wv.apply {
                        (parent as? ViewGroup)?.removeView(this)
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                    }
                },
                onRelease = { view -> (view.parent as? ViewGroup)?.removeView(view) },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ColabBrowserChromeAndBanners(
    state: ColabHostState,
    manager: ColabHostManager,
    onManualCode: (String) -> Unit,
) {
    var showPasteDialog by remember { mutableStateOf(false) }
    var pastedCode by remember { mutableStateOf("") }

    BackHandler(enabled = state.isBrowserVisible) {
        when {
            showPasteDialog -> showPasteDialog = false
            state.pendingExternalChoice != null -> manager.dismissPendingExternalChoice()
            state.hasPopup -> manager.closePopup()
            manager.goBack() -> Unit
            state.mode == ColabHostMode.SIGN_IN -> manager.cancelAddAccount()
            else -> manager.hideBrowser()
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        TopAppBar(
            windowInsets = WindowInsets(0, 0, 0, 0),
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
                if (state.mode == ColabHostMode.COLAB) {
                    IconButton(onClick = { manager.hideBrowser() }) {
                        Icon(Icons.Default.Minimize, contentDescription = "Minimize Colab")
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
        val loadFailure = state.loadFailure
        if (loadFailure != null) {
            ColabLoadFailureBanner(loadFailure, onRetry = manager::reload)
        } else if (state.usageLimitReason != null) {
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
internal fun ColabLoadFailureBanner(failure: ColabLoadFailure, onRetry: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = when (failure) {
                    ColabLoadFailure.NETWORK -> "Couldn't load the page. Check your connection and retry."
                    ColabLoadFailure.HTTP -> "The server couldn't load this page. Retry to open it again."
                },
                color = MaterialTheme.colorScheme.onErrorContainer,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onRetry) { Text("Retry") }
        }
    }
}

@Composable
fun ColabHostPopupOverlay(
    state: ColabHostState,
    manager: ColabHostManager,
) {
    val popup = manager.popupWebView
    if (state.hasPopup && popup != null) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Google Sign-In", style = MaterialTheme.typography.titleSmall)
                    IconButton(onClick = { manager.closePopup() }) {
                        Icon(Icons.Default.Close, contentDescription = "Close popup")
                    }
                }
                HorizontalDivider()
                key(popup) {
                    AndroidView(
                        factory = {
                            popup.apply {
                                (parent as? ViewGroup)?.removeView(this)
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                )
                            }
                        },
                        onRelease = { view -> (view.parent as? ViewGroup)?.removeView(view) },
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                }
            }
        }
    }
}
