package com.example.ui.edge

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import com.example.engine.UpcomingPhase
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.EdgeEventEntity
import com.example.data.EdgeSessionEntity
import com.example.engine.FinishOutcome
import com.example.engine.SessionLiveState
import com.example.engine.SessionMode
import com.example.engine.SessionPhase
import com.example.media.AmbientSoundType
import java.util.Locale
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlin.math.roundToInt
import kotlin.math.sin

/** Lowest brightness that still keeps the panel on; the plan's Blackout level. */
private const val BLACKOUT_BRIGHTNESS = 0.01f

@Composable
fun ActiveSessionScreen(
    state: SessionLiveState,
    elapsedSec: Long,
    phaseRemSec: Long,
    isBlackout: Boolean,
    isLowLight: Boolean,
    headphonesConnected: Boolean,
    speakerOverride: Boolean,
    audioCuesEnabled: Boolean,
    ambientSound: AmbientSoundType,
    awaitingPostSave: Boolean,
    completedSessions: List<EdgeSessionEntity>,
    replayEvents: List<EdgeEventEntity>,
    compareEvents: List<EdgeEventEntity>,
    onTapEdge: () -> Unit,
    onTapCloseCall: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onArousalChange: (Int) -> Unit,
    onLostControl: () -> Unit,
    onStop: () -> Unit,
    onOrgasm: () -> Unit = {},
    onDismissBreakNudge: () -> Unit,
    onToggleBlackout: () -> Unit,
    onToggleLowLight: () -> Unit,
    onSetAmbient: (AmbientSoundType) -> Unit,
    onToggleAudioCues: (Boolean) -> Unit,
    onToggleSpeakerOverride: (Boolean) -> Unit,
    onSaveCompleted: (focus: Int, distraction: Int, technique: String, notes: String) -> Unit,
    onDiscardCompleted: () -> Unit,
    onSelectCompareSession: (String?) -> Unit,
    onCloseFinished: () -> Unit,
    audioTrackName: String? = null,
    audioNotes: List<Pair<Long, String>> = emptyList(),
    metronomeEnabled: Boolean = false,
    hapticsMode: com.example.media.HapticsMode = com.example.media.HapticsMode.ALL,
    isAudioSyncSession: Boolean = false,
    edgeRestSec: Int = com.example.engine.EdgeRestOverride.DEFAULT_REST_SEC,
    onToggleMetronome: (Boolean) -> Unit = {},
    onEndEdgeRest: () -> Unit = {},
    audioPositionSec: Long = 0L,
    audioDurationMs: Long = 0L,
    onSeekAudio: (Long) -> Unit = {},
    onSkipAudio: (Long) -> Unit = {},
    onSetEdgeRest: (Int) -> Unit = {},
    onSetHapticsMode: (com.example.media.HapticsMode) -> Unit = {},
    arousalPace: Boolean = true,
    onSetArousalPace: (Boolean) -> Unit = {},
    linkedAudioPausedForRest: Boolean = false,
    onSkipToRelease: () -> Unit = {},
    onNudgeTempo: (Int) -> Unit = {},
    upcomingPhases: List<UpcomingPhase> = emptyList()
) {
    val view = LocalView.current
    val activity = LocalActivity.current

    // Keep screen on without needing a Foreground Service or notification
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = false
        }
    }

    // Blackout: OLED brightness 0.01f and system bars hidden (swipe to peek), both restored
    // when Blackout is turned off or the session screen closes.
    DisposableEffect(isBlackout) {
        val window = activity?.window
        if (window == null || !isBlackout) return@DisposableEffect onDispose { }
        val prevBrightness = window.attributes.screenBrightness
        window.attributes = window.attributes.apply { screenBrightness = BLACKOUT_BRIGHTNESS }
        val insets = WindowCompat.getInsetsController(window, window.decorView)
        insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insets.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            window.attributes = window.attributes.apply { screenBrightness = prevBrightness }
            insets.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // Back never silently ends a session: during a session it pauses and asks; on the review
    // screen it closes only once the result is saved or discarded.
    val isComplete = state.phase == SessionPhase.COMPLETE
    var showLeavePrompt by remember { mutableStateOf(false) }
    var pausedByBack by remember { mutableStateOf(false) }
    BackHandler {
        if (isComplete) {
            if (!awaitingPostSave) onCloseFinished()
        } else {
            if (state.phase != SessionPhase.PAUSED) {
                onPause()
                pausedByBack = true
            }
            showLeavePrompt = true
        }
    }
    if (showLeavePrompt && !isComplete) {
        AlertDialog(
            onDismissRequest = { showLeavePrompt = false },
            title = { Text("Leave this session?") },
            text = { Text("The session is paused. End it now to review and save it, or keep going.") },
            confirmButton = {
                TextButton(onClick = {
                    showLeavePrompt = false
                    pausedByBack = false
                    onStop()
                }) { Text("End session") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showLeavePrompt = false
                    if (pausedByBack) onResume()
                    pausedByBack = false
                }) { Text("Keep going") }
            }
        )
    }

    if (isComplete) {
        PostSessionReviewScreen(
            state = state,
            awaitingSave = awaitingPostSave,
            completedSessions = completedSessions,
            replayEvents = replayEvents,
            compareEvents = compareEvents,
            onSave = onSaveCompleted,
            onDiscard = onDiscardCompleted,
            onSelectCompare = onSelectCompareSession,
            onClose = onCloseFinished
        )
        return
    }

    val bgColor = when {
        isBlackout -> Color(0xFF000000)
        isLowLight -> Color(0xFF05070A)
        else -> MaterialTheme.colorScheme.background
    }
    val fgColor = when {
        isBlackout -> Color(0xFF4B5563)
        isLowLight -> Color(0xFFA3B1C2)
        else -> MaterialTheme.colorScheme.onBackground
    }
    val accentColor = if (isBlackout) Color(0xFF1F3A37) else MaterialTheme.colorScheme.primary
    val darkSurface = isBlackout || isLowLight || MaterialTheme.colorScheme.background.luminance() < 0.5f
    val isReleasing = state.isInReleasePhase || state.isInPeakHold
    val brightPhaseColor = sessionPhaseColor(state.phase, darkSurface, release = isReleasing)
    // Blackout keeps the phase hue but sinks it towards black so the panel stays dark.
    val phaseColor = if (isBlackout) lerp(Color.Black, brightPhaseColor, 0.4f) else brightPhaseColor
    val phaseTitle = when {
        state.isInPeakHold -> "Peak hold"
        state.isInReleasePhase -> "Release climb"
        else -> state.phase.displayName
    }

    // Halt all Compose animations in Blackout mode for OLED battery discipline
    val pulseScale = if (isBlackout || state.phase == SessionPhase.PAUSED) {
        remember { mutableFloatStateOf(0.85f) }
    } else {
        val transition = rememberInfiniteTransition(label = "pulse_ring")
        val bpmBucket = com.example.engine.SessionTicker.bpmBucket(state.currentBpm)
        val durationMs = (60_000 / bpmBucket).coerceIn(400, 1500)
        val spec = remember(durationMs) {
            infiniteRepeatable<Float>(tween(durationMs), RepeatMode.Reverse)
        }
        transition.animateFloat(
            initialValue = 0.72f,
            targetValue = 1.0f,
            animationSpec = spec,
            label = "ring_anim"
        )
    }

    // Swipe up or down on the ring to set arousal; the level shows big in the ring meanwhile.
    var dragArousal by remember { mutableStateOf<Int?>(null) }
    val hapticFeedback = LocalHapticFeedback.current
    val swipeStepPx = with(LocalDensity.current) { AROUSAL_SWIPE_STEP.toPx() }
    val latestArousal by rememberUpdatedState(state.currentArousal)
    val latestOnArousal by rememberUpdatedState(onArousalChange)
    val latestHapticsOn by rememberUpdatedState(hapticsMode != com.example.media.HapticsMode.OFF)

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = bgColor,
        contentColor = fgColor
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
        ) {
            // ── Zone 1: slim header ─────────────────────────────────────────────
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        phaseTitle,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = phaseColor,
                        maxLines = 1,
                        modifier = Modifier.testTag("session_phase_title")
                    )
                    val soundLabel = when {
                        headphonesConnected -> "Headphones"
                        speakerOverride -> "Speaker"
                        else -> "No sound"
                    }
                    val extras = buildList {
                        if (metronomeEnabled && (headphonesConnected || speakerOverride)) add("Metronome")
                        add("Haptics: ${hapticsMode.label.lowercase()}")
                    }
                    Text(
                        (listOf(state.mode.label, soundLabel) + extras).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = fgColor.copy(alpha = 0.7f),
                        maxLines = 1
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onToggleBlackout, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(if (isBlackout) "Wake" else "Blackout")
                    }
                    Button(
                        onClick = onStop,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.heightIn(min = 48.dp).testTag("stop_session_button")
                    ) {
                        Text("Stop")
                    }
                }
            }

            // Things that only show up now and then sit under the header, never in the dock.
            if (!isBlackout) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (linkedAudioPausedForRest) {
                        Text(
                            "Audio paused during Edge rest. It resumes by itself.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                    if (state.breakNudgeMessage != null) {
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest)) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(start = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(state.breakNudgeMessage, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                IconButton(onClick = onDismissBreakNudge) {
                                    Icon(Icons.Default.Close, contentDescription = "Dismiss break prompt")
                                }
                            }
                        }
                    }
                    if (audioTrackName != null && state.phase != SessionPhase.COMPLETE) {
                        AudioTrackCard(
                            trackName = audioTrackName,
                            notes = audioNotes,
                            positionSec = audioPositionSec,
                            durationMs = audioDurationMs,
                            accentColor = accentColor,
                            onSeek = onSeekAudio,
                            onSkip = onSkipAudio
                        )
                    }
                    if (state.currentCardTitle != null) {
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                            Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                                Text(state.currentCardTitle, style = MaterialTheme.typography.titleMedium, color = accentColor)
                                Text(state.currentCardInstruction ?: "", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                    // Counts as small chips instead of a full row of large text.
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
                    ) {
                        StatPill("Edges ${state.edgeCount}", fgColor)
                        StatPill("Close calls ${state.closeCallCount}", fgColor)
                        if (state.finishOddsPercent >= 0) {
                            StatPill(if (state.oddsHidden) "Odds hidden" else "Odds ${state.finishOddsPercent}%", fgColor)
                        }
                    }
                }
            }

            // ── Zone 2: the ring ───────────────────────────────────────────────
            // Tap = Edge, hold = pause, double tap = resume, swipe up or down = arousal.
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .pointerInput(state.phase) {
                        detectTapGestures(
                            onTap = { onTapEdge() },
                            onLongPress = { onPause() },
                            onDoubleTap = { onResume() }
                        )
                    }
                    .pointerInput(Unit) {
                        var startLevel = 0
                        var travel = 0f
                        detectVerticalDragGestures(
                            onDragStart = {
                                startLevel = latestArousal
                                travel = 0f
                                dragArousal = startLevel
                            },
                            onDragEnd = { dragArousal = null },
                            onDragCancel = { dragArousal = null },
                            onVerticalDrag = { change, dy ->
                                change.consume()
                                travel -= dy
                                val level = arousalAfterSwipe(startLevel, travel, swipeStepPx)
                                if (level != dragArousal) {
                                    dragArousal = level
                                    latestOnArousal(level)
                                    if (latestHapticsOn) hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            }
                        )
                    }
                    .testTag("session_gesture_zone"),
                contentAlignment = Alignment.Center
            ) {
                // The ring takes whatever room is left, so it never gets squeezed into a corner.
                val ringSize = (minOf(maxWidth, maxHeight) * 0.9f).coerceIn(140.dp, 340.dp)
                val phaseDurSec = (state.phaseDurationMillis / 1000L).coerceAtLeast(0L)
                val phaseProgress = if (phaseDurSec > 0L) {
                    (1f - phaseRemSec.toFloat() / phaseDurSec.toFloat()).coerceIn(0f, 1f)
                } else {
                    -1f
                }
                Box(
                    modifier = Modifier
                        .size(ringSize)
                        .drawWithCache {
                            val center = Offset(size.width / 2f, size.height / 2f)
                            val arcStroke = 6.dp.toPx()
                            val outerRadius = size.minDimension / 2f - arcStroke
                            val pulseMax = outerRadius - 12.dp.toPx()
                            val arcTopLeft = Offset(center.x - outerRadius, center.y - outerRadius)
                            val arcSize = Size(outerRadius * 2f, outerRadius * 2f)
                            onDrawBehind {
                                val r = pulseMax * pulseScale.value
                                drawCircle(
                                    color = phaseColor.copy(alpha = if (isBlackout) 0.25f else 0.14f),
                                    radius = r,
                                    center = center
                                )
                                drawCircle(
                                    color = phaseColor.copy(alpha = if (isBlackout) 0.5f else 0.8f),
                                    radius = r,
                                    center = center,
                                    style = Stroke(width = 4.dp.toPx())
                                )
                                // Phase progress runs clockwise around the outside of the ring.
                                if (phaseProgress >= 0f) {
                                    drawCircle(
                                        color = phaseColor.copy(alpha = 0.18f),
                                        radius = outerRadius,
                                        center = center,
                                        style = Stroke(width = arcStroke)
                                    )
                                    drawArc(
                                        color = phaseColor,
                                        startAngle = -90f,
                                        sweepAngle = 360f * phaseProgress,
                                        useCenter = false,
                                        topLeft = arcTopLeft,
                                        size = arcSize,
                                        style = Stroke(width = arcStroke, cap = StrokeCap.Round)
                                    )
                                }
                            }
                        }
                        .testTag("session_phase_progress"),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(horizontal = 24.dp)
                    ) {
                        val swiping = dragArousal
                        if (swiping != null) {
                            Text(
                                "$swiping",
                                style = MaterialTheme.typography.displayLarge,
                                fontWeight = FontWeight.Bold,
                                color = phaseColor
                            )
                            Text("Arousal / 10", style = MaterialTheme.typography.labelLarge, color = fgColor.copy(alpha = 0.8f))
                        } else {
                            IsolatedTimerDisplay(elapsedSec = elapsedSec, phaseRemSec = phaseRemSec, fgColor = fgColor)
                            if (state.phase == SessionPhase.BUILD && state.currentBpm > 0 && !isBlackout) {
                                Text(
                                    "${com.example.engine.SessionTicker.bpmBucket(state.currentBpm)} BPM",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = phaseColor
                                )
                            }
                            if (state.phase == SessionPhase.BREATHE && !isBlackout) {
                                val cycle = (elapsedSec % 10L)
                                val breathCue = if (cycle < 4L) "Inhale (4s)" else "Exhale (6s)"
                                Text(breathCue, style = MaterialTheme.typography.titleMedium, color = phaseColor)
                            } else if (state.phase == SessionPhase.SQUEEZE) {
                                Text("Apply gentle steady pressure", style = MaterialTheme.typography.labelLarge, color = phaseColor, textAlign = TextAlign.Center)
                            } else if (state.isAwaitingArousalGate) {
                                Text(
                                    "Drop arousal <= 3 to resume",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.secondary,
                                    textAlign = TextAlign.Center
                                )
                            } else if (!isBlackout) {
                                Text(
                                    "Tap = Edge · Hold = Pause · 2× tap = Resume\nSwipe up or down = Arousal",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = fgColor.copy(alpha = 0.65f),
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                }
            }

            if (!isBlackout) {
                UpNextStrip(upcoming = upcomingPhases, darkSurface = darkSurface, fgColor = fgColor)

                // ── Zone 3: the dock, within thumb reach ───────────────────────────
                Surface(
                    shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                    color = if (isLowLight) Color(0xFF0B1016) else MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = if (isLowLight) fgColor else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth().testTag("session_dock")
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ArousalControl(
                            level = state.currentArousal,
                            trace = state.arousalTrace,
                            lineColor = phaseColor,
                            onChange = onArousalChange,
                            hapticsOn = hapticsMode != com.example.media.HapticsMode.OFF
                        )

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onTapEdge,
                                modifier = Modifier.weight(1.6f).heightIn(min = 64.dp).testTag("edge_button")
                            ) { Text("Edge", style = MaterialTheme.typography.titleMedium) }
                            OutlinedButton(
                                onClick = onTapCloseCall,
                                contentPadding = PaddingValues(horizontal = 8.dp),
                                modifier = Modifier.weight(1f).heightIn(min = 64.dp).testTag("close_call_button")
                            ) { Text("Close call", textAlign = TextAlign.Center) }
                            OutlinedButton(
                                onClick = { if (state.phase == SessionPhase.PAUSED) onResume() else onPause() },
                                contentPadding = PaddingValues(horizontal = 8.dp),
                                modifier = Modifier.weight(1f).heightIn(min = 64.dp)
                            ) { Text(if (state.phase == SessionPhase.PAUSED) "Resume" else "Pause") }
                        }

                        if (isAudioSyncSession && state.currentCardTitle == com.example.engine.EdgeRestOverride.CARD_TITLE) {
                            OutlinedButton(
                                onClick = onEndEdgeRest,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            ) { Text("Back to the audio's pace now") }
                        }

                        // Live pace nudge (-5% / 100% / +5%)
                        if (state.phase != SessionPhase.PAUSED && state.phase != SessionPhase.REST) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Pace", style = MaterialTheme.typography.labelMedium)
                                Spacer(Modifier.width(8.dp))
                                OutlinedButton(
                                    onClick = { onNudgeTempo(-5) },
                                    enabled = state.tempoScalePercent > 80,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("nudge_tempo_down")
                                ) { Text("-5%") }
                                Text(
                                    "${state.tempoScalePercent}%",
                                    style = MaterialTheme.typography.labelLarge,
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                    color = accentColor
                                )
                                OutlinedButton(
                                    onClick = { onNudgeTempo(5) },
                                    enabled = state.tempoScalePercent < 120,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("nudge_tempo_up")
                                ) { Text("+5%") }
                            }
                        }

                        var showOptions by remember { mutableStateOf(false) }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (state.mode == SessionMode.ORGASM) {
                                Button(
                                    onClick = onOrgasm,
                                    colors = if (isReleasing) {
                                        ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.tertiary, contentColor = MaterialTheme.colorScheme.onTertiary)
                                    } else {
                                        ButtonDefaults.buttonColors()
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("orgasm_button")
                                ) { Text("I came") }
                                if (!isReleasing) {
                                    OutlinedButton(
                                        onClick = onSkipToRelease,
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("skip_to_release_button")
                                    ) { Text("Skip to release") }
                                }
                            } else {
                                TextButton(onClick = onLostControl, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Text("Lost Control")
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            FilledTonalButton(
                                onClick = { showOptions = true },
                                modifier = Modifier.heightIn(min = 48.dp).testTag("session_options_button")
                            ) { Text("Sound & feel") }
                        }
                        if (showOptions) {
                            SessionOptionsSheet(
                                onDismiss = { showOptions = false },
                                isLowLight = isLowLight,
                                audioCuesEnabled = audioCuesEnabled,
                                metronomeEnabled = metronomeEnabled,
                                hapticsMode = hapticsMode,
                                headphonesConnected = headphonesConnected,
                                speakerOverride = speakerOverride,
                                ambientSound = ambientSound,
                                isAudioSyncSession = isAudioSyncSession,
                                edgeRestSec = edgeRestSec,
                                onToggleLowLight = onToggleLowLight,
                                onToggleAudioCues = onToggleAudioCues,
                                onToggleMetronome = onToggleMetronome,
                                onSetHapticsMode = onSetHapticsMode,
                                onToggleSpeakerOverride = onToggleSpeakerOverride,
                                onSetAmbient = onSetAmbient,
                                onSetEdgeRest = onSetEdgeRest,
                                arousalPace = arousalPace,
                                onSetArousalPace = onSetArousalPace
                            )
                        }
                    }
                }
            } else {
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

/** How far a finger moves on the ring for one step of arousal. */
private val AROUSAL_SWIPE_STEP = 28.dp

@Composable
private fun StatPill(text: String, fgColor: Color) {
    Surface(
        shape = RoundedCornerShape(50),
        color = fgColor.copy(alpha = 0.08f),
        contentColor = fgColor
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            maxLines = 1
        )
    }
}

/** The next few phases with their colour and length, so you can see what's coming. */
@Composable
private fun UpNextStrip(upcoming: List<UpcomingPhase>, darkSurface: Boolean, fgColor: Color) {
    if (upcoming.isEmpty()) return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("session_up_next"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Up next", style = MaterialTheme.typography.labelMedium, color = fgColor.copy(alpha = 0.7f))
        upcoming.forEach { up ->
            val c = sessionPhaseColor(up.phase, darkSurface, release = up.isRelease)
            Surface(shape = RoundedCornerShape(50), color = c.copy(alpha = 0.16f), contentColor = fgColor) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(8.dp).background(c, CircleShape))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "${up.label} ${formatMmSs(up.durationMillis / 1000L)}",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

/** Big − and + buttons around the current level and its recent trace. */
@Composable
private fun ArousalControl(
    level: Int,
    trace: List<Pair<Long, Int>>,
    lineColor: Color,
    onChange: (Int) -> Unit,
    hapticsOn: Boolean
) {
    val hapticFeedback = LocalHapticFeedback.current
    fun set(to: Int) {
        val clamped = to.coerceIn(0, 10)
        if (clamped == level) return
        onChange(clamped)
        if (hapticsOn) hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        FilledTonalButton(
            onClick = { set(level - 1) },
            enabled = level > 0,
            shape = CircleShape,
            contentPadding = PaddingValues(0.dp),
            modifier = Modifier.size(56.dp).testTag("arousal_down")
        ) { Text("−", style = MaterialTheme.typography.headlineMedium) }
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom
            ) {
                Text("Arousal", style = MaterialTheme.typography.labelLarge)
                Text(
                    "$level / 10",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = lineColor,
                    modifier = Modifier.testTag("arousal_level")
                )
            }
            if (trace.size >= 2) {
                ArousalSparkline(trace = trace, lineColor = lineColor, modifier = Modifier.fillMaxWidth().height(24.dp))
            } else {
                // Ten segments, filled up to the current level.
                Row(
                    modifier = Modifier.fillMaxWidth().height(24.dp).padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    repeat(10) { i ->
                        Box(
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .background(
                                    if (i < level) lineColor else lineColor.copy(alpha = 0.18f),
                                    RoundedCornerShape(2.dp)
                                )
                        )
                    }
                }
            }
        }
        FilledTonalButton(
            onClick = { set(level + 1) },
            enabled = level < 10,
            shape = CircleShape,
            contentPadding = PaddingValues(0.dp),
            modifier = Modifier.size(56.dp).testTag("arousal_up")
        ) { Text("+", style = MaterialTheme.typography.headlineMedium) }
    }
}

@Composable
private fun AudioTrackCard(
    trackName: String,
    notes: List<Pair<Long, String>>,
    positionSec: Long,
    durationMs: Long,
    accentColor: Color,
    onSeek: (Long) -> Unit,
    onSkip: (Long) -> Unit
) {
    val durationSec = (durationMs / 1000L).coerceAtLeast(1L)
    // While dragging, the slider shows the finger's spot; the seek happens on release.
    var dragSec by remember { mutableStateOf<Float?>(null) }
    val shownSec = dragSec?.toLong() ?: positionSec.coerceIn(0L, durationSec)
    val note = notes.lastOrNull { it.first <= shownSec * 1000L }?.second
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(
                "♪ $trackName",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
            if (note != null) Text(note, style = MaterialTheme.typography.titleMedium, color = accentColor, maxLines = 2)
            Slider(
                value = shownSec.toFloat(),
                onValueChange = { dragSec = it },
                onValueChangeFinished = {
                    dragSec?.let { onSeek((it * 1000f).toLong()) }
                    dragSec = null
                },
                valueRange = 0f..durationSec.toFloat(),
                modifier = Modifier.fillMaxWidth().testTag("audio_seek_slider")
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(formatMmSs(shownSec), style = MaterialTheme.typography.labelSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { onSkip(-15_000L) }, modifier = Modifier.heightIn(min = 40.dp)) { Text("−15s") }
                    TextButton(onClick = { onSkip(15_000L) }, modifier = Modifier.heightIn(min = 40.dp)) { Text("+15s") }
                }
                Text(formatMmSs(durationSec), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun SessionOptionsSheet(
    onDismiss: () -> Unit,
    isLowLight: Boolean,
    audioCuesEnabled: Boolean,
    metronomeEnabled: Boolean,
    hapticsMode: com.example.media.HapticsMode,
    headphonesConnected: Boolean,
    speakerOverride: Boolean,
    ambientSound: AmbientSoundType,
    isAudioSyncSession: Boolean,
    edgeRestSec: Int,
    onToggleLowLight: () -> Unit,
    onToggleAudioCues: (Boolean) -> Unit,
    onToggleMetronome: (Boolean) -> Unit,
    onSetHapticsMode: (com.example.media.HapticsMode) -> Unit,
    onToggleSpeakerOverride: (Boolean) -> Unit,
    onSetAmbient: (AmbientSoundType) -> Unit,
    onSetEdgeRest: (Int) -> Unit,
    arousalPace: Boolean,
    onSetArousalPace: (Boolean) -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text("Sound", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            if (!headphonesConnected) {
                OptionSwitchRow("Play through speaker", "This session only", speakerOverride) { onToggleSpeakerOverride(it) }
            }
            OptionSwitchRow("Cue sounds", "A sound at each phase change and edge", audioCuesEnabled) { onToggleAudioCues(it) }
            OptionSwitchRow("Metronome", "A click on every beat of the pace", metronomeEnabled) { onToggleMetronome(it) }
            Text("Background", style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AmbientSoundType.entries.forEach { amb ->
                    FilterChip(selected = ambientSound == amb, onClick = { onSetAmbient(amb) }, label = { Text(amb.label) })
                }
            }
            if (!headphonesConnected && !speakerOverride) {
                Text(
                    "Sounds need headphones or the speaker switch.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (!isAudioSyncSession) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                Text("Pace", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                OptionSwitchRow(
                    "Pace follows arousal",
                    "Eases off as your level climbs, picks up a little when you're low",
                    arousalPace
                ) { onSetArousalPace(it) }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
            Text("Haptics", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                com.example.media.HapticsMode.entries.forEach { m ->
                    FilterChip(selected = hapticsMode == m, onClick = { onSetHapticsMode(m) }, label = { Text(m.label) })
                }
            }
            Text(
                when (hapticsMode) {
                    com.example.media.HapticsMode.ALL -> "Ticks on every beat, plus a buzz at each phase change and edge."
                    com.example.media.HapticsMode.CUES_ONLY -> "No beat ticks. Still buzzes at phase changes and edges."
                    com.example.media.HapticsMode.OFF -> "No vibration at all."
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (isAudioSyncSession) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                Text("Edge rest", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Text(
                    "Tapping Edge pauses the pace this long, then it follows the audio again.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    com.example.engine.EdgeRestOverride.REST_CHOICES_SEC.forEach { sec ->
                        FilterChip(selected = edgeRestSec == sec, onClick = { onSetEdgeRest(sec) }, label = { Text("${sec}s") })
                    }
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
            Text("Screen", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            OptionSwitchRow("Low-light colours", "Dimmer, warmer screen", isLowLight) { onToggleLowLight() }
        }
    }
}

@Composable
private fun OptionSwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun IsolatedTimerDisplay(elapsedSec: Long, phaseRemSec: Long, fgColor: Color) {
    // A timed phase shows its countdown big, with the session's total time under it.
    // Open-ended sessions (no phase timer) show the total time big instead.
    val timed = phaseRemSec > 0L
    val mainText = remember(elapsedSec, phaseRemSec) { formatMmSs(if (timed) phaseRemSec else elapsedSec) }
    Text(
        text = mainText,
        style = MaterialTheme.typography.displayLarge,
        color = fgColor,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.testTag("session_main_timer")
    )
    if (timed) {
        Text(
            text = "Total ${formatMmSs(elapsedSec)}",
            style = MaterialTheme.typography.labelLarge,
            color = fgColor.copy(alpha = 0.78f)
        )
    }
}

@Composable
private fun ArousalSparkline(
    trace: List<Pair<Long, Int>>,
    lineColor: Color,
    modifier: Modifier = Modifier
) {
    // One Path for the composable's lifetime: it is reset and refilled on each draw.
    val path = remember { Path() }
    Box(
        modifier = modifier.drawWithCache {
            onDrawBehind {
                if (trace.size < 2) return@onDrawBehind
                path.reset()
                val minT = trace.first().first.toFloat()
                val maxT = trace.last().first.coerceAtLeast(trace.first().first + 1L).toFloat()
                val span = (maxT - minT).coerceAtLeast(1f)
                trace.forEachIndexed { idx, (t, a) ->
                    val x = ((t - minT) / span) * size.width
                    val y = size.height - ((a / 10f) * (size.height - 8f)) - 4f
                    if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, color = lineColor, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
            }
        }
    )
}

@Composable
private fun PostSessionReviewScreen(
    state: SessionLiveState,
    awaitingSave: Boolean,
    completedSessions: List<EdgeSessionEntity>,
    replayEvents: List<EdgeEventEntity>,
    compareEvents: List<EdgeEventEntity>,
    onSave: (focus: Int, distraction: Int, technique: String, notes: String) -> Unit,
    onDiscard: () -> Unit,
    onSelectCompare: (String?) -> Unit,
    onClose: () -> Unit
) {
    var focus by remember { mutableIntStateOf(4) }
    var distraction by remember { mutableIntStateOf(2) }
    var technique by remember { mutableStateOf(state.protocolType?.label ?: state.tempoPattern.label) }
    var notes by remember { mutableStateOf("") }
    var confirmDiscard by remember { mutableStateOf(false) }
    var compareId by remember { mutableStateOf<String?>(null) }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("Session Summary", style = MaterialTheme.typography.headlineMedium)

            // Finish Decision Card
            val outcome = state.finishOutcome ?: FinishOutcome.NOT_USED
            if (outcome != FinishOutcome.NOT_USED) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = if (outcome == FinishOutcome.ALLOWED || outcome == FinishOutcome.ORGASM) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHighest
                        }
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            if (outcome == FinishOutcome.ORGASM) "Orgasm reached" else "Finish Decision: ${outcome.label}",
                            style = MaterialTheme.typography.titleLarge
                        )
                        if (state.finishOddsPercent >= 0) {
                            Text("Locked odds at start: ${state.finishOddsPercent}%", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }

            // Control Score & Metrics
            val summary = state.summary
            if (summary != null) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Card(modifier = Modifier.weight(1f)) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text("${summary.controlScore}/100", style = MaterialTheme.typography.displayMedium, color = MaterialTheme.colorScheme.primary)
                            Text("Control Score", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    Card(modifier = Modifier.weight(1f)) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text("${summary.edgeCount} / ${summary.closeCallCount}", style = MaterialTheme.typography.displayMedium)
                            Text("Edges / Close Calls", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }

            // Adaptive Coach Takeaway
            if (state.coachTakeaway != null) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Adaptive Coach Takeaway", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                        Text(state.coachTakeaway, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }

            // Guardrail Note
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest)) {
                Text(
                    stringResource(R.string.pelvic_discomfort_note),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(12.dp)
                )
            }

            if (awaitingSave) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Quick-Tag Session", style = MaterialTheme.typography.titleMedium)
                        Text("Focus: $focus / 5", style = MaterialTheme.typography.bodyMedium)
                        Slider(value = focus.toFloat(), onValueChange = { focus = it.roundToInt() }, valueRange = 1f..5f, steps = 3)
                        Text("Distraction: $distraction / 5", style = MaterialTheme.typography.bodyMedium)
                        Slider(value = distraction.toFloat(), onValueChange = { distraction = it.roundToInt() }, valueRange = 1f..5f, steps = 3)
                        OutlinedTextField(
                            value = technique,
                            onValueChange = { technique = it },
                            label = { Text("Technique Tag") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = notes,
                            onValueChange = { notes = it },
                            label = { Text("Optional encrypted note") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = { onSave(focus, distraction, technique, notes) },
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("save_session_button")
                            ) { Text("Save Encrypted Log") }
                            OutlinedButton(
                                onClick = { confirmDiscard = true },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) { Text("Discard") }
                        }
                        if (confirmDiscard) {
                            TextButton(onClick = onDiscard) {
                                Text("Confirm Discard Session Data", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            } else {
                // Session Replay & Overlay Comparison
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Session Replay & Overlay Compare", style = MaterialTheme.typography.titleMedium)
                        val eventsForChart = if (replayEvents.isNotEmpty()) replayEvents else state.events.map {
                            EdgeEventEntity(sessionId = state.sessionId, type = it.type, elapsedMillis = it.elapsedMillis, arousalLevel = it.arousalLevel, payload = it.payload)
                        }
                        ReplayTimelineChart(
                            primaryEvents = eventsForChart,
                            compareEvents = compareEvents,
                            primaryColor = MaterialTheme.colorScheme.primary,
                            compareColor = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.fillMaxWidth().height(120.dp)
                        )
                        val others = completedSessions.filter { it.id != state.sessionId }.take(5)
                        if (others.isNotEmpty()) {
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilterChip(
                                    selected = compareId == null,
                                    onClick = { compareId = null; onSelectCompare(null) },
                                    label = { Text("No Overlay") }
                                )
                                others.forEach { other ->
                                    FilterChip(
                                        selected = compareId == other.id,
                                        onClick = { compareId = other.id; onSelectCompare(other.id) },
                                        label = { Text("Score ${other.controlScore} (${other.edgeCount}e)") }
                                    )
                                }
                            }
                        }
                    }
                }
                Button(
                    onClick = onClose,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                ) { Text("Done") }
            }
        }
    }
}

@Composable
private fun ReplayTimelineChart(
    primaryEvents: List<EdgeEventEntity>,
    compareEvents: List<EdgeEventEntity>,
    primaryColor: Color,
    compareColor: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.drawWithCache {
            val primaryPath = Path()
            val comparePath = Path()
            onDrawBehind {
                val maxTime = maxOf(
                    primaryEvents.maxOfOrNull { it.elapsedMillis } ?: 1L,
                    compareEvents.maxOfOrNull { it.elapsedMillis } ?: 1L
                ).coerceAtLeast(1L).toFloat()

                fun drawCurve(evts: List<EdgeEventEntity>, path: Path, color: Color, drawMarkers: Boolean) {
                    val samples = evts.filter { it.arousalLevel != null }
                    path.reset()
                    samples.forEachIndexed { idx, ev ->
                        val x = (ev.elapsedMillis / maxTime) * size.width
                        val y = size.height - ((ev.arousalLevel!! / 10f) * (size.height - 16f)) - 8f
                        if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    if (samples.size >= 2) {
                        drawPath(path, color = color, style = Stroke(width = 2.5.dp.toPx()))
                    }
                    if (drawMarkers) {
                        evts.forEach { ev ->
                            val x = (ev.elapsedMillis / maxTime) * size.width
                            when (ev.type) {
                                "EDGE" -> drawCircle(color = Color(0xFFF59E0B), radius = 5.dp.toPx(), center = Offset(x, 12f))
                                "CLOSE_CALL" -> drawCircle(color = Color(0xFF34D399), radius = 4.dp.toPx(), center = Offset(x, 24f))
                                "LOST_CONTROL" -> drawCircle(color = Color(0xFFEF4444), radius = 5.dp.toPx(), center = Offset(x, 12f))
                                "ORGASM" -> drawCircle(color = Color(0xFFEC4899), radius = 6.dp.toPx(), center = Offset(x, 12f))
                            }
                        }
                    }
                }
                if (compareEvents.isNotEmpty()) drawCurve(compareEvents, comparePath, compareColor.copy(alpha = 0.65f), false)
                drawCurve(primaryEvents, primaryPath, primaryColor, true)
            }
        }
    )
}

private fun formatMmSs(totalSec: Long): String {
    val m = totalSec / 60L
    val s = totalSec % 60L
    return String.format(Locale.US, "%02d:%02d", m, s)
}
