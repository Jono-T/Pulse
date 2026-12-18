package com.example

import com.example.engine.ArousalTempo
import com.example.engine.ArousalTempoResponse
import com.example.engine.ArousalZone
import com.example.engine.DifficultyPreset
import com.example.engine.MonotonicClock
import com.example.engine.RandomSource
import com.example.engine.SessionEngine
import com.example.engine.TempoPattern
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class AtClock : MonotonicClock {
    var mono = 0L
    override fun elapsedRealtime(): Long = mono
    override fun currentTimeMillis(): Long = 1_700_000_000_000L + mono
}

private object AtZeroRandom : RandomSource {
    override fun nextInt(bound: Int): Int = 0
    override fun nextInt(minInclusive: Int, maxInclusive: Int): Int = minInclusive
}

class ArousalTempoTest {

    @Test
    fun off_neverChangesTempo() {
        for (a in 0..10) assertEquals(80, ArousalTempo.adjust(80, a, ArousalTempoResponse.OFF))
    }

    @Test
    fun lowArousal_isNeutralForEveryResponse() {
        ArousalTempoResponse.entries.forEach { r ->
            for (a in 0..ArousalTempo.NEUTRAL_AROUSAL) assertEquals(100, ArousalTempo.adjust(100, a, r))
        }
    }

    @Test
    fun easeOff_slowsSteadilyToFortyPercentAtTen() {
        val values = (4..10).map { ArousalTempo.adjust(100, it, ArousalTempoResponse.EASE_OFF) }
        assertTrue(values.zipWithNext().all { (a, b) -> b <= a })
        assertEquals(60, values.last())
    }

    @Test
    fun buildWith_speedsUpAndIsClamped() {
        assertEquals(130, ArousalTempo.adjust(100, 10, ArousalTempoResponse.BUILD_WITH))
        assertEquals(ArousalTempo.MAX_BPM, ArousalTempo.adjust(170, 10, ArousalTempoResponse.BUILD_WITH))
        assertEquals(ArousalTempo.MIN_BPM, ArousalTempo.adjust(40, 10, ArousalTempoResponse.EASE_OFF))
    }

    @Test
    fun zones_coverWholeScale() {
        assertEquals(ArousalZone.CALM, ArousalTempo.zone(-3))
        assertEquals(ArousalZone.CALM, ArousalTempo.zone(3))
        assertEquals(ArousalZone.BUILDING, ArousalTempo.zone(6))
        assertEquals(ArousalZone.HIGH, ArousalTempo.zone(8))
        assertEquals(ArousalZone.EDGE, ArousalTempo.zone(9))
        assertEquals(ArousalZone.EDGE, ArousalTempo.zone(42))
    }

    @Test
    fun engine_arousalChangeRetunesLiveTempoWithoutCompounding() {
        val clock = AtClock()
        val engine = SessionEngine(clock, AtZeroRandom)
        engine.setArousalTempoResponse(ArousalTempoResponse.EASE_OFF)
        val start = engine.startFreeSession()
        val base = start.currentBpm
        engine.updateArousal(10)
        val eased = engine.currentState.currentBpm
        assertEquals(ArousalTempo.adjust(base, 10, ArousalTempoResponse.EASE_OFF), eased)
        // Time passing must not apply the slow-down again on top of itself.
        repeat(5) {
            clock.mono += 1_000L
            engine.advanceTime()
        }
        assertEquals(eased, engine.currentState.currentBpm)
        engine.updateArousal(2)
        assertEquals(base, engine.currentState.currentBpm)
    }

    @Test
    fun engine_switchingResponseMidSessionAppliesImmediately() {
        val clock = AtClock()
        val engine = SessionEngine(clock, AtZeroRandom)
        engine.startGuidedSession(DifficultyPreset.GENTLE, TempoPattern.CONSTANT, rounds = 2)
        engine.updateArousal(10)
        val plan = engine.currentState.currentBpm
        engine.setArousalTempoResponse(ArousalTempoResponse.BUILD_WITH)
        assertEquals(ArousalTempo.adjust(plan, 10, ArousalTempoResponse.BUILD_WITH), engine.currentState.currentBpm)
        engine.setArousalTempoResponse(ArousalTempoResponse.OFF)
        assertEquals(plan, engine.currentState.currentBpm)
    }
}
