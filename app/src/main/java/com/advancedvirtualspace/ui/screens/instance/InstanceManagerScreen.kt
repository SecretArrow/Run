package com.advancedvirtualspace.ui.screens.instance

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.ArrowBack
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
import com.advancedvirtualspace.data.database.InstanceState
import com.advancedvirtualspace.data.entity.InstanceEntity
import com.advancedvirtualspace.ui.viewmodel.InstanceAction
import com.advancedvirtualspace.ui.viewmodel.InstanceManagerViewModel
import java.text.NumberFormat
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InstanceManagerScreen(
    appId: String,
    onNavigateBack: () -> Unit,
    viewModel: InstanceManagerViewModel = hiltViewModel()
) {
    val isLoading by viewModel.isLoading.collectAsState()
    val error by viewModel.error.collectAsState()
    val instances by viewModel.instances.collectAsState()
    val isCreating by viewModel.isCreating.collectAsState()
    val showCreateDialog by viewModel.showCreateDialog.collectAsState()
    val showInstanceDialog by viewModel.showInstanceDialog.collectAsState()
    val selectedInstance by viewModel.selectedInstance.collectAsState()

    LaunchedEffect(appId) {
        viewModel.setAppId(appId)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Instance Manager") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.refreshInstances() }) {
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
                    if (!isCreating) {
                        viewModel.showCreateInstanceDialog()
                    }
                },
                containerColor = MaterialTheme.colorScheme.primary
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "Create Instance"
                )
            }
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            when {
                isLoading -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
                error != null -> ScreenError(
                    message = error ?: "Unknown error",
                    onRetry = { viewModel.refreshInstances() },
                    onDismiss = { viewModel.clearError() }
                )
                instances.isEmpty() -> EmptyState()
                else -> InstanceList(
                    instances = instances,
                    onInstanceClick = { instance ->
                        viewModel.showInstanceDetailDialog(instance)
                    }
                )
            }
        }
    }

    if (showCreateDialog) {
        CreateInstanceDialog(
            appId = appId,
            onDismiss = { viewModel.hideCreateInstanceDialog() },
            onCreate = { name, rootMode ->
                viewModel.createAndShowResult(name, rootMode)
            }
        )
    }

    selectedInstance?.let { instance ->
        if (showInstanceDialog) {
            InstanceDetailDialog(
                instance = instance,
                onDismiss = { viewModel.hideInstanceDetailDialog() },
                onAction = { action ->
                    viewModel.handleInstanceAction(action, instance)
                    viewModel.hideInstanceDetailDialog()
                }
            )
        }
    }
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

fun instanceStateColor(state: InstanceState): Color = when (state) {
    InstanceState.RUNNING -> Color(0xFF4CAF50)
    InstanceState.STOPPED -> Color(0xFF9E9E9E)
    InstanceState.CRASHED -> Color(0xFFF44336)
    InstanceState.IDLE -> Color(0xFF2196F3)
    InstanceState.INSTALLING -> Color(0xFFFF9800)
    InstanceState.BACKING_UP -> Color(0xFF9C27B0)
    InstanceState.RESTORING -> Color(0xFF9C27B0)
    InstanceState.UNKNOWN -> Color(0xFF757575)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InstanceCard(
    instance: InstanceEntity,
    onClick: () -> Unit
) {
    val stateColor = instanceStateColor(instance.state)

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
                    text = "ID: ${instance.instanceId.take(8)}…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Column(
                horizontalAlignment = Alignment.End
            ) {
                val formatter = NumberFormat.getNumberInstance(Locale.US)
                val storageMb = instance.storageUsed / (1024 * 1024)

                Text(
                    text = "${formatter.format(storageMb)} MB",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(stateColor, shape = RoundedCornerShape(2.dp))
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = instance.state.name.lowercase(),
                        style = MaterialTheme.typography.bodySmall,
                        color = stateColor
                    )
                }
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
            text = "No instances created",
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Create your first virtual instance from this application",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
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
fun CreateInstanceDialog(
    appId: String,
    onDismiss: () -> Unit,
    onCreate: (displayName: String, rootMode: Boolean) -> Unit
) {
    var displayName by remember { mutableStateOf("") }
    var isRootMode by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create New Instance") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    label = { Text("Display Name") },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = isRootMode,
                        onCheckedChange = { isRootMode = it }
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Enable Root Mode")
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onCreate(displayName, isRootMode) },
                enabled = displayName.isNotBlank()
            ) {
                Text("Create")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
fun InstanceDetailDialog(
    instance: InstanceEntity,
    onDismiss: () -> Unit,
    onAction: (InstanceAction) -> Unit
) {
    val stateColor = instanceStateColor(instance.state)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(instance.displayName) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("State: ", style = MaterialTheme.typography.bodyMedium)
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(stateColor, shape = RoundedCornerShape(2.dp))
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = instance.state.name.lowercase(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = stateColor
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Storage: ", style = MaterialTheme.typography.bodyMedium)
                    val formatter = NumberFormat.getNumberInstance(Locale.US)
                    val storageMb = instance.storageUsed / (1024 * 1024)
                    Text(
                        text = "${formatter.format(storageMb)} MB",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("RAM: ", style = MaterialTheme.typography.bodyMedium)
                    val formatter = NumberFormat.getNumberInstance(Locale.US)
                    val ramMb = instance.ramUsage / (1024 * 1024)
                    Text(
                        text = "${formatter.format(ramMb)} MB",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        },
        confirmButton = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TextButton(
                    onClick = { onAction(InstanceAction.LAUNCH) }
                ) {
                    Text("Launch")
                }
                TextButton(
                    onClick = { onAction(InstanceAction.STOP) }
                ) {
                    Text("Stop")
                }
                TextButton(
                    onClick = { onAction(InstanceAction.DELETE) }
                ) {
                    Text("Delete")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}
