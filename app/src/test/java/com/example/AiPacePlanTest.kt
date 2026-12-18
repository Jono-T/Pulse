package com.example

import com.example.engine.AiPacePlan
import com.example.engine.AudioLevel
import com.example.engine.AudioSection
import com.example.engine.FlattenedStep
import com.example.engine.HapticStyle
import com.example.engine.SessionPhase
import com.example.engine.TempoPattern
import com.example.engine.TranscriptSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AiPacePlanTest {
    private val sections = listOf(AudioSection(0, 60_000, AudioLevel.MID, 0.4f))
    private val offline = listOf(FlattenedStep(SessionPhase.BUILD, 60_000, TempoPattern.CONSTANT, 80, 80, HapticStyle.SUBTLE))

    @Test
    fun parseCleansAndClips() {
        val json = """
            ```json
            {"segments":[
              {"start_ms":20000,"end_ms":40000,"phase":"STOP","intensity":0.1,"note":"  told   to stop  "},
              {"start_ms":0,"end_ms":25000,"phase":"build","intensity":1.7,"note":"warm up"},
              {"start_ms":40000,"end_ms":41000,"phase":"build","intensity":0.5},
              {"start_ms":50000,"end_ms":99000,"phase":"edge","intensity":0.9,"note":"x"}
            ]}
            ```
        """.trimIndent()
        val segs = AiPacePlan.parse(json, 60_000)
        assertEquals(listOf("build", "rest", "hold"), segs.map { it.phase })
        assertEquals(1f, segs[0].intensity)
        assertEquals(25_000L, segs[1].start_ms) // overlap trimmed
        assertEquals("told to stop", segs[1].note)
        assertEquals(60_000L, segs[2].end_ms)
    }

    @Test
    fun badJsonGivesNothing() {
        assertTrue(AiPacePlan.parse("I can't help with that.", 60_000).isEmpty())
    }

    @Test
    fun gapsFallBackToOfflinePlanAndCoverWholeTrack() {
        val ai = AiPacePlan.parse("""{"segments":[{"start_ms":10000,"end_ms":20000,"phase":"build","intensity":0.9,"note":"building"},
            {"start_ms":30000,"end_ms":40000,"phase":"rest","intensity":0.0,"note":"pause"}]}""", 60_000)
        val planned = AiPacePlan.toSteps(ai, sections, offline, 60_000)
        assertEquals(60_000L, planned.sumOf { it.step.durationMillis })
        assertEquals(listOf(SessionPhase.BUILD, SessionPhase.BUILD, SessionPhase.BUILD, SessionPhase.REST, SessionPhase.BUILD), planned.map { it.step.phase })
        assertEquals(80, planned[0].step.baseBpm)
        assertEquals(TempoPattern.RAMP, planned[1].step.tempoPattern) // ramps up from the offline pace
        assertEquals("building", planned[1].note)
        assertEquals(null, planned[0].note)
    }

    @Test
    fun noAiKeepsOfflinePlan() {
        val planned = AiPacePlan.toSteps(emptyList(), sections, offline, 60_000)
        assertEquals(offline, planned.map { it.step })
    }

    @Test
    fun promptListsSectionsAndTimedLines() {
        val p = AiPacePlan.buildTranscriptPrompt(listOf(TranscriptSegment(1500, 3000, "hello there")), sections, 60_000)
        assertTrue(p.contains("[1500 ms] hello there"))
        assertTrue(p.contains("[0-60000 ms] calm"))
    }
}

class OwnPacingStepsTest {
    @Test
    fun ownPacingKeepsTimingWithGapsFilled() {
        val pace = listOf(
            com.example.engine.AiPaceSegment(10_000, 40_000, "build", 0.5f, "tease"),
            com.example.engine.AiPaceSegment(40_000, 50_000, "rest", 0f, "stop")
        )
        val steps = AiPacePlan.toSteps(pace, emptyList(), AiPacePlan.fillerSteps(60_000), 60_000)
        assertEquals(60_000L, steps.sumOf { it.step.durationMillis })
        assertEquals(10_000L, steps.first().step.durationMillis) // gap before the first part
        assertEquals("tease", steps[1].note)
    }
}
