package com.motionsalt.agent.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.motionsalt.agent.BuildConfig
import com.motionsalt.agent.data.ThemeChoice
import com.motionsalt.colabhost.ColabAccount
import com.motionsalt.core.ConnectionPhase
import com.motionsalt.core.SessionNavigation
import com.motionsalt.core.TermuxCommandProtocol

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    ui: AgentUiState,
    vm: AgentViewModel,
    onStartTermux: (update: Boolean) -> Unit = { u -> vm.startTermuxHost(u) },
) {
    val ctx = LocalContext.current
    var showAddDialog by remember { mutableStateOf(false) }
    var newNick by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<ColabAccount?>(null) }
    var showCodeDialog by remember { mutableStateOf(false) }
    var manualCode by remember { mutableStateOf("") }
    var showLegacyColab by remember(ui.colab.hasWebView, ui.colab.isSessionActive) {
        mutableStateOf(ui.colab.hasWebView || ui.colab.isSessionActive)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("MOTIONSALT Agent") },
                actions = {
                    if (ui.liveSession) {
                        TextButton(onClick = { vm.returnToTerminal() }) {
                            Text("Terminal")
                        }
                    }
                    IconButton(onClick = { vm.navigate(AppRoute.Settings) }) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (!ui.termsAccepted) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Before you start", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Primary mode runs wallentx/antigravity-cli-termux natively inside Termux on this device over 127.0.0.1. Optional legacy Colab mode runs inside your Google Colab session. Driving Antigravity from a third-party app may trigger Antigravity account limits or suspension. Do not rotate accounts to bypass limits.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(onClick = { vm.acceptTermsNotice() }) {
                            Text("Acknowledge")
                        }
                    }
                }
            }

            if (ui.errorText != null) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            ui.errorText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { vm.dismissError() }) { Text("Dismiss") }
                    }
                }
            }

            if (ui.statusBanner != null) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(ui.statusBanner, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = { vm.dismissError() }) { Text("OK") }
                    }
                }
            }

            if (SessionNavigation.showReturnToTerminal(ui.liveSession)) {
                ReturnToTerminalButton(onClick = { vm.returnToTerminal() })
            }

            TermuxLocalHostCard(
                ui = ui,
                onStartTermux = { onStartTermux(false) },
                onUpdateTermux = { onStartTermux(true) },
                onCopySetup = {
                    copyToClipboard(ctx, "Termux setup command", TermuxCommandProtocol.TERMUX_BOOTSTRAP_CMD)
                    vm.showStatusBanner("Copied Termux setup command. Paste and run it inside Termux.")
                },
                onOpenTermux = {
                    if (!vm.openTermuxApp()) {
                        vm.showStatusBanner("Termux (com.termux) is not installed on this device.")
                    }
                },
                onDisconnectLocal = { vm.disconnectAndStopRuntime() },
            )

            if (!ui.isLocalTermux && SessionNavigation.showSessionControls(
                    hasLiveSession = ui.liveSession,
                    colabSessionActive = ui.colab.isSessionActive,
                    hasColabWebView = ui.colab.hasWebView,
                    phaseIsIdle = ui.phase == ConnectionPhase.Disconnected,
                    hasError = ui.errorText != null,
                )
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Colab session", style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (ui.errorText != null) ui.errorText else "A Colab session is open. You can look at it or stop it here, even if the connection failed.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SessionControlsRow(
                            onShowColab = { vm.showColab() },
                            onDisconnect = { vm.disconnectAndStopRuntime() },
                        )
                    }
                }
            }

            OutlinedButton(
                onClick = { showCodeDialog = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Default.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(" Connect with MSA1 code")
            }

            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Remote Google Colab (Legacy)", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Optional fallback for running agy on Google Colab instead of Termux.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = { showLegacyColab = !showLegacyColab }) {
                    Text(if (showLegacyColab) "Hide" else "Show")
                }
            }

            if (showLegacyColab) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Google Accounts", style = MaterialTheme.typography.titleSmall)
                    Button(onClick = { showAddDialog = true }) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(" Add account")
                    }
                }

                if (ui.colab.accounts.isEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("No accounts added yet", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Add a Google account to sign in once with an isolated browser profile, then launch Colab.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    ui.colab.accounts.forEach { account ->
                        AccountRow(
                            account = account,
                            live = ui.liveSession && ui.liveAccountId == account.id,
                            onOpenChats = {
                                if (ui.liveSession && ui.liveAccountId == account.id) {
                                    vm.returnToTerminal()
                                } else {
                                    vm.openAccountColab(account)
                                }
                            },
                            onOpenColab = { vm.openAccountColab(account) },
                            onDelete = { deleteTarget = account },
                        )
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            title = { Text("Add Google account") },
            text = {
                OutlinedTextField(
                    value = newNick,
                    onValueChange = { newNick = it },
                    label = { Text("Account label (e.g. Victor Main)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(onClick = {
                    val nick = newNick.trim()
                    showAddDialog = false
                    newNick = ""
                    vm.startAddAccount(nick)
                }) { Text("Sign in") }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) { Text("Cancel") }
            },
        )
    }

    deleteTarget?.let { acct ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete ${acct.nickname}?") },
            text = {
                Text("This clears the local browser profile and deletes saved Antigravity login, chats, and project files for this account from ${ui.dataRepo}.")
            },
            confirmButton = {
                Button(onClick = {
                    vm.deleteAccount(acct)
                    deleteTarget = null
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Cancel") }
            },
        )
    }

    if (showCodeDialog) {
        AlertDialog(
            onDismissRequest = { showCodeDialog = false },
            title = { Text("Connect with code") },
            text = {
                OutlinedTextField(
                    value = manualCode,
                    onValueChange = { manualCode = it },
                    label = { Text("Paste MSA1. code") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(onClick = {
                    val code = manualCode.trim()
                    showCodeDialog = false
                    manualCode = ""
                    if (code.isNotEmpty()) vm.connectWithCode(code)
                }) { Text("Connect") }
            },
            dismissButton = {
                TextButton(onClick = { showCodeDialog = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
fun TermuxLocalHostCard(
    ui: AgentUiState,
    onStartTermux: () -> Unit,
    onUpdateTermux: () -> Unit,
    onCopySetup: () -> Unit,
    onOpenTermux: () -> Unit,
    onDisconnectLocal: () -> Unit,
) {
    val t = ui.termux
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.Terminal, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column(modifier = Modifier.weight(1f)) {
                    Text("Termux Local Host", style = MaterialTheme.typography.titleMedium)
                    Text(
                        when {
                            !t.termuxInstalled -> "Termux (com.termux) not detected"
                            t.hasRunPermission -> "Termux detected · Run permission granted"
                            else -> "Termux detected · Permission requested on launch"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Text(
                "Runs wallentx/antigravity-cli-termux natively inside Termux on 127.0.0.1 with tmux persistence—no Colab browser or public tunnel required.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (t.statusText.isNotBlank() && t.launching) {
                Text(t.statusText, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }

            Button(
                onClick = onStartTermux,
                enabled = !t.launching,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (t.launching) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text("  Starting Termux host...")
                } else {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(" Start in Termux")
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onCopySetup, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(" Copy setup")
                }
                OutlinedButton(onClick = onOpenTermux, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(" Open Termux")
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onUpdateTermux, enabled = !t.launching) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(" Update Termux host")
                }
                if (ui.isLocalTermux && (ui.liveSession || ui.phase == ConnectionPhase.Error)) {
                    TextButton(onClick = onDisconnectLocal) {
                        Text("Stop local host")
                    }
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "First-time Termux command:\n${TermuxCommandProtocol.TERMUX_BOOTSTRAP_CMD}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    ui: AgentUiState,
    vm: AgentViewModel,
) {
    val ctx = LocalContext.current
    var patInput by remember { mutableStateOf("") }
    var repoInput by remember(ui.dataRepo) { mutableStateOf(ui.dataRepo) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = {
                        vm.navigate(if (ui.liveSession || ui.phase == ConnectionPhase.Error) AppRoute.Terminal else AppRoute.Home)
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                title = { Text("Settings & About") },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Private Data Repository & GitHub PAT", style = MaterialTheme.typography.titleMedium)
            Text(
                "Optional for local Termux-only use; required for encrypted backup/restore across devices or Legacy Colab. Create a fine-grained GitHub Personal Access Token restricted ONLY to your private data repository (${ui.dataRepo}) with Contents: Read and write.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text("Saved PAT: ${ui.patMasked}", style = MaterialTheme.typography.labelLarge)
            OutlinedTextField(
                value = patInput,
                onValueChange = { patInput = it },
                label = { Text("New GitHub PAT (leave blank to keep current)") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = repoInput,
                onValueChange = { repoInput = it },
                label = { Text("Private data repo (owner/name)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        vm.savePatAndRepo(patInput, repoInput)
                        patInput = ""
                    },
                    enabled = !ui.repoTesting,
                ) {
                    if (ui.repoTesting) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text("Save & Verify")
                    }
                }
                if (ui.hasPat) {
                    OutlinedButton(onClick = { vm.clearPat() }) {
                        Text("Clear PAT")
                    }
                }
            }
            if (ui.repoTestStatus != null) {
                Text(ui.repoTestStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }

            HorizontalDivider()
            Text("Appearance", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ThemeChoice.entries.forEach { choice ->
                    if (choice == ui.themeChoice) {
                        Button(onClick = { vm.setTheme(choice) }) { Text(choice.label) }
                    } else {
                        OutlinedButton(onClick = { vm.setTheme(choice) }) { Text(choice.label) }
                    }
                }
            }

            HorizontalDivider()
            Text("Background Keep-Alive", style = MaterialTheme.typography.titleMedium)
            Text(
                "Allow unrestricted battery usage for both MOTIONSALT Agent and Termux so Android does not pause background processes when your screen turns off.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = {
                runCatching {
                    ctx.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            }) {
                Text("Open app battery settings")
            }

            if (ui.termSessionStatus != null || ui.liveSession) {
                HorizontalDivider()
                Text("Terminal Persistence", style = MaterialTheme.typography.titleMedium)
                val ts = ui.termSessionStatus
                if (ts != null) {
                    Text(
                        text = buildString {
                            append("Saved credentials: ${if (ts.hasCredentials) "Present" else "Not found yet"}\n")
                            append("Working folder: ${ts.workdir.ifBlank { "(default)" }}\n")
                            if (ts.restored.isNotEmpty()) {
                                append("Restored this session: auth=${ts.restored["auth"] ?: 0}, conv=${ts.restored["conv"] ?: 0}, work=${ts.restored["work"] ?: 0}\n")
                            }
                            if (ts.lastSaved.isNotEmpty()) {
                                append("Saved parts: ${ts.lastSaved.keys.joinToString(", ")}\n")
                            }
                            if (ts.lastError.isNotBlank()) {
                                append("Last save note: ${ts.lastError}")
                            }
                        }.trim(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { vm.saveTerminalStateNow() }, enabled = ui.liveSession) {
                        Text("Save state now")
                    }
                    OutlinedButton(onClick = { vm.refreshTerminalPersistence() }, enabled = ui.liveSession) {
                        Text("Refresh")
                    }
                }
            }

            HorizontalDivider()
            Text("About", style = MaterialTheme.typography.titleMedium)
            Text("MOTIONSALT Agent", style = MaterialTheme.typography.bodyLarge)
            Text(
                "Version ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE}, minSdk 26)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "Built for mobile workflows with wallentx/antigravity-cli-termux in Termux (127.0.0.1) and optional legacy Google Colab.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
fun ReturnToTerminalButton(onClick: () -> Unit) {
    Button(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Text("Return to terminal")
    }
}

@Composable
fun ReturnToChatButton(onClick: () -> Unit) = ReturnToTerminalButton(onClick)

@Composable
fun AccountRow(
    account: ColabAccount,
    live: Boolean,
    onOpenChats: () -> Unit,
    onOpenColab: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(Icons.Default.Person, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column(modifier = Modifier.weight(1f)) {
                    Text(account.nickname, style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (live) "Session running" else "Isolated WebView profile",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onOpenColab) {
                    Icon(Icons.Default.PlayArrow, contentDescription = "Open Colab")
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = "Delete account")
                }
            }
            OutlinedButton(onClick = onOpenChats, modifier = Modifier.fillMaxWidth()) {
                Text(if (live) "Return to terminal" else "Launch Colab")
            }
        }
    }
}

/** Works with no backend connection: reveal the Colab browser, or stop everything and release the runtime. */
@Composable
fun SessionControlsRow(onShowColab: () -> Unit, onDisconnect: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(onClick = onShowColab, modifier = Modifier.weight(1f)) { Text("Show Colab") }
        OutlinedButton(onClick = onDisconnect, modifier = Modifier.weight(1f)) { Text("Disconnect and stop runtime") }
    }
}
