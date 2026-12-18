package com.example

import com.example.engine.CheckpointPolicy
import com.example.engine.MonotonicClock
import com.example.engine.RandomSource
import com.example.engine.RoutineBlock
import com.example.engine.RoutineBlockType
import com.example.engine.RoutineExportPayload
import com.example.engine.RoutineGraph
import com.example.engine.SessionEngine
import com.example.engine.SessionLiveState
import com.example.engine.SessionPhase
import com.example.engine.SessionTicker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class P4Clock(var mono: Long = 10_000L) : MonotonicClock {
    fun advance(sec: Long) { mono += sec * 1000L }
    fun advanceMs(ms: Long) { mono += ms }
    override fun elapsedRealtime(): Long = mono
    override fun currentTimeMillis(): Long = 1_700_000_000_000L + mono
}

private object P4ZeroRandom : RandomSource {
    override fun nextInt(bound: Int): Int = 0
    override fun nextInt(minInclusive: Int, maxInclusive: Int): Int = minInclusive
}

class SessionPhase4Test {

    @Test
    fun ticker_wakesOnNextWholeSecondOrEarlierBoundary() {
        val running = SessionLiveState(phase = SessionPhase.BUILD, totalActiveMillis = 12_300L)
        assertEquals(700L, SessionTicker.nextWakeDelayMillis(running, Long.MAX_VALUE))
        assertEquals(250L, SessionTicker.nextWakeDelayMillis(running, 250L))
        // Never spins faster than the floor, even right on a boundary.
        assertEquals(SessionTicker.MIN_WAKE_MS, SessionTicker.nextWakeDelayMillis(running, 0L))
    }

    @Test
    fun ticker_sleepsWhilePausedOrFinished() {
        assertNull(SessionTicker.nextWakeDelayMillis(SessionLiveState(phase = SessionPhase.PAUSED), 500L))
        assertNull(SessionTicker.nextWakeDelayMillis(SessionLiveState(phase = SessionPhase.COMPLETE), 500L))
        assertNull(SessionTicker.nextWakeDelayMillis(SessionLiveState(phase = SessionPhase.IDLE), 500L))
    }

    @Test
    fun layoutKey_ignoresClockAndSmallBpmDrift() {
        val a = SessionLiveState(phase = SessionPhase.BUILD, totalActiveMillis = 1_000L, phaseRemainingMillis = 9_000L, currentBpm = 71)
        val b = a.copy(totalActiveMillis = 2_000L, phaseRemainingMillis = 8_000L, currentBpm = 73)
        assertEquals(SessionTicker.layoutKey(a), SessionTicker.layoutKey(b))
        assertFalse(SessionTicker.layoutKey(a) == SessionTicker.layoutKey(a.copy(edgeCount = 1)))
        assertFalse(SessionTicker.layoutKey(a) == SessionTicker.layoutKey(a.copy(currentBpm = 90)))
    }

    @Test
    fun pendingEvents_stayQueuedUntilAcknowledged() {
        val clock = P4Clock()
        val engine = SessionEngine(clock, P4ZeroRandom)
        engine.startFreeSession()
        engine.recordEdge()
        val firstBatch = engine.peekPendingEvents()
        assertTrue(firstBatch.isNotEmpty())

        // A write that fails acknowledges nothing; an event logged meanwhile joins the queue.
        clock.advance(5)
        engine.recordCloseCall()
        val second = engine.peekPendingEvents()
        assertEquals(firstBatch, second.take(firstBatch.size))

        // Acknowledging the first batch keeps only what came after it.
        engine.acknowledgeEvents(firstBatch.size)
        assertEquals(second.drop(firstBatch.size), engine.peekPendingEvents())
        engine.acknowledgeEvents(99)
        assertTrue(engine.peekPendingEvents().isEmpty())
    }

    @Test
    fun checkpointPolicy_skipsUnchangedPausedSession() {
        val clock = P4Clock()
        val engine = SessionEngine(clock, P4ZeroRandom)
        engine.startFreeSession()
        clock.advance(10)
        engine.pauseSession()
        val cp = engine.toCheckpoint()
        engine.acknowledgeEvents(engine.peekPendingEvents().size)

        clock.advance(30) // paused: nothing changes
        val later = engine.toCheckpoint()
        assertFalse(CheckpointPolicy.shouldFlush(cp, later, engine.peekPendingEvents().size))
        assertTrue(CheckpointPolicy.shouldFlush(null, later, 0))

        engine.resumeSession()
        clock.advance(4)
        engine.advanceTime()
        assertTrue(CheckpointPolicy.shouldFlush(cp, engine.toCheckpoint(), engine.peekPendingEvents().size))
    }

    @Test
    fun sessionCap_survivesCrashRestore() {
        val clock = P4Clock()
        val engine = SessionEngine(clock, P4ZeroRandom)
        engine.startFreeSession(maxMinutes = 10)
        clock.advance(8 * 60)
        engine.advanceTime()
        val cp = engine.toCheckpoint()
        assertEquals(10L * 60_000L, cp.maxSessionMillis)

        val restored = SessionEngine(clock, P4ZeroRandom)
        restored.restoreFromCheckpoint(cp, emptyList(), null)
        restored.resumeSession()
        clock.advance(5 * 60)
        val done = restored.advanceTime()
        assertEquals(SessionPhase.COMPLETE, done.phase)
        assertEquals(600, done.summary!!.totalDurationSec)
    }

    @Test
    fun arousalSlider_repeatsAreNotLoggedAsSamples() {
        val clock = P4Clock()
        val engine = SessionEngine(clock, P4ZeroRandom)
        engine.startFreeSession()
        engine.acknowledgeEvents(engine.peekPendingEvents().size)
        engine.updateArousal(6)
        engine.updateArousal(6)
        engine.updateArousal(6)
        engine.updateArousal(7)
        val samples = engine.peekPendingEvents().filter { it.type == "AROUSAL_SAMPLE" }
        assertEquals(listOf(6, 7), samples.map { it.arousalLevel })
    }

    @Test
    fun routineSanitize_capsTextAndRejectsBadGraphs() {
        val ok = RoutineGraph.sanitize(
            RoutineExportPayload(
                name = "  " + "x".repeat(100) + "  ",
                description = "d".repeat(400),
                blocks = listOf(RoutineBlock("b1", RoutineBlockType.BUILD))
            )
        ).getOrThrow()
        assertEquals(RoutineGraph.MAX_NAME_CHARS, ok.name.length)
        assertEquals(RoutineGraph.MAX_DESCRIPTION_CHARS, ok.description.length)

        val blank = RoutineGraph.sanitize(
            RoutineExportPayload(name = "   ", description = "", blocks = listOf(RoutineBlock("b1", RoutineBlockType.HOLD)))
        ).getOrThrow()
        assertEquals("Imported routine", blank.name)

        val loop = RoutineBlock("loop", RoutineBlockType.REPEAT_GROUP, repeatCount = 500, children = listOf(RoutineBlock("c", RoutineBlockType.BUILD)))
        assertTrue(RoutineGraph.sanitize(RoutineExportPayload(name = "big", description = "", blocks = listOf(loop))).isFailure)
        assertTrue(RoutineGraph.sanitize(RoutineExportPayload(name = "empty", description = "", blocks = emptyList())).isFailure)
    }
}
