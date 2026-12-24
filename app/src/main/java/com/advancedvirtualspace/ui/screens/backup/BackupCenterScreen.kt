package com.advancedvirtualspace.ui.screens.backup

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.advancedvirtualspace.core.backup.BackupPreview
import com.advancedvirtualspace.core.util.Formatters
import com.advancedvirtualspace.data.entity.BackupEntity
import com.advancedvirtualspace.data.entity.InstanceEntity
import com.advancedvirtualspace.ui.screens.common.ConfirmDialog
import com.advancedvirtualspace.ui.screens.common.OpResultDialog
import com.advancedvirtualspace.ui.screens.common.StateChip
import com.advancedvirtualspace.ui.viewmodel.BackupViewModel
import java.util.UUID

private val AUTO_BACKUP_INTERVALS = listOf(1, 6, 12, 24, 48, 72)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupCenterScreen(
    onNavigateBack: () -> Unit,
    viewModel: BackupViewModel = hiltViewModel()
) {
    val error by viewModel.error.collectAsStateWithLifecycle()
    val backups by viewModel.backups.collectAsStateWithLifecycle()
    val instances by viewModel.instances.collectAsStateWithLifecycle()
    val perInstanceCounts by viewModel.perInstanceCounts.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val isWorking by viewModel.isWorking.collectAsStateWithLifecycle()
    val opResult by viewModel.opResult.collectAsStateWithLifecycle()
    val preview by viewModel.preview.collectAsStateWithLifecycle()

    var showCreateDialog by remember { mutableStateOf(false) }
    var selectedBackup by remember { mutableStateOf<BackupEntity?>(null) }
    var pendingRestore by remember { mutableStateOf<BackupEntity?>(null) }
    var confirmRestoreOriginal by remember { mutableStateOf<BackupEntity?>(null) }
    var pendingDelete by remember { mutableStateOf<BackupEntity?>(null) }
    var pendingExport by remember { mutableStateOf<BackupEntity?>(null) }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val backup = pendingExport
        pendingExport = null
        if (uri != null && backup != null) {
            viewModel.exportBackup(backup.id, uri)
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { viewModel.importBackup(it) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Backup Center") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            if (!isWorking) {
                                importLauncher.launch(
                                    arrayOf("application/zip", "application/octet-stream")
                                )
                            }
                        },
                        enabled = !isWorking
                    ) {
                        Icon(Icons.Default.FileDownload, contentDescription = "Import backup archive")
                    }
                    IconButton(onClick = { viewModel.refresh() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                )
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    if (!isWorking) showCreateDialog = true
                },
                containerColor = MaterialTheme.colorScheme.primary
            ) {
                Icon(
                    imageVector = Icons.Default.Backup,
                    contentDescription = "Create backup"
                )
            }
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            if (isWorking) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            when {
                error != null -> BackupErrorScreen(
                    message = error ?: "Unknown error",
                    onRetry = { viewModel.refresh() },
                    onDismiss = { viewModel.clearError() }
                )
                else -> LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item {
                        AutoBackupSection(
                            enabled = settings.autoBackupEnabled,
                            intervalHours = settings.autoBackupIntervalHours,
                            retentionCount = settings.backupRetentionCount,
                            onToggle = { enabled ->
                                viewModel.setAutoBackup(enabled, settings.autoBackupIntervalHours)
                            },
                            onInterval = { hours ->
                                viewModel.setAutoBackup(settings.autoBackupEnabled, hours)
                            },
                            onApplyRetention = { viewModel.enforceRetention() }
                        )
                    }
                    if (backups.isEmpty()) {
                        item { EmptyState() }
                    } else {
                        items(backups) { backup ->
                            BackupCard(
                                backup = backup,
                                onClick = { selectedBackup = backup }
                            )
                        }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Dialogs
    // ------------------------------------------------------------------

    if (showCreateDialog) {
        CreateBackupDialog(
            instances = instances,
            perInstanceCounts = perInstanceCounts,
            isWorking = isWorking,
            onDismiss = { showCreateDialog = false },
            onCreate = { instance ->
                showCreateDialog = false
                viewModel.createBackup(instance.instanceId)
            }
        )
    }

    selectedBackup?.let { backup ->
        BackupDetailDialog(
            backup = backup,
            isWorking = isWorking,
            onDismiss = { selectedBackup = null },
            onVerify = { viewModel.verify(backup.id) },
            onPreview = { viewModel.preview(backup.id) },
            onRestore = { pendingRestore = backup },
            onExport = {
                pendingExport = backup
                exportLauncher.launch("${backup.backupName}.zip")
            },
            onDelete = { pendingDelete = backup }
        )
    }

    pendingRestore?.let { backup ->
        RestoreChoiceDialog(
            backup = backup,
            isWorking = isWorking,
            onDismiss = { pendingRestore = null },
            onRestoreToOriginal = {
                pendingRestore = null
                confirmRestoreOriginal = backup
            },
            onRestoreAsNew = {
                pendingRestore = null
                viewModel.restore(backup.id, UUID.randomUUID().toString())
            }
        )
    }

    confirmRestoreOriginal?.let { backup ->
        ConfirmDialog(
            title = "Restore over original",
            message = "Backup \"${backup.backupName}\" will be restored over the current data of " +
                "\"${backup.instanceDisplayName}\". The current data is preserved by moving it aside. Continue?",
            confirmLabel = "Restore",
            onConfirm = {
                confirmRestoreOriginal = null
                viewModel.restore(backup.id, null)
            },
            onDismiss = { confirmRestoreOriginal = null }
        )
    }

    pendingDelete?.let { backup ->
        ConfirmDialog(
            title = "Delete backup",
            message = "The archive \"${backup.backupName}\" and its record will be deleted. " +
                "This cannot be undone.",
            confirmLabel = "Delete",
            onConfirm = {
                pendingDelete = null
                viewModel.deleteBackup(backup.id)
            },
            onDismiss = { pendingDelete = null }
        )
    }

    preview?.let { value ->
        BackupPreviewDialog(preview = value, onDismiss = viewModel::clearPreview)
    }

    OpResultDialog(result = opResult, onDismiss = viewModel::clearOpResult)
}

@Composable
fun AutoBackupSection(
    enabled: Boolean,
    intervalHours: Int,
    retentionCount: Int,
    onToggle: (Boolean) -> Unit,
    onInterval: (Int) -> Unit,
    onApplyRetention: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Auto-Backup",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (enabled) {
                            "Every $intervalHours h • keep newest $retentionCount per instance"
                        } else {
                            "Off • keep newest $retentionCount per instance"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = enabled, onCheckedChange = onToggle)
            }

            if (enabled) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Interval",
                    style = MaterialTheme.typography.bodyMedium
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AUTO_BACKUP_INTERVALS.forEach { hours ->
                        val selected = intervalHours == hours
                        if (selected) {
                            Button(onClick = { onInterval(hours) }) { Text("${hours}h") }
                        } else {
                            OutlinedButton(onClick = { onInterval(hours) }) { Text("${hours}h") }
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onApplyRetention) {
                Text("Apply retention now")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupCard(
    backup: BackupEntity,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        onClick = onClick
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .background(
                        color = if (backup.verified) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.errorContainer
                        },
                        shape = RoundedCornerShape(12.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (backup.verified) Icons.Default.CheckCircle else Icons.Default.Error,
                    contentDescription = null,
                    tint = if (backup.verified) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onErrorContainer
                    }
                )
            }

            Spacer(modifier = Modifier.width(16.dp))

            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = backup.backupName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = backup.instanceDisplayName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "${Formatters.bytes(backup.size)} • ${backup.kind.lowercase().replace('_', ' ')}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Column(
                horizontalAlignment = Alignment.End
            ) {
                StateChip(
                    text = if (backup.verified) "verified" else "unverified",
                    color = if (backup.verified) {
                        androidx.compose.ui.graphics.Color(0xFF4CAF50)
                    } else {
                        androidx.compose.ui.graphics.Color(0xFFF44336)
                    }
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = Formatters.absoluteTime(backup.createdAt.time),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun EmptyState() {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.Default.Backup,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.outline,
            modifier = Modifier.size(64.dp)
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "No backups yet",
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Create one from an instance with the + button, or import an archive from the top bar",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
fun BackupErrorScreen(
    message: String,
    onRetry: () -> Unit,
    onDismiss: () -> Unit
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Error,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(64.dp)
            )
            Text(
                text = "Error",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                TextButton(onClick = onRetry) {
                    Text("Retry")
                }
                TextButton(onClick = onDismiss) {
                    Text("Dismiss")
                }
            }
        }
    }
}

@Composable
fun CreateBackupDialog(
    instances: List<InstanceEntity>,
    perInstanceCounts: Map<String, Int>,
    isWorking: Boolean,
    onDismiss: () -> Unit,
    onCreate: (InstanceEntity) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create backup") },
        text = {
            if (instances.isEmpty()) {
                Text(
                    text = "There are no instances to back up yet. Create an instance first.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Pick the instance to back up:",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    instances.forEach { instance ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = instance.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "${Formatters.bytes(instance.storageUsed)} • " +
                                        "${perInstanceCounts[instance.instanceId] ?: 0} backup(s)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(
                                onClick = { onCreate(instance) },
                                enabled = !isWorking
                            ) {
                                Text("Back up")
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, enabled = !isWorking) { Text("Close") }
        }
    )
}

@Composable
fun BackupDetailDialog(
    backup: BackupEntity,
    isWorking: Boolean,
    onDismiss: () -> Unit,
    onVerify: () -> Unit,
    onPreview: () -> Unit,
    onRestore: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(backup.backupName) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DetailRow("Instance", backup.instanceDisplayName)
                DetailRow("Package", backup.appId)
                DetailRow("Version", backup.appVersionName ?: backup.backupVersion)
                DetailRow("Size", Formatters.bytes(backup.size))
                DetailRow("Date", Formatters.absoluteTime(backup.createdAt.time))
                DetailRow("Kind", backup.kind.lowercase().replace('_', ' '))
                DetailRow(
                    "Status",
                    if (backup.verified) "Verified" else "Not verified"
                )
                DetailRow("Entries", backup.entryCount.toString())

                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    TextButton(
                        onClick = onVerify,
                        enabled = !isWorking,
                        modifier = Modifier.weight(1f)
                    ) { Text("Verify", maxLines = 1) }
                    TextButton(
                        onClick = onPreview,
                        enabled = !isWorking,
                        modifier = Modifier.weight(1f)
                    ) { Text("Preview", maxLines = 1) }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    TextButton(
                        onClick = onRestore,
                        enabled = !isWorking,
                        modifier = Modifier.weight(1f)
                    ) { Text("Restore", maxLines = 1) }
                    TextButton(
                        onClick = onExport,
                        enabled = !isWorking,
                        modifier = Modifier.weight(1f)
                    ) { Text("Export", maxLines = 1) }
                }
                TextButton(
                    onClick = onDelete,
                    enabled = !isWorking,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    )
                ) { Text("Delete backup") }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
fun RestoreChoiceDialog(
    backup: BackupEntity,
    isWorking: Boolean,
    onDismiss: () -> Unit,
    onRestoreToOriginal: () -> Unit,
    onRestoreAsNew: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Restore \"${backup.backupName}\"") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Restore into the original instance \"${backup.instanceDisplayName}\", " +
                        "or as a brand-new instance that never touches existing data.",
                    style = MaterialTheme.typography.bodyMedium
                )
                if (isWorking) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Restoring...", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onRestoreToOriginal,
                enabled = !isWorking
            ) {
                Text("Into original")
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onRestoreAsNew, enabled = !isWorking) {
                    Text("As new instance")
                }
                TextButton(onClick = onDismiss, enabled = !isWorking) {
                    Text("Cancel")
                }
            }
        }
    )
}

@Composable
fun BackupPreviewDialog(
    preview: BackupPreview,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Restore preview") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DetailRow("Instance", preview.displayName)
                DetailRow("Package", preview.packageName)
                DetailRow("App version", preview.appVersionName ?: "unknown")
                DetailRow("Backup created", Formatters.absoluteTime(preview.createdAtMs))
                DetailRow("Size", Formatters.bytes(preview.sizeBytes))
                DetailRow("Entries", preview.entryCount.toString())
                if (preview.topEntries.isNotEmpty()) {
                    Text(
                        text = "Top entries: ${preview.topEntries.joinToString(", ")}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (preview.warnings.isNotEmpty()) {
                    Text(
                        text = "Warnings: ${preview.warnings.joinToString("; ")}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("OK") }
        }
    )
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = "$label: ",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
