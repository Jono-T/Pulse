package com.example

import com.example.engine.AdaptiveCoachEngine
import com.example.engine.CoachSnapshot
import com.example.engine.DifficultyPreset
import com.example.engine.FinishOutcome
import com.example.engine.HapticStyle
import com.example.engine.MonotonicClock
import com.example.engine.ProtocolType
import com.example.engine.RandomSource
import com.example.engine.RoutineBlock
import com.example.engine.RoutineBlockType
import com.example.engine.ScoringEngine
import com.example.engine.SessionEngine
import com.example.engine.SessionPhase
import com.example.engine.TempoCalculator
import com.example.engine.TempoPattern
import com.example.security.PasswordStrengthEvaluator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeClock(var nowMono: Long = 10_000L, var nowWall: Long = 1_700_000_000_000L) : MonotonicClock {
    fun advanceSeconds(sec: Long) {
        nowMono += sec * 1000L
        nowWall += sec * 1000L
    }
    override fun elapsedRealtime(): Long = nowMono
    override fun currentTimeMillis(): Long = nowWall
}

private class FixedRandom(private val value: Int) : RandomSource {
    override fun nextInt(bound: Int): Int = value.coerceIn(0, (bound - 1).coerceAtLeast(0))
    override fun nextInt(minInclusive: Int, maxInclusive: Int): Int = minInclusive.coerceAtMost(maxInclusive)
}

class SessionEngineTest {

    @Test
    fun freeSession_tracksEdgesCloseCallsAndScoring() {
        val clock = FakeClock()
        val engine = SessionEngine(clock, FixedRandom(10))
        engine.startFreeSession(finishOddsPercent = 30, oddsHidden = false)

        clock.advanceSeconds(70)
        engine.recordEdge()
        clock.advanceSeconds(45)
        engine.recordCloseCall()
        clock.advanceSeconds(60)
        engine.recordEdge()
        val done = engine.stopAndEvaluateDecision()

        assertEquals(SessionPhase.COMPLETE, done.phase)
        assertEquals(2, done.edgeCount)
        assertEquals(1, done.closeCallCount)
        assertEquals(FinishOutcome.ALLOWED, done.finishOutcome) // roll=10 < 30
        assertNotNull(done.summary)
        assertTrue(done.summary!!.controlScore >= 70)
    }

    @Test
    fun startStopProtocol_gatesResumeUntilArousalDropsToThree() {
        val clock = FakeClock()
        val engine = SessionEngine(clock, FixedRandom(50))
        engine.startGuidedSession(
            preset = DifficultyPreset.GENTLE,
            tempo = TempoPattern.CONSTANT,
            rounds = 2,
            protocol = ProtocolType.START_STOP
        )
        clock.advanceSeconds(40)
        // Reporting 7/10 while building ends the build: straight into the plan's REST (45s on Gentle).
        engine.updateArousal(7)
        assertEquals(SessionPhase.REST, engine.currentState.phase)
        assertEquals(45_000L, engine.currentState.phaseDurationMillis)

        // Advance past the rest while arousal is still 6 -> should pause at arousal gate
        engine.updateArousal(6)
        clock.advanceSeconds(46)
        val gated = engine.advanceTime()
        assertEquals(SessionPhase.PAUSED, gated.phase)
        assertTrue(gated.isAwaitingArousalGate)

        // Attempt resume while arousal is still 5 -> blocked
        engine.resumeSession()
        assertEquals(SessionPhase.PAUSED, engine.currentState.phase)

        // Drop arousal to 3 -> resume succeeds
        engine.updateArousal(3)
        engine.resumeSession()
        assertEquals(SessionPhase.BUILD, engine.currentState.phase)
    }

    @Test
    fun customRoutine_flattensRepeatGroupsAndRandomPick() {
        val clock = FakeClock()
        val engine = SessionEngine(clock, FixedRandom(0))
        val blocks = listOf(
            RoutineBlock(
                id = "loop",
                type = RoutineBlockType.REPEAT_GROUP,
                repeatCount = 2,
                children = listOf(
                    RoutineBlock("b1", RoutineBlockType.BUILD, 40, 60, TempoPattern.WAVE.name, 70, HapticStyle.STANDARD.name),
                    RoutineBlock("b2", RoutineBlockType.BREATHE, 20, 20, TempoPattern.CONSTANT.name, 60, HapticStyle.SUBTLE.name)
                )
            )
        )
        val steps = engine.flattenBlocks(blocks)
        assertEquals(4, steps.size)
        assertEquals(SessionPhase.BUILD, steps[0].phase)
        assertEquals(SessionPhase.BREATHE, steps[1].phase)
        assertEquals(40_000L, steps[0].durationMillis)
    }

    @Test
    fun adaptiveCoach_computesRollingMedianAndAutoTunedBuild() {
        val coach = AdaptiveCoachEngine.updateModel(
            recentTimeToEdgeSec = listOf(100, 120, 110, 90, 130),
            recentRecoverySec = listOf(40, 30, 35, 45),
            recentControlScores = listOf(82, 86, 88)
        )
        assertEquals(110, coach.medianTimeToEdgeSec)
        // Recency-weighted: the newest (40s) counts most, pulling the middle up from 37s.
        assertEquals(40, coach.medianRecoverySec)
        // avgScore ~85.3 -> 0.85 * 110 = 93.5 -> 94s
        assertEquals(94, coach.suggestedBuildSec)
    }

    @Test
    fun tempoCalculator_teaseProducesZeroDuringStops() {
        val burst = TempoCalculator.computeBpm(TempoPattern.TEASE, 0.05f, 60, 110)
        val pause = TempoCalculator.computeBpm(TempoPattern.TEASE, 0.14f, 60, 110)
        assertEquals(110, burst)
        assertEquals(0, pause)
    }

    @Test
    fun passwordStrengthEvaluator_rejectsCommonWeakAndAcceptsStrong() {
        assertEquals(0, PasswordStrengthEvaluator.evaluate("password123").score)
        assertTrue(PasswordStrengthEvaluator.evaluate("Correct-Horse!94Battery").score >= 3)
    }

    @Test
    fun lostControl_appliesNeutralPenalty() {
        val clock = FakeClock()
        val engine = SessionEngine(clock, FixedRandom(0))
        engine.startFreeSession()
        clock.advanceSeconds(60)
        val done = engine.recordLostControl()
        assertEquals(FinishOutcome.LOST_CONTROL, done.finishOutcome)
        assertTrue(done.summary!!.controlScore < 50)
        assertNotNull(done.coachTakeaway)
    }

    @Test
    fun manualPauseAndResume_tracksMonotonicRecoveryTime() {
        val clock = FakeClock()
        val engine = SessionEngine(clock, FixedRandom(0))
        engine.startFreeSession()
        clock.advanceSeconds(30)
        engine.pauseSession()
        clock.advanceSeconds(25)
        engine.resumeSession()
        val done = engine.stopAndEvaluateDecision()

        val summary = done.summary!!
        assertEquals(30, summary.totalDurationSec)
        assertEquals(25, summary.avgRecoverySec)
    }

    @Test
    fun startStopProtocol_recordsAutomaticRestRecoveryTime() {
        val clock = FakeClock()
        val engine = SessionEngine(clock, FixedRandom(0))
        engine.startGuidedSession(
            preset = DifficultyPreset.GENTLE,
            tempo = TempoPattern.CONSTANT,
            rounds = 2,
            protocol = ProtocolType.START_STOP
        )
        clock.advanceSeconds(40)
        engine.recordEdge() // into the plan's 45s Gentle rest
        clock.advanceSeconds(46)
        engine.advanceTime()
        val done = engine.stopAndEvaluateDecision()

        assertEquals(46, done.summary!!.avgRecoverySec)
    }

    @Test
    fun recordLostControl_isIdempotentAfterCompleteAndDrainClearsBuffer() {
        val clock = FakeClock()
        val engine = SessionEngine(clock, FixedRandom(0))
        engine.startFreeSession()
        clock.advanceSeconds(20)
        val first = engine.recordLostControl()
        clock.advanceSeconds(5)
        val second = engine.recordLostControl()

        assertEquals(1, second.events.count { it.type == "LOST_CONTROL" })
        assertEquals(first.totalActiveMillis, second.totalActiveMillis)
        assertTrue(engine.drainPendingEvents().isNotEmpty())
        assertTrue(engine.drainPendingEvents().isEmpty())
    }
}
