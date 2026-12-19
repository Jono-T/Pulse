package com.example

import com.example.engine.FinishOutcome
import com.example.engine.MonotonicClock
import com.example.engine.OrgasmPace
import com.example.engine.OrgasmPlan
import com.example.engine.RandomSource
import com.example.engine.SessionEngine
import com.example.engine.SessionMode
import com.example.engine.SessionPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class OrgasmClock(var mono: Long = 10_000L) : MonotonicClock {
    fun sec(s: Long) { mono += s * 1000L }
    override fun elapsedRealtime(): Long = mono
    override fun currentTimeMillis(): Long = 1_700_000_000_000L + mono
}

private object OrgasmRandom : RandomSource {
    override fun nextInt(bound: Int): Int = 0
    override fun nextInt(minInclusive: Int, maxInclusive: Int): Int = minInclusive
}

class OrgasmModeTest {

    @Test
    fun planWarmsUpEdgesThenClimbsToPeak() {
        val steps = OrgasmPlan.steps(OrgasmPace.STEADY, 2)
        // Warm-up, 2 × (build + rest), release ramp, peak hold.
        assertEquals(1 + 4 + 2, steps.size)
        assertEquals(2, steps.count { it.phase == SessionPhase.REST })
        val last = steps.last()
        assertEquals(OrgasmPace.STEADY.peakBpm, last.baseBpm)
        assertEquals(OrgasmPace.STEADY.peakBpm, last.maxBpm)
        assertEquals(SessionPhase.BUILD, last.phase)
        // No edges asked for: straight from warm-up to the final climb.
        assertEquals(3, OrgasmPlan.steps(OrgasmPace.QUICK, 0).size)
    }

    @Test
    fun tappingEdgeRestsThenClimbsAgain() {
        val clock = OrgasmClock()
        val engine = SessionEngine(clock, OrgasmRandom)
        engine.startOrgasmSession(OrgasmPace.QUICK, edgesFirst = 1, maxMinutes = 60)
        assertEquals(SessionMode.ORGASM, engine.currentState.mode)

        clock.sec(OrgasmPace.QUICK.warmupSec.toLong() + 20)
        engine.advanceTime()
        assertEquals(SessionPhase.BUILD, engine.currentState.phase)
        val afterEdge = engine.recordEdge()
        assertEquals(SessionPhase.REST, afterEdge.phase)
        assertEquals(1, afterEdge.edgeCount)

        clock.sec(OrgasmPlan.EDGE_REST_SEC.toLong() + 1)
        engine.advanceTime()
        assertEquals(SessionPhase.BUILD, engine.currentState.phase)
        // The final climb: Edge no longer stops the session for a rest.
        assertEquals(SessionPhase.BUILD, engine.recordEdge().phase)
    }

    @Test
    fun finalClimbIgnoresArousalEasing() {
        val clock = OrgasmClock()
        val engine = SessionEngine(clock, OrgasmRandom)
        engine.startOrgasmSession(OrgasmPace.QUICK, edgesFirst = 0, maxMinutes = 60)
        val p = OrgasmPace.QUICK
        clock.sec(p.warmupSec.toLong() + p.releaseSec + 10)
        engine.advanceTime()
        engine.updateArousal(10)
        assertEquals(p.peakBpm, engine.currentState.currentBpm)
    }

    @Test
    fun iCameEndsTheSessionAsAnOrgasmNotLostControl() {
        val clock = OrgasmClock()
        val engine = SessionEngine(clock, OrgasmRandom)
        engine.startOrgasmSession(OrgasmPace.STEADY, edgesFirst = 0, maxMinutes = 60)
        clock.sec(400)
        val done = engine.recordOrgasm()
        assertEquals(SessionPhase.COMPLETE, done.phase)
        assertEquals(FinishOutcome.ORGASM, done.finishOutcome)
        assertFalse(done.lostControl)
        assertFalse(done.summary!!.lostControl)
        assertTrue(done.events.any { it.type == "ORGASM" })
        assertTrue(done.coachTakeaway!!.startsWith("Orgasm reached"))
    }

    @Test
    fun sessionCapCoversTheWholePlan() {
        val clock = OrgasmClock()
        val engine = SessionEngine(clock, OrgasmRandom)
        // A 5-minute cap would cut a slow burn off mid-climb; the plan's length wins.
        engine.startOrgasmSession(OrgasmPace.SLOW_BURN, edgesFirst = 5, maxMinutes = 5)
        clock.sec(10 * 60)
        engine.advanceTime()
        assertFalse(engine.currentState.phase == SessionPhase.COMPLETE)
    }
}
