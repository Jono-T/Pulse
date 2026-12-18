package com.example

import com.example.engine.ChallengeDeck
import com.example.engine.DeckCard
import com.example.engine.DifficultyPreset
import com.example.engine.FinishDecision
import com.example.engine.FinishOutcome
import com.example.engine.LoggedEdgeEvent
import com.example.engine.MonotonicClock
import com.example.engine.ProtocolType
import com.example.engine.RandomSource
import com.example.engine.RoutineBlock
import com.example.engine.RoutineBlockType
import com.example.engine.RoutineGraph
import com.example.engine.ScoringEngine
import com.example.engine.SecureRandomSource
import com.example.engine.SessionCheckpoint
import com.example.engine.SessionEngine
import com.example.engine.SessionPhase
import com.example.engine.TempoPattern
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class StepClock(var mono: Long = 50_000L) : MonotonicClock {
    fun advance(sec: Long) { mono += sec * 1000L }
    override fun elapsedRealtime(): Long = mono
    override fun currentTimeMillis(): Long = 1_700_000_000_000L + mono
}

/** Returns the queued values in order, then [fallback]. */
private class QueueRandom(vararg values: Int, private val fallback: Int = 0) : RandomSource {
    private val queue = ArrayDeque(values.toList())
    override fun nextInt(bound: Int): Int = (queue.removeFirstOrNull() ?: fallback).coerceIn(0, (bound - 1).coerceAtLeast(0))
    override fun nextInt(minInclusive: Int, maxInclusive: Int): Int = minInclusive.coerceAtMost(maxInclusive)
}

class SessionEngineLifecycleTest {

    @Test
    fun guidedSession_endsNaturallyWithoutRecursion() {
        val clock = StepClock()
        val engine = SessionEngine(clock, QueueRandom())
        // Gentle: 75s build + 15s hold + 45s rest = 135s for one round.
        engine.startGuidedSession(DifficultyPreset.GENTLE, TempoPattern.CONSTANT, rounds = 1)
        clock.advance(200)
        val done = engine.advanceTime()
        assertEquals(SessionPhase.COMPLETE, done.phase)
        assertEquals(135, done.summary!!.totalDurationSec)
        assertEquals(FinishOutcome.NOT_USED, done.finishOutcome)
    }

    @Test
    fun sessionCap_completesAtLimitWithoutRecursion() {
        val clock = StepClock()
        val engine = SessionEngine(clock, QueueRandom())
        engine.startFreeSession(maxMinutes = 5)
        clock.advance(6 * 60)
        val done = engine.advanceTime()
        assertEquals(SessionPhase.COMPLETE, done.phase)
        assertEquals(300, done.summary!!.totalDurationSec)
        // A later stop is a no-op.
        assertEquals(done, engine.stopAndEvaluateDecision())
    }

    @Test
    fun lateWakeUp_carriesTimeAcrossSeveralBoundaries() {
        val clock = StepClock()
        val engine = SessionEngine(clock, QueueRandom())
        engine.startGuidedSession(DifficultyPreset.GENTLE, TempoPattern.CONSTANT, rounds = 2)
        clock.advance(100) // 75s build + 15s hold, then 10s into the 45s rest
        val st = engine.advanceTime()
        assertEquals(SessionPhase.REST, st.phase)
        assertEquals(35_000L, st.phaseRemainingMillis)
        assertEquals(100_000L, st.totalActiveMillis)
        val phaseChanges = st.events.filter { it.type == "PHASE_CHANGE" }.map { it.payload to it.elapsedMillis }
        assertEquals(listOf("BUILD" to 0L, "HOLD" to 75_000L, "REST" to 90_000L), phaseChanges)
    }

    @Test
    fun nextBoundaryDelay_isExactTimeToPhaseEnd() {
        val clock = StepClock()
        val engine = SessionEngine(clock, QueueRandom())
        engine.startGuidedSession(DifficultyPreset.GENTLE, TempoPattern.CONSTANT, rounds = 2)
        assertEquals(75_000L, engine.nextBoundaryDelayMillis())
        clock.advance(30)
        engine.advanceTime()
        assertEquals(45_000L, engine.nextBoundaryDelayMillis())
        engine.pauseSession()
        assertEquals(Long.MAX_VALUE, engine.nextBoundaryDelayMillis())
    }

    @Test
    fun finishDecision_isLockedAtStart() {
        val clock = StepClock()
        // First draw (at start) is the finish roll; anything drawn later must not matter.
        val engine = SessionEngine(clock, QueueRandom(10, fallback = 99))
        engine.startFreeSession(finishOddsPercent = 50)
        clock.advance(120)
        engine.recordEdge()
        val done = engine.stopAndEvaluateDecision()
        assertEquals(FinishOutcome.ALLOWED, done.finishOutcome)

        val denied = SessionEngine(StepClock(), QueueRandom(75)).run {
            startFreeSession(finishOddsPercent = 50)
            stopAndEvaluateDecision()
        }
        assertEquals(FinishOutcome.DENIED, denied.finishOutcome)
        assertEquals(FinishOutcome.NOT_USED, FinishDecision.outcome(null, 50))
        assertEquals(FinishOutcome.NOT_USED, FinishDecision.outcome(3, -1))
    }

    @Test
    fun routineDecisionBlock_runsAsTimedStepInsteadOfFreezing() {
        val clock = StepClock()
        val engine = SessionEngine(clock, QueueRandom())
        val blocks = listOf(
            RoutineBlock("b1", RoutineBlockType.BUILD, 10, 10),
            RoutineBlock("d", RoutineBlockType.DECISION),
            RoutineBlock("b2", RoutineBlockType.BUILD, 10, 10)
        )
        engine.startCustomRoutine("r1", blocks)
        clock.advance(15)
        assertEquals(SessionPhase.DECISION, engine.advanceTime().phase)
        clock.advance(60)
        assertEquals(SessionPhase.COMPLETE, engine.advanceTime().phase)
    }

    @Test
    fun checkpoint_roundTripsStepsRollAndPausePhase() {
        val json = Json { ignoreUnknownKeys = true }
        val clock = StepClock()
        val engine = SessionEngine(clock, QueueRandom(20, fallback = 99))
        engine.startGuidedSession(DifficultyPreset.GENTLE, TempoPattern.RAMP, rounds = 2, finishOddsPercent = 40)
        clock.advance(80) // 5s into the 15s hold
        engine.advanceTime()
        val encoded = json.encodeToString(engine.toCheckpoint())
        val pastEvents = engine.currentState.events

        val restoredClock = StepClock(mono = 9_000_000L)
        val restored = SessionEngine(restoredClock, QueueRandom(fallback = 99))
        val st = restored.restoreFromCheckpoint(json.decodeFromString<SessionCheckpoint>(encoded), pastEvents, null)
        assertEquals(SessionPhase.PAUSED, st.phase)
        assertEquals(80_000L, st.totalActiveMillis)

        val resumed = restored.resumeSession()
        assertEquals(SessionPhase.HOLD, resumed.phase)
        assertEquals(10_000L, resumed.phaseRemainingMillis)

        restoredClock.advance(10 * 60)
        val done = restored.advanceTime()
        assertEquals(SessionPhase.COMPLETE, done.phase)
        // Round 1 is 75+15+45s; round 2 builds 25% longer and holds 50% longer (94+23+45s).
        // The locked roll (20 < 40) survives the restore.
        assertEquals(297, done.summary!!.totalDurationSec)
        assertEquals(FinishOutcome.ALLOWED, done.finishOutcome)
    }

    @Test
    fun oldCheckpointsWithoutPhase3Fields_stillDecode() {
        val legacy = """{"sessionId":"s","entryId":"e","mode":"FREE","protocolType":null,"tempoPattern":"CONSTANT",
            "programLevelId":null,"routineTemplateId":null,"startedAtWallMillis":1,"accumulatedActiveMillis":5000,
            "phase":"BUILD","phaseRemainingMillis":0,"edgeCount":1,"closeCallCount":0,"currentArousal":4,
            "finishOddsPercent":-1,"oddsHidden":false,"lostControl":false,"finishOutcome":null,
            "currentStepIndex":0,"cardTitle":null,"cardInstruction":null}"""
        val cp = Json { ignoreUnknownKeys = true }.decodeFromString<SessionCheckpoint>(legacy)
        val st = SessionEngine(StepClock(), QueueRandom()).restoreFromCheckpoint(cp, emptyList(), null)
        assertEquals(SessionPhase.PAUSED, st.phase)
        assertTrue(cp.steps.isEmpty())
    }

    @Test
    fun challengeDeck_drawsWithoutReplacementAndNeverRepeatsBackToBack() {
        val cards = (1..5).map { DeckCard("c$it", "do $it") }
        val deck = ChallengeDeck(cards, SecureRandomSource())
        val draws = List(50) { deck.draw()!! }
        draws.chunked(5).forEach { cycle -> assertEquals(cards.toSet(), cycle.toSet()) }
        draws.zipWithNext().forEach { (a, b) -> assertNotEquals(a, b) }
    }

    @Test
    fun challengeDeck_resumesFromSavedPile() {
        val cards = (1..4).map { DeckCard("c$it", "") }
        val deck = ChallengeDeck(cards, SecureRandomSource())
        deck.draw()
        val saved = deck.remaining()
        val restored = ChallengeDeck(cards, SecureRandomSource(), saved)
        assertEquals(saved, List(3) { restored.draw()!! })
    }

    @Test
    fun routineGraph_capsExplosiveLoopsAndReportsProblems() {
        val leaf = RoutineBlock("leaf", RoutineBlockType.BUILD, 10, 10)
        val l3 = RoutineBlock("l3", RoutineBlockType.REPEAT_GROUP, repeatCount = 20, children = listOf(leaf))
        val l2 = RoutineBlock("l2", RoutineBlockType.REPEAT_GROUP, repeatCount = 20, children = listOf(l3))
        val l1 = RoutineBlock("l1", RoutineBlockType.REPEAT_GROUP, repeatCount = 20, children = listOf(l2))
        val steps = RoutineGraph.flatten(listOf(l1), QueueRandom())
        assertEquals(RoutineGraph.MAX_STEPS, steps.size)
        assertTrue(RoutineGraph.validate(listOf(l1)).any { it.contains("more than") })
        assertTrue(RoutineGraph.validate(listOf(leaf)).isEmpty())
        assertFalse(RoutineGraph.validate(emptyList()).isEmpty())

        val bad = RoutineBlock("bad", RoutineBlockType.HOLD, minDurationSec = 30, maxDurationSec = 10)
        assertTrue(RoutineGraph.validate(listOf(bad)).isNotEmpty())
        // Durations are clamped to a sane range even for bad input.
        assertEquals(30_000L, RoutineGraph.flatten(listOf(bad), QueueRandom()).single().durationMillis)
    }

    @Test
    fun scoring_measuresTimeToEdgeFromBuildStartNotLastEdge() {
        val events = listOf(
            LoggedEdgeEvent("PHASE_CHANGE", 0L, payload = "BUILD"),
            LoggedEdgeEvent("EDGE", 60_000L),
            LoggedEdgeEvent("PHASE_CHANGE", 60_000L, payload = "REST"),
            LoggedEdgeEvent("PHASE_CHANGE", 120_000L, payload = "BUILD"),
            LoggedEdgeEvent("EDGE", 180_000L)
        )
        val summary = ScoringEngine.summarizeAndScore(events, 200_000L, targetBuildSec = 60, lostControl = false)
        assertEquals(60, summary.avgTimeToEdgeSec)
    }

    @Test
    fun breakNudges_canBeTurnedOffAndStayOffAfterRestore() {
        val clock = StepClock()
        val engine = SessionEngine(clock, QueueRandom())
        engine.startFreeSession(maxMinutes = 60, enableBreakNudges = false)
        clock.advance(25 * 60)
        val st = engine.advanceTime()
        assertEquals(null, st.breakNudgeMessage)
        val cp = engine.toCheckpoint()
        assertEquals(false, cp.breakNudgesEnabled)

        val restored = SessionEngine(clock, QueueRandom())
        restored.restoreFromCheckpoint(cp, emptyList(), null)
        restored.resumeSession()
        clock.advance(20 * 60)
        assertEquals(null, restored.advanceTime().breakNudgeMessage)
    }

    @Test
    fun breakNudges_onByDefault() {
        val clock = StepClock()
        val engine = SessionEngine(clock, QueueRandom())
        engine.startFreeSession(maxMinutes = 60)
        clock.advance(21 * 60)
        assertNotNull(engine.advanceTime().breakNudgeMessage)
    }

    @Test
    fun pacedBreathingDefault_replacesRestOnlyWithoutProtocol() {
        val clock = StepClock()
        val plain = SessionEngine(clock, QueueRandom())
        plain.startGuidedSession(DifficultyPreset.GENTLE, TempoPattern.CONSTANT, rounds = 1, enablePacedBreathingDefault = true)
        clock.advance(91)
        assertEquals(SessionPhase.BREATHE, plain.advanceTime().phase)

        val squeeze = SessionEngine(clock, QueueRandom())
        squeeze.startGuidedSession(
            DifficultyPreset.GENTLE, TempoPattern.CONSTANT, rounds = 1,
            protocol = ProtocolType.SQUEEZE, enablePacedBreathingDefault = true
        )
        clock.advance(91)
        assertEquals(SessionPhase.SQUEEZE, squeeze.advanceTime().phase)
    }
}
