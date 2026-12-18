package com.example

import com.example.engine.EdgeRestOverride
import com.example.engine.SessionLiveState
import com.example.engine.SessionPhase
import com.example.media.HapticsMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class EdgeRestOverrideTest {
    private val build = SessionLiveState(phase = SessionPhase.BUILD, currentBpm = 90, totalActiveMillis = 10_000L)

    @Test
    fun showsRestWithNoPaceWhileActive() {
        val shown = EdgeRestOverride.apply(build, untilActiveMs = 40_000L, restMs = 30_000L)
        assertEquals(SessionPhase.REST, shown.phase)
        assertEquals(0, shown.currentBpm)
        assertEquals(30_000L, shown.phaseRemainingMillis)
        assertEquals(10_000L, shown.totalActiveMillis)
    }

    @Test
    fun handsBackToTheAudioPlanWhenOver() {
        val later = build.copy(totalActiveMillis = 40_000L)
        assertSame(later, EdgeRestOverride.apply(later, untilActiveMs = 40_000L, restMs = 30_000L))
    }

    @Test
    fun leavesPausedAndFinishedStatesAlone() {
        val paused = build.copy(phase = SessionPhase.PAUSED)
        assertSame(paused, EdgeRestOverride.apply(paused, 40_000L, 30_000L))
        val done = build.copy(phase = SessionPhase.COMPLETE)
        assertSame(done, EdgeRestOverride.apply(done, 40_000L, 30_000L))
        assertSame(build, EdgeRestOverride.apply(build, 0L, 30_000L))
    }

    @Test
    fun restChoicesCycle() {
        assertEquals(45, EdgeRestOverride.nextChoice(30))
        assertEquals(15, EdgeRestOverride.nextChoice(90))
        assertEquals(15, EdgeRestOverride.nextChoice(7))
    }

    @Test
    fun hapticsModeCyclesAndParses() {
        assertEquals(HapticsMode.CUES_ONLY, HapticsMode.ALL.next())
        assertEquals(HapticsMode.ALL, HapticsMode.OFF.next())
        assertEquals(HapticsMode.OFF, HapticsMode.fromName("OFF"))
        assertEquals(HapticsMode.ALL, HapticsMode.fromName("bogus"))
        assertTrue(HapticsMode.fromName(null) == HapticsMode.ALL)
    }
}
