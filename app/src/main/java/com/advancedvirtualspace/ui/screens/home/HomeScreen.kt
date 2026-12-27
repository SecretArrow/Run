package com.advancedvirtualspace.ui.screens.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.hilt.navigation.compose.hiltViewModel
import com.advancedvirtualspace.core.library.InstalledAppsSource
import com.advancedvirtualspace.ui.viewmodel.HomeViewModel
import com.advancedvirtualspace.ui.viewmodel.HomeViewModel.CloneCard

/**
 * Home, modeled directly on Parallel Space's single screen: a grid of clone
 * cards plus one "+" card. Tap "+" → pick an installed app → it is cloned and
 * launched; tap a card to run the clone; long-press a card to rename, copy
 * or delete it. Everything advanced lives behind the gear icon.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    onOpenSettings: () -> Unit,
    viewModel: HomeViewModel = hiltViewModel()
) {
    val cards by viewModel.cards.collectAsState()
    val cloning by viewModel.cloning.collectAsState()
    val snackbar = remember { SnackbarHostState() }

    var showPicker by remember { mutableStateOf(false) }
    var manageTarget by remember { mutableStateOf<CloneCard?>(null) }
    var renameTarget by remember { mutableStateOf<CloneCard?>(null) }

    LaunchedEffect(viewModel) {
        viewModel.message.collect { message ->
            val text = when (message) {
                is HomeViewModel.Message.Error -> message.text
                is HomeViewModel.Message.Cloned -> "${message.label} cloned"
                is HomeViewModel.Message.Launched -> "Opening ${message.label}…"
                is HomeViewModel.Message.Deleted -> "${message.label} deleted"
            }
            snackbar.showSnackbar(text)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Run") },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbar) }
    ) { padding ->
        if (cards.isEmpty()) {
            EmptyHome(
                onAdd = { showPicker = true },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            )
        } else {
            CloneGrid(
                cards = cards,
                onAdd = { showPicker = true },
                onOpen = { viewModel.launch(it) },
                onManage = { manageTarget = it },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            )
        }
    }

    if (showPicker) {
        AppPickerSheet(
            viewModel = viewModel,
            cloning = cloning,
            onDismiss = { showPicker = false },
            onPick = { app ->
                viewModel.cloneFromInstalled(app.packageName)
                showPicker = false
            }
        )
    }

    manageTarget?.let { card ->
        ManageSheet(
            card = card,
            onDismiss = { manageTarget = null },
            onRename = {
                renameTarget = card
                manageTarget = null
            },
            onDuplicate = {
                viewModel.duplicate(card)
                manageTarget = null
            },
            onDelete = {
                viewModel.delete(card)
                manageTarget = null
            }
        )
    }

    renameTarget?.let { card ->
        RenameDialog(
            initial = card.displayName,
            onDismiss = { renameTarget = null },
            onConfirm = { name ->
                viewModel.rename(card, name)
                renameTarget = null
            }
        )
    }
}

@Composable
private fun EmptyHome(onAdd: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Surface(
            onClick = onAdd,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(96.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Filled.Add,
                    contentDescription = "Add app",
                    modifier = Modifier.size(44.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }
        Spacer(Modifier.height(20.dp))
        Text(
            "No clones yet",
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "Tap + to clone an app from this device.\nEach clone runs in its own space.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun CloneGrid(
    cards: List<CloneCard>,
    onAdd: () -> Unit,
    onOpen: (CloneCard) -> Unit,
    onManage: (CloneCard) -> Unit,
    modifier: Modifier = Modifier
) {
    // Ordinal badge: 1st, 2nd… clone of the same app, in grid order.
    val ordinals = remember(cards) {
        val counters = mutableMapOf<String, Int>()
        cards.associate {
            val next = (counters[it.packageName] ?: 0) + 1
            counters[it.packageName] = next
            it.uuid to next
        }
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(104.dp),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = modifier
    ) {
        item(key = "add") { AddCard(onAdd) }
        items(cards, key = { it.uuid }) { card ->
            CloneCardItem(card, ordinals[card.uuid] ?: 1, onOpen, onManage)
        }
    }
}

@Composable
private fun AddCard(onAdd: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            onClick = onAdd,
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            border = androidx.compose.foundation.BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Filled.Add,
                    contentDescription = "Clone an app",
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(36.dp)
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "Clone app",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CloneCardItem(
    card: CloneCard,
    ordinal: Int,
    onOpen: (CloneCard) -> Unit,
    onManage: (CloneCard) -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                tonalElevation = 1.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .combinedClickable(
                        onClick = { onOpen(card) },
                        onLongClick = { onManage(card) }
                    )
            ) {
                Box(contentAlignment = Alignment.Center) {
                    val icon = rememberAppIcon(card.packageName)
                    if (icon != null) {
                        androidx.compose.foundation.Image(
                            bitmap = icon,
                            contentDescription = card.displayName,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp)
                                .clip(RoundedCornerShape(16.dp))
                        )
                    } else {
                        Icon(
                            Icons.Filled.Android,
                            contentDescription = card.displayName,
                            modifier = Modifier.fillMaxWidth().padding(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            if (ordinal > 1) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(20.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            ordinal.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            card.displayName,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Icon results cached across the app (also caches misses as null so a
 * dead package is not looked up again on every recomposition).
 */
private val iconCache = java.util.concurrent.ConcurrentHashMap<String, ImageBitmap?>()

/**
 * Loads a package icon OFF the composition path. Loading synchronously in
 * remember() used to block composition while the picker composed dozens of
 * PackageManager round-trips — on slow devices the sheet took minutes to
 * become interactive, so icons now stream in from a background dispatcher.
 */
@Composable
private fun rememberAppIcon(packageName: String): ImageBitmap? {
    val context = LocalContext.current
    return produceState<ImageBitmap?>(initialValue = iconCache[packageName], packageName) {
        if (value != null) return@produceState
        value = withContext(Dispatchers.Default) {
            val bitmap = runCatching {
                context.packageManager.getApplicationIcon(packageName)
                    .toBitmap(96, 96)
                    .asImageBitmap()
            }.getOrNull()
            iconCache[packageName] = bitmap
            bitmap
        }
    }.value
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppPickerSheet(
    viewModel: HomeViewModel,
    cloning: HomeViewModel.Cloning?,
    onDismiss: () -> Unit,
    onPick: (InstalledAppsSource.InstalledApp) -> Unit
) {
    val apps by viewModel.pickerApps.collectAsState()
    val loading by viewModel.pickerLoading.collectAsState()
    val cloned by viewModel.clonedPackages.collectAsState()
    var query by remember { mutableStateOf("") }

    LaunchedEffect(Unit) { viewModel.loadPickerApps() }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(bottom = 24.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search apps") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
            )
            Spacer(Modifier.height(8.dp))
            if (loading) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp)
                ) {
                    CircularProgressIndicator()
                }
            } else {
                val filtered = apps.filter {
                    it.label.contains(query, ignoreCase = true) ||
                        it.packageName.contains(query, ignoreCase = true)
                }
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(104.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.height(480.dp)
                ) {
                    items(filtered, key = { it.packageName }) { app ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Surface(
                                shape = RoundedCornerShape(18.dp),
                                color = if (app.packageName in cloned) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                },
                                onClick = { onPick(app) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(1f)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    val icon = rememberAppIcon(app.packageName)
                                    if (icon != null) {
                                        androidx.compose.foundation.Image(
                                            bitmap = icon,
                                            contentDescription = app.label,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(12.dp)
                                                .clip(RoundedCornerShape(14.dp))
                                        )
                                    } else {
                                        Icon(
                                            Icons.Filled.Android,
                                            contentDescription = app.label,
                                            modifier = Modifier.padding(16.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                if (app.packageName in cloned) "${app.label} ✓" else app.label,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
            if (cloning != null) {
                Text(
                    "Cloning ${cloning.appLabel}…",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ManageSheet(
    card: CloneCard,
    onDismiss: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(bottom = 24.dp)) {
            ListItem(
                headlineContent = { Text(card.displayName) },
                supportingContent = { Text(card.packageName) },
                leadingContent = {
                    Icon(Icons.Filled.Android, contentDescription = null)
                }
            )
            ListItem(
                headlineContent = { Text("Rename") },
                leadingContent = {
                    Icon(Icons.Filled.DriveFileRenameOutline, contentDescription = null)
                },
                modifier = Modifier.clickableRow(onRename)
            )
            ListItem(
                headlineContent = { Text("Clone again") },
                supportingContent = { Text("A second independent space for this app") },
                leadingContent = {
                    Icon(Icons.Filled.ContentCopy, contentDescription = null)
                },
                modifier = Modifier.clickableRow(onDuplicate)
            )
            ListItem(
                headlineContent = {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                },
                supportingContent = { Text("Removes this clone and its data") },
                leadingContent = {
                    Icon(
                        Icons.Filled.Delete,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error
                    )
                },
                modifier = Modifier.clickableRow(onDelete)
            )
        }
    }
}

/** ListItem rows are not clickable by default; a simple click modifier. */
private fun Modifier.clickableRow(onClick: () -> Unit): Modifier =
    this.then(Modifier.clickable(onClick = onClick))

@Composable
private fun RenameDialog(
    initial: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename clone") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true
            )
        },
        confirmButton = {
            TextButton(
                onClick = { name.takeIf { it.isNotBlank() }?.let(onConfirm) },
                enabled = name.isNotBlank()
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
