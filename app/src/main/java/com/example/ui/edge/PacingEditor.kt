package com.example.ui.edge

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.engine.AiPacePlan
import com.example.engine.AiPaceSegment
import com.example.engine.FlattenedStep
import com.example.engine.PaceEditor
import com.example.engine.PaceHistory
import com.example.engine.PaceRhythm
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

/** What the pacing editor needs from the screen that hosts it. */
data class PacingEditorHooks(
    val onSave: (List<AiPaceSegment>) -> Unit = {},
    val onPreviewAt: (Long) -> Unit = {},
    val onPausePreview: () -> Unit = {},
    val previewPosition: () -> Long? = { null },
    val onPreviewPace: (bpm: Int, isRelease: Boolean, enabled: Boolean) -> Unit = { _, _, _ -> },
    val onStopPreviewPace: () -> Unit = {}
)

/**
 * Full-screen editor for a track's pace plan. Pick a part on the graph or in the list, drag its
 * end handle or use fine-nudge steppers, switch between Build, Hold, Rest, and Release, undo/redo
 * changes, and optionally feel the pace haptics while previewing playback.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PacingEditorDialog(
    trackName: String,
    durationMillis: Long,
    ownPace: List<AiPaceSegment>?,
    steps: List<FlattenedStep>,
    onSave: (List<AiPaceSegment>) -> Unit,
    onDismiss: () -> Unit,
    onPlayFrom: (Long) -> Unit,
    onPausePlayback: () -> Unit,
    playbackPosition: () -> Long?,
    onPreviewPace: (bpm: Int, isRelease: Boolean, enabled: Boolean) -> Unit = { _, _, _ -> },
    onStopPreviewPace: () -> Unit = {}
) {
    val original = remember(ownPace, steps, durationMillis) { PaceEditor.initial(ownPace, steps, durationMillis) }
    val history = remember(original) { PaceHistory(original) }
    var parts by remember(original) { mutableStateOf(original) }
    var canUndo by remember(original) { mutableStateOf(false) }
    var canRedo by remember(original) { mutableStateOf(false) }
    var selected by remember { mutableIntStateOf(0) }
    var playhead by remember { mutableStateOf<Long?>(null) }
    var feelPace by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val changed = parts != original

    fun syncHistoryFlags() {
        canUndo = history.canUndo
        canRedo = history.canRedo
    }

    fun commit(next: List<AiPaceSegment>, selectIndex: Int? = null) {
        if (next != parts) {
            history.push(next)
            parts = next
            syncHistoryFlags()
        }
        if (selectIndex != null) {
            selected = selectIndex.coerceIn(0, (parts.size - 1).coerceAtLeast(0))
        }
    }

    fun updateLiveWithoutPush(next: List<AiPaceSegment>) {
        parts = next
    }

    fun commitLiveDrag(startSnapshot: List<AiPaceSegment>) {
        if (parts != startSnapshot) {
            history.push(parts)
            syncHistoryFlags()
        }
    }

    // Follow the track while it plays and drive "Feel pace" haptics when enabled.
    LaunchedEffect(feelPace, parts) {
        while (true) {
            val pos = playbackPosition()
            playhead = pos
            if (feelPace && pos != null) {
                val idx = PaceEditor.indexAt(parts, pos)
                val active = parts.getOrNull(idx)
                if (active != null && active.phase != "rest") {
                    onPreviewPace(PaceEditor.bpmFor(active.intensity), active.phase == "release", true)
                } else {
                    onStopPreviewPace()
                }
            } else {
                onStopPreviewPace()
            }
            delay(180)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            onStopPreviewPace()
            onPausePlayback()
        }
    }

    fun close() {
        onStopPreviewPace()
        if (changed) confirmDiscard = true else onDismiss()
    }

    fun select(i: Int) {
        selected = i.coerceIn(0, (parts.size - 1).coerceAtLeast(0))
    }
    LaunchedEffect(selected) { if (selected in parts.indices) listState.animateScrollToItem(selected) }

    Dialog(onDismissRequest = { close() }, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = false)) {
        BackHandler { close() }
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { close() }) { Text("Cancel") }
                    Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Edit pacing", style = MaterialTheme.typography.titleMedium)
                        Text(trackName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                    Button(
                        onClick = {
                            onStopPreviewPace()
                            onSave(parts)
                            onDismiss()
                        },
                        enabled = changed,
                        modifier = Modifier.testTag("pacing_editor_save")
                    ) { Text("Save") }
                }

                PaceTimeline(
                    parts = parts,
                    durationMillis = durationMillis,
                    selected = selected,
                    playhead = playhead,
                    onTapTime = { t -> select(PaceEditor.indexAt(parts, t)) },
                    onDragBoundaryStart = { parts },
                    onDragBoundary = { boundaryIdx, newEndMs ->
                        updateLiveWithoutPush(PaceEditor.setEnd(parts, boundaryIdx, newEndMs))
                    },
                    onDragBoundaryEnd = { snapshot ->
                        commitLiveDrag(snapshot)
                    }
                )

                // Player + Undo/Redo + Feel pace row.
                val sel = parts.getOrNull(selected)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val head = playhead
                    if (head == null) {
                        FilledTonalButton(
                            onClick = { sel?.let { onPlayFrom(it.start_ms) } },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text("▶ Play part") }
                    } else {
                        FilledTonalButton(
                            onClick = {
                                onStopPreviewPace()
                                onPausePlayback()
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text("❚❚ ${clock(head)}") }
                        val i = PaceEditor.indexAt(parts, head)
                        OutlinedButton(
                            onClick = {
                                val next = PaceEditor.split(parts, i, head)
                                if (next !== parts) commit(next, i + 1)
                            },
                            enabled = PaceEditor.canSplit(parts, i, head),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text("Split here") }
                    }
                    FilterChip(
                        selected = feelPace,
                        onClick = {
                            feelPace = !feelPace
                            if (!feelPace) onStopPreviewPace()
                        },
                        label = { Text("Feel pace") },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("feel_pace_toggle")
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            parts = history.undo()
                            syncHistoryFlags()
                            select(selected)
                        },
                        enabled = canUndo,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("pacing_undo_button")
                    ) { Text("Undo") }
                    OutlinedButton(
                        onClick = {
                            parts = history.redo()
                            syncHistoryFlags()
                            select(selected)
                        },
                        enabled = canRedo,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("pacing_redo_button")
                    ) { Text("Redo") }
                    Spacer(Modifier.weight(1f))
                    if (changed) {
                        TextButton(
                            onClick = {
                                history.reset(original)
                                parts = original
                                syncHistoryFlags()
                                select(0)
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text("Reset") }
                    }
                }

                if (sel != null) {
                    PartEditorCard(
                        index = selected,
                        part = sel,
                        isLast = selected == parts.lastIndex,
                        nextEnd = parts.getOrNull(selected + 1)?.end_ms,
                        canDelete = parts.size > 1,
                        onChange = { commit(PaceEditor.replace(parts, selected, it)) },
                        onSetEnd = { commit(PaceEditor.setEnd(parts, selected, it)) },
                        onSplitHalf = {
                            val mid = (sel.start_ms + sel.end_ms) / 2
                            commit(PaceEditor.split(parts, selected, mid))
                        },
                        onMergeNext = { commit(PaceEditor.mergeWithNext(parts, selected)) },
                        onDelete = {
                            val next = PaceEditor.delete(parts, selected)
                            commit(next, selected - 1)
                        }
                    )
                }

                Text("${parts.size} parts • Drag highlighted edge on chart to resize", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    itemsIndexed(parts, key = { i, p -> "${i}_${p.start_ms}" }) { i, p ->
                        PartRow(p, selected = i == selected, playing = playhead?.let { it >= p.start_ms && it < p.end_ms } == true) { select(i) }
                    }
                }
            }
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Discard your changes?") },
            text = { Text("Your edits to this track's pacing haven't been saved.") },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; onDismiss() }) { Text("Discard") } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Keep editing") } }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PartEditorCard(
    index: Int,
    part: AiPaceSegment,
    isLast: Boolean,
    nextEnd: Long?,
    canDelete: Boolean,
    onChange: (AiPaceSegment) -> Unit,
    onSetEnd: (Long) -> Unit,
    onSplitHalf: () -> Unit,
    onMergeNext: () -> Unit,
    onDelete: () -> Unit
) {
    // Capped and scrollable so the parts list below always keeps room on small phones.
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 360.dp)
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                "Part ${index + 1} · ${clock(part.start_ms)} – ${clock(part.end_ms)}",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("build" to "Build", "hold" to "Hold", "rest" to "Rest", "release" to "Release").forEach { (v, label) ->
                    FilterChip(
                        selected = part.phase == v,
                        onClick = { onChange(part.copy(phase = v)) },
                        label = { Text(label) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("phase_chip_$v")
                    )
                }
            }
            if (part.phase != "rest") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Intensity", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Text(
                        "${(part.intensity * 100).roundToInt()}% · ${PaceEditor.bpmFor(part.intensity)} BPM",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (part.phase == "release") MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
                    )
                }
                Slider(
                    value = part.intensity,
                    onValueChange = { onChange(part.copy(intensity = (it * 100).roundToInt() / 100f)) },
                    valueRange = 0f..1f
                )
            }
            if (part.phase == "build" || part.phase == "release") {
                Text("Rhythm", style = MaterialTheme.typography.bodyMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PaceRhythm.CHOICES.forEach { (v, label, _) ->
                        FilterChip(selected = part.rhythm == v, onClick = { onChange(part.copy(rhythm = v)) }, label = { Text(label) })
                    }
                }
                Text(
                    PaceRhythm.CHOICES.firstOrNull { it.first == part.rhythm }?.third.orEmpty(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!isLast && nextEnd != null) {
                val min = part.start_ms + AiPacePlan.MIN_SEGMENT_MS
                val max = nextEnd - AiPacePlan.MIN_SEGMENT_MS
                if (max > min) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Ends at", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Text(clock(part.end_ms), style = MaterialTheme.typography.labelLarge)
                    }
                    Slider(
                        value = part.end_ms.toFloat().coerceIn(min.toFloat(), max.toFloat()),
                        onValueChange = { onSetEnd((it / 500f).roundToInt() * 500L) },
                        valueRange = min.toFloat()..max.toFloat()
                    )
                    // Fine-nudge steppers for exact boundary timing.
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(-5000L to "-5s", -1000L to "-1s", 1000L to "+1s", 5000L to "+5s").forEach { (delta, label) ->
                            OutlinedButton(
                                onClick = { onSetEnd(part.end_ms + delta) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) { Text(label, style = MaterialTheme.typography.labelMedium) }
                        }
                    }
                }
            }
            OutlinedTextField(
                value = part.note,
                onValueChange = { onChange(part.copy(note = it.take(60))) },
                label = { Text("Note shown in the session") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = onSplitHalf,
                    enabled = part.end_ms - part.start_ms >= 2 * AiPacePlan.MIN_SEGMENT_MS,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("Split in half") }
                TextButton(onClick = onMergeNext, enabled = !isLast, modifier = Modifier.heightIn(min = 48.dp)) { Text("Merge with next") }
                TextButton(onClick = onDelete, enabled = canDelete, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Delete", color = if (canDelete) MaterialTheme.colorScheme.error else Color.Unspecified)
                }
            }
        }
    }
}

@Composable
private fun PartRow(part: AiPaceSegment, selected: Boolean, playing: Boolean, onClick: () -> Unit) {
    val bg = when {
        selected -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surface
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(10.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(phaseColor(part.phase))
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            val what = when (part.phase) {
                "rest" -> "Rest"
                "hold" -> "Hold · ${(part.intensity * 100).roundToInt()}%"
                "release" -> "Release · ${(part.intensity * 100).roundToInt()}% · ${PaceRhythm.label(part.rhythm)}"
                else -> "Build · ${(part.intensity * 100).roundToInt()}% · ${PaceRhythm.label(part.rhythm)}"
            }
            Text(what, style = MaterialTheme.typography.bodyMedium)
            if (part.note.isNotBlank()) Text(part.note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        Text(
            (if (playing) "▶ " else "") + "${clock(part.start_ms)}–${clock(part.end_ms)}",
            style = MaterialTheme.typography.labelMedium
        )
    }
}

/**
 * Bars across the track: height is intensity, colour is the phase. Tap to pick a part, or drag
 * the selected part's right boundary handle to resize it directly on the timeline.
 */
@Composable
private fun PaceTimeline(
    parts: List<AiPaceSegment>,
    durationMillis: Long,
    selected: Int,
    playhead: Long?,
    onTapTime: (Long) -> Unit,
    onDragBoundaryStart: () -> List<AiPaceSegment>,
    onDragBoundary: (boundaryPartIndex: Int, newEndMs: Long) -> Unit,
    onDragBoundaryEnd: (startSnapshot: List<AiPaceSegment>) -> Unit
) {
    if (durationMillis <= 0L) return
    val buildC = phaseColor("build")
    val holdC = phaseColor("hold")
    val restC = phaseColor("rest")
    val releaseC = phaseColor("release")
    val selC = MaterialTheme.colorScheme.onSurface
    val headC = MaterialTheme.colorScheme.error
    val handleC = MaterialTheme.colorScheme.tertiary
    val base = MaterialTheme.colorScheme.outlineVariant

    val latestParts by rememberUpdatedState(parts)
    val latestSelected by rememberUpdatedState(selected)

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(104.dp)
            .pointerInput(durationMillis) {
                detectTapGestures { pos ->
                    onTapTime((pos.x / size.width * durationMillis).toLong().coerceIn(0L, durationMillis - 1))
                }
            }
            .pointerInput(durationMillis) {
                var activeBoundaryIdx = -1
                var startSnapshot: List<AiPaceSegment>? = null
                detectHorizontalDragGestures(
                    onDragStart = { startOffset ->
                        val curParts = latestParts
                        val selIdx = latestSelected
                        val selEndPx = curParts.getOrNull(selIdx)?.let { it.end_ms.toFloat() / durationMillis * size.width }
                        // Prefer dragging the selected part's right boundary; fall back to nearest boundary within 28dp.
                        val tolerancePx = 28.dp.toPx()
                        activeBoundaryIdx = if (selIdx in 0 until curParts.lastIndex && selEndPx != null && abs(startOffset.x - selEndPx) <= tolerancePx) {
                            selIdx
                        } else {
                            (0 until curParts.lastIndex).minByOrNull { i ->
                                val bx = curParts[i].end_ms.toFloat() / durationMillis * size.width
                                abs(startOffset.x - bx)
                            }?.takeIf { i ->
                                val bx = curParts[i].end_ms.toFloat() / durationMillis * size.width
                                abs(startOffset.x - bx) <= tolerancePx
                            } ?: -1
                        }
                        if (activeBoundaryIdx >= 0) {
                            startSnapshot = onDragBoundaryStart()
                        }
                    },
                    onHorizontalDrag = { change, _ ->
                        if (activeBoundaryIdx >= 0) {
                            change.consume()
                            val tMs = (change.position.x / size.width * durationMillis).toLong().coerceIn(0L, durationMillis)
                            val snapped = (tMs / 500L) * 500L
                            onDragBoundary(activeBoundaryIdx, snapped)
                        }
                    },
                    onDragEnd = {
                        val snap = startSnapshot
                        if (activeBoundaryIdx >= 0 && snap != null) {
                            onDragBoundaryEnd(snap)
                        }
                        activeBoundaryIdx = -1
                        startSnapshot = null
                    },
                    onDragCancel = {
                        activeBoundaryIdx = -1
                        startSnapshot = null
                    }
                )
            }
            .testTag("pacing_timeline")
    ) {
        val w = size.width
        val h = size.height
        drawLine(base, Offset(0f, h - 1f), Offset(w, h - 1f), strokeWidth = 2f)
        parts.forEachIndexed { i, p ->
            val x0 = p.start_ms.toFloat() / durationMillis * w
            val x1 = p.end_ms.toFloat() / durationMillis * w
            val frac = if (p.phase == "rest") 0.08f else 0.14f + 0.86f * p.intensity
            val top = h - frac * (h - 8f)
            val color = when (p.phase) {
                "rest" -> restC
                "hold" -> holdC
                "release" -> releaseC
                else -> buildC
            }
            drawRect(color.copy(alpha = if (i == selected) 1f else 0.58f), Offset(x0, top), Size((x1 - x0 - 1f).coerceAtLeast(1f), h - top))
            if (i == selected) {
                drawRect(selC, Offset(x0, top), Size((x1 - x0).coerceAtLeast(2f), h - top), style = Stroke(width = 3f))
                if (i < parts.lastIndex) {
                    // Right-edge draggable handle indicator.
                    drawLine(handleC, Offset(x1, 0f), Offset(x1, h), strokeWidth = 5f)
                    drawCircle(handleC, radius = 8f, center = Offset(x1, h * 0.5f))
                }
            }
        }
        playhead?.let {
            val x = it.toFloat() / durationMillis * w
            drawLine(headC, Offset(x, 0f), Offset(x, h), strokeWidth = 4f)
        }
    }
}

@Composable
private fun phaseColor(phase: String): Color = when (phase) {
    "rest" -> MaterialTheme.colorScheme.outline
    "hold" -> MaterialTheme.colorScheme.secondary
    "release" -> MaterialTheme.colorScheme.tertiary
    else -> MaterialTheme.colorScheme.primary
}

private fun clock(ms: Long): String {
    val s = ms / 1000
    return "%d:%02d".format(s / 60, s % 60)
}

