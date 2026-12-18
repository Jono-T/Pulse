package com.example.ui.edge

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.min
import com.example.engine.ArousalTempo
import com.example.engine.ArousalTempoResponse
import com.example.engine.ArousalZone
import kotlin.math.PI
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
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
    displayPrefs: SessionDisplayPrefs = SessionDisplayPrefs(),
    onUpdateDisplayPrefs: (SessionDisplayPrefs) -> Unit = {}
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

    val prefs = displayPrefs
    val zone = ArousalTempo.zone(state.currentArousal)
    val intensity = ArousalTempo.intensity(state.currentArousal)
    var showOptions by remember { mutableStateOf(false) }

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
    val baseAccent = if (isBlackout) Color(0xFF1F3A37) else MaterialTheme.colorScheme.primary
    val targetAccent = if (prefs.arousalColors && !isBlackout) arousalColor(state.currentArousal, baseAccent) else baseAccent
    // Colour eases between zones instead of jumping when the slider moves.
    val accentColor by animateColorAsState(targetAccent, tween(600), label = "arousal_accent")
    val glowAlpha by animateFloatAsState(
        if (prefs.arousalColors && !isBlackout) 0.04f + 0.22f * intensity else 0f,
        tween(600),
        label = "arousal_glow"
    )

    // Halt all Compose animations in Blackout mode for OLED battery discipline. Speed follows
    // the live tempo (which itself reacts to arousal) and the swing grows with arousal.
    val animate = !isBlackout && state.phase != SessionPhase.PAUSED
    val bpmBucket = com.example.engine.SessionTicker.bpmBucket(state.currentBpm)
    val beatMs = (60_000 / bpmBucket).coerceIn(330, 1500)
    val swing = 0.10f + 0.22f * intensity
    val pulseScale: State<Float> = if (!animate) {
        remember { mutableFloatStateOf(0.86f) }
    } else {
        val transition = rememberInfiniteTransition(label = "pulse_ring")
        val spec = remember(beatMs) { infiniteRepeatable<Float>(tween(beatMs), RepeatMode.Reverse) }
        transition.animateFloat(0f, 1f, spec, label = "ring_anim")
    }
    val wavePhase: State<Float> = if (!animate || prefs.visualStyle != SessionVisualStyle.WAVE) {
        remember { mutableFloatStateOf(0f) }
    } else {
        val transition = rememberInfiniteTransition(label = "wave")
        val spec = remember(beatMs) { infiniteRepeatable<Float>(tween(beatMs * 2, easing = LinearEasing), RepeatMode.Restart) }
        transition.animateFloat(0f, 1f, spec, label = "wave_anim")
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = bgColor,
        contentColor = fgColor
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    if (glowAlpha > 0f) {
                        drawRect(
                            Brush.radialGradient(
                                colors = listOf(accentColor.copy(alpha = glowAlpha), Color.Transparent),
                                center = Offset(size.width / 2f, size.height * 0.42f),
                                radius = size.maxDimension * 0.7f
                            )
                        )
                    }
                }
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            // Landscape phones, foldables and tablets put the visual and the controls side by side.
            val wide = maxWidth > maxHeight && maxWidth >= 560.dp
            val shortScreen = maxHeight < 640.dp
            val controlsMaxHeight = maxHeight * 0.62f

            val topBar: @Composable () -> Unit = {
                SessionTopBar(
                    state = state,
                    accentColor = accentColor,
                    fgColor = fgColor,
                    isBlackout = isBlackout,
                    headphonesConnected = headphonesConnected,
                    speakerOverride = speakerOverride,
                    onToggleBlackout = onToggleBlackout,
                    onOpenOptions = { showOptions = true },
                    onStop = onStop
                )
            }
            val notices: @Composable () -> Unit = {
                if (state.breakNudgeMessage != null && !isBlackout) {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(state.breakNudgeMessage, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            IconButton(onClick = onDismissBreakNudge) {
                                Icon(Icons.Default.Close, contentDescription = "Dismiss break prompt")
                            }
                        }
                    }
                }
                if (state.currentCardTitle != null && !isBlackout) {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(state.currentCardTitle, style = MaterialTheme.typography.titleMedium, color = accentColor)
                            Text(state.currentCardInstruction ?: "", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
            val visualZone: @Composable (Modifier) -> Unit = { mod ->
                SessionVisualZone(
                    modifier = mod,
                    state = state,
                    prefs = prefs,
                    elapsedSec = elapsedSec,
                    phaseRemSec = phaseRemSec,
                    isBlackout = isBlackout,
                    fgColor = fgColor,
                    accentColor = accentColor,
                    intensity = intensity,
                    pulse = pulseScale,
                    swing = swing,
                    wavePhase = wavePhase,
                    onTapEdge = onTapEdge,
                    onPause = onPause,
                    onResume = onResume
                )
            }
            val controls: @Composable () -> Unit = {
                if (!isBlackout) {
                    SessionControls(
                        state = state,
                        prefs = prefs,
                        zone = zone,
                        accentColor = accentColor,
                        shortScreen = shortScreen,
                        isLowLight = isLowLight,
                        headphonesConnected = headphonesConnected,
                        speakerOverride = speakerOverride,
                        audioCuesEnabled = audioCuesEnabled,
                        ambientSound = ambientSound,
                        onTapEdge = onTapEdge,
                        onTapCloseCall = onTapCloseCall,
                        onPause = onPause,
                        onResume = onResume,
                        onArousalChange = onArousalChange,
                        onLostControl = onLostControl,
                        onOpenOptions = { showOptions = true },
                        onToggleLowLight = onToggleLowLight,
                        onSetAmbient = onSetAmbient,
                        onToggleAudioCues = onToggleAudioCues,
                        onToggleSpeakerOverride = onToggleSpeakerOverride
                    )
                }
            }

            if (wide) {
                Row(modifier = Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(
                        modifier = Modifier.weight(1.1f).fillMaxHeight(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        topBar()
                        notices()
                        visualZone(Modifier.weight(1f).fillMaxWidth())
                    }
                    if (!isBlackout) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)
                        ) {
                            controls()
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(if (shortScreen) 6.dp else 10.dp)
                ) {
                    topBar()
                    notices()
                    visualZone(Modifier.weight(1f).fillMaxWidth())
                    // Controls scroll on their own if a very short screen can't fit them, so the
                    // visual keeps at least its minimum size.
                    Column(
                        modifier = Modifier
                            .heightIn(max = controlsMaxHeight)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(if (shortScreen) 6.dp else 10.dp)
                    ) {
                        controls()
                    }
                }
            }
        }
    }

    if (showOptions) {
        SessionOptionsSheet(
            prefs = prefs,
            isLowLight = isLowLight,
            headphonesConnected = headphonesConnected,
            speakerOverride = speakerOverride,
            audioCuesEnabled = audioCuesEnabled,
            ambientSound = ambientSound,
            onUpdatePrefs = onUpdateDisplayPrefs,
            onToggleLowLight = onToggleLowLight,
            onSetAmbient = onSetAmbient,
            onToggleAudioCues = onToggleAudioCues,
            onToggleSpeakerOverride = onToggleSpeakerOverride,
            onDismiss = { showOptions = false }
        )
    }
}

/** Calm uses the theme accent, then blends through amber and orange to red at the edge. */
private fun arousalColor(arousal: Int, base: Color): Color {
    val amber = Color(0xFFF2B84B)
    val orange = Color(0xFFFF7A45)
    val red = Color(0xFFFF3D5A)
    val a = arousal.coerceIn(0, 10).toFloat()
    return when {
        a <= 3f -> base
        a <= 6f -> lerp(base, amber, (a - 3f) / 3f)
        a <= 8f -> lerp(amber, orange, (a - 6f) / 2f)
        else -> lerp(orange, red, (a - 8f) / 2f)
    }
}

@Composable
private fun SessionTopBar(
    state: SessionLiveState,
    accentColor: Color,
    fgColor: Color,
    isBlackout: Boolean,
    headphonesConnected: Boolean,
    speakerOverride: Boolean,
    onToggleBlackout: () -> Unit,
    onOpenOptions: () -> Unit,
    onStop: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                "${state.mode.label} • ${state.phase.displayName}",
                style = MaterialTheme.typography.titleMedium,
                color = accentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                if (headphonesConnected) "Headphones active"
                else if (speakerOverride) "Speaker override (this session only)"
                else "Haptics only (no headphones)",
                style = MaterialTheme.typography.labelSmall,
                color = fgColor.copy(alpha = 0.7f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        TextButton(onClick = onToggleBlackout, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(if (isBlackout) "Wake" else "Blackout", maxLines = 1)
        }
        if (!isBlackout) {
            IconButton(onClick = onOpenOptions, modifier = Modifier.testTag("session_options_button")) {
                Icon(Icons.Default.Settings, contentDescription = "Session options")
            }
        }
        Button(
            onClick = onStop,
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            contentPadding = PaddingValues(horizontal = 16.dp),
            modifier = Modifier.heightIn(min = 48.dp).testTag("stop_session_button")
        ) {
            Text("Stop", maxLines = 1)
        }
    }
}

/** One-handed gesture zone with the live visual and timer, sized to whatever space is left. */
@Composable
private fun SessionVisualZone(
    modifier: Modifier,
    state: SessionLiveState,
    prefs: SessionDisplayPrefs,
    elapsedSec: Long,
    phaseRemSec: Long,
    isBlackout: Boolean,
    fgColor: Color,
    accentColor: Color,
    intensity: Float,
    pulse: State<Float>,
    swing: Float,
    wavePhase: State<Float>,
    onTapEdge: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit
) {
    BoxWithConstraints(
        modifier = modifier
            .heightIn(min = 120.dp)
            .pointerInput(state.phase) {
                detectTapGestures(
                    onTap = { onTapEdge() },
                    onLongPress = { onPause() },
                    onDoubleTap = { onResume() }
                )
            }
            .testTag("session_gesture_zone"),
        contentAlignment = Alignment.Center
    ) {
        val side = (min(maxWidth, maxHeight) * prefs.visualSize.fraction).coerceIn(110.dp, 520.dp)
        val wave = prefs.visualStyle == SessionVisualStyle.WAVE
        // Reused for the wave so drawing allocates nothing per frame.
        val wavePath = remember { Path() }
        Box(
            modifier = Modifier
                .then(if (wave) Modifier.fillMaxWidth().height(side) else Modifier.size(side))
                .drawWithCache {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val maxRadius = size.minDimension / 2f - 6.dp.toPx()
                    val strokePx = (3.dp + 3.dp * intensity).toPx()
                    onDrawBehind {
                        val p = pulse.value
                        val scale = 1f - swing + swing * p
                        when (prefs.visualStyle) {
                            SessionVisualStyle.RING -> {
                                val r = maxRadius * scale
                                drawCircle(accentColor.copy(alpha = if (isBlackout) 0.25f else 0.10f + 0.12f * intensity), r, center)
                                drawCircle(
                                    accentColor.copy(alpha = if (isBlackout) 0.45f else 0.8f),
                                    r, center, style = Stroke(width = strokePx)
                                )
                                if (!isBlackout && intensity > 0.35f) {
                                    // Echo ring that ripples outward harder as arousal climbs.
                                    drawCircle(
                                        accentColor.copy(alpha = (1f - p) * 0.5f * intensity),
                                        (r + maxRadius * 0.12f * p).coerceAtMost(size.minDimension / 2f),
                                        center,
                                        style = Stroke(width = strokePx / 2f)
                                    )
                                }
                            }
                            SessionVisualStyle.ORB -> {
                                val r = maxRadius * scale
                                drawCircle(
                                    Brush.radialGradient(
                                        colors = listOf(
                                            accentColor.copy(alpha = if (isBlackout) 0.35f else 0.45f + 0.4f * intensity),
                                            accentColor.copy(alpha = 0.12f),
                                            Color.Transparent
                                        ),
                                        center = center,
                                        radius = r.coerceAtLeast(1f)
                                    ),
                                    r,
                                    center
                                )
                            }
                            SessionVisualStyle.WAVE -> {
                                val cycles = 1.5f + 2.5f * intensity
                                val amp = size.height / 2f * (0.18f + 0.62f * intensity) * scale
                                val shift = wavePhase.value * 2f * PI.toFloat()
                                wavePath.reset()
                                val steps = 64
                                for (i in 0..steps) {
                                    val x = size.width * i / steps
                                    val y = center.y + amp * sin(shift + cycles * 2f * PI.toFloat() * i / steps)
                                    if (i == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
                                }
                                drawPath(
                                    wavePath,
                                    accentColor.copy(alpha = if (isBlackout) 0.45f else 0.85f),
                                    style = Stroke(width = strokePx, cap = StrokeCap.Round)
                                )
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(horizontal = 8.dp)
            ) {
                IsolatedTimerDisplay(elapsedSec = elapsedSec, phaseRemSec = phaseRemSec, fgColor = fgColor, visualSide = side)
                val hintStyle = if (side < 200.dp) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelLarge
                if (state.phase == SessionPhase.BREATHE && !isBlackout) {
                    val cycle = (elapsedSec % 10L)
                    val breathCue = if (cycle < 4L) "Inhale (4s)" else "Exhale (6s)"
                    Text(breathCue, style = MaterialTheme.typography.titleMedium, color = accentColor)
                } else if (state.phase == SessionPhase.SQUEEZE) {
                    Text("Apply gentle steady pressure", style = hintStyle, color = accentColor, textAlign = TextAlign.Center)
                } else if (state.isAwaitingArousalGate) {
                    Text(
                        "Drop arousal <= 3 to resume",
                        style = hintStyle,
                        color = MaterialTheme.colorScheme.secondary,
                        textAlign = TextAlign.Center
                    )
                } else if (!isBlackout && side >= 160.dp) {
                    Text(
                        "Tap = Edge • Hold = Pause • 2x Tap = Resume",
                        style = MaterialTheme.typography.labelSmall,
                        color = fgColor.copy(alpha = 0.65f),
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SessionControls(
    state: SessionLiveState,
    prefs: SessionDisplayPrefs,
    zone: ArousalZone,
    accentColor: Color,
    shortScreen: Boolean,
    isLowLight: Boolean,
    headphonesConnected: Boolean,
    speakerOverride: Boolean,
    audioCuesEnabled: Boolean,
    ambientSound: AmbientSoundType,
    onTapEdge: () -> Unit,
    onTapCloseCall: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onArousalChange: (Int) -> Unit,
    onLostControl: () -> Unit,
    onOpenOptions: () -> Unit,
    onToggleLowLight: () -> Unit,
    onSetAmbient: (AmbientSoundType) -> Unit,
    onToggleAudioCues: (Boolean) -> Unit,
    onToggleSpeakerOverride: (Boolean) -> Unit
) {
    if (prefs.showSparkline && state.arousalTrace.size >= 2) {
        ArousalSparkline(
            trace = state.arousalTrace,
            lineColor = accentColor,
            modifier = Modifier.fillMaxWidth().height(if (shortScreen) 34.dp else 52.dp)
        )
    }

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text("Edges: ${state.edgeCount}", style = MaterialTheme.typography.titleMedium)
        Text("Close Calls: ${state.closeCallCount}", style = MaterialTheme.typography.titleMedium)
        if (state.finishOddsPercent >= 0) {
            Text(
                if (state.oddsHidden) "Odds: Hidden" else "Odds: ${state.finishOddsPercent}%",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.align(Alignment.CenterVertically)
            )
        }
    }

    Column {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Arousal", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.width(8.dp))
            Surface(
                color = accentColor.copy(alpha = 0.18f),
                contentColor = accentColor,
                shape = MaterialTheme.shapes.small
            ) {
                Text(
                    zone.label,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
            Spacer(Modifier.weight(1f))
            if (prefs.arousalTempo != ArousalTempoResponse.OFF && state.phase == SessionPhase.BUILD) {
                Text(
                    "${state.currentBpm} bpm  ",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text("${state.currentArousal} / 10", style = MaterialTheme.typography.labelLarge, color = accentColor)
        }
        Slider(
            value = state.currentArousal.toFloat(),
            onValueChange = { onArousalChange(it.roundToInt()) },
            valueRange = 0f..10f,
            steps = 9,
            colors = SliderDefaults.colors(
                thumbColor = accentColor,
                activeTrackColor = accentColor,
                activeTickColor = accentColor.copy(alpha = 0.6f)
            ),
            modifier = Modifier.testTag("arousal_slider")
        )
        if (prefs.zonePrompts && !state.isAwaitingArousalGate) {
            Text(
                zone.prompt,
                style = MaterialTheme.typography.bodySmall,
                color = if (zone == ArousalZone.HIGH || zone == ArousalZone.EDGE) accentColor
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val pad = PaddingValues(horizontal = 8.dp)
        Button(
            onClick = onTapEdge,
            contentPadding = pad,
            colors = ButtonDefaults.buttonColors(
                containerColor = accentColor,
                contentColor = if (accentColor.luminance() > 0.5f) Color.Black else Color.White
            ),
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("edge_button")
        ) { Text("Edge", maxLines = 1) }
        OutlinedButton(
            onClick = onTapCloseCall,
            contentPadding = pad,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("close_call_button")
        ) { Text("Close Call", maxLines = 1, overflow = TextOverflow.Ellipsis) }
        OutlinedButton(
            onClick = { if (state.phase == SessionPhase.PAUSED) onResume() else onPause() },
            contentPadding = pad,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
        ) { Text(if (state.phase == SessionPhase.PAUSED) "Resume" else "Pause", maxLines = 1) }
    }

    if (prefs.compactControls) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = onLostControl, modifier = Modifier.heightIn(min = 48.dp)) { Text("Lost Control") }
            TextButton(onClick = onOpenOptions, modifier = Modifier.heightIn(min = 48.dp)) { Text("Sound & options") }
        }
    } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onLostControl, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Lost Control")
            }
            SessionToggleChips(
                isLowLight = isLowLight,
                headphonesConnected = headphonesConnected,
                speakerOverride = speakerOverride,
                audioCuesEnabled = audioCuesEnabled,
                ambientSound = ambientSound,
                onToggleLowLight = onToggleLowLight,
                onSetAmbient = onSetAmbient,
                onToggleAudioCues = onToggleAudioCues,
                onToggleSpeakerOverride = onToggleSpeakerOverride
            )
        }
    }
}

@Composable
private fun SessionToggleChips(
    isLowLight: Boolean,
    headphonesConnected: Boolean,
    speakerOverride: Boolean,
    audioCuesEnabled: Boolean,
    ambientSound: AmbientSoundType,
    onToggleLowLight: () -> Unit,
    onSetAmbient: (AmbientSoundType) -> Unit,
    onToggleAudioCues: (Boolean) -> Unit,
    onToggleSpeakerOverride: (Boolean) -> Unit
) {
    FilterChip(selected = isLowLight, onClick = onToggleLowLight, label = { Text("Low-Light") })
    FilterChip(selected = audioCuesEnabled, onClick = { onToggleAudioCues(!audioCuesEnabled) }, label = { Text("Voice Cues") })
    if (!headphonesConnected) {
        FilterChip(
            selected = speakerOverride,
            onClick = { onToggleSpeakerOverride(!speakerOverride) },
            label = { Text("Speaker Override") }
        )
    }
    AmbientSoundType.entries.forEach { amb ->
        FilterChip(selected = ambientSound == amb, onClick = { onSetAmbient(amb) }, label = { Text(amb.label) })
    }
}

/** Live-editable look and feel; changes apply to the running session straight away. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SessionOptionsSheet(
    prefs: SessionDisplayPrefs,
    isLowLight: Boolean,
    headphonesConnected: Boolean,
    speakerOverride: Boolean,
    audioCuesEnabled: Boolean,
    ambientSound: AmbientSoundType,
    onUpdatePrefs: (SessionDisplayPrefs) -> Unit,
    onToggleLowLight: () -> Unit,
    onSetAmbient: (AmbientSoundType) -> Unit,
    onToggleAudioCues: (Boolean) -> Unit,
    onToggleSpeakerOverride: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Session options", style = MaterialTheme.typography.titleLarge)
            SessionDisplaySettings(prefs = prefs, onUpdate = onUpdatePrefs)
            HorizontalDivider()
            Text("Sound and light", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SessionToggleChips(
                    isLowLight = isLowLight,
                    headphonesConnected = headphonesConnected,
                    speakerOverride = speakerOverride,
                    audioCuesEnabled = audioCuesEnabled,
                    ambientSound = ambientSound,
                    onToggleLowLight = onToggleLowLight,
                    onSetAmbient = onSetAmbient,
                    onToggleAudioCues = onToggleAudioCues,
                    onToggleSpeakerOverride = onToggleSpeakerOverride
                )
            }
        }
    }
}

/** Shared by the in-session sheet and the Edge Mode Train tab. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SessionDisplaySettings(prefs: SessionDisplayPrefs, onUpdate: (SessionDisplayPrefs) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Visual", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SessionVisualStyle.entries.forEach { s ->
                FilterChip(
                    selected = prefs.visualStyle == s,
                    onClick = { onUpdate(prefs.copy(visualStyle = s)) },
                    label = { Text(s.label) }
                )
            }
        }
        Text("Visual size", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SessionVisualSize.entries.forEach { s ->
                FilterChip(
                    selected = prefs.visualSize == s,
                    onClick = { onUpdate(prefs.copy(visualSize = s)) },
                    label = { Text(s.label) }
                )
            }
        }
        Text("Tempo reacts to arousal", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ArousalTempoResponse.entries.forEach { r ->
                FilterChip(
                    selected = prefs.arousalTempo == r,
                    onClick = { onUpdate(prefs.copy(arousalTempo = r)) },
                    label = { Text(r.label) }
                )
            }
        }
        Text(
            prefs.arousalTempo.description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        SettingSwitch("Colour shifts with arousal", prefs.arousalColors) { onUpdate(prefs.copy(arousalColors = it)) }
        SettingSwitch("Buzz when entering High or Edge", prefs.zoneHaptics) { onUpdate(prefs.copy(zoneHaptics = it)) }
        SettingSwitch("Show zone prompts", prefs.zonePrompts) { onUpdate(prefs.copy(zonePrompts = it)) }
        SettingSwitch("Show arousal graph", prefs.showSparkline) { onUpdate(prefs.copy(showSparkline = it)) }
        SettingSwitch("Compact controls", prefs.compactControls) { onUpdate(prefs.copy(compactControls = it)) }
    }
}

@Composable
private fun SettingSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun IsolatedTimerDisplay(elapsedSec: Long, phaseRemSec: Long, fgColor: Color, visualSide: Dp) {
    val mainText = remember(elapsedSec) { formatMmSs(elapsedSec) }
    val style = when {
        visualSide < 170.dp -> MaterialTheme.typography.headlineMedium
        visualSide < 250.dp -> MaterialTheme.typography.displaySmall
        visualSide < 340.dp -> MaterialTheme.typography.displayMedium
        else -> MaterialTheme.typography.displayLarge
    }
    Text(
        text = mainText,
        style = style,
        color = fgColor,
        fontWeight = FontWeight.Bold,
        maxLines = 1
    )
    if (phaseRemSec > 0L) {
        Text(
            text = "Phase ${formatMmSs(phaseRemSec)}",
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
                        containerColor = if (outcome == FinishOutcome.ALLOWED) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        }
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text("Finish Decision: ${outcome.label}", style = MaterialTheme.typography.titleLarge)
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
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Adaptive Coach Takeaway", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                        Text(state.coachTakeaway, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }

            // Guardrail Note
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Text(
                    stringResource(R.string.pelvic_discomfort_note),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(12.dp)
                )
            }

            if (awaitingSave) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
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
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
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
