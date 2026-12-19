package com.example

import com.example.engine.DifficultyPreset
import com.example.engine.FlattenedStep
import com.example.engine.HapticStyle
import com.example.engine.MonotonicClock
import com.example.engine.RandomSource
import com.example.engine.SessionEngine
import com.example.engine.SessionPhase
import com.example.engine.TempoPattern
import com.example.engine.UpcomingPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpcomingPhaseTest {

    private fun step(phase: SessionPhase, sec: Long) =
        FlattenedStep(phase, sec * 1000L, TempoPattern.CONSTANT, 60, 60, HapticStyle.STANDARD)

    @Test
    fun merge_joinsBackToBackStepsOfTheSamePhase() {
        val steps = listOf(
            step(SessionPhase.BUILD, 30),
            step(SessionPhase.BUILD, 15),
            step(SessionPhase.REST, 20),
            step(SessionPhase.HOLD, 10),
            step(SessionPhase.HOLD, 5)
        )
        assertEquals(
            listOf(
                UpcomingPhase(SessionPhase.BUILD, "Build", 45_000L),
                UpcomingPhase(SessionPhase.REST, "Rest", 20_000L),
                UpcomingPhase(SessionPhase.HOLD, "Hold", 15_000L)
            ),
            UpcomingPhase.merge(steps, max = 4)
        )
    }

    @Test
    fun merge_keepsOnlyTheFirstMaxEntriesButFinishesTheLastOne() {
        val steps = listOf(
            step(SessionPhase.BUILD, 10),
            step(SessionPhase.REST, 10),
            step(SessionPhase.REST, 10),
            step(SessionPhase.BUILD, 10)
        )
        assertEquals(
            listOf(UpcomingPhase(SessionPhase.BUILD, "Build", 10_000L), UpcomingPhase(SessionPhase.REST, "Rest", 20_000L)),
            UpcomingPhase.merge(steps, max = 2)
        )
        assertTrue(UpcomingPhase.merge(steps, max = 0).isEmpty())
    }

    @Test
    fun merge_keepsAReleaseApartFromAPlainBuild() {
        val release = FlattenedStep(SessionPhase.BUILD, 20_000L, TempoPattern.RAMP, 80, 140, HapticStyle.STRONG, isRelease = true)
        val merged = UpcomingPhase.merge(listOf(step(SessionPhase.BUILD, 30), release), max = 4)
        assertEquals(listOf("Build", "Release"), merged.map { it.label })
        assertEquals(listOf(false, true), merged.map { it.isRelease })
    }

    @Test
    fun engine_listsThePhasesAfterTheCurrentOne() {
        val clock = object : MonotonicClock {
            override fun elapsedRealtime(): Long = 10_000L
            override fun currentTimeMillis(): Long = 1_700_000_000_000L
        }
        val random = object : RandomSource {
            override fun nextInt(bound: Int): Int = 0
            override fun nextInt(minInclusive: Int, maxInclusive: Int): Int = minInclusive
        }
        val engine = SessionEngine(clock, random)
        assertTrue(engine.upcomingPhases().isEmpty())

        engine.startGuidedSession(preset = DifficultyPreset.entries.first(), tempo = TempoPattern.CONSTANT, rounds = 3)
        val next = engine.upcomingPhases(max = 10)
        assertTrue(next.isNotEmpty())
        // The current step (the first build) is never part of "up next".
        assertEquals(SessionPhase.BUILD, engine.currentState.phase)
        assertTrue(next.first().phase != SessionPhase.BUILD)
        // Merged entries never repeat a phase back to back.
        next.zipWithNext().forEach { (a, b) -> assertTrue(a.phase != b.phase) }

        engine.recordLostControl()
        assertTrue(engine.upcomingPhases().size <= 4)
    }

    @Test
    fun arousalSwipe_movesOneLevelPerStepAndStaysInRange() {
        val step = 50f
        assertEquals(5, com.example.ui.edge.arousalAfterSwipe(5, 49f, step))
        assertEquals(6, com.example.ui.edge.arousalAfterSwipe(5, 50f, step))
        assertEquals(3, com.example.ui.edge.arousalAfterSwipe(5, -100f, step))
        assertEquals(10, com.example.ui.edge.arousalAfterSwipe(8, 1_000f, step))
        assertEquals(0, com.example.ui.edge.arousalAfterSwipe(2, -1_000f, step))
    }
}
