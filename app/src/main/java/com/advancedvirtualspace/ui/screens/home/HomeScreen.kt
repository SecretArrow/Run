package com.advancedvirtualspace.ui.screens.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.filled.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.hilt.navigation.compose.hiltViewModel
import com.advancedvirtualspace.core.util.EngineLog
import com.advancedvirtualspace.ui.screens.common.appIconState
import com.advancedvirtualspace.ui.viewmodel.HomeViewModel
import com.advancedvirtualspace.ui.viewmodel.HomeViewModel.CloneCard

/**
 * Home, modeled directly on Parallel Space's single screen: a grid of clone
 * cards plus one "+" card. "+" opens the full-screen clone picker; tapping a
 * card runs the clone; long-pressing a card offers rename / clone-again /
 * delete. Everything advanced lives behind the gear icon.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    onOpenSettings: () -> Unit,
    onOpenPicker: () -> Unit,
    viewModel: HomeViewModel = hiltViewModel()
) {
    val cards by viewModel.cards.collectAsState()
    val snackbar = remember { SnackbarHostState() }

    // Debug aid: what the grid actually renders, versus what the
    // ViewModel emitted (mismatches localize stale-pipeline bugs).
    LaunchedEffect(cards) {
        EngineLog.d("HomeScreen", "grid sees ${cards.size} cards")
    }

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
                onAdd = onOpenPicker,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            )
        } else {
            CloneGrid(
                cards = cards,
                onAdd = onOpenPicker,
                onOpen = { viewModel.launch(it) },
                onManage = { manageTarget = it },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            )
        }
    }

    manageTarget?.let { card ->
        ManageDialog(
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
    // Icon tile AND label are one tap target — see PickerAppCard.
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onAdd)
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            border = BorderStroke(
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
    // Icon tile AND label are one tap/long-press target — see PickerAppCard.
    // (Tapping the app NAME under the tile must launch the clone.)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = { onOpen(card) },
                onLongClick = { onManage(card) }
            )
    ) {
        Box {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                tonalElevation = 1.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    val icon by appIconState(card.packageName)
                    if (icon != null) {
                        Image(
                            bitmap = icon!!,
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
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(18.dp),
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

/** Simple action dialog for long-press management. */
@Composable
private fun ManageDialog(
    card: CloneCard,
    onDismiss: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(24.dp)) {
                Text(card.displayName, style = MaterialTheme.typography.titleMedium)
                Text(
                    card.packageName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                TextButton(onClick = onRename) { Text("Rename") }
                TextButton(onClick = onDuplicate) { Text("Clone again") }
                TextButton(onClick = onDelete) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    }
}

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
