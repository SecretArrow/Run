package com.advancedvirtualspace.ui.screens.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.advancedvirtualspace.core.storage.StorageInspection
import com.advancedvirtualspace.core.util.Formatters
import com.advancedvirtualspace.data.database.InstanceState
import com.advancedvirtualspace.ui.viewmodel.OpResult

/**
 * Small shared Material3 building blocks used by several screens:
 * result dialogs, confirmation dialogs, storage inspection dialog and
 * state/health chips. No Snackbars or Toasts anywhere in the app.
 */

/** Outcome of an operation the user must acknowledge. */
@Composable
fun OpResultDialog(result: OpResult?, onDismiss: () -> Unit) {
    if (result == null) return
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(result.title) },
        text = {
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    imageVector = if (result.success) Icons.Default.CheckCircle else Icons.Default.Error,
                    contentDescription = null,
                    tint = if (result.success) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    }
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = result.message,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("OK") }
        }
    )
}

/** Confirmation for destructive operations (delete/purge/force stop/...). */
@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Text(message, style = MaterialTheme.typography.bodyMedium)
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(confirmLabel) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

/** Details of a storage integrity inspection. */
@Composable
fun StorageInspectionDialog(inspection: StorageInspection?, onDismiss: () -> Unit) {
    if (inspection == null) return
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Storage Inspection") },
        text = {
            ColumnDialogRows(
                rows = listOf(
                    "APK" to Formatters.bytes(inspection.apkBytes),
                    "Data" to Formatters.bytes(inspection.dataBytes),
                    "Native libs" to Formatters.bytes(inspection.nativeBytes),
                    "Total" to Formatters.bytes(inspection.totalBytes),
                    "Files" to inspection.fileCount.toString(),
                    "Integrity" to if (inspection.healthy) "Healthy" else "Problems found"
                ) + (if (inspection.problems.isEmpty()) emptyList() else
                    listOf("Problems" to inspection.problems.joinToString("; ")))
            )
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("OK") }
        }
    )
}

/** Simple two-column read-only rows inside a dialog. */
@Composable
fun ColumnDialogRows(rows: List<Pair<String, String>>) {
    Column(modifier = Modifier.fillMaxWidth()) {
        rows.forEach { (label, value) ->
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
                Spacer(Modifier.width(16.dp))
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (label == "Integrity" && value == "Problems found") {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    }
                )
            }
        }
    }
}

/** Chip color for an instance lifecycle state. */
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

/** Chip color for an instance health state (OK/WARN/ERROR/UNKNOWN). */
fun healthStateColor(health: String): Color = when (health.uppercase()) {
    "OK" -> Color(0xFF4CAF50)
    "WARN" -> Color(0xFFFF9800)
    "ERROR" -> Color(0xFFF44336)
    else -> Color(0xFF757575)
}

/** Compact colored chip used for state and health indicators. */
@Composable
fun StateChip(text: String, color: Color, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        color = color.copy(alpha = 0.16f),
        contentColor = color,
        shape = RoundedCornerShape(8.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
        )
    }
}

/** Availability dot + label row. */
@Composable
fun StatusDot(text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Surface(
            color = color,
            shape = RoundedCornerShape(2.dp),
            modifier = Modifier.size(8.dp)
        ) {}
        Spacer(Modifier.width(6.dp))
        Text(text = text, style = MaterialTheme.typography.bodySmall)
    }
}
