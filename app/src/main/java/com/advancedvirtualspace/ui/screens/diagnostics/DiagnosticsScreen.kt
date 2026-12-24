package com.advancedvirtualspace.ui.screens.diagnostics

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.advancedvirtualspace.core.util.EngineLog
import com.advancedvirtualspace.core.util.Formatters
import com.advancedvirtualspace.data.entity.CrashLogEntity
import com.advancedvirtualspace.data.entity.DiagnosticEntity
import com.advancedvirtualspace.data.entity.InstanceEntity
import com.advancedvirtualspace.data.entity.RecoveryRecordEntity
import com.advancedvirtualspace.ui.screens.common.ConfirmDialog
import com.advancedvirtualspace.ui.screens.common.OpResultDialog
import com.advancedvirtualspace.ui.screens.common.StorageInspectionDialog
import com.advancedvirtualspace.ui.screens.common.StateChip
import com.advancedvirtualspace.ui.screens.common.healthStateColor
import com.advancedvirtualspace.ui.screens.common.instanceStateColor
import com.advancedvirtualspace.ui.viewmodel.DiagnosticsViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(
    onNavigateBack: () -> Unit,
    viewModel: DiagnosticsViewModel = hiltViewModel()
) {
    val error by viewModel.error.collectAsStateWithLifecycle()
    val isWorking by viewModel.isWorking.collectAsStateWithLifecycle()
    val engineLog by viewModel.engineLog.collectAsStateWithLifecycle()
    val crashLogs by viewModel.crashLogs.collectAsStateWithLifecycle()
    val recoveryHistory by viewModel.recoveryHistory.collectAsStateWithLifecycle()
    val diagnostics by viewModel.diagnostics.collectAsStateWithLifecycle()
    val instances by viewModel.instances.collectAsStateWithLifecycle()
    val storageInspection by viewModel.storageInspection.collectAsStateWithLifecycle()
    val opResult by viewModel.opResult.collectAsStateWithLifecycle()

    var pendingRepair by remember { mutableStateOf<InstanceEntity?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Diagnostics") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(
                        onClick = { viewModel.refresh() },
                        enabled = !isWorking
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                )
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            if (isWorking) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(modifier = Modifier.height(8.dp))
            }
            when {
                error != null -> DiagnosticsErrorScreen(
                    message = error ?: "Unknown error",
                    onRetry = { viewModel.refresh() },
                    onDismiss = { viewModel.clearError() }
                )
                else -> {
                    DiagnosticsOverview(
                        diagnosticsCount = diagnostics.size,
                        crashCount = crashLogs.size,
                        recoveryCount = recoveryHistory.size,
                        instanceCount = instances.size
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    EngineLogSection(
                        entries = engineLog,
                        onClear = viewModel::clearEngineLog
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    DiagnosticsRecordsSection(records = diagnostics)

                    Spacer(modifier = Modifier.height(16.dp))

                    StorageIntegritySection(
                        instances = instances,
                        isWorking = isWorking,
                        onInspect = { viewModel.inspectStorage(it) },
                        onRepair = { pendingRepair = it }
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    CrashLogsSection(crashLogs = crashLogs)

                    Spacer(modifier = Modifier.height(16.dp))

                    RecoveryHistorySection(history = recoveryHistory)
                }
            }
        }
    }

    pendingRepair?.let { instance ->
        ConfirmDialog(
            title = "Repair instance",
            message = "The recovery engine will try to repair \"${instance.displayName}\" from its " +
                "journal and metadata. Valid recent data is never deleted. Continue?",
            confirmLabel = "Repair",
            onConfirm = {
                val uuid = instance.instanceId
                pendingRepair = null
                viewModel.repairInstance(uuid)
            },
            onDismiss = { pendingRepair = null }
        )
    }

    StorageInspectionDialog(
        inspection = storageInspection,
        onDismiss = viewModel::clearStorageInspection
    )

    OpResultDialog(result = opResult, onDismiss = viewModel::clearOpResult)
}

@Composable
fun DiagnosticsOverview(
    diagnosticsCount: Int,
    crashCount: Int,
    recoveryCount: Int,
    instanceCount: Int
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
            Text(
                text = "Diagnostics Overview",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                DiagnosticStat("Records", diagnosticsCount.toString(), Modifier.weight(1f))
                DiagnosticStat("Crashes", crashCount.toString(), Modifier.weight(1f))
                DiagnosticStat("Repairs", recoveryCount.toString(), Modifier.weight(1f))
                DiagnosticStat("Instances", instanceCount.toString(), Modifier.weight(1f))
            }
        }
    }
}

@Composable
fun DiagnosticStat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = Icons.Default.CheckCircle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(24.dp)
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
fun EngineLogSection(
    entries: List<EngineLog.Entry>,
    onClear: () -> Unit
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
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Engine Log",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                TextButton(onClick = onClear, enabled = entries.isNotEmpty()) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("Clear")
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            if (entries.isEmpty()) {
                Text(
                    text = "The engine log is empty. It fills up as operations run.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Text(
                    text = entries.joinToString("\n") { EngineLog.format(it) },
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 14.sp
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState())
                )
            }
        }
    }
}

@Composable
fun StorageIntegritySection(
    instances: List<InstanceEntity>,
    isWorking: Boolean,
    onInspect: (String) -> Unit,
    onRepair: (InstanceEntity) -> Unit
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
            Text(
                text = "Storage Integrity",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(12.dp))

            if (instances.isEmpty()) {
                Text(
                    text = "No instances yet — create one from the Library",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                instances.forEach { instance ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = instance.displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                StateChip(
                                    text = instance.state.name.lowercase(),
                                    color = instanceStateColor(instance.state)
                                )
                                StateChip(
                                    text = instance.healthState,
                                    color = healthStateColor(instance.healthState)
                                )
                            }
                        }
                        TextButton(
                            onClick = { onInspect(instance.instanceId) },
                            enabled = !isWorking
                        ) {
                            Text("Inspect")
                        }
                        TextButton(
                            onClick = { onRepair(instance) },
                            enabled = !isWorking,
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.primary
                            )
                        ) {
                            Icon(
                                Icons.Default.Build,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Repair")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DiagnosticsRecordsSection(records: List<DiagnosticEntity>) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Text(
                text = "Recent Diagnostic Records",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(12.dp))

            if (records.isEmpty()) {
                Text(
                    text = "No diagnostic records yet. Operations like launches, backups and " +
                        "repairs record themselves here.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                records.take(20).forEach { record ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = record.diagnosticType.name.lowercase().replace('_', ' '),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = record.result ?: "No result recorded",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = Formatters.relativeTime(record.createdAt.time),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun CrashLogsSection(crashLogs: List<CrashLogEntity>) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Text(
                text = "Crash Logs",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(12.dp))

            if (crashLogs.isEmpty()) {
                Text(
                    text = "No crashes recorded. That is the desired state.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                crashLogs.take(20).forEach { crash ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp)
                    ) {
                        Text(
                            text = "${crash.crashType.name.lowercase().replace('_', ' ')} • " +
                                crash.instanceDisplayName.ifEmpty { "global" },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = crash.errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = Formatters.relativeTime(crash.crashTime.time) +
                                (if (crash.isResolved) " • resolved" else " • unresolved"),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun RecoveryHistorySection(history: List<RecoveryRecordEntity>) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Text(
                text = "Recovery History",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(12.dp))

            if (history.isEmpty()) {
                Text(
                    text = "No recovery actions recorded yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                history.take(20).forEach { record ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp)
                    ) {
                        Text(
                            text = "${record.action.lowercase().replace('_', ' ')} • " +
                                record.instanceDisplayName.ifEmpty { "startup" },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = record.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = Formatters.relativeTime(record.createdAt.time) +
                                " • ${record.outcome.lowercase()} • " +
                                (if (record.dataPreserved) "data preserved" else "data loss"),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun DiagnosticsErrorScreen(
    message: String,
    onRetry: () -> Unit,
    onDismiss: () -> Unit
) {
    Box(
        modifier = Modifier.fillMaxWidth(),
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
