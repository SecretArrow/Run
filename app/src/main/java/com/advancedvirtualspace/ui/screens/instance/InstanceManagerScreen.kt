package com.advancedvirtualspace.ui.screens.instance

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.advancedvirtualspace.core.instance.HealthInspection
import com.advancedvirtualspace.core.instance.TrashedInstance
import com.advancedvirtualspace.core.util.Formatters
import com.advancedvirtualspace.data.entity.DiagnosticEntity
import com.advancedvirtualspace.data.entity.InstanceEntity
import com.advancedvirtualspace.ui.screens.common.ConfirmDialog
import com.advancedvirtualspace.ui.screens.common.OpResultDialog
import com.advancedvirtualspace.ui.screens.common.StorageInspectionDialog
import com.advancedvirtualspace.ui.screens.common.StateChip
import com.advancedvirtualspace.ui.screens.common.healthStateColor
import com.advancedvirtualspace.ui.screens.common.instanceStateColor
import com.advancedvirtualspace.ui.screens.library.CreateInstanceDialog
import com.advancedvirtualspace.ui.viewmodel.InstanceManagerViewModel
import com.advancedvirtualspace.virtualization.model.CompatLevel
import com.advancedvirtualspace.virtualization.model.CompatReport

private const val APK_MIME = "application/vnd.android.package-archive"

/** Destructive operations that need explicit confirmation first. */
private sealed interface PendingConfirm {
    data class ForceStop(val instance: InstanceEntity) : PendingConfirm
    data class Delete(val instance: InstanceEntity) : PendingConfirm
    data class Purge(val uuid: String, val displayName: String) : PendingConfirm
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InstanceManagerScreen(
    appId: String,
    onNavigateBack: () -> Unit,
    viewModel: InstanceManagerViewModel = hiltViewModel()
) {
    val error by viewModel.error.collectAsStateWithLifecycle()
    val instances by viewModel.instances.collectAsStateWithLifecycle()
    val app by viewModel.app.collectAsStateWithLifecycle()
    val capabilities by viewModel.capabilities.collectAsStateWithLifecycle()
    val isWorking by viewModel.isWorking.collectAsStateWithLifecycle()
    val opResult by viewModel.opResult.collectAsStateWithLifecycle()
    val trashed by viewModel.trashed.collectAsStateWithLifecycle()
    val storageInspection by viewModel.storageInspection.collectAsStateWithLifecycle()
    val healthInspection by viewModel.healthInspection.collectAsStateWithLifecycle()
    val compatReport by viewModel.compatReport.collectAsStateWithLifecycle()
    val diagnostics by viewModel.diagnostics.collectAsStateWithLifecycle()

    LaunchedEffect(appId) { viewModel.setAppId(appId) }

    var selectedUuid by remember { mutableStateOf<String?>(null) }
    var pendingConfirm by remember { mutableStateOf<PendingConfirm?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<InstanceEntity?>(null) }
    var duplicateTarget by remember { mutableStateOf<InstanceEntity?>(null) }
    var upgradeTarget by remember { mutableStateOf<InstanceEntity?>(null) }
    var showTrash by remember { mutableStateOf(false) }
    var showDiagnostics by remember { mutableStateOf(false) }

    val upgradePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        val target = upgradeTarget
        upgradeTarget = null
        if (uris.isNotEmpty() && target != null) {
            viewModel.upgrade(target.instanceId, uris)
        }
    }

    // Always display the freshest entity for the open detail dialog.
    val selectedInstance = selectedUuid?.let { uuid ->
        instances.firstOrNull { it.instanceId == uuid }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(app?.appName ?: "Instance Manager") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            viewModel.listTrash()
                            showTrash = true
                        }
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = "Trash")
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
            ExtendedFloatingActionButton(
                onClick = { showCreateDialog = true },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ) {
                Icon(Icons.Default.Add, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text("New Instance")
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
                error != null -> ScreenError(
                    message = error ?: "Unknown error",
                    onRetry = { viewModel.refresh() },
                    onDismiss = { viewModel.clearError() }
                )
                instances.isEmpty() -> EmptyState()
                else -> InstanceList(
                    instances = instances,
                    onInstanceClick = { selectedUuid = it.instanceId }
                )
            }
        }
    }

    // ------------------------------------------------------------------
    // Dialogs
    // ------------------------------------------------------------------

    selectedInstance?.let { instance ->
        InstanceDetailDialog(
            instance = instance,
            isWorking = isWorking,
            onDismiss = { selectedUuid = null },
            onLaunch = { viewModel.launch(instance.instanceId) },
            onStop = { viewModel.stop(instance.instanceId) },
            onForceStop = { pendingConfirm = PendingConfirm.ForceStop(instance) },
            onRename = { renameTarget = instance },
            onDuplicate = { duplicateTarget = instance },
            onBackup = { viewModel.backup(instance.instanceId) },
            onDelete = { pendingConfirm = PendingConfirm.Delete(instance) },
            onUpgrade = {
                upgradeTarget = instance
                upgradePickerLauncher.launch(arrayOf(APK_MIME))
            },
            onInspectStorage = { viewModel.inspectStorage(instance.instanceId) },
            onHealthCheck = { viewModel.inspectHealth(instance.instanceId) },
            onDiagnostics = {
                viewModel.loadDiagnostics(instance.instanceId)
                showDiagnostics = true
            },
            onCompatReport = { viewModel.loadCompatReport() }
        )
    }

    if (showCreateDialog) {
        val appEntity = app
        if (appEntity == null) {
            AlertDialog(
                onDismissRequest = { showCreateDialog = false },
                title = { Text("Instance Manager") },
                text = {
                    Text(
                        "The library entry for $appId is missing. Re-import the APK in the Library first."
                    )
                },
                confirmButton = {
                    TextButton(onClick = { showCreateDialog = false }) { Text("OK") }
                }
            )
        } else {
            CreateInstanceDialog(
                app = appEntity,
                capabilities = capabilities,
                isWorking = isWorking,
                onDismiss = { showCreateDialog = false },
                onCreate = { name, backendId ->
                    showCreateDialog = false
                    viewModel.createInstance(name, backendId)
                }
            )
        }
    }

    renameTarget?.let { instance ->
        RenameDialog(
            initialName = instance.displayName,
            isWorking = isWorking,
            onDismiss = { renameTarget = null },
            onConfirm = { newName ->
                renameTarget = null
                viewModel.rename(instance.instanceId, newName)
            }
        )
    }

    duplicateTarget?.let { instance ->
        DuplicateDialog(
            isWorking = isWorking,
            onDismiss = { duplicateTarget = null },
            onConfirm = { newName ->
                duplicateTarget = null
                viewModel.duplicate(instance.instanceId, newName)
            }
        )
    }

    if (showTrash) {
        TrashDialog(
            trashed = trashed,
            onDismiss = { showTrash = false },
            onRestore = { viewModel.restoreFromTrash(it.uuid) },
            onPurge = { pendingConfirm = PendingConfirm.Purge(it.uuid, it.displayName) }
        )
    }

    if (showDiagnostics) {
        DiagnosticsDialog(
            entries = diagnostics,
            onDismiss = {
                showDiagnostics = false
                viewModel.clearDiagnostics()
            }
        )
    }

    pendingConfirm?.let { pending ->
        when (pending) {
            is PendingConfirm.ForceStop -> ConfirmDialog(
                title = "Force stop instance",
                message = "Force stopping \"${pending.instance.displayName}\" may lose unsaved data. Continue?",
                confirmLabel = "Force stop",
                onConfirm = {
                    pendingConfirm = null
                    viewModel.forceStop(pending.instance.instanceId)
                },
                onDismiss = { pendingConfirm = null }
            )
            is PendingConfirm.Delete -> ConfirmDialog(
                title = "Delete instance",
                message = "\"${pending.instance.displayName}\" will be moved to the trash. " +
                    "It stays recoverable until you purge it.",
                confirmLabel = "Delete",
                onConfirm = {
                    pendingConfirm = null
                    viewModel.delete(pending.instance.instanceId)
                },
                onDismiss = { pendingConfirm = null }
            )
            is PendingConfirm.Purge -> ConfirmDialog(
                title = "Purge permanently",
                message = "\"${pending.displayName}\" and all of its data will be deleted " +
                    "permanently. This cannot be undone.",
                confirmLabel = "Purge",
                onConfirm = {
                    pendingConfirm = null
                    viewModel.purge(pending.uuid)
                },
                onDismiss = { pendingConfirm = null }
            )
        }
    }

    StorageInspectionDialog(
        inspection = storageInspection,
        onDismiss = viewModel::clearStorageInspection
    )

    healthInspection?.let { inspection ->
        HealthInspectionDialog(
            inspection = inspection,
            onDismiss = viewModel::clearHealthInspection
        )
    }

    compatReport?.let { report ->
        CompatReportDialog(
            report = report,
            onDismiss = viewModel::clearCompatReport
        )
    }

    OpResultDialog(result = opResult, onDismiss = viewModel::clearOpResult)
}

@Composable
fun InstanceList(
    instances: List<InstanceEntity>,
    onInstanceClick: (InstanceEntity) -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(instances) { instance ->
            InstanceCard(
                instance = instance,
                onClick = { onInstanceClick(instance) }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InstanceCard(
    instance: InstanceEntity,
    onClick: () -> Unit
) {
    val stateColor = instanceStateColor(instance.state)
    val healthColor = healthStateColor(instance.healthState)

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
                    .size(56.dp)
                    .background(
                        color = stateColor.copy(alpha = 0.2f),
                        shape = RoundedCornerShape(12.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Android,
                    contentDescription = null,
                    tint = stateColor,
                    modifier = Modifier.size(32.dp)
                )
            }

            Spacer(modifier = Modifier.width(16.dp))

            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = instance.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = instance.appId,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StateChip(text = instance.state.name.lowercase(), color = stateColor)
                    StateChip(text = instance.healthState, color = healthColor)
                }
            }

            Column(
                horizontalAlignment = Alignment.End
            ) {
                Text(
                    text = Formatters.bytes(instance.storageUsed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = instance.appVersionName?.let { "v$it" } ?: "",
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
            imageVector = Icons.Default.Android,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.outline,
            modifier = Modifier.size(64.dp)
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "Nothing here yet",
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "No instances yet — create one from the Library",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
fun ScreenError(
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
fun InstanceDetailDialog(
    instance: InstanceEntity,
    isWorking: Boolean,
    onDismiss: () -> Unit,
    onLaunch: () -> Unit,
    onStop: () -> Unit,
    onForceStop: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onBackup: () -> Unit,
    onDelete: () -> Unit,
    onUpgrade: () -> Unit,
    onInspectStorage: () -> Unit,
    onHealthCheck: () -> Unit,
    onDiagnostics: () -> Unit,
    onCompatReport: () -> Unit
) {
    val stateColor = instanceStateColor(instance.state)
    val healthColor = healthStateColor(instance.healthState)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(instance.displayName) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = instance.appId,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StateChip(text = instance.state.name.lowercase(), color = stateColor)
                    StateChip(text = instance.healthState, color = healthColor)
                }
                InfoRow("Storage", Formatters.bytes(instance.storageUsed))
                InfoRow("Version", instance.appVersionName ?: "unknown")
                InfoRow("Backend", instance.backendId)
                InfoRow("Created", Formatters.relativeTime(instance.createdAt.time))
                instance.lastError?.let { InfoRow("Last error", it) }

                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    DialogAction("Launch", Modifier.weight(1f), onLaunch, isWorking)
                    DialogAction("Stop", Modifier.weight(1f), onStop, isWorking)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    DialogAction("Force stop", Modifier.weight(1f), onForceStop, isWorking)
                    DialogAction("Rename", Modifier.weight(1f), onRename, isWorking)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    DialogAction("Duplicate", Modifier.weight(1f), onDuplicate, isWorking)
                    DialogAction("Backup", Modifier.weight(1f), onBackup, isWorking)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    DialogAction("Upgrade APK", Modifier.weight(1f), onUpgrade, isWorking)
                    DialogAction("Inspect", Modifier.weight(1f), onInspectStorage, isWorking)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    DialogAction("Health check", Modifier.weight(1f), onHealthCheck, isWorking)
                    DialogAction("Diagnostics", Modifier.weight(1f), onDiagnostics, isWorking)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    DialogAction("Compatibility", Modifier.weight(1f), onCompatReport, isWorking)
                    DialogAction(
                        "Delete",
                        Modifier.weight(1f),
                        onDelete,
                        isWorking,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun DialogAction(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    enabled: Boolean,
    color: Color = MaterialTheme.colorScheme.primary
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        colors = ButtonDefaults.textButtonColors(contentColor = color)
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

@Composable
fun RenameDialog(
    initialName: String,
    isWorking: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (newName: String) -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename instance") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Display name") },
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name) },
                enabled = !isWorking && name.isNotBlank()
            ) {
                Text("Rename")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isWorking) { Text("Cancel") }
        }
    )
}

@Composable
fun DuplicateDialog(
    isWorking: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (newName: String?) -> Unit
) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Duplicate instance") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("New name (optional)") },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "The copy starts as an identical clone with its own storage.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name.trim().ifEmpty { null }) },
                enabled = !isWorking
            ) {
                Text("Duplicate")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isWorking) { Text("Cancel") }
        }
    )
}

@Composable
fun TrashDialog(
    trashed: List<TrashedInstance>,
    onDismiss: () -> Unit,
    onRestore: (TrashedInstance) -> Unit,
    onPurge: (TrashedInstance) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Trash") },
        text = {
            if (trashed.isEmpty()) {
                Text(
                    text = "The trash is empty. Deleted instances stay here until purged.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    trashed.forEach { item ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "${item.packageName} • ${Formatters.bytes(item.sizeBytes)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(onClick = { onRestore(item) }) { Text("Restore") }
                            TextButton(
                                onClick = { onPurge(item) },
                                colors = ButtonDefaults.textButtonColors(
                                    contentColor = MaterialTheme.colorScheme.error
                                )
                            ) {
                                Text("Purge")
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
fun DiagnosticsDialog(
    entries: List<DiagnosticEntity>,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Instance diagnostics") },
        text = {
            if (entries.isEmpty()) {
                Text(
                    text = "No diagnostic records for this instance yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(entries) { entry ->
                        Column {
                            Text(
                                text = entry.diagnosticType.name.lowercase()
                                    .replace('_', ' '),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = entry.result ?: "No result recorded",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = Formatters.relativeTime(entry.createdAt.time),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
fun HealthInspectionDialog(
    inspection: HealthInspection,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Health check: ${inspection.displayName}") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                InfoRow("Overall", if (inspection.healthy) "Healthy" else "Problems found")
                InfoRow("Recent crashes", inspection.recentCrashes.toString())
                InfoRow(
                    "Storage",
                    "${Formatters.bytes(inspection.storage.totalBytes)} total, " +
                        "${Formatters.bytes(inspection.storage.dataBytes)} data"
                )
                if (inspection.problems.isNotEmpty()) {
                    Text(
                        text = "Problems:",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    inspection.problems.forEach { problem ->
                        Text(
                            text = "• $problem",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("OK") }
        }
    )
}

@Composable
fun CompatReportDialog(
    report: CompatReport,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Compatibility: ${report.packageName}") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val overallColor = when (report.overall) {
                    CompatLevel.SUPPORTED -> Color(0xFF4CAF50)
                    CompatLevel.PARTIAL -> Color(0xFFFF9800)
                    CompatLevel.UNSUPPORTED -> Color(0xFFF44336)
                    CompatLevel.UNKNOWN -> Color(0xFF757575)
                }
                StateChip(text = report.overall.name, color = overallColor)
                Text(
                    text = report.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                report.items.forEach { item ->
                    Row(verticalAlignment = Alignment.Top) {
                        Text(
                            text = item.feature.name.lowercase().replace('_', ' '),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = item.level.name,
                            style = MaterialTheme.typography.bodySmall,
                            color = when (item.level) {
                                CompatLevel.SUPPORTED -> Color(0xFF4CAF50)
                                CompatLevel.PARTIAL -> Color(0xFFFF9800)
                                CompatLevel.UNSUPPORTED -> Color(0xFFF44336)
                                CompatLevel.UNKNOWN -> Color(0xFF757575)
                            }
                        )
                    }
                    if (item.note.isNotBlank()) {
                        Text(
                            text = item.note,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("OK") }
        }
    )
}
