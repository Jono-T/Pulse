package com.example

import com.example.engine.AdaptiveCoachEngine
import com.example.engine.CoachSnapshot
import com.example.engine.DifficultyPreset
import com.example.engine.GuidedPlan
import com.example.engine.MonotonicClock
import com.example.engine.ProtocolType
import com.example.engine.RandomSource
import com.example.engine.SessionEngine
import com.example.engine.SessionPhase
import com.example.engine.TempoCalculator
import com.example.engine.TempoPattern
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

private class LogicClock(var mono: Long = 10_000L) : MonotonicClock {
    fun sec(s: Long) { mono += s * 1000L }
    override fun elapsedRealtime(): Long = mono
    override fun currentTimeMillis(): Long = 1_700_000_000_000L + mono
}

private object LogicRandom : RandomSource {
    override fun nextInt(bound: Int): Int = 0
    override fun nextInt(minInclusive: Int, maxInclusive: Int): Int = minInclusive
}

class EdgeLogicTest {

    @Test
    fun waveAndTeaseRunOnRealTimeWhateverThePartLength() {
        // A Wave peaks halfway through its 20s period, in a 60s part and a 180s part alike.
        val peakShort = TempoCalculator.computeBpm(TempoPattern.WAVE, 10_000f / 60_000f, 60, 100, 0, 60_000L)
        val peakLong = TempoCalculator.computeBpm(TempoPattern.WAVE, 10_000f / 180_000f, 60, 100, 0, 180_000L)
        assertEquals(100, peakShort)
        assertEquals(100, peakLong)
        // Tease: burst for 4s, stop for 2s, every 6s.
        assertEquals(110, TempoCalculator.computeBpm(TempoPattern.TEASE, 3_000f / 120_000f, 60, 110, 0, 120_000L))
        assertEquals(0, TempoCalculator.computeBpm(TempoPattern.TEASE, 5_000f / 120_000f, 60, 110, 0, 120_000L))
        assertEquals(110, TempoCalculator.computeBpm(TempoPattern.TEASE, 61_000f / 120_000f, 60, 110, 0, 120_000L))
    }

    @Test
    fun randomWalkGlidesInsteadOfJumping() {
        var prev = TempoCalculator.computeBpm(TempoPattern.RANDOM_WALK, 0f, 60, 120, 3, 120_000L)
        for (ms in 500L..120_000L step 500L) {
            val v = TempoCalculator.computeBpm(TempoPattern.RANDOM_WALK, ms / 120_000f, 60, 120, 3, 120_000L)
            assertTrue("jump of ${abs(v - prev)} at $ms", abs(v - prev) <= 4)
            assertTrue(v in 60..120)
            prev = v
        }
    }

    @Test
    fun arousalEasesThePaceOffAsItClimbs() {
        assertTrue(TempoCalculator.arousalFactor(2, false) > 1f)
        assertEquals(1f, TempoCalculator.arousalFactor(5, false))
        assertTrue(TempoCalculator.arousalFactor(8, false) < TempoCalculator.arousalFactor(6, false))
        assertTrue(TempoCalculator.arousalFactor(8, true) < TempoCalculator.arousalFactor(8, false))
        assertTrue(TempoCalculator.isRisingFast(listOf(0L to 4, 25_000L to 5, 30_000L to 7), 30_000L))
        assertFalse(TempoCalculator.isRisingFast(listOf(0L to 6, 30_000L to 7), 30_000L))
    }

    @Test
    fun guidedPaceSlowsWhenArousalIsHigh() {
        val clock = LogicClock()
        val e = SessionEngine(clock, LogicRandom)
        e.startGuidedSession(DifficultyPreset.STANDARD, TempoPattern.CONSTANT, rounds = 2)
        clock.sec(5)
        val calm = e.updateArousal(5).currentBpm
        val high = e.updateArousal(9).currentBpm
        assertEquals(65, calm)
        assertTrue(high < calm)

        e.arousalResponsive = false
        clock.sec(1)
        assertEquals(65, e.advanceTime().currentBpm)
    }

    @Test
    fun freeSessionPaceClimbsAndRestartsAfterAnEdge() {
        val clock = LogicClock()
        val e = SessionEngine(clock, LogicRandom)
        e.arousalResponsive = false
        val start = e.startFreeSession().currentBpm
        assertEquals(TempoCalculator.FREE_START_BPM, start)
        clock.sec(45)
        val mid = e.advanceTime().currentBpm
        clock.sec(60)
        val top = e.advanceTime().currentBpm
        assertTrue(mid in (start + 1) until top)
        assertEquals(TempoCalculator.FREE_TOP_BPM, top)
        e.recordEdge()
        clock.sec(1)
        assertTrue(e.advanceTime().currentBpm < mid)
    }

    @Test
    fun startStopEndsTheBuildAtSevenOutOfTen() {
        val clock = LogicClock()
        val e = SessionEngine(clock, LogicRandom)
        e.startGuidedSession(DifficultyPreset.STANDARD, TempoPattern.CONSTANT, rounds = 2, protocol = ProtocolType.START_STOP)
        clock.sec(20)
        assertEquals(SessionPhase.BUILD, e.updateArousal(6).phase)
        val st = e.updateArousal(7)
        assertEquals(SessionPhase.REST, st.phase)
        assertEquals(35_000L, st.phaseDurationMillis)
    }

    @Test
    fun approachWarningCanFireAgainInLaterBuilds() {
        val clock = LogicClock()
        val e = SessionEngine(clock, LogicRandom)
        val coach = CoachSnapshot(medianTimeToEdgeSec = 40, medianRecoverySec = 30, spreadTimeToEdgeSec = 10, sampleCount = 5, suggestedBuildSec = 75)
        e.startGuidedSession(DifficultyPreset.GENTLE, TempoPattern.CONSTANT, rounds = 3, coach = coach)
        clock.sec(36)
        assertTrue(e.advanceTime().approachWarningTriggered)
        // Through the rest of round 1 and into round 2's build.
        while (e.currentState.phase != SessionPhase.BUILD || !e.currentState.events.any { it.type == "PHASE_CHANGE" && it.payload == "REST" }) {
            clock.sec(5); e.advanceTime()
        }
        assertFalse(e.currentState.approachWarningTriggered)
        clock.sec(36)
        assertTrue(e.advanceTime().approachWarningTriggered)
    }

    @Test
    fun guidedRoundsGetGraduallyHarder() {
        val first = GuidedPlan.round(DifficultyPreset.STANDARD, 90, 0, 5)
        val last = GuidedPlan.round(DifficultyPreset.STANDARD, 90, 4, 5)
        assertEquals(90, first.buildSec)
        assertTrue(last.buildSec > first.buildSec && last.maxBpm > first.maxBpm && last.holdSec > first.holdSec)
        assertEquals(first.restSec, last.restSec)
    }

    @Test
    fun coachBlendsInAsItLearnsAndFollowsRecentSessions() {
        val c2 = CoachSnapshot(60, 30, 10, sampleCount = 2, suggestedBuildSec = 60)
        val c6 = c2.copy(sampleCount = 6)
        assertEquals(80, GuidedPlan.blendedBuildSec(DifficultyPreset.STANDARD, c2))
        assertEquals(60, GuidedPlan.blendedBuildSec(DifficultyPreset.STANDARD, c6))

        // Newest first: lately you're lasting longer, and the one 900s mis-tap is ignored.
        val coach = AdaptiveCoachEngine.updateModel(listOf(150, 140, 145, 900, 80, 85, 90), emptyList(), emptyList())
        assertEquals(140, coach.medianTimeToEdgeSec)
    }
}
