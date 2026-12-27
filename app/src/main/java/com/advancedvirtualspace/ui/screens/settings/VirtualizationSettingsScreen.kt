package com.advancedvirtualspace.ui.screens.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.advancedvirtualspace.core.settings.Settings
import com.advancedvirtualspace.core.settings.ThemeMode
import com.advancedvirtualspace.ui.screens.common.StateChip
import com.advancedvirtualspace.ui.viewmodel.SettingsViewModel
import com.advancedvirtualspace.virtualization.model.EngineCapabilities

private val AUTO_BACKUP_INTERVALS = listOf(1, 6, 12, 24, 48, 72)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VirtualizationSettingsScreen(
    onNavigateBack: () -> Unit,
    onOpenDashboard: (() -> Unit)? = null,
    onOpenLibrary: (() -> Unit)? = null,
    onOpenBackup: (() -> Unit)? = null,
    onOpenPerformance: (() -> Unit)? = null,
    onOpenDiagnostics: (() -> Unit)? = null,
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val capabilities by viewModel.capabilities.collectAsStateWithLifecycle()
    val backendForNewInstance by viewModel.backendForNewInstance.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()

    // Errors from this screen surface in a dialog, never as a Snackbar.
    var showError by remember { mutableStateOf(false) }
    LaunchedEffect(error) { showError = error != null }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Virtualization Settings") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.refresh() }) {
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
            BackendSelectionCard(
                settings = settings,
                capabilities = capabilities,
                backendForNewInstance = backendForNewInstance,
                onAutoBackend = viewModel::setAutoBackend,
                onPreferredBackend = viewModel::setPreferredBackend
            )

            Spacer(modifier = Modifier.height(16.dp))

            ThemeCard(
                selected = settings.theme,
                onSelect = viewModel::setTheme
            )

            Spacer(modifier = Modifier.height(16.dp))

            BackupPolicyCard(
                autoBackupEnabled = settings.autoBackupEnabled,
                intervalHours = settings.autoBackupIntervalHours,
                retentionCount = settings.backupRetentionCount,
                preOperationBackup = settings.preOperationBackup,
                onAutoBackupEnabled = viewModel::setAutoBackupEnabled,
                onIntervalHours = viewModel::setAutoBackupIntervalHours,
                onRetentionCount = viewModel::setBackupRetentionCount,
                onPreOperationBackup = viewModel::setPreOperationBackup
            )

            Spacer(modifier = Modifier.height(16.dp))

            NotificationsCard(
                enabled = settings.notificationsEnabled,
                onToggle = viewModel::setNotificationsEnabled
            )

            Spacer(modifier = Modifier.height(16.dp))

            CapabilityMatrixCard(capabilities = capabilities)

            if (onOpenDashboard != null || onOpenLibrary != null || onOpenBackup != null ||
                onOpenPerformance != null || onOpenDiagnostics != null
            ) {
                Spacer(modifier = Modifier.height(16.dp))
                AdvancedToolsCard(
                    onOpenDashboard = onOpenDashboard,
                    onOpenLibrary = onOpenLibrary,
                    onOpenBackup = onOpenBackup,
                    onOpenPerformance = onOpenPerformance,
                    onOpenDiagnostics = onOpenDiagnostics
                )
            }
        }
    }

    if (showError && error != null) {
        AlertDialog(
            onDismissRequest = { showError = false },
            title = { Text("Settings problem") },
            text = {
                Text(
                    text = error ?: "Unknown error",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showError = false
                    viewModel.refresh()
                }) { Text("Retry") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showError = false
                    viewModel.clearError()
                }) { Text("Dismiss") }
            }
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold
    )
}

@Composable
private fun SettingLabel(title: String, subtitle: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun BackendSelectionCard(
    settings: Settings,
    capabilities: List<EngineCapabilities>,
    backendForNewInstance: String,
    onAutoBackend: (Boolean) -> Unit,
    onPreferredBackend: (String) -> Unit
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
            SectionTitle("Virtualization Backend")
            Spacer(modifier = Modifier.height(8.dp))

            BackendRadioRow(
                title = "Auto-detect",
                subtitle = "Picks the best available backend automatically (root when genuinely available)",
                selected = settings.autoBackend,
                enabled = true,
                onClick = { onAutoBackend(true) }
            )

            capabilities.forEach { cap ->
                BackendRadioRow(
                    title = cap.displayName,
                    subtitle = cap.availabilityNote,
                    selected = !settings.autoBackend && settings.preferredBackend == cap.backendId,
                    enabled = cap.available,
                    onClick = {
                        onPreferredBackend(cap.backendId)
                        onAutoBackend(false)
                    }
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            val backendName = capabilities
                .firstOrNull { it.backendId == backendForNewInstance }?.displayName
                ?: backendForNewInstance
            Text(
                text = "New instances will use: $backendName",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun BackendRadioRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = { if (enabled) onClick() }, enabled = enabled)
        SettingLabel(
            title = title,
            subtitle = subtitle,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun ThemeCard(
    selected: ThemeMode,
    onSelect: (ThemeMode) -> Unit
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
            SectionTitle("Theme")
            Spacer(modifier = Modifier.height(4.dp))
            listOf(
                ThemeMode.SYSTEM to "System",
                ThemeMode.LIGHT to "Light",
                ThemeMode.DARK to "Dark"
            ).forEach { (mode, label) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = selected == mode,
                        onClick = { onSelect(mode) }
                    )
                    Text(text = label, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

@Composable
private fun BackupPolicyCard(
    autoBackupEnabled: Boolean,
    intervalHours: Int,
    retentionCount: Int,
    preOperationBackup: Boolean,
    onAutoBackupEnabled: (Boolean) -> Unit,
    onIntervalHours: (Int) -> Unit,
    onRetentionCount: (Int) -> Unit,
    onPreOperationBackup: (Boolean) -> Unit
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
            SectionTitle("Backup Policy")
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SettingLabel(
                    title = "Auto-backup",
                    subtitle = "Scheduled full backups of every instance",
                    modifier = Modifier.weight(1f)
                )
                Switch(checked = autoBackupEnabled, onCheckedChange = onAutoBackupEnabled)
            }

            if (autoBackupEnabled) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Interval: every $intervalHours h",
                    style = MaterialTheme.typography.bodyMedium
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AUTO_BACKUP_INTERVALS.forEach { hours ->
                        if (intervalHours == hours) {
                            Button(onClick = { onIntervalHours(hours) }) { Text("${hours}h") }
                        } else {
                            OutlinedButton(onClick = { onIntervalHours(hours) }) { Text("${hours}h") }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SettingLabel(
                    title = "Backup retention",
                    subtitle = "Newest backups kept per instance (1–50)"
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        onClick = { onRetentionCount((retentionCount - 1).coerceAtLeast(1)) },
                        enabled = retentionCount > 1
                    ) { Text("−") }
                    Text(
                        text = retentionCount.toString(),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )
                    OutlinedButton(
                        onClick = { onRetentionCount((retentionCount + 1).coerceAtMost(50)) },
                        enabled = retentionCount < 50
                    ) { Text("+") }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SettingLabel(
                    title = "Pre-operation backup",
                    subtitle = "Back up an instance before destructive operations like upgrades",
                    modifier = Modifier.weight(1f)
                )
                Switch(checked = preOperationBackup, onCheckedChange = onPreOperationBackup)
            }
        }
    }
}

@Composable
private fun NotificationsCard(
    enabled: Boolean,
    onToggle: (Boolean) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SettingLabel(
                title = "Notifications",
                subtitle = "System notifications for recovery and backup results",
                modifier = Modifier.weight(1f)
            )
            Switch(checked = enabled, onCheckedChange = onToggle)
        }
    }
}

@Composable
private fun CapabilityMatrixCard(capabilities: List<EngineCapabilities>) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            SectionTitle("Capability Matrix")
            Spacer(modifier = Modifier.height(8.dp))
            if (capabilities.isEmpty()) {
                Text(
                    text = "Detecting backend capabilities…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                capabilities.forEach { cap ->
                    Spacer(modifier = Modifier.height(8.dp))
                    CapabilityEntry(cap)
                }
            }
        }
    }
}

@Composable
private fun CapabilityEntry(cap: EngineCapabilities) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = cap.displayName,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Bold
            )
            StateChip(
                text = if (cap.available) "available" else "unavailable",
                color = if (cap.available) {
                    Color(0xFF4CAF50)
                } else {
                    Color(0xFF9E9E9E)
                }
            )
        }
        Text(
            text = cap.availabilityNote,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(4.dp))
        CapabilityRow("Isolation", cap.isolationLevel)
        CapabilityRow(
            "SDK support",
            "API ${cap.minSupportedSdk}–${cap.maxTestedSdk}"
        )
        CapabilityRow("Activities", yesNo(cap.supportsActivities))
        CapabilityRow("Services", yesNo(cap.supportsServices))
        CapabilityRow("Content providers", yesNo(cap.supportsContentProviders))
        CapabilityRow("Broadcast receivers", yesNo(cap.supportsBroadcastReceivers))
        CapabilityRow("Multi-process apps", yesNo(cap.supportsMultiProcess))
        CapabilityRow("Notifications", yesNo(cap.supportsNotifications))
        CapabilityRow("Root required", if (cap.requiresRoot) "yes" else "no")
        cap.notes.forEach { note ->
            Text(
                text = "• $note",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun yesNo(v: Boolean): String = if (v) "supported" else "not supported"

@Composable
private fun CapabilityRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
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
private fun AdvancedToolsCard(
    onOpenDashboard: (() -> Unit)?,
    onOpenLibrary: (() -> Unit)?,
    onOpenBackup: (() -> Unit)?,
    onOpenPerformance: (() -> Unit)?,
    onOpenDiagnostics: (() -> Unit)?
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Text(
                "Advanced tools",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(bottom = 4.dp)
            )
            Text(
                "Day-to-day use never needs these; they are here for " +
                    "troubleshooting and manual control.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            if (onOpenDashboard != null) {
                TextButton(onClick = onOpenDashboard) { Text("Instance dashboard") }
            }
            if (onOpenLibrary != null) {
                TextButton(onClick = onOpenLibrary) { Text("Manual APK import (library)") }
            }
            if (onOpenBackup != null) {
                TextButton(onClick = onOpenBackup) { Text("Backup center") }
            }
            if (onOpenPerformance != null) {
                TextButton(onClick = onOpenPerformance) { Text("Performance center") }
            }
            if (onOpenDiagnostics != null) {
                TextButton(onClick = onOpenDiagnostics) { Text("Diagnostics") }
            }
        }
    }
}
