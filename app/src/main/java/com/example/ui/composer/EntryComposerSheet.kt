package com.example.ui.composer

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.*
import com.example.media.PhotoVaultManager
import com.example.ui.components.HardenedNotesEditText
import com.example.ui.components.LocalSuppressNextStopLock
import com.example.ui.components.PrivateCameraCaptureDialog
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EntryComposerDialog(
    initialDetails: EntryWithDetails?,
    allTags: List<TagEntity>,
    photoVault: PhotoVaultManager,
    onCreateCustomTag: suspend (String) -> TagEntity,
    onSave: (
        entry: PulseEntryEntity,
        tagIds: List<String>,
        newPhotos: List<PhotoAttachmentEntity>,
        removedPhotos: List<PhotoAttachmentEntity>
    ) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val entryId = remember(initialDetails) { initialDetails?.entry?.id ?: UUID.randomUUID().toString() }
    var timestampMillis by remember { mutableStateOf(initialDetails?.entry?.timestampMillis ?: System.currentTimeMillis()) }
    var contextType by remember { mutableStateOf(initialDetails?.entry?.contextType ?: "SOLO") }
    var durationMin by remember { mutableIntStateOf(initialDetails?.entry?.durationMinutes ?: 15) }
    var intensity by remember { mutableIntStateOf(initialDetails?.entry?.intensityScore ?: 3) }
    var mood by remember { mutableIntStateOf(initialDetails?.entry?.moodRating ?: 4) }
    var energy by remember { mutableIntStateOf(initialDetails?.entry?.energyLevel ?: 4) }
    var notes by remember { mutableStateOf(initialDetails?.entry?.notes ?: "") }
    var selectedTagIds by remember { mutableStateOf(initialDetails?.tags?.map { it.id }?.toSet() ?: emptySet()) }

    var existingPhotos by remember { mutableStateOf(initialDetails?.photos ?: emptyList()) }
    var newlyAddedPhotos by remember { mutableStateOf<List<PhotoAttachmentEntity>>(emptyList()) }
    var removedPhotos by remember { mutableStateOf<List<PhotoAttachmentEntity>>(emptyList()) }

    var customTagInput by remember { mutableStateOf("") }
    var showPrivateCamera by remember { mutableStateOf(false) }
    var mediaBusy by remember { mutableStateOf(false) }
    var mediaError by remember { mutableStateOf<String?>(null) }
    val suppressNextStopLock = LocalSuppressNextStopLock.current

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                mediaBusy = true
                mediaError = null
                runCatching { photoVault.ingestFromUri(entryId, uri) }
                    .onSuccess { newlyAddedPhotos = newlyAddedPhotos + it }
                    .onFailure { mediaError = it.message ?: "Failed to encrypt photo" }
                mediaBusy = false
            }
        }
    }

    if (showPrivateCamera) {
        PrivateCameraCaptureDialog(
            onCapturedBytes = { bytes ->
                showPrivateCamera = false
                scope.launch {
                    mediaBusy = true
                    mediaError = null
                    runCatching { photoVault.ingestRawImageBytes(entryId, bytes) }
                        .onSuccess { newlyAddedPhotos = newlyAddedPhotos + it }
                        .onFailure { mediaError = it.message ?: "Failed to encrypt capture" }
                    bytes.fill(0)
                    mediaBusy = false
                }
            },
            onDismiss = { showPrivateCamera = false }
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(if (initialDetails == null) "New Wellness Entry" else "Edit Entry") },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "Cancel")
                        }
                    },
                    actions = {
                        TextButton(
                            onClick = {
                                val now = System.currentTimeMillis()
                                val entity = PulseEntryEntity(
                                    id = entryId,
                                    timestampMillis = timestampMillis,
                                    durationMinutes = durationMin,
                                    intensityScore = intensity,
                                    moodRating = mood,
                                    energyLevel = energy,
                                    contextType = contextType,
                                    notes = notes,
                                    createdAt = initialDetails?.entry?.createdAt ?: now,
                                    updatedAt = now
                                )
                                onSave(entity, selectedTagIds.toList(), newlyAddedPhotos, removedPhotos)
                            },
                            modifier = Modifier.testTag("save_entry_button")
                        ) {
                            Text("Save")
                        }
                    }
                )
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text("Timing & Context", style = MaterialTheme.typography.titleMedium)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = false,
                        onClick = { timestampMillis = System.currentTimeMillis() },
                        label = { Text("Now") }
                    )
                    FilterChip(
                        selected = false,
                        onClick = { timestampMillis -= 3_600_000L },
                        label = { Text("-1 hr") }
                    )
                    FilterChip(
                        selected = false,
                        onClick = { timestampMillis -= 86_400_000L },
                        label = { Text("-1 day") }
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("SOLO" to "Solo", "PARTNERED" to "Partnered", "OTHER" to "Other").forEach { (key, label) ->
                        FilterChip(
                            selected = contextType == key,
                            onClick = { contextType = key },
                            label = { Text(label) }
                        )
                    }
                }

                SliderMetricRow("Duration", "$durationMin min", durationMin.toFloat(), 1f..90f) { durationMin = it.roundToInt() }
                SliderMetricRow("Intensity / Volume", "$intensity / 5", intensity.toFloat(), 1f..5f) { intensity = it.roundToInt() }
                SliderMetricRow("Mood", "$mood / 5", mood.toFloat(), 1f..5f) { mood = it.roundToInt() }
                SliderMetricRow("Energy", "$energy / 5", energy.toFloat(), 1f..5f) { energy = it.roundToInt() }

                Text("Tags", style = MaterialTheme.typography.titleMedium)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    allTags.forEach { tag ->
                        val selected = tag.id in selectedTagIds
                        FilterChip(
                            selected = selected,
                            onClick = {
                                selectedTagIds = if (selected) selectedTagIds - tag.id else selectedTagIds + tag.id
                            },
                            label = { Text(tag.name) }
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = customTagInput,
                        onValueChange = { customTagInput = it },
                        label = { Text("Custom tag") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            val name = customTagInput.trim()
                            if (name.isNotEmpty()) {
                                scope.launch {
                                    val created = onCreateCustomTag(name)
                                    selectedTagIds = selectedTagIds + created.id
                                    customTagInput = ""
                                }
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "Add tag")
                    }
                }

                Text("Private Encrypted Notes (No Keyboard Learning)", style = MaterialTheme.typography.titleMedium)
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    HardenedNotesEditText(
                        value = notes,
                        onValueChange = { notes = it },
                        hint = "Add private reflections…",
                        modifier = Modifier.padding(12.dp)
                    )
                }

                Text("Encrypted Photo Vault", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = {
                            suppressNextStopLock()
                            photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                        enabled = !mediaBusy,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) {
                        Text("Photo Picker")
                    }
                    Button(
                        onClick = { showPrivateCamera = true },
                        enabled = !mediaBusy,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) {
                        Text("Private Camera")
                    }
                }
                if (mediaBusy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                if (mediaError != null) Text(mediaError!!, color = MaterialTheme.colorScheme.error)

                val allPhotos = existingPhotos + newlyAddedPhotos
                if (allPhotos.isNotEmpty()) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        allPhotos.forEach { photo ->
                            var thumb by remember(photo.id) { mutableStateOf<ImageBitmap?>(null) }
                            LaunchedEffect(photo.id) {
                                thumb = photoVault.loadThumbnail(photo.id, photo.entryId, photo.encryptedThumbName, photo.wrappedDataKey)
                            }
                            Box(modifier = Modifier.size(84.dp)) {
                                if (thumb != null) {
                                    Image(
                                        bitmap = thumb!!,
                                        contentDescription = "Encrypted attachment",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize().clip(MaterialTheme.shapes.small)
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        if (photo in existingPhotos) {
                                            existingPhotos = existingPhotos - photo
                                            removedPhotos = removedPhotos + photo
                                        } else {
                                            newlyAddedPhotos = newlyAddedPhotos - photo
                                            photoVault.deleteEncryptedFiles(photo)
                                        }
                                    },
                                    modifier = Modifier.align(Alignment.TopEnd)
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "Remove photo", tint = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SliderMetricRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit
) {
    Column {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(valueText, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}
