package com.example.ui.insights

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.security.AiSettings

/**
 * Settings card for the opt-in Gemini pacing used by "Sync to audio". Off by default; the key
 * is stored encrypted under the vault key and the card spells out exactly what gets sent.
 */
@Composable
fun OnlinePacingCard(settings: AiSettings, onSave: (AiSettings) -> Unit) {
    var keyDraft by remember { mutableStateOf("") }
    var modelDraft by remember(settings.model) { mutableStateOf(settings.model) }
    val hasKey = settings.apiKey.isNotBlank()

    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Online AI pacing", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (settings.enabled) "On" else "Off",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (settings.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = settings.enabled,
                    onCheckedChange = { onSave(settings.copy(enabled = it)) },
                    modifier = Modifier.testTag("online_pacing_switch")
                )
            }
            Text(
                "When on, Sync to audio sends the track's transcript (text with rough loudness levels) to your pacing service (Gemini or your backup AI) so it can understand the scene and set the pace. " +
                    when (settings.transcribeMode) {
                        AiSettings.TRANSCRIBE_PHONE -> "Audio never leaves the phone."
                        AiSettings.TRANSCRIBE_GEMINI -> "The audio itself is also sent to your transcription service: a small re-encoded copy, without the file name. Gemini deletes its copy as soon as the transcript is back."
                        else -> "If the phone can't transcribe a track, the audio itself is also sent to your transcription service: a small re-encoded copy, without the file name. Gemini deletes its copy as soon as the transcript is back."
                    } +
                    " Journal entries and anything else in your vault never leave the phone. Connections go over HTTPS to the services you set up here only, and their own terms apply to what you send.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text("Who transcribes the audio", style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    AiSettings.TRANSCRIBE_AUTO to "Phone, then AI",
                    AiSettings.TRANSCRIBE_GEMINI to "Always AI",
                    AiSettings.TRANSCRIBE_PHONE to "Phone only"
                ).forEach { (mode, label) ->
                    FilterChip(
                        selected = settings.transcribeMode == mode,
                        onClick = { onSave(settings.copy(transcribeMode = mode)) },
                        label = { Text(label) }
                    )
                }
            }
            Text("Transcription service (tried first; the others set up are the backups)", style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    AiSettings.PROVIDER_GEMINI to "Gemini",
                    AiSettings.PROVIDER_DEEPGRAM to "Deepgram",
                    AiSettings.PROVIDER_BACKUP to "Backup AI"
                ).forEach { (p, label) ->
                    FilterChip(
                        selected = settings.transcribeProvider == p,
                        onClick = { onSave(settings.copy(transcribeProvider = p)) },
                        label = { Text(label) }
                    )
                }
            }
            Text("Scene pacing service", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(AiSettings.PROVIDER_GEMINI to "Gemini", AiSettings.PROVIDER_BACKUP to "Backup AI").forEach { (p, label) ->
                    FilterChip(
                        selected = settings.paceProvider == p,
                        onClick = { onSave(settings.copy(paceProvider = p)) },
                        label = { Text(label) }
                    )
                }
            }
            Text(
                "Services in use: " + listOfNotNull(
                    if (settings.isUsable) "Gemini" else null,
                    if (settings.deepgramUsable) "Deepgram" else null,
                    settings.backupHost?.takeIf { settings.backupChatUsable || settings.backupTranscribeUsable }
                ).joinToString().ifEmpty { "none yet, add a key below" },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.secondary
            )
            Text("Gemini", style = MaterialTheme.typography.labelLarge)
            Text(
                if (hasKey) "API key saved (ends ${settings.apiKey.takeLast(4)}), encrypted with your vault key." else "No API key yet. Create one in Google AI Studio and paste it here.",
                style = MaterialTheme.typography.labelMedium
            )
            OutlinedTextField(
                value = keyDraft,
                onValueChange = { keyDraft = it.trim() },
                label = { Text(if (hasKey) "Replace API key" else "Gemini API key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth().testTag("gemini_key_field")
            )
            OutlinedTextField(
                value = modelDraft,
                onValueChange = { modelDraft = it.trim() },
                label = { Text("Model") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        onSave(
                            settings.copy(
                                apiKey = keyDraft.ifBlank { settings.apiKey },
                                model = modelDraft.ifBlank { AiSettings.DEFAULT_MODEL }
                            )
                        )
                        keyDraft = ""
                    },
                    enabled = keyDraft.isNotBlank() || modelDraft != settings.model
                ) { Text("Save") }
                if (hasKey) {
                    OutlinedButton(onClick = { onSave(settings.copy(apiKey = "", enabled = false)); keyDraft = "" }) {
                        Text("Remove key")
                    }
                }
            }
        }
    }
}

/**
 * Saved track analyses: whether to keep them, and a list to delete one (so that track is
 * transcribed again next time) or all of them.
 */
@Composable
fun SavedAnalysesCard(
    settings: AiSettings,
    entries: List<com.example.security.AudioAnalysisCache.Entry>,
    onSave: (AiSettings) -> Unit,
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
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Saved audio analyses", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Keeps each track's transcript and pace plan, encrypted with your vault key, so the same file opens instantly and isn't sent again.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = settings.saveResults, onCheckedChange = { onSave(settings.copy(saveResults = it)) })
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
                            com.example.engine.AudioAnalysisRecord.SOURCE_GEMINI -> "Gemini transcript"
                            com.example.engine.AudioAnalysisRecord.SOURCE_BACKUP -> "Backup AI transcript"
                            com.example.engine.AudioAnalysisRecord.SOURCE_DEEPGRAM -> "Deepgram transcript"
                            com.example.engine.AudioAnalysisRecord.SOURCE_IMPORTED -> if (r.transcript.isEmpty()) "No transcript" else "Imported transcript"
                            else -> "Phone transcript"
                        }
                        val pace = r.pace?.let { " • pace by ${r.paceModel ?: "AI"}" } ?: ""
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

/**
 * Backup AI (or the main one, if chosen above): any OpenAI-compatible service, with its own key,
 * on the one https address typed here.
 */
@Composable
fun BackupAiCard(
    settings: AiSettings,
    onSave: (AiSettings) -> Unit,
    loadModels: suspend (baseUrl: String, apiKey: String) -> Result<List<String>> = { _, _ -> Result.success(emptyList()) }
) {
    var pickFor by remember { mutableStateOf<String?>(null) } // "chat" or "stt"
    var usePacingFirst by remember { mutableStateOf(true) }
    var baseUrl by remember(settings.backupBaseUrl) { mutableStateOf(settings.backupBaseUrl) }
    var keyDraft by remember { mutableStateOf("") }
    var chatModel by remember(settings.backupChatModel) { mutableStateOf(settings.backupChatModel) }
    var sttModel by remember(settings.backupTranscribeModel) { mutableStateOf(settings.backupTranscribeModel) }
    val hasKey = settings.backupApiKey.isNotBlank()
    val urlOk = baseUrl.isBlank() || AiSettings.validBackupHost(baseUrl) != null

    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Backup AI", style = MaterialTheme.typography.titleMedium)
            Text(
                "Any service with an OpenAI-compatible API, for transcription, scene pacing or both. Choose it as the main service above, or it steps in when the main one refuses or fails. It gets the same things Gemini would (the transcript, and the re-encoded audio if your transcription setting allows it), over HTTPS to the address below only. That service's own terms apply.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    BackupPreset("OpenRouter (free)", "https://openrouter.ai/api/v1", FREE_OPENROUTER_MODEL, ""),
                    BackupPreset("Groq (free tier)", "https://api.groq.com/openai/v1", "", "whisper-large-v3"),
                    BackupPreset("xAI", "https://api.x.ai/v1", "", ""),
                    BackupPreset("OpenAI", "https://api.openai.com/v1", "", "whisper-1")
                ).forEach { p ->
                    AssistChip(onClick = { baseUrl = p.url; chatModel = p.chat; sttModel = p.stt }, label = { Text(p.label) })
                }
            }
            Text(
                "Free option: OpenRouter's \"$FREE_OPENROUTER_MODEL\" picks a free model for each request. Make a free key at openrouter.ai, tap OpenRouter (free), paste the key and save. Free models have daily limits; when one is hit, Pulse falls back to phrases and voice.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary
            )
            OutlinedTextField(
                value = baseUrl,
                onValueChange = { baseUrl = it.trim() },
                label = { Text("Base URL (https)") },
                singleLine = true,
                isError = !urlOk,
                supportingText = { if (!urlOk) Text("Needs to be an https address with no port or password.") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                if (hasKey) "API key saved (ends ${settings.backupApiKey.takeLast(4)}), encrypted with your vault key." else "No backup API key yet.",
                style = MaterialTheme.typography.labelMedium
            )
            OutlinedTextField(
                value = keyDraft,
                onValueChange = { keyDraft = it.trim() },
                label = { Text(if (hasKey) "Replace API key" else "API key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = chatModel,
                onValueChange = { chatModel = it.trim() },
                label = { Text("Chat model for pacing (blank = don't use)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                trailingIcon = { TextButton(onClick = { pickFor = "chat" }) { Text("Choose") } },
                modifier = Modifier.fillMaxWidth()
            )
            if (chatModel.isNotBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = usePacingFirst, onCheckedChange = { usePacingFirst = it })
                    Text("Use it for scene pacing instead of Gemini", style = MaterialTheme.typography.bodyMedium)
                }
            }
            OutlinedTextField(
                value = sttModel,
                onValueChange = { sttModel = it.trim() },
                label = { Text("Transcription model (blank = don't use)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                trailingIcon = { TextButton(onClick = { pickFor = "stt" }) { Text("Choose") } },
                modifier = Modifier.fillMaxWidth()
            )
            pickFor?.let { target ->
                ModelPickerDialog(
                    baseUrl = baseUrl,
                    apiKey = keyDraft.ifBlank { settings.backupApiKey },
                    loadModels = loadModels,
                    onPick = { id -> if (target == "chat") chatModel = id else sttModel = id; pickFor = null },
                    onDismiss = { pickFor = null }
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        onSave(
                            settings.copy(
                                backupBaseUrl = baseUrl,
                                backupApiKey = keyDraft.ifBlank { settings.backupApiKey },
                                backupChatModel = chatModel,
                                backupTranscribeModel = sttModel,
                                paceProvider = if (chatModel.isNotBlank() && usePacingFirst) AiSettings.PROVIDER_BACKUP else settings.paceProvider
                            )
                        )
                        keyDraft = ""
                    },
                    enabled = urlOk
                ) { Text("Save") }
                if (hasKey || settings.backupBaseUrl.isNotBlank()) {
                    OutlinedButton(onClick = {
                        onSave(settings.copy(backupBaseUrl = "", backupApiKey = "", backupChatModel = "", backupTranscribeModel = ""))
                        keyDraft = ""
                    }) { Text("Remove backup") }
                }
            }
        }
    }
}

/** Deepgram key and model, for transcription. */
@Composable
fun DeepgramCard(settings: AiSettings, onSave: (AiSettings) -> Unit) {
    var keyDraft by remember { mutableStateOf("") }
    var model by remember(settings.deepgramModel) { mutableStateOf(settings.deepgramModel) }
    val hasKey = settings.deepgramApiKey.isNotBlank()
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Deepgram (transcription)", style = MaterialTheme.typography.titleMedium)
            Text(
                "Speech-to-text only. Gets the re-encoded audio copy at api.deepgram.com when it's your transcription service or a backup for it. Deepgram's terms apply.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                if (hasKey) "API key saved (ends ${settings.deepgramApiKey.takeLast(4)}), encrypted with your vault key." else "No Deepgram key yet.",
                style = MaterialTheme.typography.labelMedium
            )
            OutlinedTextField(
                value = keyDraft,
                onValueChange = { keyDraft = it.trim() },
                label = { Text(if (hasKey) "Replace API key" else "Deepgram API key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = model,
                onValueChange = { model = it.trim() },
                label = { Text("Model") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        onSave(settings.copy(
                            deepgramApiKey = keyDraft.ifBlank { settings.deepgramApiKey },
                            deepgramModel = model.ifBlank { AiSettings.DEFAULT_DEEPGRAM_MODEL }
                        ))
                        keyDraft = ""
                    },
                    enabled = keyDraft.isNotBlank() || model != settings.deepgramModel
                ) { Text("Save") }
                if (hasKey) {
                    OutlinedButton(onClick = { onSave(settings.copy(deepgramApiKey = "")); keyDraft = "" }) { Text("Remove key") }
                }
            }
        }
    }
}

private data class BackupPreset(val label: String, val url: String, val chat: String, val stt: String)

/** OpenRouter's router that sends each request to one of its free models. */
const val FREE_OPENROUTER_MODEL = "openrouter/free"

/** Lists the service's models (GET /models) with a search box and a "free only" filter. */
@Composable
private fun ModelPickerDialog(
    baseUrl: String,
    apiKey: String,
    loadModels: suspend (String, String) -> Result<List<String>>,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var models by remember { mutableStateOf<List<String>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var freeOnly by remember { mutableStateOf(baseUrl.contains("openrouter", ignoreCase = true)) }
    LaunchedEffect(baseUrl, apiKey) {
        loadModels(baseUrl, apiKey).onSuccess { models = it }.onFailure { error = it.message ?: "Couldn't load models." }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose a model") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    label = { Text("Search") }, modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = freeOnly, onCheckedChange = { freeOnly = it })
                    Text("Free models only (OpenRouter)", style = MaterialTheme.typography.bodyMedium)
                }
                val list = models
                when {
                    error != null -> Text(error!!, color = MaterialTheme.colorScheme.error)
                    list == null -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    else -> {
                        val shown = list.filter {
                            (!freeOnly || it.endsWith(":free") || it == FREE_OPENROUTER_MODEL) &&
                                (query.isBlank() || it.contains(query.trim(), ignoreCase = true))
                        }
                        if (shown.isEmpty()) Text("No models match.")
                        androidx.compose.foundation.lazy.LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                            items(shown.size) { i ->
                                TextButton(onClick = { onPick(shown[i]) }, modifier = Modifier.fillMaxWidth()) {
                                    Text(shown[i], modifier = Modifier.fillMaxWidth(), maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}
