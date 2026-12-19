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

    @Test
    fun customOrgasmConfigClampsAndBuildsCurve() {
        val cfg = com.example.engine.OrgasmConfig(
            pace = OrgasmPace.CUSTOM,
            edgesFirst = 99,
            edgeRestSec = 5,
            customWarmupSec = 10,
            customEdgeBuildSec = 999,
            customReleaseSec = 5000,
            customBaseBpm = 10,
            customPeakBpm = 250,
            peakHoldMode = com.example.engine.PeakHoldMode.MIN_3
        ).clamped()
        assertEquals(OrgasmPlan.MAX_EDGES_FIRST, cfg.edgesFirst)
        assertEquals(OrgasmPlan.MIN_EDGE_REST_SEC, cfg.edgeRestSec)
        assertEquals(OrgasmPlan.MIN_WARMUP_SEC, cfg.customWarmupSec)
        assertEquals(OrgasmPlan.MAX_EDGE_BUILD_SEC, cfg.customEdgeBuildSec)
        assertEquals(OrgasmPlan.MAX_RELEASE_SEC, cfg.customReleaseSec)
        assertEquals(OrgasmPlan.MIN_BASE_BPM, cfg.customBaseBpm)
        assertEquals(OrgasmPlan.MAX_PEAK_BPM, cfg.customPeakBpm)

        val steps = OrgasmPlan.steps(cfg)
        assertTrue(steps.last().isRelease)
        assertEquals(180_000L, steps.last().durationMillis)
        assertEquals(48, OrgasmPlan.previewCurve(cfg).size)
    }

    @Test
    fun withAudioTailAppendsPeakHoldStep() {
        val track = listOf(
            com.example.engine.FlattenedStep(SessionPhase.BUILD, 60_000L, com.example.engine.TempoPattern.CONSTANT, 70, 105, com.example.engine.HapticStyle.STANDARD),
            com.example.engine.FlattenedStep(SessionPhase.REST, 15_000L, com.example.engine.TempoPattern.CONSTANT, 60, 60, com.example.engine.HapticStyle.SUBTLE)
        )
        val combined = OrgasmPlan.withAudioTail(track, com.example.engine.PeakHoldMode.UNTIL_FINISH)
        assertEquals(3, combined.size)
        assertTrue(combined.last().isRelease)
        assertEquals(com.example.engine.PeakHoldMode.UNTIL_FINISH.holdSec * 1000L, combined.last().durationMillis)
        assertEquals(105, combined.last().maxBpm)
    }

    @Test
    fun skipToReleaseAndTempoScaleWorkSafely() {
        val clock = OrgasmClock()
        val engine = SessionEngine(clock, OrgasmRandom)
        val cfg = com.example.engine.OrgasmConfig(pace = OrgasmPace.STEADY, edgesFirst = 2)
        engine.startOrgasmSession(cfg, maxMinutes = 60)
        assertFalse(engine.currentState.isInReleasePhase)
        assertEquals("Build", engine.currentState.nextPhaseLabel)

        val scaledHigh = engine.setTempoScale(199)
        assertEquals(120, scaledHigh.tempoScalePercent)
        val scaledLow = engine.setTempoScale(10)
        assertEquals(80, scaledLow.tempoScalePercent)

        val (afterSkip, seekMs) = engine.skipToRelease()
        assertTrue(afterSkip.isInReleasePhase)
        assertEquals(null, seekMs)
        assertEquals(SessionPhase.BUILD, afterSkip.phase)
    }

    @Test
    fun audioLinkedOrgasmSkipReturnsSeekTargetWhenReleaseMarked() {
        val clock = OrgasmClock()
        val engine = SessionEngine(clock, OrgasmRandom)
        val trackSteps = listOf(
            com.example.engine.FlattenedStep(SessionPhase.BUILD, 30_000L, com.example.engine.TempoPattern.CONSTANT, 70, 80, com.example.engine.HapticStyle.STANDARD),
            com.example.engine.FlattenedStep(SessionPhase.BUILD, 40_000L, com.example.engine.TempoPattern.RAMP, 85, 130, com.example.engine.HapticStyle.STRONG, isRelease = true)
        )
        engine.startOrgasmWithAudio(trackSteps, com.example.engine.OrgasmConfig(useLinkedAudio = true))
        assertEquals(SessionMode.ORGASM, engine.currentState.mode)
        assertTrue(engine.currentState.hasAudioTimeline)
        val (skipped, seekTarget) = engine.skipToRelease()
        assertTrue(skipped.isInReleasePhase)
        assertEquals(30_000L, seekTarget)
    }
}
