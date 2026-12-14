package com.motionsalt.agent.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.motionsalt.agent.data.TerminalFileItem
import com.motionsalt.agent.ui.theme.MsaMono

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalFilesSheet(
    ui: AgentUiState,
    onRefresh: () -> Unit,
    onNavigateDir: (String) -> Unit,
    onInsertPath: (String) -> Unit,
    onDownload: (String) -> Unit,
    onPickAttachments: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        TerminalFilesSheetBody(
            rootDir = ui.terminalFilesRoot,
            currentPath = ui.terminalFilesPath,
            items = ui.terminalFiles,
            loading = ui.loadingFiles,
            onRefresh = onRefresh,
            onNavigateDir = onNavigateDir,
            onInsertPath = onInsertPath,
            onDownload = onDownload,
            onPickAttachments = onPickAttachments,
        )
    }
}

@Composable
fun TerminalFilesSheetBody(
    rootDir: String,
    currentPath: String,
    items: List<TerminalFileItem>,
    loading: Boolean,
    onRefresh: () -> Unit,
    onNavigateDir: (String) -> Unit,
    onInsertPath: (String) -> Unit,
    onDownload: (String) -> Unit,
    onPickAttachments: (() -> Unit)? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (currentPath.isNotEmpty()) {
                    val parent = currentPath.substringBeforeLast('/', "")
                    IconButton(onClick = { onNavigateDir(parent) }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Parent folder")
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text("Working folder", style = MaterialTheme.typography.titleMedium)
                    val displayPath = if (currentPath.isEmpty()) rootDir.ifBlank { "." } else "$rootDir/$currentPath"
                    Text(
                        text = displayPath,
                        style = MsaMono,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (onPickAttachments != null) {
                IconButton(onClick = onPickAttachments) {
                    Icon(Icons.Default.AttachFile, contentDescription = "Upload file")
                }
            }
            IconButton(onClick = onRefresh) {
                Icon(Icons.Default.Refresh, contentDescription = "Refresh files")
            }
        }

        if (loading && items.isEmpty()) {
            Text(
                "Loading working folder...",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 24.dp),
            )
        } else if (items.isEmpty()) {
            Text(
                "This folder is empty. Attach a file to upload it into uploads/ and type its path.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 24.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(items, key = { it.path }) { item ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (item.isDir) onNavigateDir(item.path) else onInsertPath(item.path)
                            },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = if (item.isDir) Icons.Default.Folder else Icons.Default.InsertDriveFile,
                                contentDescription = null,
                                tint = if (item.isDir) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.name, style = MsaMono, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    if (item.isDir) "Folder (tap to open)" else "${formatBytes(item.sizeBytes)} · tap to type path",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (!item.isDir) {
                                OutlinedButton(onClick = { onInsertPath(item.path) }) {
                                    Text("Type")
                                }
                            }
                            IconButton(onClick = { onDownload(item.path) }) {
                                Icon(
                                    Icons.Default.Download,
                                    contentDescription = if (item.isDir) "Download folder zip" else "Download file",
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

internal fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}
