package com.example.ui.edge

import android.app.Application
import android.net.Uri
import android.view.KeyEvent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.PulseApp
import com.example.data.*
import com.example.engine.*
import com.example.media.AmbientSoundType
import com.example.media.CueController
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

class EdgeSessionViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as PulseApp
    private val repository = app.repository
    private val archiveService = com.example.archive.PulseVaultArchiveService(app, repository, app.photoVaultManager)
    val cueController = CueController(app)

    private var engine = SessionEngine()
    private val json = Json { ignoreUnknownKeys = true }

    private val _sessionState = MutableStateFlow(SessionLiveState())
    val sessionState: StateFlow<SessionLiveState> = _sessionState.asStateFlow()

    /** The phases after the current one, for the session screen's "up next" strip. */
    private val _upcomingPhases = MutableStateFlow<List<com.example.engine.UpcomingPhase>>(emptyList())
    val upcomingPhases: StateFlow<List<com.example.engine.UpcomingPhase>> = _upcomingPhases.asStateFlow()

    // Isolated 1-second timer state so fast clock ticks don't recompose complex panels
    private val _visibleElapsedSec = MutableStateFlow(0L)
    val visibleElapsedSec: StateFlow<Long> = _visibleElapsedSec.asStateFlow()

    private val _visiblePhaseRemSec = MutableStateFlow(0L)
    val visiblePhaseRemSec: StateFlow<Long> = _visiblePhaseRemSec.asStateFlow()

    private val _isSessionScreenOpen = MutableStateFlow(false)
    val isSessionScreenOpen: StateFlow<Boolean> = _isSessionScreenOpen.asStateFlow()

    private val _isBlackoutMode = MutableStateFlow(false)
    val isBlackoutMode: StateFlow<Boolean> = _isBlackoutMode.asStateFlow()

    private val _isLowLightMode = MutableStateFlow(false)
    val isLowLightMode: StateFlow<Boolean> = _isLowLightMode.asStateFlow()

    private val _ambientSound = MutableStateFlow(AmbientSoundType.NONE)
    val ambientSound: StateFlow<AmbientSoundType> = _ambientSound.asStateFlow()

    private val _audioCuesEnabled = MutableStateFlow(true)
    val audioCuesEnabled: StateFlow<Boolean> = _audioCuesEnabled.asStateFlow()

    private val _speakerOverride = MutableStateFlow(false)
    val speakerOverride: StateFlow<Boolean> = _speakerOverride.asStateFlow()

    // Session sound and feel options. Plain preferences, not the vault, since they hold no
    // personal data; the key names stay neutral.
    private val sessionPrefs = app.getSharedPreferences("session_prefs", android.content.Context.MODE_PRIVATE)

    private val _metronomeEnabled = MutableStateFlow(sessionPrefs.getBoolean(PREF_CLICK, false))
    val metronomeEnabled: StateFlow<Boolean> = _metronomeEnabled.asStateFlow()

    private val _arousalPace = MutableStateFlow(sessionPrefs.getBoolean(PREF_AROUSAL_PACE, true))
    val arousalPace: StateFlow<Boolean> = _arousalPace.asStateFlow()

    private val _hapticsMode = MutableStateFlow(com.example.media.HapticsMode.fromName(sessionPrefs.getString(PREF_HAPTICS, null)))
    val hapticsMode: StateFlow<com.example.media.HapticsMode> = _hapticsMode.asStateFlow()

    private val _edgeRestSec = MutableStateFlow(
        sessionPrefs.getInt(PREF_EDGE_REST, EdgeRestOverride.DEFAULT_REST_SEC)
            .takeIf { it in EdgeRestOverride.REST_CHOICES_SEC } ?: EdgeRestOverride.DEFAULT_REST_SEC
    )
    val edgeRestSec: StateFlow<Int> = _edgeRestSec.asStateFlow()

    private val _orgasmConfig = MutableStateFlow(loadOrgasmConfig())
    val orgasmConfig: StateFlow<OrgasmConfig> = _orgasmConfig.asStateFlow()

    private val _linkedAudioPausedForRest = MutableStateFlow(false)
    val linkedAudioPausedForRest: StateFlow<Boolean> = _linkedAudioPausedForRest.asStateFlow()

    /** Active-time point where an Edge-tap rest ends in a Sync to audio session; 0 when none. */
    private var edgeRestUntilActiveMs: Long = 0L
    private var edgeRestLengthMs: Long = 0L

    /** Position in the track during a Sync to audio session, in whole seconds. */
    private val _audioPositionSec = MutableStateFlow(0L)
    val audioPositionSec: StateFlow<Long> = _audioPositionSec.asStateFlow()

    private val _audioDurationMs = MutableStateFlow(0L)
    val audioDurationMs: StateFlow<Long> = _audioDurationMs.asStateFlow()

    private val _isAudioSyncSession = MutableStateFlow(false)
    val isAudioSyncSession: StateFlow<Boolean> = _isAudioSyncSession.asStateFlow()

    private val _postSessionAwaitingSave = MutableStateFlow(false)
    val postSessionAwaitingSave: StateFlow<Boolean> = _postSessionAwaitingSave.asStateFlow()

    private val _replayEvents = MutableStateFlow<List<EdgeEventEntity>>(emptyList())
    val replayEvents: StateFlow<List<EdgeEventEntity>> = _replayEvents.asStateFlow()

    private val _compareEvents = MutableStateFlow<List<EdgeEventEntity>>(emptyList())
    val compareEvents: StateFlow<List<EdgeEventEntity>> = _compareEvents.asStateFlow()

    // ---- Sync to audio ----
    private val audioDecoder = com.example.media.AudioTrackDecoder(app)
    private val analysisCache = com.example.security.AudioAnalysisCache(app, app.keySession)
    private var audioSyncTrackDisplayName: String? = null
    private val syncedPlayer = com.example.media.SyncedAudioPlayer(app)
    private var audioSyncJob: kotlinx.coroutines.Job? = null
    private var audioSyncUri: android.net.Uri? = null
    private var audioSyncSessionId: String? = null

    private val _audioSync = MutableStateFlow<AudioSyncUiState>(AudioSyncUiState.Idle)
    val audioSync: StateFlow<AudioSyncUiState> = _audioSync.asStateFlow()

    /** (start ms, note) for the running Audio Sync session; empty otherwise. */
    private val _audioSyncNotes = MutableStateFlow<List<Pair<Long, String>>>(emptyList())
    val audioSyncNotes: StateFlow<List<Pair<Long, String>>> = _audioSyncNotes.asStateFlow()

    private val _audioSyncTrackName = MutableStateFlow<String?>(null)
    val audioSyncTrackName: StateFlow<String?> = _audioSyncTrackName.asStateFlow()

    /**
     * Plans the picked track entirely on the phone: saved or imported pacing is used as it is;
     * otherwise the voice's loudness, speaking rate and pauses set the pace, plus spoken cues
     * from an imported transcript. Nothing leaves the phone. [fresh] ignores the saved result.
     */
    fun analyzeAudioTrack(
        uri: android.net.Uri,
        displayName: String,
        fresh: Boolean = false,
        imported: AudioAnalysisRecord? = null
    ) {
        audioSyncJob?.cancel()
        audioSyncUri = uri
        audioSyncTrackDisplayName = displayName
        audioSyncJob = viewModelScope.launch {
            try {
                // Saved pacing for this exact audio (matched by content, not name).
                _audioSync.value = AudioSyncUiState.Working("Checking for saved pacing…")
                val cacheId = runCatching { analysisCache.fingerprint(uri) }.getOrNull()
                if (fresh && cacheId != null) analysisCache.delete(cacheId)
                val cached = imported ?: if (cacheId != null && !fresh) analysisCache.load(cacheId) else null

                // Your own pacing: use it as it is, with no analysis.
                if (imported == null && cached != null && cached.transcriptSource == AudioAnalysisRecord.SOURCE_IMPORTED && !cached.pace.isNullOrEmpty()) {
                    showOwnPacing(cached.copy(trackName = displayName), fromSaved = true)
                    return@launch
                }

                _audioSync.value = AudioSyncUiState.Working("Reading the audio…", 0f)
                val decoded = withContext(Dispatchers.Default) {
                    audioDecoder.decode(uri, onProgress = { p -> _audioSync.value = AudioSyncUiState.Working("Reading the audio…", p) })
                }
                val analysis = withContext(Dispatchers.Default) { AudioSyncPlanner.analyze(decoded.envelope) }
                val toneSteps = AudioSyncPlanner.plan(analysis)

                // A transcript only comes from a file you imported; everything else is the voice.
                val segments: List<TranscriptSegment> = cached?.transcriptSegments().orEmpty()
                val transcriptBy: String? = cached?.transcriptSource?.takeIf { segments.isNotEmpty() }
                val aiPace: List<AiPaceSegment>? = cached?.pace
                val paceModel: String? = cached?.paceModel
                val notes = mutableListOf<String>()

                var planned: List<PlannedStep> = toneSteps.map { PlannedStep(it, null) }
                var source = "Voice only"
                var cueCount = 0
                if (segments.isNotEmpty()) {
                    val cues = SpeechCues.extract(segments)
                    cueCount = cues.size
                    val offline = SpeechCues.applyCues(analysis.sections, toneSteps, cues, analysis.durationMillis)
                    planned = offline.map { PlannedStep(it, null) }
                    source = "Your transcript + voice"
                    aiPace?.let {
                        planned = AiPacePlan.toSteps(it, analysis.sections, offline, analysis.durationMillis)
                        source = paceModel ?: "your pacing"
                    }
                } else if (aiPace != null) {
                    // A pace plan with no transcript (for example from an imported file).
                    planned = AiPacePlan.toSteps(aiPace, analysis.sections, toneSteps, analysis.durationMillis)
                    source = paceModel ?: "Your file"
                }

                val record = AudioAnalysisRecord(
                    trackName = displayName,
                    durationMillis = analysis.durationMillis,
                    savedAtMillis = System.currentTimeMillis(),
                    transcriptSource = transcriptBy ?: if (imported != null) AudioAnalysisRecord.SOURCE_IMPORTED else AudioAnalysisRecord.SOURCE_PHONE,
                    transcript = AudioAnalysisRecord.linesFrom(segments),
                    pace = aiPace,
                    paceModel = paceModel
                )
                lastAudioRecord = record
                // Save only once there's something worth keeping, so a failed attempt is retried next time.
                val newPace = cached != null && cached.pace == null && aiPace != null
                if (cacheId != null && (segments.isNotEmpty() || aiPace != null) &&
                    (cached == null || newPace || imported != null)
                ) {
                    runCatching { analysisCache.save(cacheId, record) }
                }

                if (planned.isEmpty()) {
                    _audioSync.value = AudioSyncUiState.Error("That track is too short or silent to plan a session.")
                    return@launch
                }
                var t0 = 0L
                val curve = planned.map { p ->
                    val v = if (p.step.phase == SessionPhase.BUILD) (p.step.maxBpm - AudioSyncPlanner.MIN_STROKE_BPM).toFloat() /
                        (AudioSyncPlanner.MAX_STROKE_BPM - AudioSyncPlanner.MIN_STROKE_BPM) else 0f
                    (t0 to v.coerceIn(0f, 1f)).also { t0 += p.step.durationMillis }
                }
                _audioSync.value = AudioSyncUiState.Ready(
                    trackName = displayName,
                    durationMillis = analysis.durationMillis,
                    kind = analysis.kind,
                    source = source,
                    fallbackReason = notes.joinToString(" ").ifBlank { null },
                    cueCount = cueCount,
                    steps = planned,
                    paceCurve = curve,
                    transcriptBy = transcriptBy,
                    fromSaved = cached != null && imported == null
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: com.example.media.AudioTrackDecoder.UnsupportedAudioException) {
                _audioSync.value = AudioSyncUiState.Error(e.message ?: "Couldn't read that audio file.")
            } catch (e: Exception) {
                _audioSync.value = AudioSyncUiState.Error("Analysis failed (${e.javaClass.simpleName}).")
            }
        }
    }

    /** The latest track analysis, for export. */
    private var lastAudioRecord: AudioAnalysisRecord? = null

    /**
     * Imports pacing (and/or a transcript) for a track from a file. See [importPacingText].
     */
    fun importAnalysis(fileUri: android.net.Uri, trackUri: android.net.Uri? = null, trackName: String? = null) {
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    app.contentResolver.openInputStream(fileUri)?.use { input ->
                        val bytes = input.readNBytesCompat(AnalysisFile.MAX_FILE_BYTES + 1)
                        if (bytes.size > AnalysisFile.MAX_FILE_BYTES) null else bytes.toString(Charsets.UTF_8)
                    }
                }.getOrNull()
            }
            if (text == null) {
                _edgeActionMessage.value = "Couldn't read that file (it must be under 5 MB)."
                return@launch
            }
            importPacingText(text, trackUri, trackName)
        }
    }

    /**
     * Imports pasted (or file) pacing in Pulse JSON, CSV or subtitle form for [trackUri] (or the
     * current track). A pace plan is used as it is: no analysis, transcription or AI runs, and
     * it's saved with the audio file (matched by content) so it loads instantly next time.
     * A transcript without pacing is paced the usual way.
     */
    fun importPacingText(text: String, trackUri: android.net.Uri? = null, trackName: String? = null) {
        val uri = trackUri ?: audioSyncUri ?: run {
            _edgeActionMessage.value = "Choose the audio file first."
            return
        }
        val name = trackName ?: audioSyncTrackDisplayName ?: "Audio track"
        val sameTrack = uri == audioSyncUri
        val knownDuration = if (sameTrack) (_audioSync.value as? AudioSyncUiState.Ready)?.durationMillis ?: lastAudioRecord?.durationMillis else null
        audioSyncJob?.cancel()
        audioSyncUri = uri
        audioSyncTrackDisplayName = name
        audioSyncJob = viewModelScope.launch {
            _audioSync.value = AudioSyncUiState.Working("Loading your pacing…")
            val duration = knownDuration
                ?: withContext(Dispatchers.IO) { audioDecoder.probeDurationMillis(uri) }
            if (duration == null) {
                _audioSync.value = AudioSyncUiState.Error("Couldn't read that audio file's length.")
                return@launch
            }
            when (val r = AnalysisFile.parse(text, duration)) {
                is AnalysisFile.Result.Error -> {
                    _edgeActionMessage.value = r.message
                    _audioSync.value = AudioSyncUiState.Idle
                }
                is AnalysisFile.Result.Ok -> {
                    val a = r.analysis
                    val record = AudioAnalysisRecord(
                        trackName = name,
                        durationMillis = duration,
                        savedAtMillis = System.currentTimeMillis(),
                        transcriptSource = AudioAnalysisRecord.SOURCE_IMPORTED,
                        transcript = AudioAnalysisRecord.linesFrom(a.transcript),
                        pace = a.pace.ifEmpty { null },
                        paceModel = if (a.pace.isNotEmpty()) "your pacing" else null
                    )
                    val parts = listOfNotNull(
                        if (a.pace.isNotEmpty()) "${a.pace.size} pace parts" else null,
                        if (a.transcript.isNotEmpty()) "${a.transcript.size} transcript lines" else null
                    ).joinToString(" and ")
                    _edgeActionMessage.value = "Imported $parts." + (a.warnings.firstOrNull()?.let { " $it" } ?: "")
                    if (a.pace.isEmpty()) {
                        analyzeAudioTrack(uri, name, imported = record)
                        return@launch
                    }
                    runCatching { analysisCache.save(analysisCache.fingerprint(uri), record) }
                        .onFailure { _edgeActionMessage.value = "Imported, but couldn't save it for next time." }
                    showOwnPacing(record, fromSaved = false)
                }
            }
        }
    }


    /** Ready state straight from your own pacing: nothing is analysed or sent anywhere. */
    private fun showOwnPacing(record: AudioAnalysisRecord, fromSaved: Boolean) {
        val pace = record.pace.orEmpty()
        val planned = AiPacePlan.toSteps(pace, emptyList(), AiPacePlan.fillerSteps(record.durationMillis), record.durationMillis)
        lastAudioRecord = record
        _audioSync.value = AudioSyncUiState.Ready(
            trackName = audioSyncTrackDisplayName ?: record.trackName,
            durationMillis = record.durationMillis,
            kind = AudioKind.SPEECH,
            source = "your pacing",
            fallbackReason = null,
            cueCount = 0,
            steps = planned,
            paceCurve = paceCurve(planned),
            transcriptBy = AudioAnalysisRecord.SOURCE_IMPORTED,
            fromSaved = fromSaved,
            ownPace = pace
        )
    }

    /**
     * Saves pacing edited in the app for the current track, replacing whatever was saved for it.
     * It's kept with the audio file (matched by content) like imported pacing, and used as is.
     */
    fun saveEditedPacing(parts: List<AiPaceSegment>) {
        val uri = audioSyncUri ?: return
        val ready = _audioSync.value as? AudioSyncUiState.Ready ?: return
        val pace = AiPacePlan.normalize(parts, ready.durationMillis)
        if (pace.isEmpty()) {
            _edgeActionMessage.value = "Nothing to save."
            return
        }
        val record = AudioAnalysisRecord(
            trackName = audioSyncTrackDisplayName ?: ready.trackName,
            durationMillis = ready.durationMillis,
            savedAtMillis = System.currentTimeMillis(),
            transcriptSource = AudioAnalysisRecord.SOURCE_IMPORTED,
            transcript = lastAudioRecord?.transcript.orEmpty(),
            pace = pace,
            paceModel = "your edits"
        )
        showOwnPacing(record, fromSaved = false)
        viewModelScope.launch {
            val ok = runCatching { analysisCache.save(analysisCache.fingerprint(uri), record) }.isSuccess
            _edgeActionMessage.value = if (ok) "Pacing saved for this track." else "Pacing updated, but couldn't save it for next time."
        }
    }

    @Volatile
    private var previewFeelBpm: Int = 0
    @Volatile
    private var previewFeelActive: Boolean = false

    /** Plays the current track from [positionMs] so you can hear a spot while editing its pacing. */
    fun previewTrackAt(positionMs: Long) {
        val uri = audioSyncUri ?: return
        if (isAudioSyncActive()) return
        if (syncedPlayer.load(uri)) syncedPlayer.playFrom(positionMs)
        else _edgeActionMessage.value = "Couldn't play that audio file. Try choosing it again."
    }

    fun pauseTrackPreview() {
        stopPreviewPaceHaptics()
        if (!isAudioSyncActive()) syncedPlayer.pause()
    }

    fun setPreviewPaceHaptics(bpm: Int, isRelease: Boolean, enabled: Boolean) {
        if (isAudioSyncActive()) return
        previewFeelBpm = bpm.coerceIn(40, 150)
        if (!enabled) {
            stopPreviewPaceHaptics()
            return
        }
        val wasActive = previewFeelActive
        previewFeelActive = true
        if (!wasActive) {
            cueController.hapticsMode = _hapticsMode.value
            cueController.metronomeEnabled = _metronomeEnabled.value
            cueController.startTempoHaptics(
                bpmProvider = { previewFeelBpm },
                isActiveProvider = { previewFeelActive && !isAudioSyncActive() },
                style = if (isRelease) HapticStyle.STRONG else HapticStyle.STANDARD
            )
        }
    }

    fun stopPreviewPaceHaptics() {
        previewFeelActive = false
        previewFeelBpm = 0
        if (!isAudioSyncActive() && !_isSessionScreenOpen.value) {
            cueController.stopTempoLoop()
        }
    }

    /** The preview's position while it plays, else null. */
    fun trackPreviewPosition(): Long? =
        if (!isAudioSyncActive() && syncedPlayer.isPlaying) syncedPlayer.positionMillis() else null

    private fun paceCurve(planned: List<PlannedStep>): List<Pair<Long, Float>> {
        var t0 = 0L
        return planned.map { p ->
            val v = if (p.step.phase == SessionPhase.BUILD) (p.step.maxBpm - AudioSyncPlanner.MIN_STROKE_BPM).toFloat() /
                (AudioSyncPlanner.MAX_STROKE_BPM - AudioSyncPlanner.MIN_STROKE_BPM) else 0f
            (t0 to v.coerceIn(0f, 1f)).also { t0 += p.step.durationMillis }
        }
    }

    /** Writes the current track's analysis to [dest] in Pulse's analysis format (not encrypted). */
    fun exportAnalysis(dest: android.net.Uri) {
        val record = lastAudioRecord ?: run {
            _edgeActionMessage.value = "Analyse a track first."
            return
        }
        writeAnalysis(dest, record)
    }

    fun exportSavedAnalysis(id: String, dest: android.net.Uri) {
        viewModelScope.launch {
            val record = analysisCache.load(id) ?: run {
                _edgeActionMessage.value = "That saved analysis couldn't be read."
                return@launch
            }
            writeAnalysis(dest, record)
        }
    }

    private fun writeAnalysis(dest: android.net.Uri, record: AudioAnalysisRecord) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    app.contentResolver.openOutputStream(dest, "wt")?.use { it.write(AnalysisFile.export(record).toByteArray(Charsets.UTF_8)) } != null
                }.getOrDefault(false)
            }
            _edgeActionMessage.value = if (ok) "Analysis exported. The file isn't encrypted." else "Couldn't write the analysis file."
        }
    }

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() < limit) {
            val n = read(buf, 0, minOf(buf.size, limit - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** Forgets the saved result for the current track and analyses it again from scratch. */
    fun redoAudioAnalysis() {
        val uri = audioSyncUri ?: return
        analyzeAudioTrack(uri, audioSyncTrackDisplayName ?: "Audio track", fresh = true)
    }

    init {
        // Builds that had online AI kept encrypted API keys here; remove them.
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { java.io.File(app.noBackupFilesDir, com.example.security.LEGACY_AI_SETTINGS_FILE).delete() }
        }
    }

    private val _savedAnalyses = MutableStateFlow<List<com.example.security.AudioAnalysisCache.Entry>>(emptyList())
    val savedAnalyses: StateFlow<List<com.example.security.AudioAnalysisCache.Entry>> = _savedAnalyses.asStateFlow()

    fun refreshSavedAnalyses() {
        viewModelScope.launch { _savedAnalyses.value = runCatching { analysisCache.list() }.getOrDefault(emptyList()) }
    }

    fun deleteSavedAnalysis(id: String) {
        viewModelScope.launch {
            analysisCache.delete(id)
            _savedAnalyses.value = runCatching { analysisCache.list() }.getOrDefault(emptyList())
            _edgeActionMessage.value = "Saved analysis deleted. That track will be transcribed again next time."
        }
    }

    fun clearSavedAnalyses() {
        viewModelScope.launch {
            analysisCache.clear()
            _savedAnalyses.value = emptyList()
            _edgeActionMessage.value = "All saved analyses deleted."
        }
    }

    fun clearAudioTrack() {
        audioSyncJob?.cancel()
        audioSyncUri = null
        lastAudioRecord = null
        _audioSync.value = AudioSyncUiState.Idle
    }

    fun startAudioSyncSession(odds: Int, oddsHidden: Boolean, settings: VaultFeatureSettingsEntity) {
        val ready = _audioSync.value as? AudioSyncUiState.Ready ?: return
        val uri = audioSyncUri ?: return
        viewModelScope.launch {
            if (!syncedPlayer.load(uri)) {
                _edgeActionMessage.value = "Couldn't play that audio file. Please pick it again."
                return@launch
            }
            val coach = repository.getCoachSnapshot()
            val sessionOdds = ChallengeRules.sessionOdds(repository.activeChallengeForSession(), odds)
            prepareAudioAndDisplay(settings)
            activeProgramId = null
            activeRoutineId = null
            sessionStartedWallMillis = System.currentTimeMillis()
            var t = 0L
            _audioSyncNotes.value = ready.steps.mapNotNull { p -> (t to p.note).also { t += p.step.durationMillis }.let { (s, n) -> n?.let { s to it } } }
            _audioSyncTrackName.value = ready.trackName
            val st = engine.startAudioSyncSession(
                steps = ready.steps.map { it.step },
                finishOddsPercent = sessionOdds,
                oddsHidden = oddsHidden,
                coach = coach,
                enableBreakNudges = false
            )
            audioSyncSessionId = st.sessionId
            _isAudioSyncSession.value = true
            _linkedAudioPausedForRest.value = false
            _audioDurationMs.value = engine.timelineDurationMillis()
            _audioPositionSec.value = 0L
            onSessionStarted(st, HapticStyle.STANDARD)
            syncedPlayer.playFrom(0L)
        }
    }

    private fun isAudioSyncActive(): Boolean =
        audioSyncSessionId != null && audioSyncSessionId == engine.currentState.sessionId

    private fun stopAudioSyncPlayback() {
        syncedPlayer.release()
        audioSyncSessionId = null
        _isAudioSyncSession.value = false
        _linkedAudioPausedForRest.value = false
        edgeRestUntilActiveMs = 0L
        _audioDurationMs.value = 0L
        _audioPositionSec.value = 0L
        _audioSyncNotes.value = emptyList()
        _audioSyncTrackName.value = null
    }

    private val _edgeActionMessage = MutableStateFlow<String?>(null)
    val edgeActionMessage: StateFlow<String?> = _edgeActionMessage.asStateFlow()

    private var activeProgramId: String? = null
    private var activeRoutineId: String? = null
    private var activeHapticStyle: HapticStyle = HapticStyle.STANDARD
    private var activeApproachCueEnabled: Boolean = true
    private var sessionStartedWallMillis: Long = 0L
    private var lastPhaseObserved: SessionPhase = SessionPhase.IDLE
    private val pinThrottle = PinAttemptThrottle { android.os.SystemClock.elapsedRealtime() }
    private var sessionLoopJob: Job? = null
    private var checkpointLoopJob: Job? = null
    private var lastLayoutKey: SessionLiveState? = null
    private var lastWrittenCheckpoint: SessionCheckpoint? = null

    /** Read by the haptics coroutine on another thread, so it never touches the engine. */
    @Volatile
    private var liveTempoBpm: Int = 0

    init {
        app.keySession.registerPreLockCallback {
            flushAndPauseOnLockSync()
        }
        // Headphones coming back mid-session restart the chosen ambient bed; unplugging
        // already stops it inside CueController.
        viewModelScope.launch {
            cueController.headphonesConnected.collect { connected ->
                if (connected && _isSessionScreenOpen.value && _ambientSound.value != AmbientSoundType.NONE &&
                    _sessionState.value.phase.let { it != SessionPhase.PAUSED && it != SessionPhase.COMPLETE }
                ) {
                    cueController.startAmbient(_ambientSound.value)
                }
            }
        }
    }

    fun startFreeSession(odds: Int, oddsHidden: Boolean, settings: VaultFeatureSettingsEntity) {
        viewModelScope.launch {
            val coach = repository.getCoachSnapshot()
            val sessionOdds = ChallengeRules.sessionOdds(repository.activeChallengeForSession(), odds)
            prepareAudioAndDisplay(settings)
            activeProgramId = null
            activeRoutineId = null
            sessionStartedWallMillis = System.currentTimeMillis()
            val st = engine.startFreeSession(
                finishOddsPercent = sessionOdds,
                oddsHidden = oddsHidden,
                maxMinutes = settings.maxSessionMinutes,
                coach = coach,
                enableBreakNudges = settings.enableBreakNudges
            )
            onSessionStarted(st, HapticStyle.STANDARD)
        }
    }

    fun startGuidedOrProtocol(
        preset: DifficultyPreset,
        tempo: TempoPattern,
        rounds: Int,
        odds: Int,
        oddsHidden: Boolean,
        protocol: ProtocolType?,
        programId: String?,
        settings: VaultFeatureSettingsEntity
    ) {
        viewModelScope.launch {
            val coach = repository.getCoachSnapshot()
            val sessionOdds = ChallengeRules.sessionOdds(repository.activeChallengeForSession(), odds)
            prepareAudioAndDisplay(settings)
            activeProgramId = programId
            activeRoutineId = null
            sessionStartedWallMillis = System.currentTimeMillis()
            val st = engine.startGuidedSession(
                preset = preset,
                tempo = tempo,
                rounds = rounds,
                finishOddsPercent = sessionOdds,
                oddsHidden = oddsHidden,
                maxMinutes = settings.maxSessionMinutes,
                coach = coach,
                protocol = protocol,
                programId = programId,
                enablePacedBreathingDefault = settings.enablePacedBreathingDefault,
                enableBreakNudges = settings.enableBreakNudges
            )
            onSessionStarted(st, HapticStyle.STANDARD)
        }
    }

    fun updateOrgasmConfig(transform: (OrgasmConfig) -> OrgasmConfig) {
        val updated = transform(_orgasmConfig.value).clamped()
        _orgasmConfig.value = updated
        persistOrgasmConfig(updated)
    }

    fun startOrgasmSession(pace: OrgasmPace, edgesFirst: Int, settings: VaultFeatureSettingsEntity) {
        val config = _orgasmConfig.value.copy(pace = pace, edgesFirst = edgesFirst).clamped()
        _orgasmConfig.value = config
        persistOrgasmConfig(config)
        startOrgasmSession(config, settings)
    }

    fun startOrgasmSession(config: OrgasmConfig, settings: VaultFeatureSettingsEntity) {
        val clamped = config.clamped()
        _orgasmConfig.value = clamped
        persistOrgasmConfig(clamped)
        viewModelScope.launch {
            stopPreviewPaceHaptics()
            val coach = repository.getCoachSnapshot()
            val ready = _audioSync.value as? AudioSyncUiState.Ready
            val uri = audioSyncUri
            val linkAudio = clamped.useLinkedAudio && ready != null && uri != null
            if (linkAudio && ready != null && uri != null) {
                if (!syncedPlayer.load(uri)) {
                    _edgeActionMessage.value = "Couldn't play that audio file. Please pick it again."
                    return@launch
                }
                prepareAudioAndDisplay(settings)
                activeProgramId = null
                activeRoutineId = null
                sessionStartedWallMillis = System.currentTimeMillis()
                var t = 0L
                _audioSyncNotes.value = ready.steps.mapNotNull { p -> (t to p.note).also { t += p.step.durationMillis }.let { (s, n) -> n?.let { s to it } } }
                _audioSyncTrackName.value = ready.trackName
                val st = engine.startOrgasmWithAudio(
                    trackSteps = ready.steps.map { it.step },
                    config = clamped,
                    coach = coach,
                    enableBreakNudges = false
                )
                audioSyncSessionId = st.sessionId
                _isAudioSyncSession.value = true
                _linkedAudioPausedForRest.value = false
                _audioDurationMs.value = engine.timelineDurationMillis()
                _audioPositionSec.value = 0L
                onSessionStarted(st, HapticStyle.STANDARD)
                syncedPlayer.playFrom(0L)
            } else {
                stopAudioSyncPlayback()
                prepareAudioAndDisplay(settings)
                activeProgramId = null
                activeRoutineId = null
                sessionStartedWallMillis = System.currentTimeMillis()
                val st = engine.startOrgasmSession(
                    config = clamped,
                    maxMinutes = settings.maxSessionMinutes,
                    coach = coach,
                    enableBreakNudges = settings.enableBreakNudges
                )
                onSessionStarted(st, HapticStyle.STANDARD)
            }
        }
    }

    fun startDeckSession(cards: List<ChallengeCardEntity>, odds: Int, oddsHidden: Boolean, settings: VaultFeatureSettingsEntity) {
        val enabled = cards.filter { it.isEnabled }.map { it.title to it.instructionText }
        if (enabled.isEmpty()) {
            _edgeActionMessage.value = "Enable at least one Challenge Card first."
            return
        }
        viewModelScope.launch {
            val coach = repository.getCoachSnapshot()
            val sessionOdds = ChallengeRules.sessionOdds(repository.activeChallengeForSession(), odds)
            prepareAudioAndDisplay(settings)
            activeProgramId = null
            activeRoutineId = null
            sessionStartedWallMillis = System.currentTimeMillis()
            val st = engine.startDeckSession(
                cards = enabled,
                finishOddsPercent = sessionOdds,
                oddsHidden = oddsHidden,
                maxMinutes = settings.maxSessionMinutes,
                coach = coach,
                enableBreakNudges = settings.enableBreakNudges
            )
            onSessionStarted(st, HapticStyle.STANDARD)
        }
    }

    fun startRoutineSession(
        template: RoutineTemplateEntity,
        cards: List<ChallengeCardEntity>,
        odds: Int,
        oddsHidden: Boolean,
        isPartnerMode: Boolean,
        settings: VaultFeatureSettingsEntity
    ) {
        val blocks = runCatching { json.decodeFromString<List<RoutineBlock>>(template.blocksJson) }.getOrNull()
        if (blocks.isNullOrEmpty()) {
            _edgeActionMessage.value = "Routine has no blocks."
            return
        }
        viewModelScope.launch {
            val coach = repository.getCoachSnapshot()
            val sessionOdds = ChallengeRules.sessionOdds(repository.activeChallengeForSession(), odds)
            prepareAudioAndDisplay(settings)
            activeProgramId = null
            activeRoutineId = template.id
            sessionStartedWallMillis = System.currentTimeMillis()
            val st = engine.startCustomRoutine(
                routineId = template.id,
                blocks = blocks,
                cards = cards.filter { it.isEnabled }.map { it.title to it.instructionText },
                finishOddsPercent = sessionOdds,
                oddsHidden = oddsHidden,
                maxMinutes = settings.maxSessionMinutes,
                coach = coach,
                isPartnerMode = isPartnerMode,
                enableBreakNudges = settings.enableBreakNudges
            )
            onSessionStarted(st, HapticStyle.STANDARD)
        }
    }

    fun resumeCheckpointedSession(cp: SessionCheckpoint, settings: VaultFeatureSettingsEntity) {
        viewModelScope.launch {
            val db = repository.ensureSeeded()
            val pastEvents = db.edgeDao().getEventsForSession(cp.sessionId).map {
                LoggedEdgeEvent(it.type, it.elapsedMillis, it.arousalLevel, it.payload)
            }
            val coach = repository.getCoachSnapshot()
            prepareAudioAndDisplay(settings)
            activeProgramId = cp.programLevelId
            activeRoutineId = cp.routineTemplateId
            sessionStartedWallMillis = cp.startedAtWallMillis
            val st = engine.restoreFromCheckpoint(cp, pastEvents, coach)
            onSessionStarted(st, HapticStyle.STANDARD)
        }
    }

    /**
     * "Save as Ended" on the interrupted-session banner. The checkpoint is replayed into a
     * separate engine and stopped there, so the saved session gets a real score, Finish
     * Decision, journal entry and rollups, the same as a session ended normally.
     */
    fun endInterruptedSession(cp: SessionCheckpoint, onDone: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val ok = runCatching {
                val db = repository.ensureSeeded()
                val pastEvents = db.edgeDao().getEventsForSession(cp.sessionId).map {
                    LoggedEdgeEvent(it.type, it.elapsedMillis, it.arousalLevel, it.payload)
                }
                val replay = SessionEngine()
                replay.restoreFromCheckpoint(cp, pastEvents, repository.getCoachSnapshot())
                val done = replay.stopAndEvaluateDecision()
                repository.finalizeEdgeSession(
                    liveState = done,
                    remainingEvents = replay.drainPendingEvents(),
                    startedAtWallMillis = cp.startedAtWallMillis,
                    programLevelId = cp.programLevelId,
                    routineTemplateId = cp.routineTemplateId,
                    focusScore = null,
                    distractionLevel = null,
                    techniqueLabel = null,
                    notes = ""
                )
            }.isSuccess
            if (!ok) _edgeActionMessage.value = "Couldn't save the interrupted session."
            onDone(ok)
        }
    }

    private fun prepareAudioAndDisplay(settings: VaultFeatureSettingsEntity) {
        activeApproachCueEnabled = settings.enableApproachCue
        _isBlackoutMode.value = settings.blackoutByDefault
        _isLowLightMode.value = true
        _speakerOverride.value = false
        cueController.setSpeakerOverrideForCurrentSession(false)
        cueController.startObservingAudioDevices()
        _postSessionAwaitingSave.value = false
    }

    private fun onSessionStarted(st: SessionLiveState, hapticStyle: HapticStyle) {
        activeHapticStyle = hapticStyle
        edgeRestUntilActiveMs = 0L
        if (!isAudioSyncActive()) _isAudioSyncSession.value = false
        cueController.hapticsMode = _hapticsMode.value
        cueController.metronomeEnabled = _metronomeEnabled.value
        engine.arousalResponsive = _arousalPace.value
        lastWrittenCheckpoint = null
        publish(st, force = true)
        _isSessionScreenOpen.value = true
        lastPhaseObserved = st.phase
        cueController.triggerPhaseCue(st.phase, hapticStyle, _audioCuesEnabled.value)
        startLoops(hapticStyle)
    }

    /**
     * One coroutine drives the session: it advances the engine, then sleeps until the next
     * whole second or the next engine boundary, whichever is first. While paused it stops,
     * and [onResumeTap] starts it again.
     */
    private fun startLoops(hapticStyle: HapticStyle) {
        sessionLoopJob?.cancel()
        checkpointLoopJob?.cancel()

        sessionLoopJob = viewModelScope.launch {
            while (isActive) {
                val st = engine.advanceTime()
                syncStateAndCues(st, hapticStyle)
                if (st.phase == SessionPhase.COMPLETE) {
                    onReachedComplete()
                    break
                }
                val wait = SessionTicker.nextWakeDelayMillis(st, engine.nextBoundaryDelayMillis()) ?: break
                delay(wait)
            }
        }

        // Batched crash-recovery checkpoint, written only when something changed.
        checkpointLoopJob = viewModelScope.launch {
            while (isActive) {
                delay(CheckpointPolicy.INTERVAL_MS)
                if (_sessionState.value.phase != SessionPhase.COMPLETE) writeCheckpoint()
            }
        }

        cueController.startTempoHaptics(
            bpmProvider = { liveTempoBpm },
            isActiveProvider = {
                _isSessionScreenOpen.value && _sessionState.value.phase != SessionPhase.COMPLETE
            },
            style = hapticStyle
        )
    }

    /**
     * Writes the checkpoint plus any queued events in one transaction. Events leave the
     * engine's queue only after the write succeeds, so a failed write loses nothing.
     */
    private suspend fun writeCheckpoint() {
        if (!app.keySession.isUnlocked) return
        val cp = engine.toCheckpoint()
        val events = engine.peekPendingEvents()
        if (!CheckpointPolicy.shouldFlush(lastWrittenCheckpoint, cp, events.size)) return
        runCatching { repository.flushCheckpointAndEvents(cp, events) }.onSuccess {
            engine.acknowledgeEvents(events.size)
            lastWrittenCheckpoint = cp
        }
    }

    /** Clock flows update every tick; the full state only when something the layout draws changes. */
    private fun publish(raw: SessionLiveState, force: Boolean = false): SessionLiveState {
        val st = if (edgeRestUntilActiveMs > 0L) {
            EdgeRestOverride.apply(raw, edgeRestUntilActiveMs, edgeRestLengthMs).also {
                // Rest is over: drop the override so the audio's plan shows again.
                if (raw.totalActiveMillis >= edgeRestUntilActiveMs) {
                    edgeRestUntilActiveMs = 0L
                    if (_linkedAudioPausedForRest.value && isAudioSyncActive() && raw.phase != SessionPhase.PAUSED && raw.phase != SessionPhase.COMPLETE) {
                        _linkedAudioPausedForRest.value = false
                        syncedPlayer.playFrom(engine.timelinePositionMillis())
                    }
                }
            }
        } else {
            raw
        }
        _visibleElapsedSec.value = st.totalActiveMillis / 1000L
        if (_isAudioSyncSession.value) _audioPositionSec.value = engine.timelinePositionMillis() / 1000L
        _visiblePhaseRemSec.value = st.phaseRemainingMillis / 1000L
        _upcomingPhases.value = engine.upcomingPhases()
        liveTempoBpm = if (st.phase == SessionPhase.BUILD) st.currentBpm else 0
        val key = SessionTicker.layoutKey(st)
        if (force || st.phase == SessionPhase.COMPLETE || key != lastLayoutKey) {
            lastLayoutKey = key
            _sessionState.value = st
        }
        return st
    }

    private fun syncStateAndCues(raw: SessionLiveState, style: HapticStyle) {
        val prevApproach = _sessionState.value.approachWarningTriggered
        val st = publish(raw)
        if (st.phase != lastPhaseObserved) {
            lastPhaseObserved = st.phase
            if (st.phase != SessionPhase.COMPLETE && st.phase != SessionPhase.IDLE && st.phase != SessionPhase.PAUSED) {
                cueController.triggerPhaseCue(st.phase, style, _audioCuesEnabled.value)
            }
        }
        if (!prevApproach && st.approachWarningTriggered && activeApproachCueEnabled) {
            cueController.triggerApproachCue(_audioCuesEnabled.value)
        }
    }

    fun onEdgeTap() {
        val st = engine.recordEdge()
        if (isAudioSyncActive() && st.phase != SessionPhase.COMPLETE && st.phase != SessionPhase.PAUSED) {
            // Stop the pace for a rest, overriding the audio's plan, then pick back up with it.
            val restSec = if (st.mode == SessionMode.ORGASM) _orgasmConfig.value.edgeRestSec else _edgeRestSec.value
            edgeRestLengthMs = restSec * 1000L
            edgeRestUntilActiveMs = st.totalActiveMillis + edgeRestLengthMs
            if (st.mode == SessionMode.ORGASM && _orgasmConfig.value.pauseAudioOnEdgeRest) {
                syncedPlayer.pause()
                _linkedAudioPausedForRest.value = true
            }
            lastPhaseObserved = SessionPhase.REST
            publish(st, force = true)
            cueController.triggerEdgeTapCue(_audioCuesEnabled.value)
            return
        }
        syncStateAndCues(st, activeHapticStyle)
        if (st.phase == SessionPhase.COMPLETE) {
            onReachedComplete()
            return
        }
        cueController.triggerEdgeTapCue(_audioCuesEnabled.value)
    }

    fun onCloseCallTap() {
        val st = engine.recordCloseCall()
        publish(st, force = true)
        cueController.triggerPhaseCue(SessionPhase.REST, HapticStyle.SUBTLE, _audioCuesEnabled.value)
    }

    fun onPauseTap() {
        if (isAudioSyncActive()) syncedPlayer.pause()
        val st = engine.pauseSession()
        publish(st, force = true)
        lastPhaseObserved = st.phase
        cueController.stopAmbient()
        // Save the paused point straight away rather than waiting for the next batch.
        viewModelScope.launch { writeCheckpoint() }
    }

    fun onResumeTap() {
        val wasPhase = lastPhaseObserved
        val st = publish(engine.resumeSession(), force = true)
        if (st.phase != SessionPhase.PAUSED && st.phase != SessionPhase.COMPLETE) {
            lastPhaseObserved = st.phase
            if (wasPhase == SessionPhase.PAUSED) {
                cueController.triggerPhaseCue(st.phase, activeHapticStyle, _audioCuesEnabled.value)
            }
            cueController.startObservingAudioDevices()
            if (isAudioSyncActive() && !_linkedAudioPausedForRest.value) {
                syncedPlayer.playFrom(engine.timelinePositionMillis())
            }
            if (sessionLoopJob?.isActive != true || checkpointLoopJob?.isActive != true) {
                startLoops(activeHapticStyle)
            }
            if (_ambientSound.value != AmbientSoundType.NONE) {
                cueController.startAmbient(_ambientSound.value)
            }
        }
    }

    fun onArousalSliderChange(level: Int) {
        publish(engine.updateArousal(level))
    }

    fun onLostControlTap() {
        val st = engine.recordLostControl()
        publish(st, force = true)
        onReachedComplete()
    }

    fun onOrgasmTap() {
        val st = engine.recordOrgasm()
        publish(st, force = true)
        onReachedComplete()
    }

    fun onStopSessionTap() {
        val st = engine.stopAndEvaluateDecision()
        publish(st, force = true)
        onReachedComplete()
    }

    fun onDismissBreakNudge() {
        engine.dismissBreakNudge()
        publish(engine.currentState, force = true)
    }

    private fun onReachedComplete() {
        if (_postSessionAwaitingSave.value) return
        if (isAudioSyncActive()) stopAudioSyncPlayback()
        sessionLoopJob?.cancel()
        checkpointLoopJob?.cancel()
        cueController.stopAllAndResetOverrides()
        _speakerOverride.value = false
        _ambientSound.value = AmbientSoundType.NONE
        _postSessionAwaitingSave.value = true
    }

    fun saveCompletedSession(
        focusScore: Int,
        distractionLevel: Int,
        techniqueLabel: String,
        notes: String
    ) {
        val st = _sessionState.value
        viewModelScope.launch {
            repository.finalizeEdgeSession(
                liveState = st,
                remainingEvents = engine.drainPendingEvents(),
                startedAtWallMillis = sessionStartedWallMillis,
                programLevelId = activeProgramId,
                routineTemplateId = activeRoutineId,
                focusScore = focusScore,
                distractionLevel = distractionLevel,
                techniqueLabel = techniqueLabel,
                notes = notes
            )
            loadReplayEvents(st.sessionId)
            _postSessionAwaitingSave.value = false
        }
    }

    fun discardCompletedSession() {
        val sid = _sessionState.value.sessionId
        engine.drainPendingEvents()
        viewModelScope.launch {
            val db = repository.ensureSeeded()
            db.edgeDao().deleteEventsForSession(sid)
            db.edgeDao().deleteSession(sid)
        }
        closeSessionScreen()
    }

    fun closeSessionScreen() {
        stopAudioSyncPlayback()
        sessionLoopJob?.cancel()
        checkpointLoopJob?.cancel()
        cueController.stopAllAndResetOverrides()
        _isSessionScreenOpen.value = false
        _postSessionAwaitingSave.value = false
        _isBlackoutMode.value = false
    }

    fun toggleBlackoutMode() {
        _isBlackoutMode.value = !_isBlackoutMode.value
    }

    fun toggleLowLightMode() {
        _isLowLightMode.value = !_isLowLightMode.value
    }

    fun setAmbientSound(type: AmbientSoundType) {
        _ambientSound.value = type
        if (type == AmbientSoundType.NONE) cueController.stopAmbient()
        else cueController.startAmbient(type)
    }

    fun setAudioCuesEnabled(enabled: Boolean) {
        _audioCuesEnabled.value = enabled
    }

    fun setMetronomeEnabled(enabled: Boolean) {
        _metronomeEnabled.value = enabled
        cueController.metronomeEnabled = enabled
        sessionPrefs.edit().putBoolean(PREF_CLICK, enabled).apply()
    }

    fun setArousalPace(enabled: Boolean) {
        _arousalPace.value = enabled
        engine.arousalResponsive = enabled
        sessionPrefs.edit().putBoolean(PREF_AROUSAL_PACE, enabled).apply()
    }

    fun setHapticsMode(mode: com.example.media.HapticsMode) {
        _hapticsMode.value = mode
        cueController.hapticsMode = mode
        sessionPrefs.edit().putString(PREF_HAPTICS, mode.name).apply()
    }

    fun setEdgeRest(sec: Int) {
        val v = sec.takeIf { it in EdgeRestOverride.REST_CHOICES_SEC } ?: return
        _edgeRestSec.value = v
        sessionPrefs.edit().putInt(PREF_EDGE_REST, v).apply()
    }

    /** Jumps an Orgasm Mode session straight to its release climb / peak hold. */
    fun skipToRelease() {
        val (st, seekTargetMs) = engine.skipToRelease()
        edgeRestUntilActiveMs = 0L
        if (_linkedAudioPausedForRest.value && isAudioSyncActive()) {
            _linkedAudioPausedForRest.value = false
        }
        if (seekTargetMs != null && isAudioSyncActive()) {
            syncedPlayer.playFrom(seekTargetMs)
        }
        syncStateAndCues(st, HapticStyle.STRONG)
    }

    /** Nudges live pace scale in percent (clamped 80..120). */
    fun nudgeTempoScale(deltaPercent: Int) {
        val cur = engine.currentState.tempoScalePercent
        val st = engine.setTempoScale(cur + deltaPercent)
        publish(st, force = true)
    }

    /**
     * Moves a Sync to audio session to [positionMs] in the track. The pace jumps to the plan
     * at that spot, and any Edge rest ends. While paused, the track starts there on resume.
     */
    fun seekAudio(positionMs: Long) {
        if (!isAudioSyncActive()) return
        val before = engine.currentState.phase
        val st = engine.seekTimeline(positionMs)
        edgeRestUntilActiveMs = 0L
        _linkedAudioPausedForRest.value = false
        if (before == SessionPhase.PAUSED || st.phase == SessionPhase.PAUSED) {
            publish(st, force = true)
            return
        }
        syncStateAndCues(st, activeHapticStyle)
        syncedPlayer.playFrom(engine.timelinePositionMillis())
    }

    fun skipAudio(deltaMs: Long) {
        if (!isAudioSyncActive()) return
        seekAudio(engine.timelinePositionMillis() + deltaMs)
    }

    /** Ends an Edge-tap rest early so the audio's pace comes straight back. */
    fun endEdgeRestNow() {
        if (edgeRestUntilActiveMs == 0L) return
        edgeRestUntilActiveMs = 0L
        if (_linkedAudioPausedForRest.value && isAudioSyncActive()) {
            _linkedAudioPausedForRest.value = false
            syncedPlayer.playFrom(engine.timelinePositionMillis())
        }
        syncStateAndCues(engine.advanceTime(), activeHapticStyle)
    }

    fun setSpeakerOverride(enabled: Boolean) {
        _speakerOverride.value = enabled
        cueController.setSpeakerOverrideForCurrentSession(enabled)
        if (enabled && _ambientSound.value != AmbientSoundType.NONE) {
            cueController.startAmbient(_ambientSound.value)
        } else if (!enabled && !cueController.headphonesConnected.value) {
            cueController.stopAmbient()
        }
    }

    /**
     * Volume Up logs an edge and Volume Down toggles pause, while a session runs and the
     * setting is on. A held key repeats its key-down; repeats are swallowed so one long
     * press can't log a burst of edges, and the volume doesn't change either.
     */
    fun handleHardwareKeyDown(keyCode: Int, enableVolumeKeys: Boolean, isRepeat: Boolean = false): Boolean {
        if (!enableVolumeKeys || !_isSessionScreenOpen.value) return false
        val st = _sessionState.value
        if (st.phase == SessionPhase.COMPLETE || st.phase == SessionPhase.IDLE) return false
        if (isRepeat && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) return true
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> {
                onEdgeTap()
                true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (st.phase == SessionPhase.PAUSED) onResumeTap() else onPauseTap()
                true
            }
            else -> false
        }
    }

    fun loadReplayEvents(sessionId: String) {
        viewModelScope.launch {
            val db = repository.ensureSeeded()
            _replayEvents.value = db.edgeDao().getEventsForSession(sessionId)
        }
    }

    fun loadCompareEvents(sessionId: String?) {
        if (sessionId == null) {
            _compareEvents.value = emptyList()
            return
        }
        viewModelScope.launch {
            val db = repository.ensureSeeded()
            _compareEvents.value = db.edgeDao().getEventsForSession(sessionId)
        }
    }

    fun saveCustomCard(title: String, instruction: String) {
        viewModelScope.launch {
            val db = repository.ensureSeeded()
            db.edgeDao().upsertCard(
                ChallengeCardEntity(
                    id = "card_${UUID.randomUUID()}",
                    title = title.trim(),
                    instructionText = instruction.trim(),
                    phaseSpecJson = "{}",
                    isBuiltIn = false,
                    isEnabled = true
                )
            )
        }
    }

    fun toggleCardEnabled(card: ChallengeCardEntity) {
        viewModelScope.launch {
            val db = repository.ensureSeeded()
            db.edgeDao().upsertCard(card.copy(isEnabled = !card.isEnabled))
        }
    }

    fun resetPrograms() {
        viewModelScope.launch {
            val db = repository.ensureSeeded()
            db.edgeDao().upsertPrograms(SeedData.starterPrograms)
            _edgeActionMessage.value = "Program progression reset to Level 1."
        }
    }

    fun saveRoutineTemplate(name: String, description: String, blocks: List<RoutineBlock>, existingId: String? = null) {
        val checked = RoutineGraph.sanitize(RoutineExportPayload(name = name, description = description, blocks = blocks))
            .getOrElse {
                _edgeActionMessage.value = "Routine not saved: ${it.message}"
                return
            }
        viewModelScope.launch {
            val db = repository.ensureSeeded()
            val entity = RoutineTemplateEntity(
                id = existingId ?: "rt_${UUID.randomUUID()}",
                name = checked.name,
                description = checked.description,
                blocksJson = json.encodeToString(checked.blocks),
                isPinned = false,
                isFavorite = false,
                createdAt = System.currentTimeMillis()
            )
            db.edgeDao().upsertRoutine(entity)
            _edgeActionMessage.value = "Saved routine \"${entity.name}\""
        }
    }

    fun toggleRoutinePinned(routine: RoutineTemplateEntity, allRoutines: List<RoutineTemplateEntity>) {
        viewModelScope.launch {
            val db = repository.ensureSeeded()
            if (!routine.isPinned && allRoutines.count { it.isPinned } >= 3) {
                _edgeActionMessage.value = "You can pin up to 3 routines on Overview."
                return@launch
            }
            db.edgeDao().upsertRoutine(routine.copy(isPinned = !routine.isPinned))
        }
    }

    fun toggleRoutineFavorite(routine: RoutineTemplateEntity) {
        viewModelScope.launch {
            val db = repository.ensureSeeded()
            db.edgeDao().upsertRoutine(routine.copy(isFavorite = !routine.isFavorite))
        }
    }

    fun deleteRoutine(routine: RoutineTemplateEntity) {
        viewModelScope.launch {
            val db = repository.ensureSeeded()
            db.edgeDao().deleteRoutine(routine.id)
        }
    }

    fun exportRoutine(uri: Uri, routine: RoutineTemplateEntity, password: String?) {
        viewModelScope.launch {
            runCatching {
                archiveService.exportRoutineToUri(uri, routine, password?.takeIf { it.isNotEmpty() }?.toCharArray())
            }.onSuccess {
                _edgeActionMessage.value = "Exported ${routine.name}.pulseroutine"
            }.onFailure {
                _edgeActionMessage.value = "Routine export failed: ${it.message}"
            }
        }
    }

    fun importRoutine(uri: Uri, password: String?) {
        viewModelScope.launch {
            runCatching {
                archiveService.importRoutineFromUri(uri, password?.takeIf { it.isNotEmpty() }?.toCharArray())
            }.onSuccess {
                _edgeActionMessage.value = "Imported routine \"${it.name}\""
            }.onFailure {
                _edgeActionMessage.value = "Routine import failed: ${it.message}"
            }
        }
    }

    fun logKegelRoutine(routineName: String, durationSec: Int, reps: Int) {
        viewModelScope.launch {
            repository.recordKegelSession(routineName, durationSec, reps)
            _edgeActionMessage.value = "Logged Kegel session ($reps reps)"
        }
    }

    fun startChallenge(title: String, desc: String, days: Int, sessions: Int, odds: Int, partnerPin: String?) {
        viewModelScope.launch {
            val error = repository.startMultiDayChallenge(
                title = title,
                description = desc,
                targetDays = days,
                targetSessions = sessions,
                initialOdds = odds,
                partnerPinChars = partnerPin?.takeIf { it.isNotBlank() }?.toCharArray()
            )
            _edgeActionMessage.value = error ?: "Started challenge: ${title.trim()}"
        }
    }

    fun endChallengeEarly(challenge: ChallengeEntity, partnerPin: String?, onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            if (challenge.isPartnerControlled) {
                val wait = pinThrottle.secondsUntilAllowed(challenge.id)
                if (wait > 0) {
                    onResult(false, "Too many wrong PINs. Try again in ${wait}s.")
                    return@launch
                }
                if (partnerPin.isNullOrBlank()) {
                    onResult(false, "Partner PIN required")
                    return@launch
                }
                val ok = repository.verifyPartnerPin(challenge, partnerPin.toCharArray())
                if (!ok) {
                    pinThrottle.recordFailure(challenge.id)
                    onResult(false, "Incorrect Partner PIN")
                    return@launch
                }
                pinThrottle.recordSuccess(challenge.id)
            }
            val db = repository.ensureSeeded()
            db.edgeDao().upsertChallenge(challenge.copy(status = ChallengeRules.STATUS_ENDED_EARLY))
            onResult(true, "Challenge marked as ended early.")
        }
    }

    fun forceEndChallengeFromSettings(challenge: ChallengeEntity) {
        viewModelScope.launch {
            val db = repository.ensureSeeded()
            db.edgeDao().upsertChallenge(challenge.copy(status = "ENDED_EARLY"))
            _edgeActionMessage.value = "Challenge ended via escape hatch (no penalty)."
        }
    }

    override fun onCleared() {
        syncedPlayer.release()
        super.onCleared()
    }

    fun clearMessage() {
        _edgeActionMessage.value = null
    }

    private fun flushAndPauseOnLockSync() {
        // The player stays loaded so resuming after unlock picks up at the same spot.
        stopPreviewPaceHaptics()
        syncedPlayer.pause()
        audioSyncJob?.cancel()
        if (_audioSync.value is AudioSyncUiState.Working) _audioSync.value = AudioSyncUiState.Idle
        _savedAnalyses.value = emptyList()
        lastAudioRecord = null
        sessionLoopJob?.cancel()
        checkpointLoopJob?.cancel()
        cueController.stopAllAndResetOverrides()
        _speakerOverride.value = false
        _ambientSound.value = AmbientSoundType.NONE
        val cur = _sessionState.value
        if (_isSessionScreenOpen.value && cur.phase != SessionPhase.COMPLETE && cur.phase != SessionPhase.IDLE) {
            val paused = engine.pauseSession()
            publish(paused, force = true)
            lastPhaseObserved = paused.phase
            if (app.keySession.isUnlocked) {
                val cp = engine.toCheckpoint()
                val events = engine.peekPendingEvents()
                val ok = runBlocking(Dispatchers.IO) {
                    withTimeoutOrNull(750L) {
                        runCatching { repository.flushCheckpointAndEvents(cp, events) }.isSuccess
                    } ?: false
                }
                if (ok) {
                    engine.acknowledgeEvents(events.size)
                    lastWrittenCheckpoint = cp
                }
            }
        }
    }

    private fun loadOrgasmConfig(): OrgasmConfig {
        val pace = runCatching {
            OrgasmPace.valueOf(sessionPrefs.getString(PREF_MODE_PACE, OrgasmPace.STEADY.name).orEmpty())
        }.getOrDefault(OrgasmPace.STEADY)
        val rhythm = runCatching {
            TempoPattern.valueOf(sessionPrefs.getString(PREF_MODE_RHYTHM, TempoPattern.WAVE.name).orEmpty())
        }.getOrDefault(TempoPattern.WAVE)
        val hold = runCatching {
            PeakHoldMode.valueOf(sessionPrefs.getString(PREF_MODE_HOLD, PeakHoldMode.MIN_5.name).orEmpty())
        }.getOrDefault(PeakHoldMode.MIN_5)
        return OrgasmConfig(
            pace = pace,
            edgesFirst = sessionPrefs.getInt(PREF_MODE_EDGES, 2),
            edgeRhythm = rhythm,
            edgeRestSec = sessionPrefs.getInt(PREF_MODE_REST, OrgasmPlan.EDGE_REST_SEC),
            customWarmupSec = sessionPrefs.getInt(PREF_MODE_WARMUP, 120),
            customEdgeBuildSec = sessionPrefs.getInt(PREF_MODE_BUILD, 90),
            customReleaseSec = sessionPrefs.getInt(PREF_MODE_CLIMB, 180),
            customBaseBpm = sessionPrefs.getInt(PREF_MODE_BASE, 56),
            customPeakBpm = sessionPrefs.getInt(PREF_MODE_PEAK, 124),
            peakHoldMode = hold,
            pauseAudioOnEdgeRest = sessionPrefs.getBoolean(PREF_MODE_PAUSE_AUDIO, false),
            useLinkedAudio = sessionPrefs.getBoolean(PREF_MODE_LINK_AUDIO, false)
        ).clamped()
    }

    private fun persistOrgasmConfig(c: OrgasmConfig) {
        sessionPrefs.edit()
            .putString(PREF_MODE_PACE, c.pace.name)
            .putInt(PREF_MODE_EDGES, c.edgesFirst)
            .putString(PREF_MODE_RHYTHM, c.edgeRhythm.name)
            .putInt(PREF_MODE_REST, c.edgeRestSec)
            .putInt(PREF_MODE_WARMUP, c.customWarmupSec)
            .putInt(PREF_MODE_BUILD, c.customEdgeBuildSec)
            .putInt(PREF_MODE_CLIMB, c.customReleaseSec)
            .putInt(PREF_MODE_BASE, c.customBaseBpm)
            .putInt(PREF_MODE_PEAK, c.customPeakBpm)
            .putString(PREF_MODE_HOLD, c.peakHoldMode.name)
            .putBoolean(PREF_MODE_PAUSE_AUDIO, c.pauseAudioOnEdgeRest)
            .putBoolean(PREF_MODE_LINK_AUDIO, c.useLinkedAudio)
            .apply()
    }

    private companion object {
        const val PREF_CLICK = "pace_click"
        const val PREF_HAPTICS = "haptics_mode"
        const val PREF_EDGE_REST = "tap_rest_sec"
        const val PREF_AROUSAL_PACE = "pace_follows_level"
        const val PREF_MODE_PACE = "finish_pace"
        const val PREF_MODE_EDGES = "finish_count"
        const val PREF_MODE_RHYTHM = "finish_rhythm"
        const val PREF_MODE_REST = "finish_rest_sec"
        const val PREF_MODE_WARMUP = "finish_warmup_sec"
        const val PREF_MODE_BUILD = "finish_build_sec"
        const val PREF_MODE_CLIMB = "finish_climb_sec"
        const val PREF_MODE_BASE = "finish_base_bpm"
        const val PREF_MODE_PEAK = "finish_peak_bpm"
        const val PREF_MODE_HOLD = "finish_hold_mode"
        const val PREF_MODE_PAUSE_AUDIO = "finish_pause_track"
        const val PREF_MODE_LINK_AUDIO = "finish_link_track"
    }
}
