package com.advancedvirtualspace.ui.screens.dashboard

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.advancedvirtualspace.core.instance.ActivityEntry
import com.advancedvirtualspace.core.instance.DashboardCore
import com.advancedvirtualspace.core.monitor.SystemResourceSnapshot
import com.advancedvirtualspace.core.util.Formatters
import com.advancedvirtualspace.ui.screens.common.StatusDot
import com.advancedvirtualspace.ui.viewmodel.DashboardViewModel
import com.advancedvirtualspace.virtualization.model.EngineCapabilities

data class StatItem(
    val icon: ImageVector,
    val label: String,
    val value: String,
    val caption: String? = null
)

data class ActionItem(
    val icon: ImageVector,
    val label: String,
    val color: Color,
    val onClick: () -> Unit
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    onNavigateToLibrary: () -> Unit,
    onNavigateToInstance: (String) -> Unit,
    onNavigateToSettings: () -> Unit,
    onNavigateToBackup: () -> Unit,
    onNavigateToPerformance: () -> Unit,
    onNavigateToDiagnostics: () -> Unit,
    viewModel: DashboardViewModel = hiltViewModel()
) {
    val error by viewModel.error.collectAsStateWithLifecycle()
    val dashboardCore by viewModel.dashboardCore.collectAsStateWithLifecycle()
    val recentActivities by viewModel.recentActivities.collectAsStateWithLifecycle()
    val resourceSnapshot by viewModel.resourceSnapshot.collectAsStateWithLifecycle()
    val capabilities by viewModel.capabilities.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Advanced Virtual Space") },
                actions = {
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
                onClick = onNavigateToLibrary,
                containerColor = MaterialTheme.colorScheme.primary
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "Open the Library to import apps and create instances"
                )
            }
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            when {
                dashboardCore == null && error != null -> ErrorScreen(
                    message = error ?: "Unknown error",
                    onRetry = { viewModel.refresh() },
                    onDismiss = { viewModel.clearError() }
                )
                dashboardCore == null -> CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center)
                )
                else -> DashboardContent(
                    core = dashboardCore!!,
                    recentActivities = recentActivities,
                    resourceSnapshot = resourceSnapshot,
                    capabilities = capabilities,
                    capabilityError = error,
                    onRetry = { viewModel.refresh() },
                    onDismissError = { viewModel.clearError() },
                    onNavigateToLibrary = onNavigateToLibrary,
                    onNavigateToSettings = onNavigateToSettings,
                    onNavigateToBackup = onNavigateToBackup,
                    onNavigateToPerformance = onNavigateToPerformance,
                    onNavigateToDiagnostics = onNavigateToDiagnostics
                )
            }
        }
    }
}

@Composable
fun DashboardContent(
    core: DashboardCore,
    recentActivities: List<ActivityEntry>,
    resourceSnapshot: SystemResourceSnapshot?,
    capabilities: List<EngineCapabilities>,
    capabilityError: String?,
    onRetry: () -> Unit,
    onDismissError: () -> Unit,
    onNavigateToLibrary: () -> Unit,
    onNavigateToSettings: () -> Unit,
    onNavigateToBackup: () -> Unit,
    onNavigateToPerformance: () -> Unit,
    onNavigateToDiagnostics: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            StatsRow(
                totalApps = core.totalApps,
                totalInstances = core.totalInstances,
                runningInstances = core.runningInstances,
                usedStorage = core.usedStorageBytes,
                availableStorage = core.availableStorageBytes
            )
        }

        item {
            StorageRow(
                availableStorage = core.availableStorageBytes,
                usedStorage = core.usedStorageBytes
            )
        }

        item {
            RamRow(resourceSnapshot)
        }

        item {
            BackendStatusRow(
                capabilities = capabilities,
                error = capabilityError,
                onRetry = onRetry,
                onDismissError = onDismissError,
                onNavigateToSettings = onNavigateToSettings
            )
        }

        item {
            QuickActions(
                onNavigateToSettings = onNavigateToSettings,
                onNavigateToBackup = onNavigateToBackup,
                onNavigateToPerformance = onNavigateToPerformance,
                onNavigateToDiagnostics = onNavigateToDiagnostics
            )
        }

        item {
            RecentActivities(recentActivities, onNavigateToLibrary)
        }
    }
}

@Composable
fun StatsRow(
    totalApps: Int,
    totalInstances: Int,
    runningInstances: Int,
    usedStorage: Long,
    availableStorage: Long
) {
    val stats = listOf(
        StatItem(
            icon = Icons.Default.Apps,
            label = "Apps",
            value = totalApps.toString()
        ),
        StatItem(
            icon = Icons.Default.Android,
            label = "Instances",
            value = totalInstances.toString()
        ),
        StatItem(
            icon = Icons.Default.PlayArrow,
            label = "Running",
            value = runningInstances.toString()
        ),
        StatItem(
            icon = Icons.Default.TrendingUp,
            label = "Storage used",
            value = Formatters.bytes(usedStorage),
            caption = "${Formatters.bytes(availableStorage)} free"
        )
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        stats.forEach { stat ->
            StatCard(stat, Modifier.weight(1f))
        }
    }
}

@Composable
fun StatCard(stat: StatItem, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = stat.icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp)
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stat.value,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = stat.label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            stat.caption?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
fun StorageRow(
    availableStorage: Long,
    usedStorage: Long
) {
    val totalStorage = availableStorage + usedStorage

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
                    text = "Instance Storage",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = Formatters.bytes(usedStorage),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            LinearProgressIndicator(
                progress = if (totalStorage > 0) {
                    usedStorage.toFloat() / totalStorage.toFloat()
                } else {
                    0f
                },
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Used: ${Formatters.bytes(usedStorage)}",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = "Available: ${Formatters.bytes(availableStorage)}",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
fun RamRow(resourceSnapshot: SystemResourceSnapshot?) {
    val snapshot = resourceSnapshot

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
                    text = "Device RAM",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = snapshot
                        ?.let { "${Formatters.bytes(it.usedRamBytes)} / ${Formatters.bytes(it.totalRamBytes)}" }
                        ?: "measuring…",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            LinearProgressIndicator(
                progress = ((snapshot?.ramPercent ?: 0) / 100f).coerceIn(0f, 1f),
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.secondary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = snapshot
                    ?.let { "${it.ramPercent}% used • ${it.activeProcessCount} active processes" }
                    ?: "Waiting for the first measurement…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun BackendStatusRow(
    capabilities: List<EngineCapabilities>,
    error: String?,
    onRetry: () -> Unit,
    onDismissError: () -> Unit,
    onNavigateToSettings: () -> Unit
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
                    text = "Virtualization Backends",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                TextButton(onClick = onNavigateToSettings) {
                    Text("Settings")
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            when {
                error != null && capabilities.isEmpty() -> {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    Row {
                        TextButton(onClick = onRetry) { Text("Retry") }
                        TextButton(onClick = onDismissError) { Text("Dismiss") }
                    }
                }
                capabilities.isEmpty() -> Text(
                    text = "Detecting available backends…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                else -> capabilities.forEach { cap ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = cap.displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = cap.availabilityNote,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        StatusDot(
                            text = if (cap.available) "available" else "unavailable",
                            color = if (cap.available) {
                                Color(0xFF4CAF50)
                            } else {
                                MaterialTheme.colorScheme.outline
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun QuickActions(
    onNavigateToSettings: () -> Unit,
    onNavigateToBackup: () -> Unit,
    onNavigateToPerformance: () -> Unit,
    onNavigateToDiagnostics: () -> Unit
) {
    val actions = listOf(
        ActionItem(
            icon = Icons.Default.Settings,
            label = "Settings",
            color = MaterialTheme.colorScheme.primary,
            onClick = onNavigateToSettings
        ),
        ActionItem(
            icon = Icons.Default.Backup,
            label = "Backup",
            color = MaterialTheme.colorScheme.secondary,
            onClick = onNavigateToBackup
        ),
        ActionItem(
            icon = Icons.Default.TrendingUp,
            label = "Performance",
            color = MaterialTheme.colorScheme.tertiary,
            onClick = onNavigateToPerformance
        ),
        ActionItem(
            icon = Icons.Default.Assessment,
            label = "Diagnostics",
            color = MaterialTheme.colorScheme.error,
            onClick = onNavigateToDiagnostics
        )
    )

    Column(
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = "Quick Actions",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(bottom = 8.dp)
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            actions.forEach { action ->
                QuickActionButton(action, Modifier.weight(1f))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickActionButton(action: ActionItem, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        onClick = action.onClick
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = action.icon,
                contentDescription = null,
                tint = action.color,
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = action.label,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
fun RecentActivities(
    activities: List<ActivityEntry>,
    onNavigateToLibrary: () -> Unit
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
                text = "Recent Activities",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            if (activities.isEmpty()) {
                Text(
                    text = "No recent activities yet — import an app and launch an instance to see history here",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                activities.forEach { activity ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = activity.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = activity.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = Formatters.relativeTime(activity.timestampMs),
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
fun ErrorScreen(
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
