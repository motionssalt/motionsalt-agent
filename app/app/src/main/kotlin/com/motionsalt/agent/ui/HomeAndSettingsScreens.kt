package com.motionsalt.agent.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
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
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.motionsalt.agent.BuildConfig
import com.motionsalt.agent.data.AgentEngine
import com.motionsalt.agent.data.LocalCacheStore
import com.motionsalt.agent.data.ThemeChoice
import com.motionsalt.colabhost.ColabAccount
import com.motionsalt.core.ApiProviderSpec
import com.motionsalt.core.ApiProviders
import com.motionsalt.core.ConnectionPhase
import com.motionsalt.core.SessionNavigation

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    ui: AgentUiState,
    vm: AgentViewModel,
) {
    var showAddDialog by remember { mutableStateOf(false) }
    var newNick by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<ColabAccount?>(null) }
    var showCodeDialog by remember { mutableStateOf(false) }
    var manualCode by remember { mutableStateOf("") }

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
                            "This app runs the official Antigravity CLI inside your Google Colab session. Free Colab may reclaim inactive runtimes, and driving Antigravity from a third-party app may trigger Antigravity account limits or suspension. Do not rotate accounts to bypass limits.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(onClick = { vm.acceptTermsNotice() }) {
                            Text("Acknowledge")
                        }
                    }
                }
            }

            if (SessionNavigation.showSessionControls(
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

            if (!ui.hasPat) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("GitHub token required", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onErrorContainer)
                        Text(
                            "Add a fine-grained GitHub PAT in Settings scoped ONLY to ${ui.dataRepo} (Contents: Read and write) so logins, chats, and project files are saved privately.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Button(onClick = { vm.navigate(AppRoute.Settings) }) {
                            Text("Open Settings")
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

            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Terminal agent", style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AgentEngine.entries.forEach { engine ->
                            if (ui.selectedAgent == engine.id) {
                                Button(onClick = { vm.setSelectedAgent(engine.id) }) {
                                    Text(engine.label)
                                }
                            } else {
                                OutlinedButton(onClick = { vm.setSelectedAgent(engine.id) }) {
                                    Text(engine.label)
                                }
                            }
                        }
                    }
                    Text(
                        if (ui.selectedAgent == AgentEngine.OpenCode.id) {
                            "OpenCode runs in Colab via local FreeLLMAPI using your API keys in Settings."
                        } else {
                            "Antigravity CLI runs in Colab using your signed-in Google account."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Google Accounts", style = MaterialTheme.typography.titleMedium)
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
                        onOpenOfflineCache = { vm.openOfflineTerminalCache(account) },
                        onDelete = { deleteTarget = account },
                    )
                }
            }

            OutlinedButton(
                onClick = { showCodeDialog = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Default.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(" Connect with MSA1 code")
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
fun SettingsScreen(
    ui: AgentUiState,
    vm: AgentViewModel,
    onOpenUrl: (String) -> Unit = {},
) {
    SettingsScreenContent(
        ui = ui,
        onBack = { vm.goBackRoute() },
        onSavePatAndRepo = { pat, repo -> vm.savePatAndRepo(pat, repo) },
        onClearPat = { vm.clearPat() },
        onSetTheme = { vm.setTheme(it) },
        onSetRunWithoutAsking = { vm.setRunWithoutAsking(it) },
        onSaveTerminalStateNow = { vm.saveTerminalStateNow() },
        onRefreshTerminalPersistence = { vm.refreshTerminalPersistence() },
        onSaveProviderKey = { id, key -> vm.saveProviderKey(id, key) },
        onDeleteProviderKey = { id -> vm.deleteProviderKey(id) },
        onTestProviderKey = { id -> vm.testProviderKey(id) },
        onSyncProviderKeys = { vm.syncProviderKeys(silent = false) },
        onOpenUrl = onOpenUrl,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreenContent(
    ui: AgentUiState,
    onBack: () -> Unit,
    onSavePatAndRepo: (String, String) -> Unit,
    onClearPat: () -> Unit,
    onSetTheme: (ThemeChoice) -> Unit,
    onSetRunWithoutAsking: (Boolean) -> Unit,
    onSaveTerminalStateNow: () -> Unit,
    onRefreshTerminalPersistence: () -> Unit,
    onSaveProviderKey: (String, String) -> Unit = { _, _ -> },
    onDeleteProviderKey: (String) -> Unit = {},
    onTestProviderKey: (String) -> Unit = {},
    onSyncProviderKeys: () -> Unit = {},
    onOpenUrl: (String) -> Unit = {},
) {
    val ctx = LocalContext.current
    var patInput by remember { mutableStateOf("") }
    var repoInput by remember(ui.dataRepo) { mutableStateOf(ui.dataRepo) }
    var editingProvider by remember { mutableStateOf<ApiProviderSpec?>(null) }
    val bgPerms = rememberBackgroundPermissionControls()
    BackHandler(enabled = editingProvider != null) {
        editingProvider = null
    }
    var keyDraft by remember { mutableStateOf("") }

    Box(modifier = Modifier.fillMaxSize()) {
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                title = { Text("Settings & About") },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp)
                .testTag("settings_list"),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item { Spacer(Modifier.height(4.dp)) }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Private Data Repository & GitHub PAT", style = MaterialTheme.typography.titleMedium)
            Text(
                "Create a fine-grained GitHub Personal Access Token restricted ONLY to your private data repository (${ui.dataRepo}) with Contents: Read and write. It is encrypted with Android Keystore on this device and sent only to your active Colab session over the encrypted tunnel.",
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
                        onSavePatAndRepo(patInput, repoInput)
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
                    OutlinedButton(onClick = onClearPat) {
                        Text("Clear PAT")
                    }
                }
            }
            if (ui.repoTestStatus != null) {
                Text(ui.repoTestStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }

            HorizontalDivider()

            Text("Agent Auto-Run", style = MaterialTheme.typography.titleMedium)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Run commands without asking", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Auto-approve commands and file edits in Antigravity and OpenCode. Restored settings keep this setting.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = ui.runWithoutAsking,
                    onCheckedChange = onSetRunWithoutAsking,
                )
            }

            HorizontalDivider()

            Text("API Keys (FreeLLMAPI & OpenCode)", style = MaterialTheme.typography.titleMedium)
            Text(
                "Add one free-tier API key per provider. Keys are encrypted on your phone with Android Keystore and synced to ${ui.dataRepo}.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    "Team sharing notice: Everyone with access to ${ui.dataRepo} can use these keys.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(10.dp),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onSyncProviderKeys,
                    enabled = !ui.apiKeysSyncing,
                ) {
                    if (ui.apiKeysSyncing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text("Sync keys")
                    }
                }
                if (!ui.apiKeysSyncStatus.isNullOrBlank()) {
                    Text(
                        ui.apiKeysSyncStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

                }
            }

            items(ApiProviders.ALL, key = { it.id }) { spec ->
                val masked = ui.apiKeyMasks[spec.id]
                val isSaved = !masked.isNullOrBlank()
                val testRes = ui.apiKeyTestMessages[spec.id]
                val isTesting = ui.apiKeyTestingId == spec.id
                Surface(
                    tonalElevation = 1.dp,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(spec.name, style = MaterialTheme.typography.titleSmall)
                                if (spec.note.isNotBlank()) {
                                    Text(
                                        spec.note,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            TextButton(onClick = { onOpenUrl(spec.keyUrl) }) {
                                Text("Get key")
                            }
                        }
                        Text(
                            text = if (isSaved) "Saved: $masked" else "Not configured",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (isSaved) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (testRes != null) {
                            Text(
                                text = testRes.second,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (testRes.first) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    keyDraft = ""
                                    editingProvider = spec
                                },
                                modifier = Modifier.testTag("provider_btn_${spec.id}"),
                            ) {
                                Text(if (isSaved) "Edit" else "Add key")
                            }
                            if (isSaved) {
                                OutlinedButton(
                                    onClick = { onTestProviderKey(spec.id) },
                                    enabled = !isTesting,
                                    modifier = Modifier.testTag("provider_test_${spec.id}"),
                                ) {
                                    if (isTesting) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                    } else {
                                        Text("Test")
                                    }
                                }
                                TextButton(onClick = { onDeleteProviderKey(spec.id) }) {
                                    Text("Delete")
                                }
                            }
                        }
                    }
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    HorizontalDivider()

            Text("Appearance", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ThemeChoice.entries.forEach { choice ->
                    if (choice == ui.themeChoice) {
                        Button(onClick = { onSetTheme(choice) }) { Text(choice.label) }
                    } else {
                        OutlinedButton(onClick = { onSetTheme(choice) }) { Text(choice.label) }
                    }
                }
            }

            HorizontalDivider()

            Text("Permissions & Keep-Alive", style = MaterialTheme.typography.titleMedium)
            Text(
                "Allow notifications and unrestricted battery usage using Android's system pop-ups so sessions stay alive in the background.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Notifications", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        if (bgPerms.notifications) "Allowed" else "Needed for session & agent alerts",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (bgPerms.notifications) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!bgPerms.notifications) {
                    Button(onClick = bgPerms.askNotifications) { Text("Allow") }
                } else {
                    Text("On", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Battery optimization", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        if (bgPerms.battery) "Unrestricted" else "Restricted — may pause background sessions",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (bgPerms.battery) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!bgPerms.battery) {
                    Button(onClick = bgPerms.askBattery) { Text("Allow") }
                } else {
                    Text("Unrestricted", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }

            if (ui.termSessionStatus != null || ui.liveSession) {
                HorizontalDivider()
                Text("Terminal Persistence", style = MaterialTheme.typography.titleMedium)
                val ts = ui.termSessionStatus
                if (ui.termSettingsUpdatedAtMs > 0L) {
                    Text(
                        text = "Last updated: ${LocalCacheStore.formatUpdatedAgo(ui.termSettingsUpdatedAtMs)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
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
                            if (ts.syncRev > 0) {
                                append("Team sync revision: r${ts.syncRev}\n")
                            }
                            if (ts.peers.isNotEmpty()) {
                                append("Active teammates: ${ts.peers.joinToString(", ") { it.who }}\n")
                            }
                            if (ts.conflicts.isNotEmpty()) {
                                append("Conflict copies kept: ${ts.conflicts.joinToString(", ")}\n")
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
                    OutlinedButton(onClick = onSaveTerminalStateNow, enabled = ui.liveSession) {
                        Text("Save state now")
                    }
                    OutlinedButton(onClick = onRefreshTerminalPersistence, enabled = ui.liveSession) {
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
                "Built for mobile workflows with Google Antigravity CLI over Google Colab.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }

    editingProvider?.let { spec ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.55f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { editingProvider = null },
                )
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                tonalElevation = 6.dp,
                shadowElevation = 12.dp,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 420.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("${spec.name} API key", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "One key per provider. Stored encrypted on this device and synced with ${ui.dataRepo}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = keyDraft,
                        onValueChange = { keyDraft = it },
                        label = { Text(spec.formatHint) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(onClick = { onOpenUrl(spec.keyUrl) }) {
                            Text("Get key")
                        }
                        TextButton(onClick = { editingProvider = null }) {
                            Text("Cancel")
                        }
                        Button(
                            onClick = {
                                val value = keyDraft.trim()
                                editingProvider = null
                                keyDraft = ""
                                if (value.isNotEmpty()) {
                                    onSaveProviderKey(spec.id, value)
                                }
                            },
                            enabled = keyDraft.trim().isNotEmpty(),
                        ) {
                            Text("Save")
                        }
                    }
                }
            }
        }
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
    onOpenOfflineCache: (() -> Unit)? = null,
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
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onOpenChats, modifier = Modifier.weight(1f)) {
                    Text(if (live) "Return to terminal" else "Launch Colab")
                }
                if (!live && onOpenOfflineCache != null) {
                    TextButton(onClick = onOpenOfflineCache) {
                        Text("Offline cache")
                    }
                }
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
