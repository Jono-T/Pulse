package com.example.ui.composer

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.*
import com.example.media.PhotoVaultManager
import com.example.ui.components.HardenedNotesEditText
import com.example.ui.components.LocalSuppressNextStopLock
import com.example.ui.components.PrivateCameraCaptureDialog
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import java.util.UUID
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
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
    onDismiss: () -> Unit,
    loadLastEntry: (suspend () -> EntryWithDetails?)? = null
) {
    val scope = rememberCoroutineScope()
    val isNew = initialDetails == null
    val entryId = remember(initialDetails) { initialDetails?.entry?.id ?: UUID.randomUUID().toString() }
    val initialDraft = remember(initialDetails) {
        initialDetails?.let { EntryDraft.fromExisting(it.entry, it.tags.map { t -> t.id }) }
            ?: EntryDraft.blank(System.currentTimeMillis())
    }
    var draft by remember(initialDetails) { mutableStateOf(initialDraft) }

    var existingPhotos by remember { mutableStateOf(initialDetails?.photos ?: emptyList()) }
    var newlyAddedPhotos by remember { mutableStateOf<List<PhotoAttachmentEntity>>(emptyList()) }
    var removedPhotos by remember { mutableStateOf<List<PhotoAttachmentEntity>>(emptyList()) }

    var lastEntry by remember { mutableStateOf<EntryWithDetails?>(null) }
    var appliedLast by remember { mutableStateOf(false) }
    LaunchedEffect(isNew) {
        if (isNew && loadLastEntry != null) lastEntry = runCatching { loadLastEntry() }.getOrNull()
    }

    var customTagInput by remember { mutableStateOf("") }
    var showPrivateCamera by remember { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    var showDiscardConfirm by remember { mutableStateOf(false) }
    var mediaBusy by remember { mutableStateOf(false) }
    var mediaError by remember { mutableStateOf<String?>(null) }
    val suppressNextStopLock = LocalSuppressNextStopLock.current

    val hasChanges = draft != initialDraft || newlyAddedPhotos.isNotEmpty() || removedPhotos.isNotEmpty()

    fun discardAndClose() {
        // Photos added in this session were already encrypted to disk; don't leave them orphaned.
        newlyAddedPhotos.forEach { photoVault.deleteEncryptedFiles(it) }
        newlyAddedPhotos = emptyList()
        onDismiss()
    }

    fun requestClose() {
        if (hasChanges) showDiscardConfirm = true else discardAndClose()
    }

    fun addCustomTag() {
        val name = customTagInput.trim()
        if (name.isEmpty()) return
        val existing = findTagByName(allTags, name)
        if (existing != null) {
            draft = draft.copy(tagIds = draft.tagIds + existing.id)
            customTagInput = ""
            return
        }
        scope.launch {
            val created = onCreateCustomTag(name)
            draft = draft.copy(tagIds = draft.tagIds + created.id)
            customTagInput = ""
        }
    }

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

    if (showDatePicker) {
        val todayUtc = remember { localDateAsUtcMidnight(System.currentTimeMillis()) }
        val dateState = rememberDatePickerState(
            initialSelectedDateMillis = localDateAsUtcMidnight(draft.timestampMillis),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean = utcTimeMillis <= todayUtc
            }
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    dateState.selectedDateMillis?.let { draft = draft.copy(timestampMillis = withDate(draft.timestampMillis, it)) }
                    showDatePicker = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { showDatePicker = false }) { Text("Cancel") } }
        ) {
            DatePicker(state = dateState)
        }
    }

    if (showTimePicker) {
        val cal = remember { Calendar.getInstance().apply { timeInMillis = draft.timestampMillis } }
        val context = LocalContext.current
        val timeState = rememberTimePickerState(
            initialHour = cal.get(Calendar.HOUR_OF_DAY),
            initialMinute = cal.get(Calendar.MINUTE),
            is24Hour = android.text.format.DateFormat.is24HourFormat(context)
        )
        AlertDialog(
            onDismissRequest = { showTimePicker = false },
            title = { Text("Time") },
            text = {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { TimePicker(state = timeState) }
            },
            confirmButton = {
                TextButton(onClick = {
                    draft = draft.copy(timestampMillis = withTime(draft.timestampMillis, timeState.hour, timeState.minute))
                    showTimePicker = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { showTimePicker = false }) { Text("Cancel") } }
        )
    }

    if (showDiscardConfirm) {
        AlertDialog(
            onDismissRequest = { showDiscardConfirm = false },
            title = { Text(if (isNew) "Discard this entry?" else "Discard your changes?") },
            text = { Text("What you've entered here won't be saved.") },
            confirmButton = {
                TextButton(onClick = {
                    showDiscardConfirm = false
                    discardAndClose()
                }) { Text("Discard", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { showDiscardConfirm = false }) { Text("Keep editing") } }
        )
    }

    Dialog(
        onDismissRequest = { requestClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                TopAppBar(
                    title = { Text(if (isNew) "New wellness entry" else "Edit entry") },
                    navigationIcon = {
                        IconButton(onClick = { requestClose() }) {
                            Icon(Icons.Default.Close, contentDescription = "Cancel")
                        }
                    },
                    actions = {
                        Button(
                            onClick = {
                                val entity = draft.toEntity(entryId, initialDetails?.entry?.createdAt, System.currentTimeMillis())
                                onSave(entity, draft.tagIds.toList(), newlyAddedPhotos, removedPhotos)
                            },
                            enabled = !mediaBusy,
                            modifier = Modifier.padding(end = 8.dp).testTag("save_entry_button")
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
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val last = lastEntry
                if (isNew && last != null) {
                    SameAsLastTimeCard(
                        last = last,
                        applied = appliedLast,
                        onApply = {
                            draft = draft.copyHabitsFrom(last.entry, last.tags.map { it.id }, allTags.map { it.id }.toSet())
                            appliedLast = true
                        }
                    )
                }

                // When
                SectionCard(title = "When") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { showDatePicker = true },
                            modifier = Modifier.weight(1.3f).heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.DateRange, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(friendlyDate(draft.timestampMillis), maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = { showTimePicker = true },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                        ) {
                            Text(DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(draft.timestampMillis)), maxLines = 1)
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AssistChip(
                            onClick = { draft = draft.copy(timestampMillis = System.currentTimeMillis()) },
                            label = { Text("Now") }
                        )
                        AssistChip(
                            onClick = { draft = draft.copy(timestampMillis = System.currentTimeMillis() - 3_600_000L) },
                            label = { Text("1 hr ago") }
                        )
                        AssistChip(
                            onClick = { draft = draft.copy(timestampMillis = System.currentTimeMillis() - 86_400_000L) },
                            label = { Text("Yesterday") }
                        )
                    }
                }

                // Context
                SectionCard(title = "Context") {
                    val options = buildList {
                        add("SOLO" to "Solo")
                        add("PARTNERED" to "Partnered")
                        add("OTHER" to "Other")
                        if (initialDraft.contextType == "EDGE_SESSION") add("EDGE_SESSION" to "Edge")
                    }
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        options.forEachIndexed { index, (key, label) ->
                            SegmentedButton(
                                selected = draft.contextType == key,
                                onClick = { draft = draft.copy(contextType = key) },
                                shape = SegmentedButtonDefaults.itemShape(index, options.size)
                            ) { Text(label, maxLines = 1) }
                        }
                    }
                }

                // Duration
                SectionCard(title = "Duration", trailing = {
                    Text(
                        formatDuration(draft.durationMinutes),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold
                    )
                }) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        EntryDraft.DURATION_PRESETS.forEach { m ->
                            FilterChip(
                                selected = draft.durationMinutes == m,
                                onClick = { draft = draft.copy(durationMinutes = m) },
                                label = { Text("$m min") }
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FilledTonalIconButton(
                            onClick = { draft = draft.copy(durationMinutes = (draft.durationMinutes - 1).coerceAtLeast(EntryDraft.MIN_DURATION)) },
                            modifier = Modifier.semantics { contentDescription = "One minute less" }
                        ) { Text("−", style = MaterialTheme.typography.titleLarge) }
                        Slider(
                            value = draft.durationMinutes.coerceIn(1, 120).toFloat(),
                            onValueChange = { draft = draft.copy(durationMinutes = it.roundToInt()) },
                            valueRange = 1f..120f,
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                        )
                        FilledTonalIconButton(
                            onClick = { draft = draft.copy(durationMinutes = (draft.durationMinutes + 1).coerceAtMost(EntryDraft.MAX_DURATION)) },
                            modifier = Modifier.semantics { contentDescription = "One minute more" }
                        ) { Text("+", style = MaterialTheme.typography.titleLarge) }
                    }
                }

                // How it felt
                SectionCard(title = "How it felt") {
                    RatingSelector(
                        label = "Mood",
                        value = draft.mood,
                        labels = MOOD_LABELS,
                        symbols = MOOD_FACES,
                        onChange = { draft = draft.copy(mood = it) }
                    )
                    RatingSelector(
                        label = "Energy",
                        value = draft.energy,
                        labels = ENERGY_LABELS,
                        symbols = null,
                        onChange = { draft = draft.copy(energy = it) }
                    )
                    RatingSelector(
                        label = "Intensity",
                        value = draft.intensity,
                        labels = INTENSITY_LABELS,
                        symbols = null,
                        onChange = { draft = draft.copy(intensity = it) }
                    )
                }

                // Tags
                SectionCard(
                    title = "Tags",
                    trailing = if (draft.tagIds.isNotEmpty()) {
                        { Text("${draft.tagIds.size} selected", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    } else null
                ) {
                    if (allTags.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(0.dp)
                        ) {
                            allTags.forEach { tag ->
                                val selected = tag.id in draft.tagIds
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        draft = draft.copy(tagIds = if (selected) draft.tagIds - tag.id else draft.tagIds + tag.id)
                                    },
                                    label = { Text(tag.name) }
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = customTagInput,
                            onValueChange = { customTagInput = it.take(32) },
                            label = { Text("New tag") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                capitalization = KeyboardCapitalization.Sentences,
                                autoCorrectEnabled = false,
                                imeAction = ImeAction.Done
                            ),
                            keyboardActions = KeyboardActions(onDone = { addCustomTag() }),
                            modifier = Modifier.weight(1f)
                        )
                        FilledTonalIconButton(
                            onClick = { addCustomTag() },
                            enabled = customTagInput.isNotBlank(),
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = "Add tag")
                        }
                    }
                }

                // Notes
                SectionCard(title = "Private notes", subtitle = "Encrypted. Your keyboard won't learn from what you type here.") {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceContainerHighest
                    ) {
                        HardenedNotesEditText(
                            value = draft.notes,
                            onValueChange = { draft = draft.copy(notes = it) },
                            hint = "How did it go? Anything you want to remember…",
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                // Photos
                SectionCard(title = "Photos", subtitle = "Encrypted and kept only in Pulse.") {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = {
                                suppressNextStopLock()
                                photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                            enabled = !mediaBusy,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                        ) {
                            Text("From gallery")
                        }
                        FilledTonalButton(
                            onClick = { showPrivateCamera = true },
                            enabled = !mediaBusy,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                        ) {
                            Text("Private camera")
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
                                Box(
                                    modifier = Modifier
                                        .size(84.dp)
                                        .clip(MaterialTheme.shapes.small)
                                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.small)
                                ) {
                                    if (thumb != null) {
                                        Image(
                                            bitmap = thumb!!,
                                            contentDescription = "Encrypted attachment",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                    FilledTonalIconButton(
                                        onClick = {
                                            if (photo in existingPhotos) {
                                                existingPhotos = existingPhotos - photo
                                                removedPhotos = removedPhotos + photo
                                            } else {
                                                newlyAddedPhotos = newlyAddedPhotos - photo
                                                photoVault.deleteEncryptedFiles(photo)
                                            }
                                        },
                                        modifier = Modifier.align(Alignment.TopEnd).padding(2.dp).size(28.dp)
                                    ) {
                                        Icon(Icons.Default.Close, contentDescription = "Remove photo", modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun SameAsLastTimeCard(last: EntryWithDetails, applied: Boolean, onApply: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (applied) "Filled in from your last entry" else "Same as last time?",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
                val e = last.entry
                Text(
                    "${contextLabel(e.contextType)} · ${formatDuration(e.durationMinutes)} · mood ${MOOD_LABELS[(e.moodRating - 1).coerceIn(0, 4)].lowercase()}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
            if (!applied) {
                TextButton(onClick = onApply) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Use it")
                }
            }
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    if (subtitle != null) {
                        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                trailing?.invoke()
            }
            content()
        }
    }
}

/** Five tappable choices with the chosen one's word shown, instead of a bare 1–5 slider. */
@Composable
private fun RatingSelector(
    label: String,
    value: Int,
    labels: List<String>,
    symbols: List<String>?,
    onChange: (Int) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(
                labels[(value - 1).coerceIn(0, labels.lastIndex)],
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for (level in 1..5) {
                val selected = level == value
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    border = if (selected) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .selectable(selected = selected, role = Role.RadioButton, onClick = { onChange(level) })
                        .semantics { contentDescription = "$label: ${labels[level - 1]}" }
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 10.dp)) {
                        Text(
                            symbols?.get(level - 1) ?: level.toString(),
                            style = if (symbols != null) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}

private fun friendlyDate(millis: Long): String {
    val today = localDateAsUtcMidnight(System.currentTimeMillis())
    val day = localDateAsUtcMidnight(millis)
    return when ((today - day) / 86_400_000L) {
        0L -> "Today"
        1L -> "Yesterday"
        else -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(millis))
    }
}

private fun formatDuration(minutes: Int): String =
    if (minutes < 60) "$minutes min" else "${minutes / 60} h${if (minutes % 60 != 0) " ${minutes % 60} min" else ""}"

private fun contextLabel(key: String): String = when (key) {
    "SOLO" -> "Solo"
    "PARTNERED" -> "Partnered"
    "EDGE_SESSION" -> "Edge"
    else -> "Other"
}
