package com.example.ui.insights

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Saved per-track pacing and analyses (encrypted with the vault key): export one, or delete one
 * or all of them.
 */
@Composable
fun SavedAnalysesCard(
    entries: List<com.example.security.AudioAnalysisCache.Entry>,
    onDelete: (String) -> Unit,
    onClearAll: () -> Unit,
    onExport: (String, android.net.Uri) -> Unit = { _, _ -> }
) {
    var pendingExport by remember { mutableStateOf<String?>(null) }
    val suppressNextStopLock = com.example.ui.components.LocalSuppressNextStopLock.current
    val exporter = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val id = pendingExport
        if (uri != null && id != null) onExport(id, uri)
        pendingExport = null
    }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Saved audio pacing", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Each track's pacing and analysis is kept on this phone, encrypted with your vault key, so the same audio file opens instantly next time.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (entries.isEmpty()) {
                Text("Nothing saved yet.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            entries.forEach { e ->
                val r = e.record
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(r.trackName, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                        val mins = r.durationMillis / 60_000
                        val secs = (r.durationMillis / 1000) % 60
                        val by = when (r.transcriptSource) {
                            com.example.engine.AudioAnalysisRecord.SOURCE_GEMINI,
                            com.example.engine.AudioAnalysisRecord.SOURCE_BACKUP,
                            com.example.engine.AudioAnalysisRecord.SOURCE_DEEPGRAM -> "Older AI transcript"
                            com.example.engine.AudioAnalysisRecord.SOURCE_IMPORTED -> if (r.transcript.isEmpty()) "No transcript" else "Imported transcript"
                            else -> "Phone transcript"
                        }
                        val pace = r.pace?.let { " • pacing included" } ?: ""
                        Text(
                            "%d:%02d • %s%s".format(mins, secs, by, pace),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = {
                        pendingExport = e.id
                        suppressNextStopLock()
                        exporter.launch(r.trackName.substringBeforeLast('.') + "-analysis.json")
                    }) { Text("Export") }
                    TextButton(onClick = { onDelete(e.id) }) { Text("Delete") }
                }
            }
            if (entries.size > 1) {
                OutlinedButton(onClick = onClearAll) { Text("Delete all") }
            }
        }
    }
}

