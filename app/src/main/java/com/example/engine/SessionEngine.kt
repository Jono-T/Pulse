package com.example.engine

import kotlinx.serialization.Serializable
import java.util.UUID
import kotlin.math.roundToInt

@Serializable
data class FlattenedStep(
    val phase: SessionPhase,
    val durationMillis: Long,
    val tempoPattern: TempoPattern,
    val baseBpm: Int,
    val maxBpm: Int,
    val hapticStyle: HapticStyle,
    val isRelease: Boolean = false
)

/** The name a step is shown under: "Release" and "Peak hold" for Orgasm Mode's finish. */
fun FlattenedStep.displayLabel(): String = when {
    isRelease && tempoPattern == TempoPattern.CONSTANT -> "Peak hold"
    isRelease -> "Release"
    else -> when (phase) {
        SessionPhase.BUILD -> "Build"
        SessionPhase.HOLD -> "Hold"
        SessionPhase.REST -> "Rest"
        SessionPhase.SQUEEZE -> "Squeeze"
        SessionPhase.BREATHE -> "Breathe"
        SessionPhase.KEGEL -> "Kegel"
        else -> phase.name.lowercase().replaceFirstChar(Char::titlecase)
    }
}

/** One entry of the "up next" strip: a phase, the name it's shown under and how long it lasts. */
data class UpcomingPhase(
    val phase: SessionPhase,
    val label: String,
    val durationMillis: Long,
    val isRelease: Boolean = false
) {
    companion object {
        /** Merges back-to-back steps shown under the same name and keeps the first [max] entries. */
        fun merge(steps: List<FlattenedStep>, max: Int): List<UpcomingPhase> {
            if (max <= 0) return emptyList()
            val out = mutableListOf<UpcomingPhase>()
            for (st in steps) {
                val label = st.displayLabel()
                val last = out.lastOrNull()
                if (last != null && last.phase == st.phase && last.label == label) {
                    out[out.lastIndex] = last.copy(durationMillis = last.durationMillis + st.durationMillis)
                } else {
                    if (out.size == max) break
                    out += UpcomingPhase(st.phase, label, st.durationMillis, st.isRelease)
                }
            }
            return out
        }
    }
}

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
    val events: List<LoggedEdgeEvent> = emptyList(),
    val tempoScalePercent: Int = 100,
    val isInPeakHold: Boolean = false,
    val isInReleasePhase: Boolean = false,
    val nextPhaseLabel: String? = null,
    val nextPhaseInSec: Long = 0L,
    val hasAudioTimeline: Boolean = false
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
    private var nextBreakNudgeMillis: Long = BREAK_NUDGE_INTERVAL_MS
    private var breakNudgesEnabled: Boolean = true
    private var programLevelId: String? = null
    private var routineTemplateId: String? = null
    private var pendingEventBuffer = mutableListOf<LoggedEdgeEvent>()
    private var phaseElapsedInStepMillis: Long = 0L
    private var recoveryStartedMonoMillis: Long? = null
    private var deck: ChallengeDeck? = null
    private var lockedFinishRoll: Int? = null

    /**
     * When on, the pace in build phases eases off as your reported arousal climbs (and more if
     * it's climbing fast), and picks up a little when you're low. Sync to audio is never changed.
     */
    var arousalResponsive: Boolean = true
    private var audioTimelineActive: Boolean = false
    private var orgasmEdgeRestSec: Int = OrgasmPlan.EDGE_REST_SEC

    val currentState: SessionLiveState get() = state

    fun drainPendingEvents(): List<LoggedEdgeEvent> {
        if (pendingEventBuffer.isEmpty()) return emptyList()
        val copy = pendingEventBuffer.toList()
        pendingEventBuffer.clear()
        return copy
    }

    /** Events not yet written to the database, oldest first. Pair with [acknowledgeEvents]. */
    fun peekPendingEvents(): List<LoggedEdgeEvent> = pendingEventBuffer.toList()

    /**
     * Drops the oldest [count] pending events once they are safely stored. Events recorded
     * after the peek stay queued, so a failed write never loses anything.
     */
    fun acknowledgeEvents(count: Int) {
        val n = count.coerceIn(0, pendingEventBuffer.size)
        if (n > 0) pendingEventBuffer.subList(0, n).clear()
    }

    fun startFreeSession(
        finishOddsPercent: Int = -1,
        oddsHidden: Boolean = false,
        maxMinutes: Int = 60,
        coach: CoachSnapshot? = null,
        enableBreakNudges: Boolean = true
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
            cards = emptyList(),
            breakNudges = enableBreakNudges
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
        programId: String? = null,
        enablePacedBreathingDefault: Boolean = false,
        enableBreakNudges: Boolean = true
    ): SessionLiveState {
        val buildSec = GuidedPlan.blendedBuildSec(preset, coach)
        val list = mutableListOf<FlattenedStep>()
        val total = rounds.coerceAtLeast(1)
        repeat(total) { round ->
            val r = GuidedPlan.round(preset, buildSec, round, total)
            list += FlattenedStep(SessionPhase.BUILD, r.buildSec * 1000L, tempo, r.baseBpm, r.maxBpm, HapticStyle.STANDARD)
            val holdPhase = if (protocol == ProtocolType.PELVIC_FLOOR) SessionPhase.KEGEL else SessionPhase.HOLD
            list += FlattenedStep(holdPhase, r.holdSec * 1000L, TempoPattern.CONSTANT, preset.baseBpm, preset.baseBpm, HapticStyle.STRONG)
            val restPhase = when (protocol) {
                ProtocolType.SQUEEZE -> SessionPhase.SQUEEZE
                ProtocolType.PACED_BREATHING -> SessionPhase.BREATHE
                null -> if (enablePacedBreathingDefault) SessionPhase.BREATHE else SessionPhase.REST
                else -> SessionPhase.REST
            }
            val restSec = if (protocol == ProtocolType.SQUEEZE) maxOf(r.restSec, 20) else r.restSec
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
            cards = emptyList(),
            breakNudges = enableBreakNudges
        )
    }

    fun startDeckSession(
        cards: List<Pair<String, String>>,
        finishOddsPercent: Int = -1,
        oddsHidden: Boolean = false,
        maxMinutes: Int = 60,
        coach: CoachSnapshot? = null,
        enableBreakNudges: Boolean = true
    ): SessionLiveState {
        // Each card gets its own build, climbing a little card by card, with a short breather between.
        val list = buildList {
            repeat(DECK_ROUNDS) { i ->
                add(FlattenedStep(SessionPhase.BUILD, 60_000L, TempoPattern.WAVE, 62 + i * 2, 95 + i * 4, HapticStyle.STANDARD))
                if (i < DECK_ROUNDS - 1) add(FlattenedStep(SessionPhase.REST, 15_000L, TempoPattern.CONSTANT, 55, 55, HapticStyle.SUBTLE))
            }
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
            cards = cards,
            breakNudges = enableBreakNudges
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
        isPartnerMode: Boolean = false,
        enableBreakNudges: Boolean = true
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
            cards = cards,
            breakNudges = enableBreakNudges
        )
    }

    fun flattenBlocks(blocks: List<RoutineBlock>): List<FlattenedStep> = RoutineGraph.flatten(blocks, random)

    /**
     * A session whose steps were planned from an audio track ([AudioSyncPlanner] /
     * [SpeechCues]), so the pace follows the audio as it plays. The cap covers the whole track.
     */
    fun startAudioSyncSession(
        steps: List<FlattenedStep>,
        finishOddsPercent: Int = -1,
        oddsHidden: Boolean = false,
        coach: CoachSnapshot? = null,
        enableBreakNudges: Boolean = false
    ): SessionLiveState {
        val totalMs = steps.sumOf { it.durationMillis }
        val minutes = ((totalMs + 59_999L) / 60_000L).toInt() + 1
        return startSessionInternal(
            mode = SessionMode.AUDIO_SYNC,
            protocolType = null,
            tempo = steps.firstOrNull()?.tempoPattern ?: TempoPattern.CONSTANT,
            stepsList = steps,
            finishOdds = finishOddsPercent,
            oddsHidden = oddsHidden,
            maxMinutes = minutes,
            coach = coach,
            programId = null,
            routineId = null,
            cards = emptyList(),
            breakNudges = enableBreakNudges
        )
    }

    /**
     * Orgasm Mode: warm up, edge [edgesFirst] times (tapping Edge goes straight to a short
     * rest), then ramp to peak pace and hold it until [recordOrgasm]. No Finish Decision.
     */
    fun startOrgasmSession(
        pace: OrgasmPace,
        edgesFirst: Int,
        maxMinutes: Int = 60,
        coach: CoachSnapshot? = null,
        enableBreakNudges: Boolean = true
    ): SessionLiveState = startOrgasmSession(
        config = OrgasmConfig(pace = pace, edgesFirst = edgesFirst),
        maxMinutes = maxMinutes,
        coach = coach,
        enableBreakNudges = enableBreakNudges
    )

    fun startOrgasmSession(
        config: OrgasmConfig,
        maxMinutes: Int = 60,
        coach: CoachSnapshot? = null,
        enableBreakNudges: Boolean = true
    ): SessionLiveState {
        val clamped = config.clamped()
        val list = OrgasmPlan.steps(clamped)
        val planMinutes = OrgasmPlan.totalMinutes(clamped) + 1
        audioTimelineActive = false
        orgasmEdgeRestSec = clamped.edgeRestSec
        return startSessionInternal(
            mode = SessionMode.ORGASM,
            protocolType = null,
            tempo = TempoPattern.RAMP,
            stepsList = list,
            finishOdds = -1,
            oddsHidden = false,
            maxMinutes = maxOf(maxMinutes, planMinutes),
            coach = coach,
            programId = null,
            routineId = null,
            cards = emptyList(),
            breakNudges = enableBreakNudges
        )
    }

    /**
     * Unified Orgasm Mode backed by an Audio Sync track timeline, with a trailing Peak Hold step
     * so the session keeps running until the user taps "I came".
     */
    fun startOrgasmWithAudio(
        trackSteps: List<FlattenedStep>,
        config: OrgasmConfig,
        coach: CoachSnapshot? = null,
        enableBreakNudges: Boolean = false
    ): SessionLiveState {
        val clamped = config.clamped()
        val combined = OrgasmPlan.withAudioTail(trackSteps, clamped.peakHoldMode, clamped.effectivePeakBpm)
        val totalMs = combined.sumOf { it.durationMillis }
        val minutes = ((totalMs + 59_999L) / 60_000L).toInt() + 1
        audioTimelineActive = true
        orgasmEdgeRestSec = clamped.edgeRestSec
        return startSessionInternal(
            mode = SessionMode.ORGASM,
            protocolType = null,
            tempo = combined.firstOrNull()?.tempoPattern ?: TempoPattern.CONSTANT,
            stepsList = combined,
            finishOdds = -1,
            oddsHidden = false,
            maxMinutes = maxOf(minutes, 10),
            coach = coach,
            programId = null,
            routineId = null,
            cards = emptyList(),
            breakNudges = enableBreakNudges
        )
    }

    /** Orgasm Mode's release phase is active once on a release-marked step or past all remaining rests. */
    fun isOrgasmRelease(): Boolean {
        if (state.mode != SessionMode.ORGASM || steps.isEmpty()) return false
        val idx = stepIndex.coerceIn(0, steps.lastIndex)
        if (steps[idx].isRelease) return true
        return !audioTimelineActive && (idx until steps.size).none { steps[it].phase == SessionPhase.REST }
    }

    /** Adjusts live pace multiplier (80..120%) without disturbing the underlying plan. */
    fun setTempoScale(percent: Int): SessionLiveState {
        val clamped = percent.coerceIn(MIN_TEMPO_SCALE_PERCENT, MAX_TEMPO_SCALE_PERCENT)
        if (clamped == state.tempoScalePercent) return state
        state = state.copy(tempoScalePercent = clamped)
        state = state.copy(currentBpm = paceNow())
        return refreshTimelineMeta()
    }

    /**
     * Jumps an Orgasm Mode session directly to its release climb / peak hold.
     * If a release-marked step exists, returns its timeline offset (ms) so linked audio can seek.
     */
    fun skipToRelease(): Pair<SessionLiveState, Long?> {
        advanceTime()
        if (state.mode != SessionMode.ORGASM || state.phase == SessionPhase.COMPLETE || state.phase == SessionPhase.IDLE) {
            return state to null
        }
        val existingReleaseIdx = steps.indexOfFirst { it.isRelease }
        if (existingReleaseIdx >= 0) {
            if (existingReleaseIdx <= stepIndex && steps.getOrNull(stepIndex)?.isRelease == true) {
                return refreshTimelineMeta() to null
            }
            val targetMs = (0 until existingReleaseIdx).sumOf { steps[it].durationMillis }
            stepIndex = existingReleaseIdx
            val s = steps[stepIndex]
            phaseElapsedInStepMillis = 0L
            recoveryStartedMonoMillis = null
            state = state.copy(
                phase = s.phase,
                phaseDurationMillis = s.durationMillis,
                phaseRemainingMillis = s.durationMillis,
                tempoPattern = s.tempoPattern,
                isAwaitingArousalGate = false,
                approachWarningTriggered = false
            )
            state = state.copy(currentBpm = paceNow())
            recordEvent("PHASE_CHANGE", payload = "RELEASE")
            val seekTarget = if (audioTimelineActive) targetMs else null
            return refreshTimelineMeta() to seekTarget
        }

        // Fallback for audio-synced plans without a marked release step: replace remaining with a release ramp + peak hold.
        val peakBpm = (steps.maxOfOrNull { it.maxBpm } ?: 125).coerceIn(OrgasmPlan.MIN_PEAK_BPM, OrgasmPlan.MAX_PEAK_BPM)
        val baseBpm = state.currentBpm.coerceIn(OrgasmPlan.MIN_BASE_BPM, peakBpm)
        val prefix = if (steps.isEmpty()) emptyList() else steps.take((stepIndex + 1).coerceAtMost(steps.size))
        val ramp = FlattenedStep(SessionPhase.BUILD, 60_000L, TempoPattern.RAMP, baseBpm, peakBpm, HapticStyle.STRONG, isRelease = true)
        val hold = FlattenedStep(SessionPhase.BUILD, OrgasmPlan.PEAK_HOLD_SEC * 1000L, TempoPattern.CONSTANT, peakBpm, peakBpm, HapticStyle.STRONG, isRelease = true)
        steps = prefix + ramp + hold
        stepIndex = prefix.size
        phaseElapsedInStepMillis = 0L
        recoveryStartedMonoMillis = null
        state = state.copy(
            phase = ramp.phase,
            phaseDurationMillis = ramp.durationMillis,
            phaseRemainingMillis = ramp.durationMillis,
            tempoPattern = ramp.tempoPattern,
            isAwaitingArousalGate = false,
            approachWarningTriggered = false
        )
        state = state.copy(currentBpm = paceNow())
        recordEvent("PHASE_CHANGE", payload = "RELEASE")
        return refreshTimelineMeta() to null
    }

    /** Ends the session as a finish: logged as an orgasm, never as lost control. */
    fun recordOrgasm(): SessionLiveState {
        advanceTime()
        if (state.phase == SessionPhase.COMPLETE || state.phase == SessionPhase.IDLE) return state
        recordEvent("ORGASM", arousalLevel = state.currentArousal)
        state = state.copy(finishOutcome = FinishOutcome.ORGASM)
        return completeSession()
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
        cards: List<Pair<String, String>>,
        breakNudges: Boolean
    ): SessionLiveState {
        pendingEventBuffer.clear()
        steps = stepsList
        stepIndex = 0
        coachModel = coach
        programLevelId = programId
        routineTemplateId = routineId
        deck = if (cards.isEmpty()) null else ChallengeDeck(cards.map { DeckCard(it.first, it.second) }, random)
        // Finish Decision is rolled now and kept hidden; stopping early or late can't change it.
        lockedFinishRoll = if (finishOdds >= 0) FinishDecision.lockRoll(random) else null
        maxSessionMillis = (maxMinutes * 60_000L).coerceIn(MIN_SESSION_CAP_MS, MAX_SESSION_CAP_MS)
        breakNudgesEnabled = breakNudges
        nextBreakNudgeMillis = if (breakNudges) BREAK_NUDGE_INTERVAL_MS else Long.MAX_VALUE
        lastTickMonoMillis = clock.elapsedRealtime()
        startedWallMillis = clock.currentTimeMillis()
        phaseElapsedInStepMillis = 0L
        recoveryStartedMonoMillis = null

        val firstStep = steps.firstOrNull()
        val startPhase = firstStep?.phase ?: SessionPhase.BUILD
        val startDur = firstStep?.durationMillis ?: 0L
        targetBuildSec = if (firstStep == null) (coach?.suggestedBuildSec ?: 90) else (firstStep.durationMillis / 1000L).toInt()
        approachCueMillis = approachCueFor(coach)

        if (mode != SessionMode.ORGASM) {
            audioTimelineActive = (mode == SessionMode.AUDIO_SYNC)
        }
        state = SessionLiveState(
            sessionId = UUID.randomUUID().toString(),
            entryId = UUID.randomUUID().toString(),
            mode = mode,
            protocolType = protocolType,
            tempoPattern = firstStep?.tempoPattern ?: tempo,
            phase = startPhase,
            phaseDurationMillis = startDur,
            phaseRemainingMillis = startDur,
            currentBpm = firstStep?.baseBpm ?: if (mode == SessionMode.FREE) TempoCalculator.FREE_START_BPM else 70,
            finishOddsPercent = finishOdds,
            oddsHidden = oddsHidden,
            hasAudioTimeline = audioTimelineActive
        )
        if (startPhase.isRecoveryPhase()) {
            markRecoveryStartedIfNeeded(lastTickMonoMillis)
        }
        recordEvent("PHASE_CHANGE", payload = startPhase.name)
        return refreshTimelineMeta()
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
        return (candidates.minOrNull() ?: 1000L).coerceAtLeast(MIN_WAKE_MS)
    }

    /**
     * Advances the session to "now" on the monotonic clock. Safe to call at any rate: time that
     * spans several phase boundaries (e.g. a late wake-up) is carried across them step by step,
     * so no time is lost and events keep correct timestamps.
     */
    fun advanceTime(): SessionLiveState {
        val now = clock.elapsedRealtime()
        val delta = (now - lastTickMonoMillis).coerceAtLeast(0L)
        lastTickMonoMillis = now
        if (state.phase == SessionPhase.IDLE || state.phase == SessionPhase.PAUSED || state.phase == SessionPhase.COMPLETE) {
            return state
        }

        // Never run past the wellness cap.
        var remaining = minOf(delta, (maxSessionMillis - state.totalActiveMillis).coerceAtLeast(0L))
        while (true) {
            val timedStep = steps.isNotEmpty() && state.phaseDurationMillis > 0L
            val slice = if (timedStep) minOf(remaining, state.phaseRemainingMillis) else remaining
            consumeActiveTime(slice)
            remaining -= slice
            if (!timedStep || state.phaseRemainingMillis > 0L) break
            if (!crossPhaseBoundary(now)) break
            if (remaining <= 0L) break
        }

        if (state.phase != SessionPhase.COMPLETE && state.totalActiveMillis >= maxSessionMillis) {
            return finishSession()
        }
        return refreshTimelineMeta()
    }

    private fun consumeActiveTime(slice: Long) {
        val newActive = state.totalActiveMillis + slice
        phaseElapsedInStepMillis += slice

        var breakMsg = state.breakNudgeMessage
        if (newActive >= nextBreakNudgeMillis) {
            nextBreakNudgeMillis += BREAK_NUDGE_INTERVAL_MS
            breakMsg = "20-minute wellness check: take a breath, hydrate, and relax your shoulders."
        }
        val cue = approachCueMillis
        val approach = state.approachWarningTriggered ||
            (cue != null && state.phase == SessionPhase.BUILD && phaseElapsedInStepMillis >= cue)

        var rem = state.phaseRemainingMillis
        if (steps.isNotEmpty() && state.phaseDurationMillis > 0L) {
            rem = (rem - slice).coerceAtLeast(0L)
        }
        state = state.copy(
            totalActiveMillis = newActive,
            phaseRemainingMillis = rem,
            approachWarningTriggered = approach,
            breakNudgeMessage = breakMsg
        )
        state = state.copy(currentBpm = paceNow())
    }

    /** The pace right now: the step's tempo pattern (or Free Session's curve), shaped by arousal and live scale. */
    private fun paceNow(): Int {
        val raw = when {
            steps.isNotEmpty() && state.phaseDurationMillis > 0L -> {
                val st = steps.getOrNull(stepIndex) ?: return state.currentBpm
                val progress = 1f - (state.phaseRemainingMillis.toFloat() / state.phaseDurationMillis.toFloat())
                TempoCalculator.computeBpm(st.tempoPattern, progress, st.baseBpm, st.maxBpm, stepIndex, state.phaseDurationMillis)
            }
            steps.isEmpty() && state.mode == SessionMode.FREE ->
                TempoCalculator.freeSessionBpm(phaseElapsedInStepMillis, targetBuildSec)
            else -> state.currentBpm
        }
        val scaled = if (state.tempoScalePercent == 100 || raw <= 0) raw
        else (raw * (state.tempoScalePercent / 100f)).roundToInt().coerceIn(40, 150)
        return shapeForArousal(scaled)
    }

    private fun shapeForArousal(raw: Int): Int {
        if (!arousalResponsive || raw <= 0 || audioTimelineActive || state.phase != SessionPhase.BUILD) return raw
        // Orgasm Mode's final climb keeps building however high arousal gets.
        if (isOrgasmRelease()) return raw
        val f = TempoCalculator.arousalFactor(
            state.currentArousal,
            TempoCalculator.isRisingFast(state.arousalTrace, state.totalActiveMillis)
        )
        return (raw * f).roundToInt().coerceIn(40, 160)
    }

    private fun refreshTimelineMeta(): SessionLiveState {
        if (steps.isEmpty() || state.phase == SessionPhase.COMPLETE || state.phase == SessionPhase.IDLE) {
            state = state.copy(nextPhaseLabel = null, nextPhaseInSec = 0L, isInPeakHold = false, isInReleasePhase = false, hasAudioTimeline = audioTimelineActive)
            return state
        }
        val idx = stepIndex.coerceIn(0, steps.lastIndex)
        val cur = steps[idx]
        val next = steps.getOrNull(idx + 1)
        val nextLabel = next?.displayLabel()
        val remMs = if (state.phase == SessionPhase.PAUSED) phaseRemainingBeforePause else state.phaseRemainingMillis
        val inSec = if (next != null) ((remMs + 999L) / 1000L).coerceAtLeast(0L) else 0L
        val releaseNow = isOrgasmRelease()
        val peakHoldNow = state.mode == SessionMode.ORGASM && cur.isRelease && cur.tempoPattern == TempoPattern.CONSTANT && idx == steps.lastIndex
        state = state.copy(
            nextPhaseLabel = nextLabel,
            nextPhaseInSec = inSec,
            isInReleasePhase = releaseNow,
            isInPeakHold = peakHoldNow,
            hasAudioTimeline = audioTimelineActive
        )
        return state
    }

    /**
     * When to warn that you're nearing your usual edge: a little before your typical time, and
     * earlier when your times vary a lot. Never in the first 20 seconds of a build.
     */
    private fun approachCueFor(coach: CoachSnapshot?): Long? {
        if (coach == null || coach.sampleCount < 2) return null
        val median = coach.medianTimeToEdgeSec * 1000L
        val byRatio = (median * 0.85).toLong()
        val bySpread = median - coach.spreadTimeToEdgeSec * 500L
        return minOf(byRatio, bySpread).coerceAtLeast(20_000L)
    }

    /** Handles a step reaching zero. Returns true if the next timed step started. */
    private fun crossPhaseBoundary(now: Long): Boolean {
        val isRestPhase = state.phase == SessionPhase.REST ||
            state.phase == SessionPhase.SQUEEZE ||
            state.phase == SessionPhase.BREATHE

        // Start-Stop / Squeeze: don't resume building until self-reported arousal is back to ~3/10.
        if ((state.protocolType == ProtocolType.START_STOP || state.protocolType == ProtocolType.SQUEEZE) &&
            isRestPhase && state.currentArousal > AROUSAL_GATE_LEVEL
        ) {
            phaseBeforePause = SessionPhase.BUILD
            phaseRemainingBeforePause = 0L
            markRecoveryStartedIfNeeded(now)
            state = state.copy(phase = SessionPhase.PAUSED, isAwaitingArousalGate = true)
            recordEvent("PAUSE", arousalLevel = state.currentArousal, payload = "AROUSAL_GATE")
            return false
        }

        if (stepIndex + 1 < steps.size) {
            stepIndex++
            val next = steps[stepIndex]
            phaseElapsedInStepMillis = 0L
            state = state.copy(
                phase = next.phase,
                phaseDurationMillis = next.durationMillis,
                phaseRemainingMillis = next.durationMillis,
                tempoPattern = next.tempoPattern,
                currentBpm = next.baseBpm,
                // Each new build can warn again as you near your usual edge.
                approachWarningTriggered = if (next.phase == SessionPhase.BUILD) false else state.approachWarningTriggered
            )
            state = state.copy(currentBpm = paceNow())
            if (state.mode == SessionMode.DECK && next.phase == SessionPhase.BUILD) {
                drawNextCard()
            }
            if (!isRestPhase && next.phase.isRecoveryPhase()) {
                markRecoveryStartedIfNeeded(now)
            } else if (isRestPhase && !next.phase.isRecoveryPhase()) {
                consumeRecoverySeconds(now)?.let {
                    recordEvent("RECOVERY_COMPLETE", arousalLevel = state.currentArousal, payload = "RECOVERY_SEC:$it")
                }
            }
            recordEvent("PHASE_CHANGE", payload = next.phase.name)
            return true
        }

        if (isRestPhase) {
            consumeRecoverySeconds(now)?.let {
                recordEvent("RECOVERY_COMPLETE", arousalLevel = state.currentArousal, payload = "RECOVERY_SEC:$it")
            }
        }
        finishSession()
        return false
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
            enterProtocolRest()
        } else if (state.mode == SessionMode.ORGASM && !audioTimelineActive && state.phase == SessionPhase.BUILD && !isOrgasmRelease()) {
            // Orgasm Mode's edges: rest now, then climb to the next one.
            enterProtocolRest()
        } else if (state.phase == SessionPhase.BUILD) {
            state = state.copy(currentBpm = paceNow())
        }
        return refreshTimelineMeta()
    }

    /** Start–Stop / Squeeze / Orgasm Mode edges: jump straight to this round's rest (or squeeze) phase. */
    private fun enterProtocolRest() {
        val restIdx = if (steps.isEmpty()) null else (stepIndex until steps.size).firstOrNull {
            steps[it].phase == SessionPhase.REST ||
                steps[it].phase == SessionPhase.SQUEEZE ||
                steps[it].phase == SessionPhase.BREATHE
        }
        if (restIdx != null) stepIndex = restIdx
        // Use the plan's own rest length (your difficulty), with a floor long enough to come down.
        val minMs = if (state.protocolType == ProtocolType.SQUEEZE) 20_000L else 25_000L
        val fallbackMs = if (state.mode == SessionMode.ORGASM) orgasmEdgeRestSec * 1000L else 30_000L
        val restMs = (restIdx?.let { steps[it].durationMillis } ?: fallbackMs).coerceAtLeast(minMs)
        val restPhase = if (state.protocolType == ProtocolType.SQUEEZE) SessionPhase.SQUEEZE else SessionPhase.REST
        markRecoveryStartedIfNeeded(clock.elapsedRealtime())
        state = state.copy(
            phase = restPhase,
            phaseDurationMillis = restMs,
            phaseRemainingMillis = restMs,
            approachWarningTriggered = false
        )
        recordEvent("PHASE_CHANGE", payload = state.phase.name)
    }

    /**
     * Where the session is on its step timeline, in ms from the first step. In a Sync to audio
     * session this is the position in the track.
     */
    fun timelinePositionMillis(): Long {
        if (steps.isEmpty()) return state.totalActiveMillis
        val idx = stepIndex.coerceIn(0, steps.lastIndex)
        val before = (0 until idx).sumOf { steps[it].durationMillis }
        val dur = steps[idx].durationMillis
        val rem = if (state.phase == SessionPhase.PAUSED) phaseRemainingBeforePause else state.phaseRemainingMillis
        return before + (dur - rem.coerceIn(0L, dur))
    }

    /** Total length of the step timeline: the track length in a Sync to audio session. */
    fun timelineDurationMillis(): Long = steps.sumOf { it.durationMillis }

    /**
     * The timed phases that come after the current one, for the session screen's "up next"
     * strip. Back-to-back steps of the same phase (common in audio pacing) are merged into one.
     */
    fun upcomingPhases(max: Int = 4): List<UpcomingPhase> =
        UpcomingPhase.merge(steps.drop(stepIndex + 1), max)

    /**
     * Jumps an audio-backed session to [targetMillis] on its step timeline, so the pace follows
     * a seek in the track. Active time is not changed, so session stats stay real. Seeking back
     * extends the session cap by the same amount so the track can still play to the end.
     */
    fun seekTimeline(targetMillis: Long): SessionLiveState {
        advanceTime()
        if (!audioTimelineActive || steps.isEmpty()) return state
        if (state.phase == SessionPhase.COMPLETE || state.phase == SessionPhase.IDLE) return state
        val total = timelineDurationMillis()
        val target = targetMillis.coerceIn(0L, (total - 1_000L).coerceAtLeast(0L))
        val current = timelinePositionMillis()
        if (target < current) {
            maxSessionMillis = (maxSessionMillis + (current - target)).coerceAtMost(MAX_SESSION_CAP_MS)
        }
        var start = 0L
        var idx = 0
        while (idx < steps.lastIndex && start + steps[idx].durationMillis <= target) {
            start += steps[idx].durationMillis
            idx++
        }
        val step = steps[idx]
        val rem = (start + step.durationMillis - target).coerceIn(1L, step.durationMillis.coerceAtLeast(1L))
        val progress = if (step.durationMillis > 0L) 1f - rem.toFloat() / step.durationMillis.toFloat() else 0f
        val rawBpm = TempoCalculator.computeBpm(step.tempoPattern, progress, step.baseBpm, step.maxBpm, idx, step.durationMillis)
        val bpm = if (state.tempoScalePercent == 100) rawBpm
        else (rawBpm * (state.tempoScalePercent / 100f)).roundToInt().coerceIn(40, 150)
        val changedStep = idx != stepIndex
        stepIndex = idx
        phaseElapsedInStepMillis = 0L
        if (state.phase == SessionPhase.PAUSED) {
            phaseBeforePause = step.phase
            phaseRemainingBeforePause = rem
            state = state.copy(
                phaseDurationMillis = step.durationMillis,
                phaseRemainingMillis = rem,
                tempoPattern = step.tempoPattern,
                currentBpm = bpm
            )
        } else {
            state = state.copy(
                phase = step.phase,
                phaseDurationMillis = step.durationMillis,
                phaseRemainingMillis = rem,
                tempoPattern = step.tempoPattern,
                currentBpm = bpm
            )
            if (changedStep) recordEvent("PHASE_CHANGE", payload = step.phase.name)
        }
        return refreshTimelineMeta()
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
        // A slider drag reports the same value many times; only real changes are samples.
        if (clamped == state.currentArousal && state.arousalTrace.isNotEmpty()) return state
        val trace = (state.arousalTrace + (state.totalActiveMillis to clamped)).takeLast(180)
        recordEvent("AROUSAL_SAMPLE", arousalLevel = clamped)
        state = state.copy(
            currentArousal = clamped,
            arousalTrace = trace
        )
        // Start–Stop / Squeeze: reaching about 7/10 while building means stop now, not when the timer ends.
        if ((state.protocolType == ProtocolType.START_STOP || state.protocolType == ProtocolType.SQUEEZE) &&
            state.phase == SessionPhase.BUILD && clamped >= START_STOP_PEAK
        ) {
            phaseElapsedInStepMillis = 0L
            enterProtocolRest()
            return state
        }
        if (state.phase == SessionPhase.BUILD) state = state.copy(currentBpm = paceNow())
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
        return finishSession()
    }

    /**
     * Ends the session without touching the clock (so it can't recurse through [advanceTime]),
     * revealing the Finish Decision that was locked at start.
     */
    private fun finishSession(): SessionLiveState {
        if (state.phase == SessionPhase.COMPLETE || state.phase == SessionPhase.IDLE) return state
        val outcome = state.finishOutcome ?: FinishDecision.outcome(lockedFinishRoll, state.finishOddsPercent)
        state = state.copy(finishOutcome = outcome)
        return completeSession()
    }

    private fun completeSession(): SessionLiveState {
        val summary = ScoringEngine.summarizeAndScore(
            events = state.events,
            totalActiveMillis = state.totalActiveMillis,
            targetBuildSec = targetBuildSec,
            lostControl = state.lostControl
        )
        val takeaway = if (state.finishOutcome == FinishOutcome.ORGASM) {
            OrgasmPlan.takeaway(state.totalActiveMillis, summary.edgeCount)
        } else {
            AdaptiveCoachEngine.generateTakeaway(summary, coachModel)
        }
        state = state.copy(
            phase = SessionPhase.COMPLETE,
            summary = summary,
            coachTakeaway = takeaway
        )
        return state
    }

    fun drawNextCard() {
        val chosen = deck?.draw() ?: return
        recordEvent("CARD_DRAWN", payload = chosen.title)
        state = state.copy(currentCardTitle = chosen.title, currentCardInstruction = chosen.instruction)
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
        cardInstruction = state.currentCardInstruction,
        steps = steps,
        phaseDurationMillis = state.phaseDurationMillis,
        phaseBeforePause = if (state.phase == SessionPhase.PAUSED) phaseBeforePause.name else null,
        awaitingArousalGate = state.isAwaitingArousalGate,
        lockedFinishRoll = lockedFinishRoll,
        deckCards = deck?.cards ?: emptyList(),
        deckRemaining = deck?.remaining() ?: emptyList(),
        breakNudgesEnabled = breakNudgesEnabled,
        maxSessionMillis = maxSessionMillis
    )

    /**
     * Rebuilds a session after a crash or lock. It always comes back PAUSED; resuming continues
     * the same step list, deck order and locked Finish Decision.
     */
    fun restoreFromCheckpoint(cp: SessionCheckpoint, pastEvents: List<LoggedEdgeEvent>, coach: CoachSnapshot?): SessionLiveState {
        pendingEventBuffer.clear()
        coachModel = coach
        programLevelId = cp.programLevelId
        routineTemplateId = cp.routineTemplateId
        startedWallMillis = cp.startedAtWallMillis
        lastTickMonoMillis = clock.elapsedRealtime()
        steps = cp.steps
        stepIndex = if (steps.isEmpty()) 0 else cp.currentStepIndex.coerceIn(0, steps.lastIndex)
        phaseElapsedInStepMillis = 0L
        lockedFinishRoll = cp.lockedFinishRoll
        deck = if (cp.deckCards.isEmpty()) null else ChallengeDeck(cp.deckCards, random, cp.deckRemaining)
        approachCueMillis = approachCueFor(coach)
        targetBuildSec = ((steps.firstOrNull { it.phase == SessionPhase.BUILD }?.durationMillis ?: 90_000L) / 1000L).toInt()
        breakNudgesEnabled = cp.breakNudgesEnabled
        maxSessionMillis = cp.maxSessionMillis.coerceIn(MIN_SESSION_CAP_MS, MAX_SESSION_CAP_MS)
        nextBreakNudgeMillis = if (cp.breakNudgesEnabled) {
            ((cp.accumulatedActiveMillis / BREAK_NUDGE_INTERVAL_MS) + 1) * BREAK_NUDGE_INTERVAL_MS
        } else {
            Long.MAX_VALUE
        }

        val savedPhase = runCatching { SessionPhase.valueOf(cp.phase) }.getOrDefault(SessionPhase.PAUSED)
        val beforePause = cp.phaseBeforePause?.let { runCatching { SessionPhase.valueOf(it) }.getOrNull() }
        phaseBeforePause = when {
            savedPhase != SessionPhase.PAUSED -> savedPhase
            beforePause != null && beforePause != SessionPhase.PAUSED -> beforePause
            else -> SessionPhase.BUILD
        }
        phaseRemainingBeforePause = cp.phaseRemainingMillis
        recoveryStartedMonoMillis = if (phaseBeforePause.isRecoveryPhase() || savedPhase == SessionPhase.PAUSED) lastTickMonoMillis else null

        val restoredOutcome = cp.finishOutcome?.let { runCatching { FinishOutcome.valueOf(it) }.getOrNull() }
        state = SessionLiveState(
            sessionId = cp.sessionId,
            entryId = cp.entryId,
            mode = runCatching { SessionMode.valueOf(cp.mode) }.getOrDefault(SessionMode.FREE),
            protocolType = cp.protocolType?.let { runCatching { ProtocolType.valueOf(it) }.getOrNull() },
            tempoPattern = runCatching { TempoPattern.valueOf(cp.tempoPattern) }.getOrDefault(TempoPattern.CONSTANT),
            phase = SessionPhase.PAUSED,
            phaseDurationMillis = cp.phaseDurationMillis.takeIf { it > 0L } ?: cp.phaseRemainingMillis,
            phaseRemainingMillis = cp.phaseRemainingMillis,
            totalActiveMillis = cp.accumulatedActiveMillis,
            edgeCount = cp.edgeCount,
            closeCallCount = cp.closeCallCount,
            currentArousal = cp.currentArousal,
            isAwaitingArousalGate = cp.awaitingArousalGate,
            finishOddsPercent = cp.finishOddsPercent,
            oddsHidden = cp.oddsHidden,
            finishOutcome = restoredOutcome?.takeIf { it == FinishOutcome.LOST_CONTROL },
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

    private companion object {
        const val BREAK_NUDGE_INTERVAL_MS = 20L * 60L * 1000L
        const val MIN_SESSION_CAP_MS = 5L * 60L * 1000L
        const val MAX_SESSION_CAP_MS = 180L * 60L * 1000L
        const val AROUSAL_GATE_LEVEL = 3
        const val DECK_ROUNDS = 6
        /** Start–Stop / Squeeze: reported arousal that ends a build early. */
        const val START_STOP_PEAK = 7
        const val MIN_WAKE_MS = 50L
        const val MIN_TEMPO_SCALE_PERCENT = 80
        const val MAX_TEMPO_SCALE_PERCENT = 120
    }
}
