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

    private val _postSessionAwaitingSave = MutableStateFlow(false)
    val postSessionAwaitingSave: StateFlow<Boolean> = _postSessionAwaitingSave.asStateFlow()

    private val _replayEvents = MutableStateFlow<List<EdgeEventEntity>>(emptyList())
    val replayEvents: StateFlow<List<EdgeEventEntity>> = _replayEvents.asStateFlow()

    private val _compareEvents = MutableStateFlow<List<EdgeEventEntity>>(emptyList())
    val compareEvents: StateFlow<List<EdgeEventEntity>> = _compareEvents.asStateFlow()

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

    private val _displayPrefs = MutableStateFlow(SessionDisplayPrefs())
    val displayPrefs: StateFlow<SessionDisplayPrefs> = _displayPrefs.asStateFlow()

    fun updateDisplayPrefs(prefs: SessionDisplayPrefs) {
        _displayPrefs.value = prefs
        applyArousalTempo(prefs.arousalTempo)
        viewModelScope.launch { app.vaultConfigStore.updateSessionDisplay(prefs) }
    }

    private fun applyArousalTempo(response: ArousalTempoResponse) {
        val st = engine.setArousalTempoResponse(response)
        if (_isSessionScreenOpen.value) publish(st, force = true)
    }

    init {
        // Display prefs live in DataStore; the tempo response is pushed into the engine so the
        // metronome, haptic pulse and ring speed all follow arousal the same way.
        viewModelScope.launch {
            app.vaultConfigStore.sessionDisplayFlow.collect { prefs ->
                _displayPrefs.value = prefs
                applyArousalTempo(prefs.arousalTempo)
            }
        }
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
    private fun publish(st: SessionLiveState, force: Boolean = false) {
        _visibleElapsedSec.value = st.totalActiveMillis / 1000L
        _visiblePhaseRemSec.value = st.phaseRemainingMillis / 1000L
        liveTempoBpm = if (st.phase == SessionPhase.BUILD) st.currentBpm else 0
        val key = SessionTicker.layoutKey(st)
        if (force || st.phase == SessionPhase.COMPLETE || key != lastLayoutKey) {
            lastLayoutKey = key
            _sessionState.value = st
        }
    }

    private fun syncStateAndCues(st: SessionLiveState, style: HapticStyle) {
        val prevApproach = _sessionState.value.approachWarningTriggered
        publish(st)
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
        val st = engine.pauseSession()
        publish(st, force = true)
        lastPhaseObserved = st.phase
        cueController.stopAmbient()
        // Save the paused point straight away rather than waiting for the next batch.
        viewModelScope.launch { writeCheckpoint() }
    }

    fun onResumeTap() {
        val wasPhase = lastPhaseObserved
        val st = engine.resumeSession()
        publish(st, force = true)
        if (st.phase != SessionPhase.PAUSED && st.phase != SessionPhase.COMPLETE) {
            lastPhaseObserved = st.phase
            if (wasPhase == SessionPhase.PAUSED) {
                cueController.triggerPhaseCue(st.phase, activeHapticStyle, _audioCuesEnabled.value)
            }
            cueController.startObservingAudioDevices()
            if (sessionLoopJob?.isActive != true || checkpointLoopJob?.isActive != true) {
                startLoops(activeHapticStyle)
            }
            if (_ambientSound.value != AmbientSoundType.NONE) {
                cueController.startAmbient(_ambientSound.value)
            }
        }
    }

    fun onArousalSliderChange(level: Int) {
        val before = ArousalTempo.zone(engine.currentState.currentArousal)
        val st = engine.updateArousal(level)
        val after = ArousalTempo.zone(st.currentArousal)
        if (after.ordinal > before.ordinal && _displayPrefs.value.zoneHaptics) {
            cueController.triggerZoneCue(after)
        }
        publish(st)
    }

    fun onLostControlTap() {
        val st = engine.recordLostControl()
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

    fun clearMessage() {
        _edgeActionMessage.value = null
    }

    private fun flushAndPauseOnLockSync() {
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
}
