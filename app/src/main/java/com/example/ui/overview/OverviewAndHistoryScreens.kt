package com.example.ui.overview

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.paging.compose.LazyPagingItems
import com.example.data.*
import com.example.engine.SessionCheckpoint
import com.example.media.PhotoVaultManager
import com.example.ui.components.copySensitiveTextToClipboard
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Composable
fun OverviewScreen(
    dailyRollups: List<DailyRollupEntity>,
    pinnedRoutines: List<RoutineTemplateEntity>,
    activeChallenge: ChallengeEntity?,
    quests: List<QuestEntity>,
    settings: VaultFeatureSettingsEntity,
    recoveryCodeBanner: String?,
    promptExportBanner: Boolean,
    pendingCheckpoint: SessionCheckpoint?,
    onDismissRecoveryBanner: () -> Unit,
    onGoToExport: () -> Unit,
    onResumeCheckpoint: (SessionCheckpoint) -> Unit,
    onDiscardCheckpoint: () -> Unit,
    onStartPinnedRoutine: (RoutineTemplateEntity) -> Unit,
    onOpenComposer: () -> Unit,
    onLockNow: () -> Unit
) {
    val context = LocalContext.current
    val activeDays = remember(dailyRollups) { dailyRollups.filter { it.entryCount > 0 }.map { it.dayKey }.toSet() }
    val totalEntries = remember(dailyRollups) { dailyRollups.sumOf { it.entryCount } }
    val streak = remember(dailyRollups, settings.allowRestDaysInStreak) {
        computePracticeStreak(dailyRollups, settings.allowRestDaysInStreak)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("Pulse Vault", style = MaterialTheme.typography.headlineMedium)
                    Text(
                        "Offline • SQLCipher Encrypted",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                IconButton(
                    onClick = onLockNow,
                    modifier = Modifier.testTag("lock_now_button")
                ) {
                    Icon(Icons.Default.Lock, contentDescription = "Lock vault immediately")
                }
            }
        }

        if (recoveryCodeBanner != null) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Save Your Recovery Code Offline", style = MaterialTheme.typography.titleMedium)
                        Text(
                            recoveryCodeBanner,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            "If you enroll a new fingerprint or change your device PIN, Android Keystore invalidates the hardware key. Only this code restores access.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                copySensitiveTextToClipboard(context, "Pulse Recovery Code", recoveryCodeBanner)
                            }) {
                                Text("Copy (Sensitive)")
                            }
                            Button(onClick = onDismissRecoveryBanner) {
                                Text("Saved")
                            }
                        }
                    }
                }
            }
        }

        if (promptExportBanner) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondary.copy(alpha = 0.16f))
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Vault Recovered", style = MaterialTheme.typography.titleMedium)
                            Text("Recommended: create a fresh .pulsevault export backup.", style = MaterialTheme.typography.bodyMedium)
                        }
                        TextButton(onClick = onGoToExport) { Text("Export") }
                    }
                }
            }
        }

        if (pendingCheckpoint != null && !settings.isEdgeModeHidden) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Interrupted Session Found", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${pendingCheckpoint.mode} • ${pendingCheckpoint.edgeCount} edges • ${(pendingCheckpoint.accumulatedActiveMillis / 60000)}m elapsed",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(onClick = { onResumeCheckpoint(pendingCheckpoint) }) { Text("Resume") }
                            OutlinedButton(onClick = onDiscardCheckpoint) { Text("Save as Ended") }
                        }
                    }
                }
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MetricTile(
                    label = "Total Entries",
                    value = "$totalEntries",
                    modifier = Modifier.weight(1f)
                )
                MetricTile(
                    label = if (settings.allowRestDaysInStreak) "Rhythm Streak" else "Daily Streak",
                    value = "${streak}d",
                    modifier = Modifier.weight(1f)
                )
                if (!settings.isEdgeModeHidden) {
                    val totalEdges = dailyRollups.sumOf { it.totalEdges }
                    MetricTile(
                        label = "Total Edges",
                        value = "$totalEdges",
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        item {
            MonthlyCadenceHeatmap(activeDays = activeDays)
        }

        if (!settings.isEdgeModeHidden && pinnedRoutines.isNotEmpty()) {
            item {
                Text("Pinned Quick-Start Routines", style = MaterialTheme.typography.titleMedium)
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    pinnedRoutines.take(3).forEach { routine ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onStartPinnedRoutine(routine) },
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(routine.name, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        routine.description,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Icon(Icons.Default.PlayArrow, contentDescription = "Start ${routine.name}", tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }

        if (!settings.isEdgeModeHidden && activeChallenge != null) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Active Challenge: ${activeChallenge.title}", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${activeChallenge.completedSessions}/${activeChallenge.targetSessions} sessions • Current finish odds ${activeChallenge.currentOdds}%",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary
                        )
                        LinearProgressIndicator(
                            progress = {
                                (activeChallenge.completedSessions.toFloat() / activeChallenge.targetSessions.coerceAtLeast(1)).coerceIn(0f, 1f)
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }

        if (!settings.isEdgeModeHidden && quests.isNotEmpty()) {
            item {
                Text("Weekly Quests", style = MaterialTheme.typography.titleMedium)
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        quests.forEach { q ->
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(q.title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                    Text(
                                        "${q.progressCount}/${q.targetCount}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (q.completedAt != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                LinearProgressIndicator(
                                    progress = { (q.progressCount.toFloat() / q.targetCount.coerceAtLeast(1)).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            OutlinedButton(
                onClick = onOpenComposer,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Icon(Icons.Default.Add, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Log Wellness Entry")
            }
        }
    }
}

@Composable
private fun MetricTile(label: String, value: String, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        // Three tiles share a row, so the number shrinks on narrow phones instead of wrapping.
        BoxWithConstraints(modifier = Modifier.padding(14.dp)) {
            val valueStyle = when {
                maxWidth < 90.dp -> MaterialTheme.typography.headlineMedium
                maxWidth < 140.dp -> MaterialTheme.typography.headlineLarge
                else -> MaterialTheme.typography.displayMedium
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(value, style = valueStyle, color = MaterialTheme.colorScheme.primary, maxLines = 1)
                Text(
                    label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2
                )
            }
        }
    }
}

@Composable
private fun MonthlyCadenceHeatmap(activeDays: Set<String>) {
    val daysList = remember {
        val cal = Calendar.getInstance()
        (27 downTo 0).map { offset ->
            val c = (cal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -offset) }
            SeedData.currentDayKey(c.timeInMillis) to c.get(Calendar.DAY_OF_MONTH)
        }
    }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("28-Day Cadence Heatmap", style = MaterialTheme.typography.titleMedium)
            for (row in 0 until 4) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    for (col in 0 until 7) {
                        val (dayKey, dayNum) = daysList[row * 7 + col]
                        val active = dayKey in activeDays
                        // Cells share the row width so the grid fits any phone width.
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(34.dp)
                                .clip(MaterialTheme.shapes.small)
                                .background(
                                    if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
                                    else MaterialTheme.colorScheme.surfaceVariant
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                "$dayNum",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun HistoryScreen(
    pagingItems: LazyPagingItems<EntrySummaryProjection>,
    tags: List<TagEntity>,
    searchQuery: String,
    selectedTagId: String?,
    selectedContext: String?,
    isEdgeModeHidden: Boolean,
    photoVault: PhotoVaultManager,
    onSearchChange: (String) -> Unit,
    onTagSelect: (String?) -> Unit,
    onContextSelect: (String?) -> Unit,
    onOpenEntryDetail: (String) -> Unit
) {
    val dateFmt = remember { SimpleDateFormat("MMM d, yyyy • HH:mm", Locale.getDefault()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchChange,
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            placeholder = { Text("Search private notes…") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp)
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val contexts = buildList {
                add(null to "All")
                add("SOLO" to "Solo")
                add("PARTNERED" to "Partnered")
                if (!isEdgeModeHidden) add("EDGE_SESSION" to "Edge Mode")
            }
            contexts.forEach { (ctx, label) ->
                FilterChip(
                    selected = selectedContext == ctx,
                    onClick = { onContextSelect(ctx) },
                    label = { Text(label) }
                )
            }
            tags.forEach { tag ->
                FilterChip(
                    selected = selectedTagId == tag.id,
                    onClick = { onTagSelect(if (selectedTagId == tag.id) null else tag.id) },
                    label = { Text(tag.name) }
                )
            }
        }

        if (pagingItems.itemCount == 0) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "No encrypted entries match yet. Tap + to create your first record.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(
                    count = pagingItems.itemCount,
                    key = { idx -> pagingItems.peek(idx)?.id ?: idx }
                ) { idx ->
                    val item = pagingItems[idx] ?: return@items
                    HistorySummaryCard(
                        item = item,
                        formattedDate = dateFmt.format(Date(item.timestampMillis)),
                        photoVault = photoVault,
                        onClick = { onOpenEntryDetail(item.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun HistorySummaryCard(
    item: EntrySummaryProjection,
    formattedDate: String,
    photoVault: PhotoVaultManager,
    onClick: () -> Unit
) {
    var thumbBitmap by remember(item.firstThumbId) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(item.firstThumbId) {
        val pid = item.firstThumbId
        val eid = item.firstThumbEntryId
        val file = item.firstThumbFile
        val key = item.firstThumbWrappedKey
        if (pid != null && eid != null && file != null && key != null) {
            thumbBitmap = photoVault.loadThumbnail(pid, eid, file, key)
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (thumbBitmap != null) {
                Image(
                    bitmap = thumbBitmap!!,
                    contentDescription = "Encrypted thumbnail",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(56.dp).clip(MaterialTheme.shapes.small)
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(formattedDate, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                val headline = if (item.contextType == "EDGE_SESSION") {
                    "Edge Session • ${item.edgeCount ?: 0} edges • Score ${item.edgeControlScore ?: 0}/100"
                } else {
                    "${item.contextType.lowercase().replaceFirstChar { it.uppercase() }} • ${item.durationMinutes}m • Intensity ${item.intensityScore}/5"
                }
                Text(headline, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "Mood ${item.moodRating}/5 • Energy ${item.energyLevel}/5" +
                        (if (item.photoCount > 0) " • ${item.photoCount} encrypted photo(s)" else "") +
                        (if (item.hasNotes) " • Notes" else ""),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun EntryDetailDialog(
    details: EntryWithDetails,
    photoVault: PhotoVaultManager,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    val dateFmt = remember { SimpleDateFormat("EEEE, MMM d yyyy • HH:mm", Locale.getDefault()) }
    var confirmDelete by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(dateFmt.format(Date(details.entry.timestampMillis))) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "Context: ${details.entry.contextType} • ${details.entry.durationMinutes} min\nIntensity ${details.entry.intensityScore}/5 • Mood ${details.entry.moodRating}/5 • Energy ${details.entry.energyLevel}/5",
                    style = MaterialTheme.typography.bodyMedium
                )
                details.edgeSession?.let { es ->
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                        shape = MaterialTheme.shapes.small
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                "Edge Session • ${es.mode}" + (es.protocolType?.let { " ($it)" } ?: ""),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                "Score: ${es.controlScore}/100 • Edges: ${es.edgeCount} • Close Calls: ${es.closeCallCount}\nAvg Edge: ${es.avgTimeToEdgeSec}s • Avg Recovery: ${es.avgRecoverySec}s • Decision: ${es.finishOutcome}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            if (!es.coachTakeaway.isNullOrBlank()) {
                                Text(
                                    es.coachTakeaway,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                if (details.tags.isNotEmpty()) {
                    Text(
                        "Tags: ${details.tags.joinToString(", ") { it.name }}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                if (details.entry.notes.isNotBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text(
                            details.entry.notes,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
                details.photos.forEach { photo ->
                    var bmp by remember(photo.id) { mutableStateOf<ImageBitmap?>(null) }
                    LaunchedEffect(photo.id) {
                        bmp = photoVault.loadFullImage(photo)
                    }
                    bmp?.let {
                        Image(
                            bitmap = it,
                            contentDescription = "Decrypted vault photo",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 260.dp)
                                .clip(MaterialTheme.shapes.small)
                        )
                    }
                }
                if (confirmDelete) {
                    Text(
                        "Confirm delete: photo keys and encrypted files will be crypto-shredded.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        },
        confirmButton = {
            if (confirmDelete) {
                Button(
                    onClick = onDelete,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Crypto-Shred & Delete") }
            } else {
                TextButton(onClick = onEdit) { Text("Edit") }
            }
        },
        dismissButton = {
            Row {
                if (!confirmDelete) {
                    IconButton(onClick = { confirmDelete = true }) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete entry", tint = MaterialTheme.colorScheme.error)
                    }
                }
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        }
    )
}

private fun computePracticeStreak(rollups: List<DailyRollupEntity>, allowRestDays: Boolean): Int {
    if (rollups.isEmpty()) return 0
    val active = rollups.filter { it.entryCount > 0 || it.kegelCount > 0 }.map { it.dayKey }.toSet()
    val cal = Calendar.getInstance()
    var streak = 0
    var missedGrace = 0
    for (i in 0 until 60) {
        val key = SeedData.currentDayKey(cal.timeInMillis)
        if (key in active) {
            streak++
            missedGrace = 0
        } else if (i > 0) {
            if (allowRestDays && missedGrace == 0) {
                missedGrace = 1
            } else {
                break
            }
        }
        cal.add(Calendar.DAY_OF_YEAR, -1)
    }
    return streak
}
