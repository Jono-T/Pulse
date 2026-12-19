package com.example.engine

import kotlinx.serialization.Serializable
import java.security.SecureRandom

interface MonotonicClock {
    fun elapsedRealtime(): Long
    fun currentTimeMillis(): Long
}

object SystemMonotonicClock : MonotonicClock {
    override fun elapsedRealtime(): Long = android.os.SystemClock.elapsedRealtime()
    override fun currentTimeMillis(): Long = System.currentTimeMillis()
}

interface RandomSource {
    fun nextInt(bound: Int): Int
    fun nextInt(minInclusive: Int, maxInclusive: Int): Int
}

class SecureRandomSource : RandomSource {
    private val rng = SecureRandom()
    override fun nextInt(bound: Int): Int = if (bound <= 1) 0 else rng.nextInt(bound)
    override fun nextInt(minInclusive: Int, maxInclusive: Int): Int {
        if (maxInclusive <= minInclusive) return minInclusive
        return minInclusive + rng.nextInt(maxInclusive - minInclusive + 1)
    }
}

@Serializable
enum class SessionPhase(val displayName: String) {
    IDLE("Ready"),
    BUILD("Build"),
    HOLD("Hold"),
    REST("Rest"),
    SQUEEZE("Squeeze"),
    BREATHE("Breathe"),
    KEGEL("Pelvic Control"),
    PAUSED("Paused"),
    DECISION("Decision"),
    COMPLETE("Complete")
}

@Serializable
enum class TempoPattern(val label: String) {
    CONSTANT("Constant"),
    RAMP("Ramp"),
    WAVE("Wave"),
    STAIRCASE("Staircase"),
    RANDOM_WALK("Random Walk"),
    TEASE("Tease")
}

enum class SessionMode(val label: String) {
    FREE("Free Session"),
    GUIDED("Guided Intervals"),
    PROTOCOL("Technique Protocol"),
    DECK("Challenge Deck"),
    PROGRAM("Program"),
    CUSTOM("Custom Routine"),
    PARTNER("Partner Pass & Play"),
    AUDIO_SYNC("Audio Sync"),
    ORGASM("Orgasm Mode")
}

enum class ProtocolType(val label: String, val summary: String) {
    START_STOP(
        "Start–Stop",
        "Build to ~7/10 arousal, pause completely, and resume only once self-reported arousal drops to ~3/10."
    ),
    SQUEEZE(
        "Squeeze Technique",
        "Start–Stop paired with a timed 15-second gentle pressure cue during each pause phase."
    ),
    PELVIC_FLOOR(
        "Pelvic Floor Control",
        "Integrates timed pelvic-floor holds during Hold phases to support ejaculatory control."
    ),
    PACED_BREATHING(
        "Paced Breathing",
        "Guided 4s inhale / 6s exhale breathing ring during Rest phases to accelerate recovery."
    )
}

enum class DifficultyPreset(
    val label: String,
    val buildSec: Int,
    val holdSec: Int,
    val restSec: Int,
    val baseBpm: Int,
    val maxBpm: Int
) {
    GENTLE("Gentle", 75, 15, 45, 55, 85),
    STANDARD("Standard", 90, 20, 35, 65, 105),
    ENDURANCE("Endurance", 120, 25, 25, 75, 125)
}

enum class FinishOutcome(val label: String) {
    ALLOWED("Finish Allowed"),
    DENIED("Not This Time"),
    LOST_CONTROL("Lost Control"),
    NOT_USED("Not Used"),
    ORGASM("Orgasm")
}

@Serializable
enum class HapticStyle(val label: String) {
    SUBTLE("Subtle"),
    STANDARD("Standard"),
    STRONG("Strong")
}

@Serializable
enum class RoutineBlockType(val label: String) {
    BUILD("Build"),
    HOLD("Hold"),
    REST("Rest"),
    BREATHE("Breathe"),
    KEGEL("Kegel"),
    CARD_DRAW("Card Draw"),
    DECISION("Decision"),
    REPEAT_GROUP("Loop Group"),
    RANDOM_PICK("Random Pick")
}

@Serializable
data class RoutineBlock(
    val id: String,
    val type: RoutineBlockType,
    val minDurationSec: Int = 45,
    val maxDurationSec: Int = 45,
    val tempoPattern: String = TempoPattern.CONSTANT.name,
    val baseBpm: Int = 70,
    val hapticStyle: String = HapticStyle.STANDARD.name,
    val repeatCount: Int = 1,
    val children: List<RoutineBlock> = emptyList()
)

@Serializable
data class RoutineExportPayload(
    val schemaVersion: Int = 1,
    val name: String,
    val description: String,
    val blocks: List<RoutineBlock>
)

@Serializable
data class LoggedEdgeEvent(
    val type: String,
    val elapsedMillis: Long,
    val arousalLevel: Int? = null,
    val payload: String? = null
)

@Serializable
data class SessionCheckpoint(
    val sessionId: String,
    val entryId: String,
    val mode: String,
    val protocolType: String?,
    val tempoPattern: String,
    val programLevelId: String?,
    val routineTemplateId: String?,
    val startedAtWallMillis: Long,
    val accumulatedActiveMillis: Long,
    val phase: String,
    val phaseRemainingMillis: Long,
    val edgeCount: Int,
    val closeCallCount: Int,
    val currentArousal: Int,
    val finishOddsPercent: Int,
    val oddsHidden: Boolean,
    val lostControl: Boolean,
    val finishOutcome: String?,
    val currentStepIndex: Int,
    val cardTitle: String?,
    val cardInstruction: String?,
    // Added in Phase 3 (defaults keep older checkpoints readable):
    val steps: List<FlattenedStep> = emptyList(),
    val phaseDurationMillis: Long = 0L,
    val phaseBeforePause: String? = null,
    val awaitingArousalGate: Boolean = false,
    val lockedFinishRoll: Int? = null,
    val deckCards: List<DeckCard> = emptyList(),
    val deckRemaining: List<DeckCard> = emptyList(),
    val breakNudgesEnabled: Boolean = true,
    // Added in Phase 4: the session cap survives a crash. Old checkpoints fall back to 60 min.
    val maxSessionMillis: Long = 60L * 60L * 1000L
)
