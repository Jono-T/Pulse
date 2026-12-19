package com.example

import com.example.engine.AiPacePlan
import com.example.engine.AiPaceSegment
import com.example.engine.AnalysisFile
import com.example.engine.AudioAnalysisRecord
import com.example.engine.FlattenedStep
import com.example.engine.HapticStyle
import com.example.engine.PaceEditor
import com.example.engine.PaceRhythm
import com.example.engine.SessionPhase
import com.example.engine.TempoPattern
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PaceEditorTest {
    private val dur = 120_000L
    private val plan = listOf(
        AiPaceSegment(0, 40_000, "build", 0.3f),
        AiPaceSegment(40_000, 60_000, "rest", 0.2f),
        AiPaceSegment(60_000, 120_000, "build", 0.8f)
    )

    private fun assertCovers(parts: List<AiPaceSegment>) {
        assertEquals(0L, parts.first().start_ms)
        assertEquals(dur, parts.last().end_ms)
        parts.zipWithNext().forEach { (a, b) -> assertEquals(a.end_ms, b.start_ms) }
        parts.forEach { assertTrue(it.end_ms - it.start_ms >= AiPacePlan.MIN_SEGMENT_MS) }
    }

    @Test
    fun splitMergeDeleteKeepTheTrackCovered() {
        val split = PaceEditor.split(plan, 2, 90_000L)
        assertEquals(4, split.size)
        assertEquals(90_000L, split[3].start_ms)
        assertCovers(split)

        val merged = PaceEditor.mergeWithNext(split, 2)
        assertEquals(plan, merged)

        val deleted = PaceEditor.delete(plan, 1)
        assertEquals(2, deleted.size)
        assertEquals(60_000L, deleted[0].end_ms)
        assertCovers(deleted)

        val firstGone = PaceEditor.delete(plan, 0)
        assertEquals(0L, firstGone[0].start_ms)
        assertCovers(firstGone)
    }

    @Test
    fun splitTooCloseToAnEdgeDoesNothing() {
        assertFalse(PaceEditor.canSplit(plan, 0, 1_000L))
        assertSame(plan, PaceEditor.split(plan, 0, 39_500L))
    }

    @Test
    fun movingABoundaryIsClamped() {
        val moved = PaceEditor.setEnd(plan, 0, 50_000L)
        assertEquals(50_000L, moved[0].end_ms)
        assertEquals(50_000L, moved[1].start_ms)
        val clamped = PaceEditor.setEnd(plan, 0, 100_000L)
        assertEquals(60_000L - AiPacePlan.MIN_SEGMENT_MS, clamped[0].end_ms)
        assertCovers(clamped)
    }

    @Test
    fun replaceKeepsTimesAndCleansValues() {
        val r = PaceEditor.replace(plan, 0, plan[0].copy(start_ms = 5, end_ms = 9, intensity = 3f, rhythm = "Wave"))
        assertEquals(0L, r[0].start_ms)
        assertEquals(40_000L, r[0].end_ms)
        assertEquals(1f, r[0].intensity)
        assertEquals(PaceRhythm.WAVE, r[0].rhythm)
    }

    @Test
    fun initialFromStepsMergesSimilarNeighbours() {
        fun s(phase: SessionPhase, sec: Long, bpm: Int) =
            FlattenedStep(phase, sec * 1000, TempoPattern.CONSTANT, bpm, bpm, HapticStyle.STANDARD)
        val steps = listOf(
            s(SessionPhase.BUILD, 30, 77), s(SessionPhase.BUILD, 30, 79),
            s(SessionPhase.REST, 20, 60), s(SessionPhase.BUILD, 40, 122)
        )
        val parts = PaceEditor.initial(null, steps, dur)
        assertEquals(3, parts.size)
        assertEquals("build", parts[0].phase)
        assertEquals(60_000L, parts[0].end_ms)
        assertEquals("rest", parts[1].phase)
        assertCovers(parts)
    }

    @Test
    fun initialFillsGapsInOwnPacing() {
        val gappy = listOf(AiPaceSegment(5_000, 30_000, "build", 0.5f), AiPaceSegment(50_000, 100_000, "rest", 0.2f))
        val parts = PaceEditor.initial(gappy, emptyList(), dur)
        assertEquals(2, parts.size)
        assertCovers(parts)
    }

    @Test
    fun rhythmChangesTheTempoPattern() {
        fun patternFor(rhythm: String) = AiPacePlan.toSteps(
            listOf(AiPaceSegment(0, dur, "build", 0.8f, rhythm = rhythm)), emptyList(), emptyList(), dur
        ).single().step
        assertEquals(TempoPattern.CONSTANT, patternFor(PaceRhythm.STEADY).tempoPattern)
        assertEquals(TempoPattern.WAVE, patternFor(PaceRhythm.WAVE).tempoPattern)
        assertEquals(TempoPattern.STAIRCASE, patternFor(PaceRhythm.STAIRS).tempoPattern)
        assertEquals(TempoPattern.TEASE, patternFor(PaceRhythm.TEASE).tempoPattern)
        val up = patternFor(PaceRhythm.SPEED_UP)
        assertEquals(TempoPattern.RAMP, up.tempoPattern)
        assertTrue(up.baseBpm < up.maxBpm)
        assertEquals(PaceEditor.bpmFor(0.8f), up.maxBpm)
    }

    @Test
    fun rhythmSurvivesExportAndImport() {
        val record = AudioAnalysisRecord(
            trackName = "t", durationMillis = dur, savedAtMillis = 0, transcriptSource = AudioAnalysisRecord.SOURCE_IMPORTED,
            pace = listOf(AiPaceSegment(0, 60_000, "build", 0.5f, "go", PaceRhythm.WAVE), AiPaceSegment(60_000, dur, "rest", 0.2f))
        )
        val r = AnalysisFile.parse(AnalysisFile.export(record), dur) as AnalysisFile.Result.Ok
        assertEquals(PaceRhythm.WAVE, r.analysis.pace[0].rhythm)
        assertEquals(PaceRhythm.AUTO, r.analysis.pace[1].rhythm)
    }

    @Test
    fun releasePhaseNormalizesMapsAndRoundTrips() {
        val normalized = AiPacePlan.normalize(
            listOf(
                AiPaceSegment(0, 30_000, "build", 0.4f),
                AiPaceSegment(30_000, 60_000, "peak", 0.9f),
                AiPaceSegment(60_000, 90_000, "finish", 1.0f),
                AiPaceSegment(90_000, dur, "release", 0.95f)
            ),
            dur
        )
        assertEquals("build", normalized[0].phase)
        assertEquals("release", normalized[1].phase)
        assertEquals("release", normalized[2].phase)
        assertEquals("release", normalized[3].phase)

        val steps = AiPacePlan.toSteps(normalized, emptyList(), emptyList(), dur)
        assertFalse(steps[0].step.isRelease)
        assertTrue(steps[1].step.isRelease)
        assertEquals(HapticStyle.STRONG, steps[1].step.hapticStyle)

        val fromSteps = PaceEditor.fromSteps(steps.map { it.step })
        assertEquals("release", fromSteps.last().phase)

        val record = AudioAnalysisRecord(
            trackName = "t", durationMillis = dur, savedAtMillis = 0, transcriptSource = AudioAnalysisRecord.SOURCE_IMPORTED,
            pace = listOf(AiPaceSegment(0, 60_000, "build", 0.5f), AiPaceSegment(60_000, dur, "release", 0.95f, "peak", PaceRhythm.SPEED_UP))
        )
        val parsed = AnalysisFile.parse(AnalysisFile.export(record), dur) as AnalysisFile.Result.Ok
        assertEquals("release", parsed.analysis.pace[1].phase)
        assertEquals(PaceRhythm.SPEED_UP, parsed.analysis.pace[1].rhythm)
    }

    @Test
    fun paceHistoryUndoRedoAndCapWork() {
        val history = com.example.engine.PaceHistory(0, maxEntries = 50)
        assertFalse(history.canUndo)
        assertFalse(history.canRedo)

        history.push(1)
        history.push(2)
        assertTrue(history.canUndo)
        assertEquals(1, history.undo())
        assertTrue(history.canRedo)
        assertEquals(2, history.redo())
        history.undo()
        history.push(99)
        assertFalse(history.canRedo)
        assertEquals(99, history.current)

        history.reset(0)
        for (i in 1..60) history.push(i)
        assertEquals(50, history.undoCount)
        var last = history.current
        repeat(55) { last = history.undo() }
        assertEquals(10, last)
    }
}
