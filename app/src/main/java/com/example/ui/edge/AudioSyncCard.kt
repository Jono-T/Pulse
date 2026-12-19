package com.example.ui.edge

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.FontFamily
import com.example.engine.AnalysisFile
import com.example.ui.components.copySensitiveTextToClipboard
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
    onPick: (Uri, String) -> Unit,
    onClear: () -> Unit,
    onStart: () -> Unit,
    onRedo: () -> Unit = {},
    onImport: (file: Uri, track: Uri?, trackName: String?) -> Unit = { _, _, _ -> },
    onExport: (Uri) -> Unit = {},
    onImportText: (text: String, track: Uri?, trackName: String?) -> Unit = { _, _, _ -> },
    onSaveEditedPacing: (List<com.example.engine.AiPaceSegment>) -> Unit = {},
    onPreviewAt: (Long) -> Unit = {},
    onPausePreview: () -> Unit = {},
    previewPosition: () -> Long? = { null },
    onPreviewPace: (bpm: Int, isRelease: Boolean, enabled: Boolean) -> Unit = { _, _, _ -> },
    onStopPreviewPace: () -> Unit = {},
    onUseInOrgasmMode: () -> Unit = {}
) {
    var showEditor by remember { mutableStateOf(false) }
    // Track picked for "Use my own pacing" (null = the current track), and whether the paste dialog is open.
    var ownTrack by remember { mutableStateOf<Pair<Uri, String>?>(null) }
    var pickingOwn by remember { mutableStateOf(false) }
    var showPacingDialog by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val suppressNextStopLock = LocalSuppressNextStopLock.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val name = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull() ?: "Audio track"
            if (pickingOwn) {
                ownTrack = uri to name
                showPacingDialog = true
            } else {
                onPick(uri, name)
            }
        }
        pickingOwn = false
    }
    var showFormat by remember { mutableStateOf(false) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            onImport(uri, ownTrack?.first, ownTrack?.second)
            showPacingDialog = false
            ownTrack = null
        }
    }
    if (showPacingDialog) {
        PacingInputDialog(
            trackName = ownTrack?.second ?: (state as? AudioSyncUiState.Ready)?.trackName,
            onDismiss = { showPacingDialog = false; ownTrack = null },
            onChooseFile = {
                suppressNextStopLock()
                importer.launch(arrayOf("application/json", "text/plain", "text/csv", "text/comma-separated-values", "application/x-subrip", "text/vtt", "application/octet-stream"))
            },
            onShowFormat = { showFormat = true },
            onSubmit = { text ->
                onImportText(text, ownTrack?.first, ownTrack?.second)
                showPacingDialog = false
                ownTrack = null
            }
        )
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> if (uri != null) onExport(uri) }
    if (showFormat) AnalysisFormatDialog(onDismiss = { showFormat = false })
    val launchPicker = {
        suppressNextStopLock()
        picker.launch(arrayOf("audio/*"))
    }

    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Sync to audio", style = MaterialTheme.typography.titleMedium)
            when (state) {
                AudioSyncUiState.Idle -> {
                    Text(
                        "Pick a track and Pulse paces the session to the voice's loudness, speed and pauses, all on the phone. Or bring your own pacing for it.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(onClick = launchPicker, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("pick_audio_button")) {
                        Text("Choose audio file")
                    }
                    OutlinedButton(
                        onClick = {
                            pickingOwn = true
                            suppressNextStopLock()
                            picker.launch(arrayOf("audio/*"))
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text("Use my own pacing") }
                    Text(
                        "Pick the audio, then paste your pacing or choose its file. It's saved with that audio, so next time just choose the audio file and it loads instantly.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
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
                            "imported" -> "Your own pacing"
                            null -> null
                            else -> "Saved transcript"
                        },
                        if (state.fromSaved) "loaded from saved" else null
                    ).joinToString(" • ")
                    if (origin.isNotEmpty()) {
                        Text(origin, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    state.fallbackReason?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    PacePreview(state.paceCurve, state.durationMillis)
                    OutlinedButton(
                        onClick = { showEditor = true },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("edit_pacing_button")
                    ) { Text("Edit pacing") }
                    if (showEditor) {
                        PacingEditorDialog(
                            trackName = state.trackName,
                            durationMillis = state.durationMillis,
                            ownPace = state.ownPace,
                            steps = state.steps.map { it.step },
                            onSave = onSaveEditedPacing,
                            onDismiss = { showEditor = false },
                            onPlayFrom = onPreviewAt,
                            onPausePlayback = onPausePreview,
                            playbackPosition = previewPosition,
                            onPreviewPace = onPreviewPace,
                            onStopPreviewPace = onStopPreviewPace
                        )
                    }
                    Button(onClick = onStart, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("start_audio_sync_button")) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Start synced session")
                    }
                    FilledTonalButton(
                        onClick = onUseInOrgasmMode,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("use_in_orgasm_mode_button")
                    ) {
                        Text("Use in Orgasm Mode")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = launchPicker) { Text("Change track") }
                        TextButton(onClick = onRedo) { Text("Redo analysis") }
                        TextButton(onClick = onClear) { Text("Clear") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { ownTrack = null; showPacingDialog = true }) { Text("Import pacing") }
                        TextButton(onClick = {
                            suppressNextStopLock()
                            exporter.launch(state.trackName.substringBeforeLast('.') + "-analysis.json")
                        }) { Text("Export") }
                        TextButton(onClick = { showFormat = true }) { Text("File format") }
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

/** Explains the import file format and offers a ready-made prompt to use with any chat tool you like. */
@Composable
private fun AnalysisFormatDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Analysis file format") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Upload your own pacing (and/or a transcript) for the track you've picked with Import pacing. Pulse reads:",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text("• A pacing spreadsheet (.csv), one row per part:\n   start, end, phase, intensity or bpm, note\n   e.g. 0:45, 1:00, rest, 0, told to stop\n• Pulse JSON (below), from Export or made by you or an AI\n• Subtitle files (.srt or .vtt), used as the transcript", style = MaterialTheme.typography.bodyMedium)
                Text(
                    FORMAT_EXAMPLE,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                )
                Text(
                    "Times are seconds (12.5) or m:ss (1:23.5). phase is build (keep going), rest (stop), hold (stay still at the edge) or release (final climb / peak). intensity runs from 0 (slowest) to 1 (fastest), or give bpm (45 to 150) instead. Parts of the track the pace plan doesn't cover follow the voice. With only a transcript, Pulse plans the pace from it as usual.",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Exported files aren't encrypted, so keep them somewhere private.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { copySensitiveTextToClipboard(context, "Pulse pacing prompt", AnalysisFile.AI_PROMPT) }) { Text("Copy prompt") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

private const val FORMAT_EXAMPLE = """{
  "format": "pulse-audio-analysis",
  "version": 1,
  "transcript": [
    { "start": "0:00", "end": "0:04.2",
      "text": "Take it slow." }
  ],
  "pace": [
    { "start": "0:00", "end": "0:45",
      "phase": "build", "intensity": 0.3,
      "note": "slow tease" },
    { "start": "0:45", "end": "1:00",
      "phase": "rest", "note": "told to stop" },
    { "start": "1:00", "end": "1:30",
      "phase": "build", "bpm": 120 }
  ]
}"""

/** Paste pacing (Pulse JSON or CSV) or choose a file, for [trackName]. */
@Composable
private fun PacingInputDialog(
    trackName: String?,
    onDismiss: () -> Unit,
    onChooseFile: () -> Unit,
    onShowFormat: () -> Unit,
    onSubmit: (String) -> Unit
) {
    val context = LocalContext.current
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Your pacing") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                trackName?.let { Text("For: $it", style = MaterialTheme.typography.labelMedium, maxLines = 1) }
                Text(
                    "Paste your pacing JSON (or a pacing CSV). Pulse uses it exactly as given, with no analysis.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Paste here") },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp, max = 260.dp)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = {
                        val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.let { text = it.toString() }
                    }) { Text("Paste") }
                    TextButton(onClick = onChooseFile) { Text("Choose file") }
                    TextButton(onClick = onShowFormat) { Text("Format") }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSubmit(text) }, enabled = text.isNotBlank()) { Text("Use this pacing") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
