package com.example

import com.example.engine.FlattenedStep
import com.example.engine.HapticStyle
import com.example.engine.MonotonicClock
import com.example.engine.RandomSource
import com.example.engine.SessionEngine
import com.example.engine.SessionPhase
import com.example.engine.TempoPattern
import org.junit.Assert.assertEquals
import org.junit.Test

private class SeekClock(var mono: Long = 10_000L) : MonotonicClock {
    override fun elapsedRealtime(): Long = mono
    override fun currentTimeMillis(): Long = 1_700_000_000_000L + mono
}

private object SeekRandom : RandomSource {
    override fun nextInt(bound: Int): Int = 0
    override fun nextInt(minInclusive: Int, maxInclusive: Int): Int = minInclusive
}

class AudioSeekTest {
    private fun step(phase: SessionPhase, sec: Long, bpm: Int) =
        FlattenedStep(phase, sec * 1000L, TempoPattern.CONSTANT, bpm, bpm, HapticStyle.STANDARD)

    private val steps = listOf(
        step(SessionPhase.BUILD, 60, 70),
        step(SessionPhase.REST, 30, 0),
        step(SessionPhase.BUILD, 90, 110)
    )

    private fun start(clock: SeekClock): SessionEngine =
        SessionEngine(clock, SeekRandom).also { it.startAudioSyncSession(steps) }

    @Test
    fun seekForwardJumpsToTheMatchingStep() {
        val clock = SeekClock()
        val e = start(clock)
        clock.mono += 10_000L
        val st = e.seekTimeline(100_000L)
        assertEquals(SessionPhase.BUILD, st.phase)
        assertEquals(110, st.currentBpm)
        assertEquals(80_000L, st.phaseRemainingMillis)
        assertEquals(100_000L, e.timelinePositionMillis())
        // Active time stays real.
        assertEquals(10_000L, st.totalActiveMillis)
    }

    @Test
    fun timelineKeepsRunningAfterSeek() {
        val clock = SeekClock()
        val e = start(clock)
        e.seekTimeline(55_000L)
        clock.mono += 7_000L
        val st = e.advanceTime()
        assertEquals(SessionPhase.REST, st.phase)
        assertEquals(62_000L, e.timelinePositionMillis())
    }

    @Test
    fun seekWhilePausedResumesAtNewSpot() {
        val clock = SeekClock()
        val e = start(clock)
        clock.mono += 5_000L
        e.pauseSession()
        e.seekTimeline(70_000L)
        assertEquals(70_000L, e.timelinePositionMillis())
        val st = e.resumeSession()
        assertEquals(SessionPhase.REST, st.phase)
        assertEquals(20_000L, st.phaseRemainingMillis)
    }

    @Test
    fun seekIsClampedToTheTrack() {
        val clock = SeekClock()
        val e = start(clock)
        e.seekTimeline(-5_000L)
        assertEquals(0L, e.timelinePositionMillis())
        e.seekTimeline(999_000L)
        assertEquals(179_000L, e.timelinePositionMillis())
        assertEquals(180_000L, e.timelineDurationMillis())
    }
}
