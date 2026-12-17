package com.example.engine

import java.util.UUID

data class FlattenedStep(
    val phase: SessionPhase,
    val durationMillis: Long,
    val tempoPattern: TempoPattern,
    val baseBpm: Int,
    val maxBpm: Int,
    val hapticStyle: HapticStyle
)

data class SessionLiveState(
    val sessionId: String = "",
    val entryId: String = "",
    val mode: SessionMode = SessionMode.FREE,
    val protocolType: ProtocolType? = null,
    val tempoPattern: TempoPattern = TempoPattern.CONSTANT,
    val phase: SessionPhase = SessionPhase.IDLE,
    val phaseDurationMillis: Long = 0L,
    val phaseRemainingMillis: Long = 0L,
    val totalActiveMillis: Long = 0L,
    val edgeCount: Int = 0,
    val closeCallCount: Int = 0,
    val currentArousal: Int = 3,
    val currentBpm: Int = 70,
    val isAwaitingArousalGate: Boolean = false,
    val approachWarningTriggered: Boolean = false,
    val breakNudgeMessage: String? = null,
    val currentCardTitle: String? = null,
    val currentCardInstruction: String? = null,
    val finishOddsPercent: Int = -1,
    val oddsHidden: Boolean = false,
    val finishOutcome: FinishOutcome? = null,
    val lostControl: Boolean = false,
    val summary: SessionMetricsSummary? = null,
    val coachTakeaway: String? = null,
    val arousalTrace: List<Pair<Long, Int>> = emptyList(),
    val events: List<LoggedEdgeEvent> = emptyList()
)

/**
 * Pure Kotlin event-driven session state machine.
 * Zero Android dependencies: relies on injectable MonotonicClock and RandomSource.
 */
class SessionEngine(
    private val clock: MonotonicClock = SystemMonotonicClock,
    private val random: RandomSource = SecureRandomSource()
) {
    private var state = SessionLiveState()
    private var steps: List<FlattenedStep> = emptyList()
    private var stepIndex = 0
    private var phaseBeforePause: SessionPhase = SessionPhase.BUILD
    private var phaseRemainingBeforePause: Long = 0L
    private var lastTickMonoMillis: Long = 0L
    private var startedWallMillis: Long = 0L
    private var maxSessionMillis: Long = 60L * 60L * 1000L
    private var coachModel: CoachSnapshot? = null
    private var targetBuildSec: Int = 90
    private var approachCueMillis: Long? = null
    private var nextBreakNudgeMillis: Long = 20L * 60L * 1000L
    private var programLevelId: String? = null
    private var routineTemplateId: String? = null
    private var pendingEventBuffer = mutableListOf<LoggedEdgeEvent>()
    private var phaseElapsedInStepMillis: Long = 0L
    private var recoveryStartedMonoMillis: Long? = null
    private var deckCards: List<Pair<String, String>> = emptyList()

    val currentState: SessionLiveState get() = state

    fun drainPendingEvents(): List<LoggedEdgeEvent> {
        if (pendingEventBuffer.isEmpty()) return emptyList()
        val copy = pendingEventBuffer.toList()
        pendingEventBuffer.clear()
        return copy
    }

    fun startFreeSession(
        finishOddsPercent: Int = -1,
        oddsHidden: Boolean = false,
        maxMinutes: Int = 60,
        coach: CoachSnapshot? = null
    ): SessionLiveState {
        return startSessionInternal(
            mode = SessionMode.FREE,
            protocolType = null,
            tempo = TempoPattern.CONSTANT,
            stepsList = emptyList(),
            finishOdds = finishOddsPercent,
            oddsHidden = oddsHidden,
            maxMinutes = maxMinutes,
            coach = coach,
            programId = null,
            routineId = null,
            cards = emptyList()
        )
    }

    fun startGuidedSession(
        preset: DifficultyPreset,
        tempo: TempoPattern,
        rounds: Int = 5,
        finishOddsPercent: Int = -1,
        oddsHidden: Boolean = false,
        maxMinutes: Int = 60,
        coach: CoachSnapshot? = null,
        protocol: ProtocolType? = null,
        programId: String? = null
    ): SessionLiveState {
        val buildSec = if (coach != null && coach.sampleCount >= 2) {
            coach.suggestedBuildSec
        } else {
            preset.buildSec
        }
        val list = mutableListOf<FlattenedStep>()
        repeat(rounds.coerceAtLeast(1)) {
            list += FlattenedStep(SessionPhase.BUILD, buildSec * 1000L, tempo, preset.baseBpm, preset.maxBpm, HapticStyle.STANDARD)
            val holdPhase = if (protocol == ProtocolType.PELVIC_FLOOR) SessionPhase.KEGEL else SessionPhase.HOLD
            list += FlattenedStep(holdPhase, preset.holdSec * 1000L, TempoPattern.CONSTANT, preset.baseBpm, preset.baseBpm, HapticStyle.STRONG)
            val restPhase = when (protocol) {
                ProtocolType.SQUEEZE -> SessionPhase.SQUEEZE
                ProtocolType.PACED_BREATHING -> SessionPhase.BREATHE
                else -> SessionPhase.REST
            }
            val restSec = if (protocol == ProtocolType.SQUEEZE) maxOf(preset.restSec, 20) else preset.restSec
            list += FlattenedStep(restPhase, restSec * 1000L, TempoPattern.CONSTANT, preset.baseBpm, preset.baseBpm, HapticStyle.SUBTLE)
        }
        return startSessionInternal(
            mode = when {
                programId != null -> SessionMode.PROGRAM
                protocol != null -> SessionMode.PROTOCOL
                else -> SessionMode.GUIDED
            },
            protocolType = protocol,
            tempo = tempo,
            stepsList = list,
            finishOdds = finishOddsPercent,
            oddsHidden = oddsHidden,
            maxMinutes = maxMinutes,
            coach = coach,
            programId = programId,
            routineId = null,
            cards = emptyList()
        )
    }

    fun startDeckSession(
        cards: List<Pair<String, String>>,
        finishOddsPercent: Int = -1,
        oddsHidden: Boolean = false,
        maxMinutes: Int = 60,
        coach: CoachSnapshot? = null
    ): SessionLiveState {
        val list = List(6) {
            FlattenedStep(SessionPhase.BUILD, 60_000L, TempoPattern.WAVE, 65, 100, HapticStyle.STANDARD)
        }
        val res = startSessionInternal(
            mode = SessionMode.DECK,
            protocolType = null,
            tempo = TempoPattern.WAVE,
            stepsList = list,
            finishOdds = finishOddsPercent,
            oddsHidden = oddsHidden,
            maxMinutes = maxMinutes,
            coach = coach,
            programId = null,
            routineId = null,
            cards = cards
        )
        drawNextCard()
        return state
    }

    fun startCustomRoutine(
        routineId: String,
        blocks: List<RoutineBlock>,
        cards: List<Pair<String, String>> = emptyList(),
        finishOddsPercent: Int = -1,
        oddsHidden: Boolean = false,
        maxMinutes: Int = 60,
        coach: CoachSnapshot? = null,
        isPartnerMode: Boolean = false
    ): SessionLiveState {
        val expanded = flattenBlocks(blocks)
        return startSessionInternal(
            mode = if (isPartnerMode) SessionMode.PARTNER else SessionMode.CUSTOM,
            protocolType = null,
            tempo = expanded.firstOrNull()?.tempoPattern ?: TempoPattern.CONSTANT,
            stepsList = expanded,
            finishOdds = finishOddsPercent,
            oddsHidden = oddsHidden,
            maxMinutes = maxMinutes,
            coach = coach,
            programId = null,
            routineId = routineId,
            cards = cards
        )
    }

    fun flattenBlocks(blocks: List<RoutineBlock>): List<FlattenedStep> {
        val out = mutableListOf<FlattenedStep>()
        for (b in blocks) {
            when (b.type) {
                RoutineBlockType.REPEAT_GROUP -> {
                    val times = b.repeatCount.coerceIn(1, 20)
                    repeat(times) {
                        out += flattenBlocks(b.children)
                    }
                }
                RoutineBlockType.RANDOM_PICK -> {
                    if (b.children.isNotEmpty()) {
                        val chosen = b.children[random.nextInt(b.children.size)]
                        out += flattenBlocks(listOf(chosen))
                    }
                }
                RoutineBlockType.DECISION, RoutineBlockType.CARD_DRAW -> {
                    out += FlattenedStep(
                        phase = if (b.type == RoutineBlockType.DECISION) SessionPhase.DECISION else SessionPhase.BUILD,
                        durationMillis = 30_000L,
                        tempoPattern = TempoPattern.CONSTANT,
                        baseBpm = b.baseBpm,
                        maxBpm = b.baseBpm,
                        hapticStyle = HapticStyle.STANDARD
                    )
                }
                else -> {
                    val sec = random.nextInt(b.minDurationSec.coerceAtLeast(5), b.maxDurationSec.coerceAtLeast(b.minDurationSec))
                    val phase = when (b.type) {
                        RoutineBlockType.BUILD -> SessionPhase.BUILD
                        RoutineBlockType.HOLD -> SessionPhase.HOLD
                        RoutineBlockType.REST -> SessionPhase.REST
                        RoutineBlockType.BREATHE -> SessionPhase.BREATHE
                        RoutineBlockType.KEGEL -> SessionPhase.KEGEL
                        RoutineBlockType.CARD_DRAW,
                        RoutineBlockType.DECISION,
                        RoutineBlockType.REPEAT_GROUP,
                        RoutineBlockType.RANDOM_PICK -> SessionPhase.BUILD
                    }
                    val tempo = runCatching { TempoPattern.valueOf(b.tempoPattern) }.getOrDefault(TempoPattern.CONSTANT)
                    val hStyle = runCatching { HapticStyle.valueOf(b.hapticStyle) }.getOrDefault(HapticStyle.STANDARD)
                    out += FlattenedStep(phase, sec * 1000L, tempo, b.baseBpm, (b.baseBpm + 35).coerceAtMost(150), hStyle)
                }
            }
        }
        return out
    }

    private fun startSessionInternal(
        mode: SessionMode,
        protocolType: ProtocolType?,
        tempo: TempoPattern,
        stepsList: List<FlattenedStep>,
        finishOdds: Int,
        oddsHidden: Boolean,
        maxMinutes: Int,
        coach: CoachSnapshot?,
        programId: String?,
        routineId: String?,
        cards: List<Pair<String, String>>
    ): SessionLiveState {
        pendingEventBuffer.clear()
        steps = stepsList
        stepIndex = 0
        coachModel = coach
        programLevelId = programId
        routineTemplateId = routineId
        deckCards = cards
        maxSessionMillis = maxMinutes.coerceIn(5, 180) * 60L * 1000L
        nextBreakNudgeMillis = 20L * 60L * 1000L
        lastTickMonoMillis = clock.elapsedRealtime()
        startedWallMillis = clock.currentTimeMillis()
        phaseElapsedInStepMillis = 0L
        recoveryStartedMonoMillis = null

        val firstStep = steps.firstOrNull()
        val startPhase = firstStep?.phase ?: SessionPhase.BUILD
        val startDur = firstStep?.durationMillis ?: 0L
        targetBuildSec = ((firstStep?.durationMillis ?: 90_000L) / 1000L).toInt()
        approachCueMillis = coach?.let { (it.medianTimeToEdgeSec * 0.85 * 1000L).toLong() }

        state = SessionLiveState(
            sessionId = UUID.randomUUID().toString(),
            entryId = UUID.randomUUID().toString(),
            mode = mode,
            protocolType = protocolType,
            tempoPattern = firstStep?.tempoPattern ?: tempo,
            phase = startPhase,
            phaseDurationMillis = startDur,
            phaseRemainingMillis = startDur,
            currentBpm = firstStep?.baseBpm ?: 70,
            finishOddsPercent = finishOdds,
            oddsHidden = oddsHidden
        )
        if (startPhase.isRecoveryPhase()) {
            markRecoveryStartedIfNeeded(lastTickMonoMillis)
        }
        recordEvent("PHASE_CHANGE", payload = startPhase.name)
        return state
    }

    /**
     * Event-driven boundary calculation: computes exact ms until the next phase boundary,
     * approach warning, or wellness break prompt, avoiding 60Hz polling.
     */
    fun nextBoundaryDelayMillis(): Long {
        if (state.phase == SessionPhase.IDLE || state.phase == SessionPhase.COMPLETE || state.phase == SessionPhase.PAUSED) {
            return Long.MAX_VALUE
        }
        val candidates = mutableListOf<Long>()
        if (state.phaseDurationMillis > 0L && state.phaseRemainingMillis > 0L) {
            candidates += state.phaseRemainingMillis
        }
        val remainingMax = maxSessionMillis - state.totalActiveMillis
        if (remainingMax > 0L) candidates += remainingMax
        val remBreak = nextBreakNudgeMillis - state.totalActiveMillis
        if (remBreak > 0L) candidates += remBreak
        val appCue = approachCueMillis
        if (appCue != null && !state.approachWarningTriggered) {
            val remApp = appCue - phaseElapsedInStepMillis
            if (remApp > 0L) candidates += remApp
        }
        return (candidates.minOrNull() ?: 1000L).coerceAtLeast(50L)
    }

    fun advanceTime(): SessionLiveState {
        val now = clock.elapsedRealtime()
        val delta = (now - lastTickMonoMillis).coerceAtLeast(0L)
        lastTickMonoMillis = now
        if (state.phase == SessionPhase.IDLE || state.phase == SessionPhase.PAUSED || state.phase == SessionPhase.COMPLETE || state.phase == SessionPhase.DECISION) {
            return state
        }

        val newActive = state.totalActiveMillis + delta
        phaseElapsedInStepMillis += delta

        val approachTriggered = state.approachWarningTriggered ||
            (approachCueMillis != null && state.phase == SessionPhase.BUILD && phaseElapsedInStepMillis >= approachCueMillis!!)

        val breakMsg = if (newActive >= nextBreakNudgeMillis) {
            nextBreakNudgeMillis += 20L * 60L * 1000L
            "20-minute wellness check: take a breath, hydrate, and relax your shoulders."
        } else state.breakNudgeMessage

        var newPhase = state.phase
        var newPhaseDur = state.phaseDurationMillis
        var newPhaseRem = state.phaseRemainingMillis
        var newTempo = state.tempoPattern
        var newBpm = state.currentBpm
        var awaitingGate = state.isAwaitingArousalGate

        if (steps.isNotEmpty() && newPhaseDur > 0L) {
            newPhaseRem = (newPhaseRem - delta).coerceAtLeast(0L)
            val progress = 1f - (newPhaseRem.toFloat() / newPhaseDur.toFloat())
            val curStep = steps.getOrNull(stepIndex)
            if (curStep != null) {
                newBpm = TempoCalculator.computeBpm(curStep.tempoPattern, progress, curStep.baseBpm, curStep.maxBpm, stepIndex)
            }
            if (newPhaseRem == 0L) {
                // Start-Stop / Squeeze arousal gate on Pause/Rest -> Build transition
                val isRestPhase = newPhase == SessionPhase.REST || newPhase == SessionPhase.SQUEEZE || newPhase == SessionPhase.BREATHE
                if ((state.protocolType == ProtocolType.START_STOP || state.protocolType == ProtocolType.SQUEEZE) &&
                    isRestPhase && state.currentArousal > 3
                ) {
                    awaitingGate = true
                    newPhase = SessionPhase.PAUSED
                    phaseBeforePause = SessionPhase.BUILD
                    phaseRemainingBeforePause = 0L
                    markRecoveryStartedIfNeeded(now)
                    recordEvent("PAUSE", arousalLevel = state.currentArousal, payload = "AROUSAL_GATE")
                } else if (stepIndex + 1 < steps.size) {
                    stepIndex++
                    val next = steps[stepIndex]
                    newPhase = next.phase
                    newPhaseDur = next.durationMillis
                    newPhaseRem = next.durationMillis
                    newTempo = next.tempoPattern
                    newBpm = next.baseBpm
                    phaseElapsedInStepMillis = 0L
                    if (state.mode == SessionMode.DECK && newPhase == SessionPhase.BUILD) {
                        drawNextCard()
                    }
                    if (!isRestPhase && next.phase.isRecoveryPhase()) {
                        markRecoveryStartedIfNeeded(now)
                    } else if (isRestPhase && !next.phase.isRecoveryPhase()) {
                        val recSec = consumeRecoverySeconds(now)
                        if (recSec != null) {
                            recordEvent("RECOVERY_COMPLETE", arousalLevel = state.currentArousal, payload = "RECOVERY_SEC:$recSec")
                        }
                    }
                    recordEvent("PHASE_CHANGE", payload = newPhase.name)
                } else {
                    if (isRestPhase) {
                        val recSec = consumeRecoverySeconds(now)
                        if (recSec != null) {
                            recordEvent("RECOVERY_COMPLETE", arousalLevel = state.currentArousal, payload = "RECOVERY_SEC:$recSec")
                        }
                    }
                    state = state.copy(totalActiveMillis = newActive, breakNudgeMessage = breakMsg)
                    return stopAndEvaluateDecision()
                }
            }
        }

        state = state.copy(
            totalActiveMillis = newActive,
            phase = newPhase,
            phaseDurationMillis = newPhaseDur,
            phaseRemainingMillis = newPhaseRem,
            tempoPattern = newTempo,
            currentBpm = newBpm,
            isAwaitingArousalGate = awaitingGate,
            approachWarningTriggered = approachTriggered,
            breakNudgeMessage = breakMsg
        )

        if (newActive >= maxSessionMillis) {
            return stopAndEvaluateDecision()
        }
        return state
    }

    fun recordEdge(): SessionLiveState {
        advanceTime()
        if (state.phase == SessionPhase.COMPLETE || state.phase == SessionPhase.IDLE) return state
        val nextCount = state.edgeCount + 1
        phaseElapsedInStepMillis = 0L
        recordEvent("EDGE", arousalLevel = state.currentArousal)
        state = state.copy(
            edgeCount = nextCount,
            approachWarningTriggered = false
        )
        // Start-Stop / Squeeze automatically pauses when edge is reached
        if (state.protocolType == ProtocolType.START_STOP || state.protocolType == ProtocolType.SQUEEZE) {
            val restSec = if (state.protocolType == ProtocolType.SQUEEZE) 20 else 30
            if (steps.isNotEmpty()) {
                val restIdx = (stepIndex until steps.size).firstOrNull {
                    steps[it].phase == SessionPhase.REST ||
                        steps[it].phase == SessionPhase.SQUEEZE ||
                        steps[it].phase == SessionPhase.BREATHE
                }
                if (restIdx != null) {
                    stepIndex = restIdx
                }
            }
            val restPhase = if (state.protocolType == ProtocolType.SQUEEZE) SessionPhase.SQUEEZE else SessionPhase.REST
            markRecoveryStartedIfNeeded(clock.elapsedRealtime())
            state = state.copy(
                phase = restPhase,
                phaseDurationMillis = restSec * 1000L,
                phaseRemainingMillis = restSec * 1000L
            )
            recordEvent("PHASE_CHANGE", payload = state.phase.name)
        }
        return state
    }

    fun recordCloseCall(): SessionLiveState {
        advanceTime()
        if (state.phase == SessionPhase.COMPLETE || state.phase == SessionPhase.IDLE) return state
        recordEvent("CLOSE_CALL", arousalLevel = state.currentArousal)
        state = state.copy(closeCallCount = state.closeCallCount + 1)
        return state
    }

    fun pauseSession(): SessionLiveState {
        advanceTime()
        if (state.phase == SessionPhase.PAUSED || state.phase == SessionPhase.COMPLETE || state.phase == SessionPhase.IDLE) {
            return state
        }
        phaseBeforePause = state.phase
        phaseRemainingBeforePause = state.phaseRemainingMillis
        markRecoveryStartedIfNeeded(clock.elapsedRealtime())
        recordEvent("PAUSE", arousalLevel = state.currentArousal)
        state = state.copy(phase = SessionPhase.PAUSED)
        return state
    }

    fun resumeSession(): SessionLiveState {
        if (state.phase != SessionPhase.PAUSED) return state
        if (state.isAwaitingArousalGate && state.currentArousal > 3) {
            return state // Still gated until arousal <= 3
        }
        val now = clock.elapsedRealtime()
        lastTickMonoMillis = now
        val wasAwaitingGate = state.isAwaitingArousalGate
        val nextPhase = if (wasAwaitingGate && stepIndex + 1 < steps.size) {
            stepIndex++
            val s = steps[stepIndex]
            state = state.copy(phaseDurationMillis = s.durationMillis, phaseRemainingMillis = s.durationMillis, tempoPattern = s.tempoPattern)
            s.phase
        } else if (wasAwaitingGate) {
            SessionPhase.BUILD
        } else if (phaseBeforePause == SessionPhase.PAUSED) {
            SessionPhase.BUILD
        } else {
            phaseBeforePause
        }
        val recSec = if (!nextPhase.isRecoveryPhase()) consumeRecoverySeconds(now) else null
        recordEvent(
            type = "RESUME",
            arousalLevel = state.currentArousal,
            payload = recSec?.let { "RECOVERY_SEC:$it" }
        )
        state = state.copy(
            phase = nextPhase,
            phaseRemainingMillis = if (wasAwaitingGate) state.phaseRemainingMillis else phaseRemainingBeforePause,
            isAwaitingArousalGate = false
        )
        return state
    }

    fun updateArousal(level: Int): SessionLiveState {
        advanceTime()
        if (state.phase == SessionPhase.COMPLETE || state.phase == SessionPhase.IDLE) return state
        val clamped = level.coerceIn(0, 10)
        val trace = (state.arousalTrace + (state.totalActiveMillis to clamped)).takeLast(180)
        recordEvent("AROUSAL_SAMPLE", arousalLevel = clamped)
        state = state.copy(
            currentArousal = clamped,
            arousalTrace = trace
        )
        return state
    }

    fun recordLostControl(): SessionLiveState {
        advanceTime()
        if (state.phase == SessionPhase.COMPLETE || state.phase == SessionPhase.IDLE) return state
        recordEvent("LOST_CONTROL", arousalLevel = state.currentArousal)
        state = state.copy(
            lostControl = true,
            finishOutcome = FinishOutcome.LOST_CONTROL
        )
        return completeSession()
    }

    fun stopAndEvaluateDecision(): SessionLiveState {
        advanceTime()
        if (state.phase == SessionPhase.COMPLETE || state.phase == SessionPhase.IDLE) return state
        if (state.finishOutcome != null || state.finishOddsPercent < 0) {
            val outcome = state.finishOutcome ?: FinishOutcome.NOT_USED
            state = state.copy(finishOutcome = outcome)
            return completeSession()
        }
        val roll = random.nextInt(100)
        val allowed = roll < state.finishOddsPercent
        val outcome = if (allowed) FinishOutcome.ALLOWED else FinishOutcome.DENIED
        state = state.copy(
            phase = SessionPhase.DECISION,
            finishOutcome = outcome
        )
        return completeSession()
    }

    private fun completeSession(): SessionLiveState {
        val summary = ScoringEngine.summarizeAndScore(
            events = state.events,
            totalActiveMillis = state.totalActiveMillis,
            targetBuildSec = targetBuildSec,
            lostControl = state.lostControl
        )
        val takeaway = AdaptiveCoachEngine.generateTakeaway(summary, coachModel)
        state = state.copy(
            phase = SessionPhase.COMPLETE,
            summary = summary,
            coachTakeaway = takeaway
        )
        return state
    }

    fun drawNextCard() {
        if (deckCards.isEmpty()) return
        val chosen = deckCards[random.nextInt(deckCards.size)]
        recordEvent("CARD_DRAWN", payload = chosen.first)
        state = state.copy(currentCardTitle = chosen.first, currentCardInstruction = chosen.second)
    }

    fun dismissBreakNudge() {
        state = state.copy(breakNudgeMessage = null)
    }

    fun toCheckpoint(): SessionCheckpoint = SessionCheckpoint(
        sessionId = state.sessionId,
        entryId = state.entryId,
        mode = state.mode.name,
        protocolType = state.protocolType?.name,
        tempoPattern = state.tempoPattern.name,
        programLevelId = programLevelId,
        routineTemplateId = routineTemplateId,
        startedAtWallMillis = startedWallMillis,
        accumulatedActiveMillis = state.totalActiveMillis,
        phase = state.phase.name,
        phaseRemainingMillis = state.phaseRemainingMillis,
        edgeCount = state.edgeCount,
        closeCallCount = state.closeCallCount,
        currentArousal = state.currentArousal,
        finishOddsPercent = state.finishOddsPercent,
        oddsHidden = state.oddsHidden,
        lostControl = state.lostControl,
        finishOutcome = state.finishOutcome?.name,
        currentStepIndex = stepIndex,
        cardTitle = state.currentCardTitle,
        cardInstruction = state.currentCardInstruction
    )

    fun restoreFromCheckpoint(cp: SessionCheckpoint, pastEvents: List<LoggedEdgeEvent>, coach: CoachSnapshot?): SessionLiveState {
        pendingEventBuffer.clear()
        coachModel = coach
        programLevelId = cp.programLevelId
        routineTemplateId = cp.routineTemplateId
        startedWallMillis = cp.startedAtWallMillis
        lastTickMonoMillis = clock.elapsedRealtime()
        stepIndex = cp.currentStepIndex
        val restoredPhase = runCatching { SessionPhase.valueOf(cp.phase) }.getOrDefault(SessionPhase.PAUSED)
        phaseBeforePause = if (restoredPhase == SessionPhase.PAUSED) SessionPhase.BUILD else restoredPhase
        phaseRemainingBeforePause = cp.phaseRemainingMillis
        recoveryStartedMonoMillis = if (restoredPhase.isRecoveryPhase()) lastTickMonoMillis else null
        state = SessionLiveState(
            sessionId = cp.sessionId,
            entryId = cp.entryId,
            mode = runCatching { SessionMode.valueOf(cp.mode) }.getOrDefault(SessionMode.FREE),
            protocolType = cp.protocolType?.let { runCatching { ProtocolType.valueOf(it) }.getOrNull() },
            tempoPattern = runCatching { TempoPattern.valueOf(cp.tempoPattern) }.getOrDefault(TempoPattern.CONSTANT),
            phase = SessionPhase.PAUSED,
            phaseDurationMillis = cp.phaseRemainingMillis,
            phaseRemainingMillis = cp.phaseRemainingMillis,
            totalActiveMillis = cp.accumulatedActiveMillis,
            edgeCount = cp.edgeCount,
            closeCallCount = cp.closeCallCount,
            currentArousal = cp.currentArousal,
            finishOddsPercent = cp.finishOddsPercent,
            oddsHidden = cp.oddsHidden,
            lostControl = cp.lostControl,
            currentCardTitle = cp.cardTitle,
            currentCardInstruction = cp.cardInstruction,
            events = pastEvents
        )
        return state
    }

    private fun SessionPhase.isRecoveryPhase(): Boolean =
        this == SessionPhase.PAUSED ||
            this == SessionPhase.REST ||
            this == SessionPhase.SQUEEZE ||
            this == SessionPhase.BREATHE

    private fun markRecoveryStartedIfNeeded(nowMono: Long) {
        if (recoveryStartedMonoMillis == null) {
            recoveryStartedMonoMillis = nowMono
        }
    }

    private fun consumeRecoverySeconds(nowMono: Long): Int? {
        val started = recoveryStartedMonoMillis ?: return null
        recoveryStartedMonoMillis = null
        return ((nowMono - started) / 1000L).toInt().coerceAtLeast(1)
    }

    private fun recordEvent(type: String, arousalLevel: Int? = null, payload: String? = null) {
        val ev = LoggedEdgeEvent(
            type = type,
            elapsedMillis = state.totalActiveMillis,
            arousalLevel = arousalLevel,
            payload = payload
        )
        pendingEventBuffer.add(ev)
        state = state.copy(events = state.events + ev)
    }
}
