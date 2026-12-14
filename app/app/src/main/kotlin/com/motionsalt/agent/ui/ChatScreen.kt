package com.motionsalt.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Web
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.motionsalt.agent.ui.theme.MsaMono
import com.motionsalt.core.ChatSummary
import com.motionsalt.core.ConnectionPhase
import com.motionsalt.core.DiffFile
import com.motionsalt.core.TimelineItem
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    ui: AgentUiState,
    vm: AgentViewModel,
    onPickAttachments: () -> Unit,
    onOpenLoginUrl: (String) -> Unit,
    onExportFile: (String) -> Unit,
) {
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val appContext = androidx.compose.ui.platform.LocalContext.current
    var inputText by remember { mutableStateOf("") }
    var showModelMenu by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<ChatSummary?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<ChatSummary?>(null) }

    val listState = rememberLazyListState()
    BackHandler(enabled = drawerState.isOpen || showModelMenu || renameTarget != null || deleteTarget != null) {
        when {
            renameTarget != null -> renameTarget = null
            deleteTarget != null -> deleteTarget = null
            showModelMenu -> showModelMenu = false
            drawerState.isOpen -> scope.launch { drawerState.close() }
        }
    }
    LaunchedEffect(ui.timeline.size) {
        if (ui.timeline.isNotEmpty()) {
            listState.animateScrollToItem(ui.timeline.lastIndex)
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(modifier = Modifier.width(300.dp)) {
                Column(modifier = Modifier.fillMaxHeight().padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Chats", style = MaterialTheme.typography.titleLarge)
                        Button(
                            onClick = {
                                vm.createNewChat()
                                scope.launch { drawerState.close() }
                            },
                            enabled = ui.phase == ConnectionPhase.Ready,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("New")
                        }
                    }
                    HorizontalDivider()
                    Spacer(Modifier.height(8.dp))

                    LazyColumn(modifier = Modifier.weight(1f)) {
                        items(ui.chats, key = { it.id }) { chat ->
                            val selected = chat.id == ui.currentChatId
                            NavigationDrawerItem(
                                label = {
                                    Text(
                                        chat.title,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                selected = selected,
                                onClick = {
                                    vm.openChat(chat.id)
                                    scope.launch { drawerState.close() }
                                },
                                badge = {
                                    Row {
                                        IconButton(
                                            onClick = {
                                                renameTarget = chat
                                                renameText = chat.title
                                            },
                                            modifier = Modifier.size(32.dp),
                                        ) {
                                            Icon(Icons.Default.Edit, contentDescription = "Rename", modifier = Modifier.size(16.dp))
                                        }
                                        IconButton(
                                            onClick = { deleteTarget = chat },
                                            modifier = Modifier.size(32.dp),
                                        ) {
                                            Icon(Icons.Default.Delete, contentDescription = "Delete", modifier = Modifier.size(16.dp))
                                        }
                                    }
                                },
                            )
                        }
                    }

                    HorizontalDivider()
                    Spacer(Modifier.height(8.dp))
                    TextButton(
                        onClick = {
                            scope.launch { drawerState.close() }
                            vm.navigate(AppRoute.Home)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Accounts & Colab")
                    }
                    TextButton(
                        onClick = {
                            scope.launch { drawerState.close() }
                            vm.navigate(AppRoute.Settings)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Settings & About")
                    }
                }
            }
        },
    ) {
        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                Column {
                    TopAppBar(
                        navigationIcon = {
                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                Icon(Icons.Default.Menu, contentDescription = "Open chats")
                            }
                        },
                        title = {
                            Column {
                                Text(
                                    text = ui.currentChatTitle,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Box {
                                    val modelLabel = ui.models.firstOrNull { it.id == ui.selectedModelId }?.name
                                        ?: ui.selectedModelId.ifBlank { "Default model" }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.clickable(enabled = ui.models.isNotEmpty()) {
                                            showModelMenu = true
                                        },
                                    ) {
                                        Text(
                                            text = modelLabel,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.primary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (ui.models.isNotEmpty()) {
                                            Icon(
                                                Icons.Default.KeyboardArrowDown,
                                                contentDescription = "Select model",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    }
                                    DropdownMenu(
                                        expanded = showModelMenu,
                                        onDismissRequest = { showModelMenu = false },
                                    ) {
                                        ui.models.forEach { m ->
                                            DropdownMenuItem(
                                                text = {
                                                    Column {
                                                        Text(m.name, fontWeight = if (m.id == ui.selectedModelId) FontWeight.Bold else FontWeight.Normal)
                                                        if (m.description.isNotBlank()) {
                                                            Text(m.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                        }
                                                    }
                                                },
                                                onClick = {
                                                    showModelMenu = false
                                                    vm.selectModel(m.id)
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        },
                        actions = {
                            IconButton(onClick = { vm.openWorkspaceFilesSheet() }) {
                                Icon(Icons.Default.Folder, contentDescription = "Workspace files")
                            }
                            IconButton(onClick = { vm.colabHost.showBrowser() }) {
                                Icon(Icons.Default.Web, contentDescription = "Open Colab")
                            }
                            IconButton(onClick = { vm.navigate(AppRoute.Settings) }) {
                                Icon(Icons.Default.Settings, contentDescription = "Settings")
                            }
                        },
                    )

                    ConnectionStatusStrip(
                        ui = ui,
                        onReconnect = { vm.reconnectLastOrColab() },
                        onDismissError = { vm.dismissError() },
                        onCopyLog = { vm.collectDiagnostics { text -> copyToClipboard(appContext, "MOTIONSALT Agent log", text) } },
                    )
                    if (ui.phase == ConnectionPhase.Error || ui.phase == ConnectionPhase.Disconnected || ui.errorText != null) {
                        SessionControlsRow(
                            onShowColab = { vm.showColab() },
                            onDisconnect = { vm.disconnectAndStopRuntime() },
                        )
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
                if (ui.connectOffer) {
                    ConnectOfferDialog(
                        hasDraft = ui.pendingDraft.isNotBlank(),
                        onConnect = { vm.confirmConnectOffer() },
                        onDismiss = { vm.dismissConnectOffer() },
                    )
                }
                if (ui.phase == ConnectionPhase.NeedsAntigravitySignIn) {
                    AntigravitySignInCard(
                        loginUrl = ui.loginUrl,
                        submitting = ui.loginSubmitting,
                        error = ui.loginError,
                        onOpenUrl = onOpenLoginUrl,
                        onRefreshUrl = { vm.refreshLoginUrl() },
                        onSubmitCode = { vm.submitAntigravityCode(it) },
                    )
                }

                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (ui.timeline.isEmpty() && ui.phase == ConnectionPhase.Ready) {
                        item {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("Ready", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "Send a prompt or attach files below. Commands, output, and code changes appear as cards here.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    items(ui.timeline, key = { it.key }) { item ->
                        TimelineItemView(
                            item = item,
                            onPermissionChoice = { reqId, optId, optName ->
                                vm.answerPermission(reqId, optId, optName)
                            },
                            onSignInAgain = { vm.signInAgain() },
                        )
                    }
                }

                if (ui.saveStatusText.isNotBlank()) {
                    Text(
                        text = ui.saveStatusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                    )
                }

                if (ui.pendingAttachments.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ui.pendingAttachments.forEach { att ->
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = MaterialTheme.shapes.small,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                ) {
                                    Text(att.name, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                                    IconButton(onClick = { vm.removeAttachment(att.uri) }, modifier = Modifier.size(24.dp)) {
                                        Icon(Icons.Default.Close, contentDescription = "Remove", modifier = Modifier.size(14.dp))
                                    }
                                }
                            }
                        }
                    }
                }

                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 2.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        IconButton(
                            onClick = onPickAttachments,
                            enabled = ui.phase == ConnectionPhase.Ready && !ui.isStreaming,
                        ) {
                            Icon(Icons.Default.AttachFile, contentDescription = "Attach files")
                        }
                        OutlinedTextField(
                            value = inputText,
                            onValueChange = { inputText = it },
                            placeholder = { Text("Message Antigravity...") },
                            maxLines = 5,
                            enabled = ui.phase == ConnectionPhase.Ready || ui.phase == ConnectionPhase.Disconnected || ui.phase == ConnectionPhase.Error,
                            modifier = Modifier.weight(1f),
                        )
                        if (ui.isStreaming) {
                            IconButton(
                                onClick = { vm.stopStreaming() },
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.errorContainer),
                            ) {
                                Icon(
                                    Icons.Default.Stop,
                                    contentDescription = "Stop",
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            }
                        } else {
                            IconButton(
                                onClick = {
                                    val msg = inputText
                                    inputText = ""
                                    vm.sendMessage(msg)
                                },
                                enabled = (ui.phase == ConnectionPhase.Ready || ui.phase == ConnectionPhase.Disconnected || ui.phase == ConnectionPhase.Error) && (inputText.isNotBlank() || ui.pendingAttachments.isNotEmpty()),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.Send,
                                    contentDescription = "Send",
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (ui.showFilesSheet) {
        ModalBottomSheet(onDismissRequest = { vm.closeWorkspaceFilesSheet() }) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Workspace files", style = MaterialTheme.typography.titleMedium)
                    IconButton(onClick = { vm.refreshWorkspaceFiles() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh files")
                    }
                }
                if (ui.workspaceFiles.isEmpty()) {
                    Text(
                        "No project files in this workspace yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 24.dp),
                    )
                } else {
                    ui.workspaceFiles.forEach { f ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(f.path, style = MsaMono, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${f.sizeBytes} bytes", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                IconButton(onClick = { onExportFile(f.path) }) {
                                    Icon(Icons.Default.Download, contentDescription = "Save to phone")
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename chat") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(onClick = {
                    vm.renameChat(target.id, renameText)
                    renameTarget = null
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Cancel") }
            },
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete chat?") },
            text = { Text("Delete \"${target.title}\" and its saved workspace archive from your private data repository?") },
            confirmButton = {
                Button(onClick = {
                    vm.deleteChat(target.id)
                    deleteTarget = null
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun ConnectionStatusStrip(
    ui: AgentUiState,
    onReconnect: () -> Unit,
    onDismissError: () -> Unit,
    onCopyLog: () -> Unit = {},
) {
    val busy = ui.phase in listOf(
        ConnectionPhase.OpeningColab,
        ConnectionPhase.ConnectingBackend,
        ConnectionPhase.RestoringAuth,
    ) || ui.loadingChats
    if (busy) {
        Column(modifier = Modifier.fillMaxWidth()) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            if (ui.statusText.isNotBlank()) {
                Text(
                    text = ui.statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                )
            }
        }
    }
    if (ui.errorText != null) {
        Surface(
            color = MaterialTheme.colorScheme.errorContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                Text(
                    text = ui.errorText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onCopyLog) { Text("Copy log") }
                TextButton(onClick = onReconnect) { Text("Reconnect") }
                IconButton(onClick = onDismissError, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Dismiss", modifier = Modifier.size(16.dp))
                }
            }
        }
    } else if (ui.phase == ConnectionPhase.Disconnected || ui.phase == ConnectionPhase.Error) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(if (ui.offline) "Saved chats (offline)" else "Disconnected", style = MaterialTheme.typography.bodySmall)
                Button(onClick = onReconnect, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                    Text("Reconnect")
                }
            }
        }
    }
}

@Composable
private fun AntigravitySignInCard(
    loginUrl: String?,
    submitting: Boolean,
    error: String?,
    onOpenUrl: (String) -> Unit,
    onRefreshUrl: () -> Unit,
    onSubmitCode: (String) -> Unit,
) {
    var code by remember { mutableStateOf("") }
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(14.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Sign in to Antigravity", style = MaterialTheme.typography.titleMedium)
            Text(
                "Sign in once with Google. Your session credentials are saved privately in your data repo and restored automatically on future sessions.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (loginUrl != null) {
                Button(onClick = { onOpenUrl(loginUrl) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Open Google sign-in")
                }
            } else {
                OutlinedButton(onClick = onRefreshUrl, modifier = Modifier.fillMaxWidth()) {
                    Text("Get sign-in link")
                }
            }
            OutlinedTextField(
                value = code,
                onValueChange = { code = it },
                label = { Text("Authorization code or callback URL") },
                singleLine = true,
                enabled = !submitting,
                modifier = Modifier.fillMaxWidth(),
            )
            if (error != null) {
                Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Button(
                onClick = { onSubmitCode(code) },
                enabled = !submitting && code.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (submitting) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text("Complete sign-in")
            }
        }
    }
}

@Composable
fun TimelineItemView(
    item: TimelineItem,
    onPermissionChoice: (reqId: String, optionId: String?, optionName: String) -> Unit,
    onSignInAgain: (() -> Unit)? = null,
) {
    when (item) {
        is TimelineItem.UserBubble -> {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(0.86f),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = item.text,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        if (item.attachments.isNotEmpty()) {
                            Text(
                                text = "Attached: ${item.attachments.joinToString(", ")}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                            )
                        }
                    }
                }
            }
        }

        is TimelineItem.AssistantBubble -> {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.medium,
                tonalElevation = 1.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column {
                    Text(
                        text = item.text,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(14.dp),
                    )
                    if (onSignInAgain != null && com.motionsalt.core.LicenseError.matches(item.text)) {
                        Text(
                            "Antigravity does not accept the saved sign-in. Signing in again usually fixes it.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 14.dp),
                        )
                        TextButton(onClick = onSignInAgain, modifier = Modifier.padding(horizontal = 6.dp)) { Text("Sign in again") }
                    }
                }
            }
        }

        is TimelineItem.ThoughtBlock -> {
            var expanded by remember { mutableStateOf(false) }
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Reasoning", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Icon(
                            if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    if (expanded) {
                        Spacer(Modifier.height(6.dp))
                        Text(item.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        is TimelineItem.PlanCard -> {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Plan", style = MaterialTheme.typography.labelLarge)
                    item.entries.forEach { e ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val icon = when (e.status.lowercase()) {
                                "completed", "done" -> Icons.Default.CheckCircle
                                "in_progress", "running" -> Icons.Default.PlayCircle
                                else -> Icons.Default.RadioButtonUnchecked
                            }
                            Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                            Text(e.content, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }

        is TimelineItem.ToolCard -> ToolCardView(item)

        is TimelineItem.PermissionCard -> {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Permission needed", style = MaterialTheme.typography.labelLarge)
                    Text(item.title, style = MaterialTheme.typography.bodyMedium)
                    if (item.resolvedOptionName != null) {
                        Text(
                            "Selected: ${item.resolvedOptionName}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            item.options.forEach { opt ->
                                Button(
                                    onClick = { onPermissionChoice(item.id, opt.id, opt.name) },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text(opt.name)
                                }
                            }
                            OutlinedButton(
                                onClick = { onPermissionChoice(item.id, null, "Denied") },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text("Deny")
                            }
                        }
                    }
                }
            }
        }

        is TimelineItem.ErrorBanner -> {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(modifier = Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                    Text(item.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
        }
    }
}

@Composable
private fun ToolCardView(card: TimelineItem.ToolCard) {
    var expanded by remember { mutableStateOf(card.kind == "edit" || card.files.isNotEmpty()) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (card.kind == "execute") Icons.Default.Terminal else Icons.Default.Code,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = card.command ?: card.title,
                        style = if (card.command != null) MsaMono else MaterialTheme.typography.labelLarge,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val meta = buildList {
                        add(card.status)
                        card.exitCode?.let { add("exit $it") }
                        card.cwd?.let { add(it) }
                    }.joinToString(" | ")
                    Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null)
            }

            if (expanded) {
                val inputText = card.input
                if (!inputText.isNullOrBlank()) {
                    Text(inputText, style = MsaMono, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val outputText = card.output
                if (!outputText.isNullOrBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.background,
                        shape = MaterialTheme.shapes.extraSmall,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = outputText,
                            style = MsaMono,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                }
                card.files.forEach { f -> DiffCardView(f) }
            }
        }
    }
}

@Composable
private fun DiffCardView(file: DiffFile) {
    Surface(
        color = MaterialTheme.colorScheme.background,
        shape = MaterialTheme.shapes.extraSmall,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(file.path, style = MsaMono, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text("+${file.added} -${file.removed}", style = MsaMono, color = MaterialTheme.colorScheme.primary)
            }
            if (file.diff.isNotBlank()) {
                Column(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    file.diff.lines().take(120).forEach { line ->
                        val color = when {
                            line.startsWith("+") && !line.startsWith("+++") -> Color(0xFF7FD6A2)
                            line.startsWith("-") && !line.startsWith("---") -> Color(0xFFFF8A8A)
                            line.startsWith("@@") -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Text(line, style = MsaMono, color = color)
                    }
                }
            }
        }
    }
}


@Composable
fun ConnectOfferDialog(hasDraft: Boolean, onConnect: () -> Unit, onDismiss: () -> Unit) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Connect to send?") },
        text = {
            Text(
                if (hasDraft) "Sending needs a running Colab session. Connect now and your message will be sent as soon as it is ready."
                else "This needs a running Colab session. Connect now?",
            )
        },
        confirmButton = { Button(onClick = onConnect) { Text("Connect") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Not now") } },
    )
}
