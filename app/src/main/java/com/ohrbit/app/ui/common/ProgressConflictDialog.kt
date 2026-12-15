package com.ohrbit.app.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ohrbit.app.data.ConflictChoice
import com.ohrbit.app.data.ProgressConflict
import com.ohrbit.app.data.ProgressMerge
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val conflictTimeFormat = DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.getDefault())

private fun formatConflictPosition(chapter: String?, globalMs: Long): String {
    val clock = formatClock(globalMs)
    return if (chapter.isNullOrBlank()) clock else "$chapter · $clock"
}

private fun formatConflictTime(epochMs: Long): String? {
    if (epochMs <= 0L) return null
    return runCatching {
        Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(conflictTimeFormat)
    }.getOrNull()
}

@Composable
fun ProgressConflictDialog(
    conflict: ProgressConflict,
    providerLabel: String,
    onChoose: (ConflictChoice) -> Unit,
    onDismiss: () -> Unit,
) {
    val localTime = formatConflictTime(conflict.local.capturedAt)
    val serverTime = formatConflictTime(ProgressMerge.parseInstant(conflict.server.capturedAt))

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Different playback positions") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (conflict.bookTitle.isNotBlank()) {
                    Text(
                        conflict.bookTitle,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ConflictOptionCard(
                    label = "This device",
                    position = formatConflictPosition(conflict.localChapter, conflict.local.globalMs),
                    timestamp = localTime,
                    onClick = { onChoose(ConflictChoice.Local) },
                )
                ConflictOptionCard(
                    label = providerLabel,
                    position = formatConflictPosition(conflict.serverChapter, conflict.serverGlobalMs),
                    timestamp = serverTime,
                    onClick = { onChoose(ConflictChoice.Server) },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onChoose(ConflictChoice.Server) }) {
                Text("Use $providerLabel")
            }
        },
        dismissButton = {
            TextButton(onClick = { onChoose(ConflictChoice.Local) }) {
                Text("Keep this device")
            }
        },
    )
}

@Composable
private fun ConflictOptionCard(
    label: String,
    position: String,
    timestamp: String?,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            Text(position, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (timestamp != null) {
                Text(timestamp, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
