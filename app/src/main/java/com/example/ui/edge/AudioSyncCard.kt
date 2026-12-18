package com.example.ui.edge

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.engine.AudioKind
import com.example.ui.components.LocalSuppressNextStopLock

/**
 * "Sync to audio" on the Train tab: pick a track, Pulse analyses it ahead of time, then the
 * session plays it and follows the pace it planned.
 */
@Composable
fun AudioSyncCard(
    state: AudioSyncUiState,
    onlineAiOn: Boolean,
    onPick: (Uri, String) -> Unit,
    onClear: () -> Unit,
    onStart: () -> Unit,
    onRedo: () -> Unit = {}
) {
    val context = LocalContext.current
    val suppressNextStopLock = LocalSuppressNextStopLock.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val name = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull() ?: "Audio track"
            onPick(uri, name)
        }
    }
    val launchPicker = {
        suppressNextStopLock()
        picker.launch(arrayOf("audio/*"))
    }

    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Sync to audio", style = MaterialTheme.typography.titleMedium)
            when (state) {
                AudioSyncUiState.Idle -> {
                    Text(
                        if (onlineAiOn) {
                            "Pick a track. Pulse listens to the voice, transcribes it, and asks the AI what's happening, then paces the session to match."
                        } else {
                            "Pick a track. Pulse listens to the voice and transcribes it on the phone, then paces the session to the words and tone. Turn on online pacing in Settings for scene-aware pacing."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(onClick = launchPicker, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("pick_audio_button")) {
                        Text("Choose audio file")
                    }
                }
                is AudioSyncUiState.Working -> {
                    Text(state.stage, style = MaterialTheme.typography.bodyMedium)
                    val p = state.progress
                    if (p != null) {
                        LinearProgressIndicator(progress = { p.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    TextButton(onClick = onClear) { Text("Cancel") }
                }
                is AudioSyncUiState.Error -> {
                    Text(state.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    OutlinedButton(onClick = launchPicker, modifier = Modifier.fillMaxWidth()) { Text("Choose another file") }
                }
                is AudioSyncUiState.Ready -> {
                    Text(state.trackName, style = MaterialTheme.typography.bodyLarge)
                    val mins = state.durationMillis / 60_000
                    val secs = (state.durationMillis / 1000) % 60
                    val kind = if (state.kind == AudioKind.SPEECH) "Voice" else "Music"
                    val cues = if (state.cueCount > 0) " • ${state.cueCount} spoken cues" else ""
                    Text(
                        "%d:%02d • %s • Pace from %s%s".format(mins, secs, kind, state.source, cues),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    val origin = listOfNotNull(
                        when (state.transcriptBy) {
                            "gemini" -> "Transcribed by Gemini"
                            "phone" -> "Transcribed on the phone"
                            "backup" -> "Transcribed by the backup AI"
                            "deepgram" -> "Transcribed by Deepgram"
                            else -> null
                        },
                        if (state.fromSaved) "saved result, nothing re-sent" else null
                    ).joinToString(" • ")
                    if (origin.isNotEmpty()) {
                        Text(origin, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    state.fallbackReason?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    PacePreview(state.paceCurve, state.durationMillis)
                    Button(onClick = onStart, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("start_audio_sync_button")) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Start synced session")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = launchPicker) { Text("Change track") }
                        TextButton(onClick = onRedo) { Text("Redo analysis") }
                        TextButton(onClick = onClear) { Text("Clear") }
                    }
                }
            }
        }
    }
}

/** A small step graph of the planned pace over the track, so it's clear what Pulse decided. */
@Composable
private fun PacePreview(curve: List<Pair<Long, Float>>, durationMillis: Long) {
    if (curve.isEmpty() || durationMillis <= 0) return
    val line = MaterialTheme.colorScheme.primary
    val base = MaterialTheme.colorScheme.outlineVariant
    Canvas(modifier = Modifier.fillMaxWidth().height(56.dp)) {
        val w = size.width
        val h = size.height
        drawLine(base, Offset(0f, h - 1f), Offset(w, h - 1f), strokeWidth = 2f)
        val path = Path()
        curve.forEachIndexed { i, (t, v) ->
            val x = w * t / durationMillis
            val y = h - 4f - (h - 8f) * v
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            val nextT = curve.getOrNull(i + 1)?.first ?: durationMillis
            path.lineTo(w * nextT / durationMillis, y)
        }
        drawPath(path, line, style = Stroke(width = 4f))
    }
}
