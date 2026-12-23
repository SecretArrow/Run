package com.advancedvirtualspace.ui.screens.dashboard

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.PlayArrow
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
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.advancedvirtualspace.ui.viewmodel.DashboardViewModel
import java.text.NumberFormat
import java.util.Locale

data class StatItem(
    val icon: ImageVector,
    val label: String,
    val value: String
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
    val isLoading by viewModel.isLoading.collectAsState()
    val error by viewModel.error.collectAsState()
    val totalApps by viewModel.totalApps.collectAsState()
    val totalInstances by viewModel.totalInstances.collectAsState()
    val runningInstances by viewModel.runningInstances.collectAsState()
    val availableStorage by viewModel.availableStorage.collectAsState()
    val usedStorage by viewModel.usedStorage.collectAsState()
    val totalRamUsage by viewModel.totalRamUsage.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Advanced Virtual Space") },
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
                    contentDescription = "Create Instance"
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
                isLoading -> CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center)
                )
                error != null -> ErrorScreen(
                    message = error ?: "Unknown error",
                    onRetry = { viewModel.refreshData() },
                    onDismiss = { viewModel.clearError() }
                )
                else -> DashboardContent(
                    totalApps = totalApps,
                    totalInstances = totalInstances,
                    runningInstances = runningInstances,
                    availableStorage = availableStorage,
                    usedStorage = usedStorage,
                    totalRamUsage = totalRamUsage,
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
    totalApps: Int,
    totalInstances: Int,
    runningInstances: Int,
    availableStorage: Long,
    usedStorage: Long,
    totalRamUsage: Long,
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
                totalApps = totalApps,
                totalInstances = totalInstances,
                runningInstances = runningInstances
            )
        }

        item {
            StorageRow(
                availableStorage = availableStorage,
                usedStorage = usedStorage
            )
        }

        item {
            RamRow(ramUsage = totalRamUsage)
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
            RecentActivities()
        }
    }
}

@Composable
fun StatsRow(
    totalApps: Int,
    totalInstances: Int,
    runningInstances: Int
) {
    val stats = listOf(
        StatItem(
            icon = Icons.Default.Apps,
            label = "Total Apps",
            value = totalApps.toString()
        ),
        StatItem(
            icon = Icons.Default.Android,
            label = "Total Instances",
            value = totalInstances.toString()
        ),
        StatItem(
            icon = Icons.Default.PlayArrow,
            label = "Running",
            value = runningInstances.toString()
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
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = stat.icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(32.dp)
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stat.value,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stat.label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun StorageRow(
    availableStorage: Long,
    usedStorage: Long
) {
    val formatter = NumberFormat.getNumberInstance(Locale.US)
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
                    text = "Storage Usage",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${formatter.format(usedStorage / (1024 * 1024))} MB",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            LinearProgressIndicator(
                progress = if (totalStorage > 0) usedStorage.toFloat() / totalStorage.toFloat() else 0f,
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
                    text = "Used: ${formatter.format(usedStorage / (1024 * 1024))} MB",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = "Available: ${formatter.format(availableStorage / (1024 * 1024))} MB",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
fun RamRow(ramUsage: Long) {
    val formatter = NumberFormat.getNumberInstance(Locale.US)
    val ramInMb = ramUsage / (1024 * 1024)
    val totalRamMb = 8L * 1024 // assume 8 GB device for display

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
                    text = "RAM Usage",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${formatter.format(ramInMb)} MB",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            LinearProgressIndicator(
                progress = (ramInMb.toFloat() / totalRamMb.toFloat()).coerceIn(0f, 1f),
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.secondary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )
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
fun RecentActivities() {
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
            Text(
                text = "No recent activities",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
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
