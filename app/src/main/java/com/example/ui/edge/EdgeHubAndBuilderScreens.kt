package com.example.ui.edge

import android.content.Intent
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.saveable.rememberSaveable
import com.example.R
import com.example.data.*
import com.example.engine.*
import com.example.ui.components.LocalSuppressNextStopLock
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EdgeModeHubScreen(
    coachModel: CoachModelEntity?,
    cards: List<ChallengeCardEntity>,
    programs: List<ProgramProgressEntity>,
    achievements: List<AchievementEntity>,
    routines: List<RoutineTemplateEntity>,
    activeChallenge: ChallengeEntity?,
    kegels: List<KegelSessionEntity>,
    settings: VaultFeatureSettingsEntity,
    onStartFree: (odds: Int, hidden: Boolean) -> Unit,
    onStartGuided: (DifficultyPreset, TempoPattern, Int, Int, Boolean, ProtocolType?, String?) -> Unit,
    onStartDeck: (Int, Boolean) -> Unit,
    onStartOrgasm: (OrgasmPace, Int) -> Unit = { _, _ -> },
    orgasmConfig: OrgasmConfig = OrgasmConfig(),
    onUpdateOrgasmConfig: ((OrgasmConfig) -> OrgasmConfig) -> Unit = {},
    onStartOrgasmWithConfig: (OrgasmConfig) -> Unit = { onStartOrgasm(it.pace, it.edgesFirst) },
    onStartRoutine: (RoutineTemplateEntity, Int, Boolean, Boolean) -> Unit,
    onToggleCard: (ChallengeCardEntity) -> Unit,
    onCreateCard: (String, String) -> Unit,
    onResetPrograms: () -> Unit,
    onSaveRoutine: (String, String, List<RoutineBlock>) -> Unit,
    onTogglePinRoutine: (RoutineTemplateEntity) -> Unit,
    onDeleteRoutine: (RoutineTemplateEntity) -> Unit,
    onExportRoutine: (android.net.Uri, RoutineTemplateEntity, String?) -> Unit,
    onImportRoutine: (android.net.Uri, String?) -> Unit,
    onCompleteKegel: (String, Int, Int) -> Unit,
    onStartChallenge: (String, String, Int, Int, Int, String?) -> Unit,
    onEndChallengeWithPin: (ChallengeEntity, String?, (Boolean, String) -> Unit) -> Unit,
    audioSync: AudioSyncUiState = AudioSyncUiState.Idle,
    onPickAudio: (android.net.Uri, String) -> Unit = { _, _ -> },
    onClearAudio: () -> Unit = {},
    onStartAudioSync: (odds: Int, hidden: Boolean) -> Unit = { _, _ -> },
    onRedoAudio: () -> Unit = {},
    onImportAnalysis: (android.net.Uri, android.net.Uri?, String?) -> Unit = { _, _, _ -> },
    onExportAnalysis: (android.net.Uri) -> Unit = {},
    onImportPacingText: (String, android.net.Uri?, String?) -> Unit = { _, _, _ -> },
    pacingEditor: PacingEditorHooks = PacingEditorHooks()
) {
    var subTab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf("Train", "Orgasm", "Protocols", "Builder", "Kegel", "Challenges")
    // Back from an inner tab returns to Train before leaving Edge Mode.
    BackHandler(enabled = subTab != 0) { subTab = 0 }

    Column(modifier = Modifier.fillMaxSize()) {
        ScrollableTabRow(selectedTabIndex = subTab, edgePadding = 12.dp) {
            tabs.forEachIndexed { idx, title ->
                Tab(
                    selected = subTab == idx,
                    onClick = { subTab = idx },
                    text = { Text(title) }
                )
            }
        }

        when (subTab) {
            0 -> EdgeTrainTab(
                challengeOdds = activeChallenge?.currentOdds,
                coachModel = coachModel,
                cards = cards,
                programs = programs,
                achievements = achievements,
                onStartFree = onStartFree,
                onStartGuided = onStartGuided,
                onStartDeck = onStartDeck,
                onToggleCard = onToggleCard,
                onCreateCard = onCreateCard,
                onResetPrograms = onResetPrograms,
                audioSync = audioSync,
                onPickAudio = onPickAudio,
                onClearAudio = onClearAudio,
                onStartAudioSync = onStartAudioSync,
                onRedoAudio = onRedoAudio,
                onImportAnalysis = onImportAnalysis,
                onExportAnalysis = onExportAnalysis,
                onImportPacingText = onImportPacingText,
                pacingEditor = pacingEditor,
                onUseInOrgasmMode = {
                    onUpdateOrgasmConfig { it.copy(useLinkedAudio = true) }
                    subTab = 1
                }
            )
            1 -> OrgasmModeTab(
                config = orgasmConfig,
                audioSync = audioSync,
                onPickAudio = onPickAudio,
                onClearAudio = onClearAudio,
                onUpdateConfig = onUpdateOrgasmConfig,
                onStart = onStartOrgasmWithConfig
            )
            2 -> ProtocolsTab(onStartProtocol = { proto, preset, odds ->
                onStartGuided(preset, TempoPattern.CONSTANT, 5, odds, false, proto, null)
            })
            3 -> CustomBuilderTab(
                routines = routines,
                onStartRoutine = onStartRoutine,
                onSaveRoutine = onSaveRoutine,
                onTogglePin = onTogglePinRoutine,
                onDelete = onDeleteRoutine,
                onExportRoutine = onExportRoutine,
                onImportRoutine = onImportRoutine
            )
            4 -> KegelTrainerTab(
                kegelHistory = kegels,
                onCompleteKegel = onCompleteKegel
            )
            5 -> ChallengesAndPartnerTab(
                activeChallenge = activeChallenge,
                routines = routines,
                onStartChallenge = onStartChallenge,
                onEndChallenge = onEndChallengeWithPin,
                onStartPartnerSession = { r, odds, hidden -> onStartRoutine(r, odds, hidden, true) }
            )
        }
    }
}

/** Orgasm Mode: a session built to finish, with optional linked audio, custom curve, and release controls. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OrgasmModeTab(
    config: OrgasmConfig,
    audioSync: AudioSyncUiState,
    onPickAudio: (android.net.Uri, String) -> Unit,
    onClearAudio: () -> Unit,
    onUpdateConfig: ((OrgasmConfig) -> OrgasmConfig) -> Unit,
    onStart: (OrgasmConfig) -> Unit
) {
    val context = LocalContext.current
    val suppressNextStopLock = LocalSuppressNextStopLock.current
    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val name = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull() ?: "Audio track"
            onPickAudio(uri, name)
            onUpdateConfig { it.copy(useLinkedAudio = true) }
        }
    }

    val readyAudio = audioSync as? AudioSyncUiState.Ready
    val audioLinkedActive = config.useLinkedAudio && readyAudio != null
    val curvePoints = remember(config) { OrgasmPlan.previewCurve(config) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Orgasm Mode", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "Built to finish with your own curve or a linked audio track. When the release climb ends, Pulse holds peak pace until you tap \"I came\".",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }

        // Audio track slot
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Use audio track", style = MaterialTheme.typography.titleMedium)
                        Switch(
                            checked = config.useLinkedAudio,
                            onCheckedChange = { enabled -> onUpdateConfig { it.copy(useLinkedAudio = enabled) } },
                            modifier = Modifier.testTag("orgasm_use_audio_switch")
                        )
                    }
                    AnimatedVisibility(visible = config.useLinkedAudio) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            when (audioSync) {
                                AudioSyncUiState.Idle -> {
                                    Text(
                                        "Pick an audio file and Pulse will sync the pace to its plan, then hold peak pace when it finishes.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    FilledTonalButton(
                                        onClick = {
                                            suppressNextStopLock()
                                            audioPicker.launch(arrayOf("audio/*"))
                                        },
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("orgasm_pick_audio_button")
                                    ) { Text("Choose audio file") }
                                }
                                is AudioSyncUiState.Working -> {
                                    Text(audioSync.stage, style = MaterialTheme.typography.bodyMedium)
                                    val p = audioSync.progress
                                    if (p != null) LinearProgressIndicator(progress = { p.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                                    else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                }
                                is AudioSyncUiState.Error -> {
                                    Text(audioSync.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                    OutlinedButton(
                                        onClick = {
                                            suppressNextStopLock()
                                            audioPicker.launch(arrayOf("audio/*"))
                                        },
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    ) { Text("Choose another file") }
                                }
                                is AudioSyncUiState.Ready -> {
                                    val mins = audioSync.durationMillis / 60_000
                                    val secs = (audioSync.durationMillis / 1000) % 60
                                    Text(audioSync.trackName, style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        "%d:%02d • Linked with Peak Hold tail".format(mins, secs),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TextButton(
                                            onClick = {
                                                suppressNextStopLock()
                                                audioPicker.launch(arrayOf("audio/*"))
                                            },
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        ) { Text("Change track") }
                                        TextButton(
                                            onClick = {
                                                onClearAudio()
                                                onUpdateConfig { it.copy(useLinkedAudio = false) }
                                            },
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        ) { Text("Unlink") }
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("Pause audio during Edge rest", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                        Switch(
                                            checked = config.pauseAudioOnEdgeRest,
                                            onCheckedChange = { v -> onUpdateConfig { it.copy(pauseAudioOnEdgeRest = v) } },
                                            modifier = Modifier.testTag("orgasm_pause_audio_on_rest_switch")
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Pace & Custom Curve card (hidden only if audio drives the whole track, still editable for Peak Hold fallback)
        if (!audioLinkedActive) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Pace & curve", style = MaterialTheme.typography.titleMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OrgasmPace.entries.forEach { p ->
                                FilterChip(
                                    selected = config.pace == p,
                                    onClick = { onUpdateConfig { it.copy(pace = p) } },
                                    label = { Text(p.label) },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("orgasm_pace_${p.name.lowercase()}")
                                )
                            }
                        }
                        Text(config.pace.summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

                        OrgasmCurvePreview(points = curvePoints)

                        AnimatedVisibility(visible = config.pace == OrgasmPace.CUSTOM) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                LabeledIntSlider(
                                    label = "Warm-up",
                                    valueText = "${config.customWarmupSec}s",
                                    value = config.customWarmupSec.toFloat(),
                                    range = OrgasmPlan.MIN_WARMUP_SEC.toFloat()..OrgasmPlan.MAX_WARMUP_SEC.toFloat(),
                                    onChange = { v -> onUpdateConfig { it.copy(customWarmupSec = (v / 15f).roundToInt() * 15) } }
                                )
                                LabeledIntSlider(
                                    label = "Edge build",
                                    valueText = "${config.customEdgeBuildSec}s",
                                    value = config.customEdgeBuildSec.toFloat(),
                                    range = OrgasmPlan.MIN_EDGE_BUILD_SEC.toFloat()..OrgasmPlan.MAX_EDGE_BUILD_SEC.toFloat(),
                                    onChange = { v -> onUpdateConfig { it.copy(customEdgeBuildSec = (v / 15f).roundToInt() * 15) } }
                                )
                                LabeledIntSlider(
                                    label = "Release climb",
                                    valueText = "${config.customReleaseSec}s",
                                    value = config.customReleaseSec.toFloat(),
                                    range = OrgasmPlan.MIN_RELEASE_SEC.toFloat()..OrgasmPlan.MAX_RELEASE_SEC.toFloat(),
                                    onChange = { v -> onUpdateConfig { it.copy(customReleaseSec = (v / 15f).roundToInt() * 15) } }
                                )
                                LabeledIntSlider(
                                    label = "Base pace",
                                    valueText = "${config.customBaseBpm} BPM",
                                    value = config.customBaseBpm.toFloat(),
                                    range = OrgasmPlan.MIN_BASE_BPM.toFloat()..OrgasmPlan.MAX_BASE_BPM.toFloat(),
                                    onChange = { v -> onUpdateConfig { it.copy(customBaseBpm = v.roundToInt()) } }
                                )
                                LabeledIntSlider(
                                    label = "Peak pace",
                                    valueText = "${config.customPeakBpm} BPM",
                                    value = config.customPeakBpm.toFloat(),
                                    range = OrgasmPlan.MIN_PEAK_BPM.toFloat()..OrgasmPlan.MAX_PEAK_BPM.toFloat(),
                                    onChange = { v -> onUpdateConfig { it.copy(customPeakBpm = v.roundToInt()) } }
                                )
                            }
                        }
                    }
                }
            }
        }

        // Edge & Release options card
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Edge & release options", style = MaterialTheme.typography.titleMedium)

                    if (!audioLinkedActive) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Edges first", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                if (config.edgesFirst == 0) "None" else "${config.edgesFirst}",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Slider(
                            value = config.edgesFirst.toFloat(),
                            onValueChange = { v -> onUpdateConfig { it.copy(edgesFirst = v.roundToInt()) } },
                            valueRange = 0f..OrgasmPlan.MAX_EDGES_FIRST.toFloat(),
                            steps = OrgasmPlan.MAX_EDGES_FIRST - 1
                        )
                        Text("Edge rhythm", style = MaterialTheme.typography.bodyMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TempoPattern.entries.forEach { t ->
                                FilterChip(
                                    selected = config.edgeRhythm == t,
                                    onClick = { onUpdateConfig { it.copy(edgeRhythm = t) } },
                                    label = { Text(t.label) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                    }

                    Text("Edge-tap rest length", style = MaterialTheme.typography.bodyMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        EdgeRestOverride.REST_CHOICES_SEC.forEach { sec ->
                            FilterChip(
                                selected = config.edgeRestSec == sec,
                                onClick = { onUpdateConfig { it.copy(edgeRestSec = sec) } },
                                label = { Text("${sec}s") },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }

                    Text("Peak hold", style = MaterialTheme.typography.bodyMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PeakHoldMode.entries.forEach { mode ->
                            FilterChip(
                                selected = config.peakHoldMode == mode,
                                onClick = { onUpdateConfig { it.copy(peakHoldMode = mode) } },
                                label = { Text(mode.label) },
                                modifier = Modifier.heightIn(min = 48.dp).testTag("peak_hold_${mode.name.lowercase()}")
                            )
                        }
                    }
                    Text(
                        if (audioLinkedActive) "After the track ends, peak pace holds for ${config.peakHoldMode.label.lowercase()}."
                        else "Tap Edge when close to rest for ${config.edgeRestSec}s before the next climb.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        item {
            val estMinutes = if (audioLinkedActive && readyAudio != null) {
                (((readyAudio.durationMillis + config.peakHoldMode.holdSec * 1000L) + 59_999L) / 60_000L).toInt()
            } else {
                OrgasmPlan.totalMinutes(config)
            }
            val startLabel = when {
                config.useLinkedAudio && readyAudio != null -> "Start Orgasm Mode with audio (~$estMinutes min)"
                config.useLinkedAudio && readyAudio == null -> "Pick an audio track or turn off audio link"
                else -> "Start Orgasm Mode (~$estMinutes min)"
            }
            Button(
                onClick = { onStart(config) },
                enabled = !config.useLinkedAudio || readyAudio != null,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("start_orgasm_session_button")
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(startLabel)
            }
        }
    }
}

@Composable
private fun LabeledIntSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit
) {
    Column {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(valueText, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range)
    }
}

@Composable
private fun OrgasmCurvePreview(points: List<Float>) {
    if (points.size < 2) return
    val lineColor = MaterialTheme.colorScheme.primary
    val baseColor = MaterialTheme.colorScheme.outlineVariant
    Canvas(modifier = Modifier.fillMaxWidth().height(56.dp)) {
        val w = size.width
        val h = size.height
        drawLine(baseColor, Offset(0f, h - 2f), Offset(w, h - 2f), strokeWidth = 2f)
        val path = Path()
        points.forEachIndexed { i, v ->
            val x = w * i / (points.size - 1)
            val y = h - 6f - (h - 12f) * v.coerceIn(0f, 1f)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, lineColor, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round))
    }
}

@Composable
private fun EdgeTrainTab(
    challengeOdds: Int?,
    coachModel: CoachModelEntity?,
    cards: List<ChallengeCardEntity>,
    programs: List<ProgramProgressEntity>,
    achievements: List<AchievementEntity>,
    onStartFree: (odds: Int, hidden: Boolean) -> Unit,
    onStartGuided: (DifficultyPreset, TempoPattern, Int, Int, Boolean, ProtocolType?, String?) -> Unit,
    onStartDeck: (Int, Boolean) -> Unit,
    onToggleCard: (ChallengeCardEntity) -> Unit,
    onCreateCard: (String, String) -> Unit,
    onResetPrograms: () -> Unit,
    audioSync: AudioSyncUiState,
    onPickAudio: (android.net.Uri, String) -> Unit,
    onClearAudio: () -> Unit,
    onStartAudioSync: (odds: Int, hidden: Boolean) -> Unit,
    onRedoAudio: () -> Unit,
    onImportAnalysis: (android.net.Uri, android.net.Uri?, String?) -> Unit,
    onExportAnalysis: (android.net.Uri) -> Unit,
    onImportPacingText: (String, android.net.Uri?, String?) -> Unit,
    pacingEditor: PacingEditorHooks,
    onUseInOrgasmMode: () -> Unit
) {
    var useOdds by remember { mutableStateOf(false) }
    var oddsPercent by remember { mutableIntStateOf(30) }
    var oddsHidden by remember { mutableStateOf(false) }
    var preset by remember { mutableStateOf(DifficultyPreset.STANDARD) }
    var tempo by remember { mutableStateOf(TempoPattern.WAVE) }
    var newCardTitle by remember { mutableStateOf("") }
    var newCardDesc by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest)) {
                Text(
                    stringResource(R.string.pelvic_discomfort_note),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        if (coachModel != null && coachModel.sampleCount > 0) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text("Adaptive Coach Timing Model", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Rolling median edge: ${coachModel.medianTimeToEdgeSec}s • Recovery: ${coachModel.medianRecoverySec}s • Auto-tuned Build: ${coachModel.suggestedBuildSec}s",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }
        }

        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Finish Decision Roll", style = MaterialTheme.typography.titleMedium)
                        Switch(checked = useOdds, onCheckedChange = { useOdds = it })
                    }
                    if (challengeOdds != null) {
                        Text(
                            "Your active challenge sets the odds: $challengeOdds% this session.",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                    if (useOdds) {
                        Text("Locked Finish Odds: $oddsPercent%", style = MaterialTheme.typography.labelMedium)
                        Slider(value = oddsPercent.toFloat(), onValueChange = { oddsPercent = it.roundToInt() }, valueRange = 0f..100f)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = oddsHidden, onCheckedChange = { oddsHidden = it })
                            Text("Hide odds during session")
                        }
                    }
                }
            }
        }

        item {
            val effOdds = if (useOdds) oddsPercent else -1
            Button(
                onClick = { onStartFree(effOdds, oddsHidden) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("start_free_session_button")
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Start Free Session")
            }
        }

        item {
            val effOdds = if (useOdds) oddsPercent else -1
            AudioSyncCard(
                state = audioSync,
                onPick = onPickAudio,
                onClear = onClearAudio,
                onStart = { onStartAudioSync(effOdds, oddsHidden) },
                onRedo = onRedoAudio,
                onImport = onImportAnalysis,
                onExport = onExportAnalysis,
                onImportText = onImportPacingText,
                onSaveEditedPacing = pacingEditor.onSave,
                onPreviewAt = pacingEditor.onPreviewAt,
                onPausePreview = pacingEditor.onPausePreview,
                previewPosition = pacingEditor.previewPosition,
                onPreviewPace = pacingEditor.onPreviewPace,
                onStopPreviewPace = pacingEditor.onStopPreviewPace,
                onUseInOrgasmMode = onUseInOrgasmMode
            )
        }

        item {
            val effOdds = if (useOdds) oddsPercent else -1
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Guided Intervals", style = MaterialTheme.typography.titleMedium)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DifficultyPreset.entries.forEach { d ->
                            FilterChip(selected = preset == d, onClick = { preset = d }, label = { Text(d.label) })
                        }
                    }
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TempoPattern.entries.forEach { tp ->
                            FilterChip(selected = tempo == tp, onClick = { tempo = tp }, label = { Text(tp.label) })
                        }
                    }
                    Button(
                        onClick = { onStartGuided(preset, tempo, 5, effOdds, oddsHidden, null, null) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) {
                        Text("Start Guided (${preset.label} • ${tempo.label})")
                    }
                }
            }
        }

        item {
            val effOdds = if (useOdds) oddsPercent else -1
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Challenge Deck (${cards.count { it.isEnabled }} active)", style = MaterialTheme.typography.titleMedium)
                        Button(onClick = { onStartDeck(effOdds, oddsHidden) }) { Text("Draw & Play") }
                    }
                    cards.forEach { card ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(card.title, style = MaterialTheme.typography.bodyLarge)
                                Text(card.instructionText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Checkbox(checked = card.isEnabled, onCheckedChange = { onToggleCard(card) })
                        }
                    }
                    OutlinedTextField(value = newCardTitle, onValueChange = { newCardTitle = it }, label = { Text("New card title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = newCardDesc, onValueChange = { newCardDesc = it }, label = { Text("Instruction") }, modifier = Modifier.fillMaxWidth())
                    OutlinedButton(
                        onClick = {
                            if (newCardTitle.isNotBlank() && newCardDesc.isNotBlank()) {
                                onCreateCard(newCardTitle, newCardDesc)
                                newCardTitle = ""; newCardDesc = ""
                            }
                        }
                    ) { Text("Add Custom Card") }
                }
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Progression Ladder", style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = onResetPrograms) { Text("Reset") }
            }
        }

        items(programs, key = { it.levelId }) { prog ->
            val effOdds = if (useOdds) oddsPercent else -1
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Level ${prog.levelOrder}: ${prog.programName}", style = MaterialTheme.typography.titleMedium)
                        Text(prog.goalSummary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (prog.isCompleted) Text("Completed", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    Button(
                        onClick = { onStartGuided(DifficultyPreset.STANDARD, TempoPattern.CONSTANT, prog.targetEdges, effOdds, oddsHidden, null, prog.levelId) },
                        enabled = prog.isUnlocked
                    ) { Text(if (prog.isUnlocked) "Start" else "Locked") }
                }
            }
        }

        item {
            Text("Local Achievements", style = MaterialTheme.typography.titleMedium)
        }
        items(achievements, key = { it.id }) { ach ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(ach.title, style = MaterialTheme.typography.titleMedium)
                        Text(ach.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        if (ach.unlockedAt != null) "Unlocked" else "Locked",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (ach.unlockedAt != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun ProtocolsTab(onStartProtocol: (ProtocolType, DifficultyPreset, Int) -> Unit) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        contentPadding = PaddingValues(bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(ProtocolType.entries) { proto ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(proto.label, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
                    Text(proto.summary, style = MaterialTheme.typography.bodyMedium)
                    Button(
                        onClick = { onStartProtocol(proto, DifficultyPreset.STANDARD, -1) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text("Begin ${proto.label}")
                    }
                }
            }
        }
    }
}

@Composable
private fun CustomBuilderTab(
    routines: List<RoutineTemplateEntity>,
    onStartRoutine: (RoutineTemplateEntity, Int, Boolean, Boolean) -> Unit,
    onSaveRoutine: (String, String, List<RoutineBlock>) -> Unit,
    onTogglePin: (RoutineTemplateEntity) -> Unit,
    onDelete: (RoutineTemplateEntity) -> Unit,
    onExportRoutine: (android.net.Uri, RoutineTemplateEntity, String?) -> Unit,
    onImportRoutine: (android.net.Uri, String?) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var blocks by remember {
        mutableStateOf(
            listOf(
                RoutineBlock("b1", RoutineBlockType.BUILD, 45, 75, TempoPattern.WAVE.name, 70, HapticStyle.STANDARD.name),
                RoutineBlock("b2", RoutineBlockType.HOLD, 15, 20, TempoPattern.CONSTANT.name, 70, HapticStyle.STRONG.name),
                RoutineBlock("b3", RoutineBlockType.BREATHE, 30, 30, TempoPattern.CONSTANT.name, 60, HapticStyle.SUBTLE.name)
            )
        )
    }
    var loopCount by remember { mutableIntStateOf(2) }
    var pendingExportRoutine by remember { mutableStateOf<RoutineTemplateEntity?>(null) }
    var sharePassword by remember { mutableStateOf("") }
    val suppressNextStopLock = LocalSuppressNextStopLock.current

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val r = pendingExportRoutine
        if (uri != null && r != null) {
            onExportRoutine(uri, r, sharePassword)
            pendingExportRoutine = null
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportRoutine(uri, sharePassword)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        contentPadding = PaddingValues(bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Custom Session Builder", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Routine Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())

                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            RoutineBlockType.BUILD,
                            RoutineBlockType.HOLD,
                            RoutineBlockType.REST,
                            RoutineBlockType.BREATHE,
                            RoutineBlockType.KEGEL,
                            RoutineBlockType.CARD_DRAW,
                            RoutineBlockType.DECISION
                        ).forEach { bt ->
                            AssistChip(
                                onClick = {
                                    blocks = blocks + RoutineBlock("b_${System.nanoTime()}", bt, 30, 60, TempoPattern.CONSTANT.name, 70, HapticStyle.STANDARD.name)
                                },
                                label = { Text("+ ${bt.label}") }
                            )
                        }
                    }

                    blocks.forEachIndexed { index, b ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("${index + 1}. ${b.type.label} (${b.minDurationSec}–${b.maxDurationSec}s • ${b.tempoPattern})", modifier = Modifier.weight(1f))
                            IconButton(onClick = { blocks = blocks.filterIndexed { i, _ -> i != index } }) {
                                Icon(Icons.Default.Delete, contentDescription = "Remove block")
                            }
                        }
                    }

                    Text("Loop entire sequence: ${loopCount}x", style = MaterialTheme.typography.bodyMedium)
                    Slider(value = loopCount.toFloat(), onValueChange = { loopCount = it.roundToInt() }, valueRange = 1f..6f, steps = 4)

                    Button(
                        onClick = {
                            if (name.isNotBlank() && blocks.isNotEmpty()) {
                                val finalBlocks = if (loopCount > 1) {
                                    listOf(RoutineBlock("grp_${System.nanoTime()}", RoutineBlockType.REPEAT_GROUP, repeatCount = loopCount, children = blocks))
                                } else blocks
                                onSaveRoutine(name, "${blocks.size} blocks • ${loopCount}x loop", finalBlocks)
                                name = ""
                            }
                        },
                        enabled = name.isNotBlank() && blocks.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text("Save Routine Template") }
                }
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = sharePassword,
                    onValueChange = { sharePassword = it },
                    label = { Text("Optional .pulseroutine password") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = {
                        suppressNextStopLock()
                        importLauncher.launch(arrayOf("*/*"))
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Import")
                }
            }
        }

        items(routines, key = { it.id }) { routine ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(routine.name, style = MaterialTheme.typography.titleMedium)
                    Text(routine.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onStartRoutine(routine, -1, false, false) }) { Text("Start") }
                        OutlinedButton(onClick = { onTogglePin(routine) }) {
                            Text(if (routine.isPinned) "Unpin" else "Pin")
                        }
                        OutlinedButton(onClick = {
                            pendingExportRoutine = routine
                            suppressNextStopLock()
                            val safeName = routine.name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "routine" }
                            exportLauncher.launch("$safeName.pulseroutine")
                        }) { Text("Share") }
                        IconButton(onClick = { onDelete(routine) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete routine")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun KegelTrainerTab(
    kegelHistory: List<KegelSessionEntity>,
    onCompleteKegel: (routineName: String, durationSec: Int, reps: Int) -> Unit
) {
    var running by remember { mutableStateOf(false) }
    var routineName by remember { mutableStateOf("Quick Flicks & Holds") }
    var rep by remember { mutableIntStateOf(0) }
    var phaseText by remember { mutableStateOf("Ready") }
    var elapsedSec by remember { mutableIntStateOf(0) }

    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        rep = 0
        elapsedSec = 0
        while (running && rep < 10) {
            phaseText = "Contract Pelvic Floor (5s)"
            repeat(5) {
                if (!running) return@LaunchedEffect
                delay(1000L)
                elapsedSec++
            }
            phaseText = "Reverse Kegel / Relax (5s)"
            repeat(5) {
                if (!running) return@LaunchedEffect
                delay(1000L)
                elapsedSec++
            }
            rep++
        }
        if (running) {
            running = false
            onCompleteKegel(routineName, elapsedSec.coerceAtLeast(10), rep.coerceAtLeast(1))
            phaseText = "Complete ($rep reps)"
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        contentPadding = PaddingValues(bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Standalone Kegel Trainer", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "Daily quick flicks, sustained holds, and reverse Kegels for relaxation. Logged independently to build your Pelvic Floor streak.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(phaseText, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    Text("Reps: $rep / 10 • ${elapsedSec}s", style = MaterialTheme.typography.displayMedium)
                    Button(
                        onClick = { running = !running },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                    ) { Text(if (running) "Stop Routine" else "Start 10-Rep Routine") }
                }
            }
        }
        item {
            Text("Recent Kegel Sessions (${kegelHistory.size})", style = MaterialTheme.typography.titleMedium)
        }
        items(kegelHistory.take(10), key = { it.id }) { k ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Row(modifier = Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(k.routineName, style = MaterialTheme.typography.bodyLarge)
                    Text("${k.completedReps} reps • ${k.durationSec}s", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

@Composable
private fun ChallengesAndPartnerTab(
    activeChallenge: ChallengeEntity?,
    routines: List<RoutineTemplateEntity>,
    onStartChallenge: (String, String, Int, Int, Int, String?) -> Unit,
    onEndChallenge: (ChallengeEntity, String?, (Boolean, String) -> Unit) -> Unit,
    onStartPartnerSession: (RoutineTemplateEntity, Int, Boolean) -> Unit
) {
    var title by remember { mutableStateOf("7-Day Progressive Control") }
    var days by remember { mutableIntStateOf(7) }
    var sessions by remember { mutableIntStateOf(5) }
    var initialOdds by remember { mutableIntStateOf(20) }
    var partnerPin by remember { mutableStateOf("") }
    var unlockPinInput by remember { mutableStateOf("") }
    var pinFeedback by remember { mutableStateOf<String?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        contentPadding = PaddingValues(bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (activeChallenge != null) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(activeChallenge.title, style = MaterialTheme.typography.titleLarge)
                        Text(
                            "${activeChallenge.completedSessions}/${activeChallenge.targetSessions} sessions • Current finish odds: ${activeChallenge.currentOdds}%",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        if (activeChallenge.isPartnerControlled) {
                            Text("Partner-PIN Protected (never unlocks main vault)", style = MaterialTheme.typography.labelMedium)
                            OutlinedTextField(
                                value = unlockPinInput,
                                onValueChange = { unlockPinInput = it },
                                label = { Text("Partner PIN for Early End") },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        if (pinFeedback != null) Text(pinFeedback!!, color = MaterialTheme.colorScheme.error)
                        OutlinedButton(onClick = {
                            onEndChallenge(activeChallenge, unlockPinInput.ifEmpty { null }) { ok, msg ->
                                pinFeedback = msg
                                if (ok) unlockPinInput = ""
                            }
                        }) { Text("End Challenge") }
                    }
                }
            }
        } else {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Start Multi-Day or Partner Challenge", style = MaterialTheme.typography.titleMedium)
                        OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Challenge Title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Text("Target Sessions: $sessions over $days days")
                        Slider(value = sessions.toFloat(), onValueChange = { sessions = it.roundToInt() }, valueRange = 2f..14f, steps = 11)
                        Text("Starting Finish Odds: $initialOdds% (+10% per session)")
                        Slider(value = initialOdds.toFloat(), onValueChange = { initialOdds = it.roundToInt() }, valueRange = 0f..80f)
                        OutlinedTextField(
                            value = partnerPin,
                            onValueChange = { partnerPin = it },
                            label = { Text("Optional Partner PIN (Argon2id protected)") },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = {
                                onStartChallenge(title, "$sessions sessions over $days days", days, sessions, initialOdds, partnerPin.ifBlank { null })
                                partnerPin = ""
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) { Text("Activate Challenge") }
                    }
                }
            }
        }

        if (routines.isNotEmpty()) {
            item {
                Text("Partner Pass-and-Play (Single Device)", style = MaterialTheme.typography.titleMedium)
            }
            item {
                val r = routines.first()
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Hand device over after locking routine & hidden odds", style = MaterialTheme.typography.bodyMedium)
                        Button(onClick = { onStartPartnerSession(r, initialOdds, true) }) {
                            Text("Launch Pass & Play (${r.name})")
                        }
                    }
                }
            }
        }
    }
}
