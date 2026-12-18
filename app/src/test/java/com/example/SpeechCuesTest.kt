package com.example

import com.example.engine.AudioLevel
import com.example.engine.AudioSection
import com.example.engine.FlattenedStep
import com.example.engine.HapticStyle
import com.example.engine.SessionPhase
import com.example.engine.SpeechCueType
import com.example.engine.SpeechCues
import com.example.engine.TempoPattern
import com.example.engine.TranscriptSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechCuesTest {

    private fun types(text: String) =
        SpeechCues.extract(listOf(TranscriptSegment(0, 10_000, text))).map { it.type }

    @Test
    fun recognisesInstructionsAndNegation() {
        assertEquals(listOf(SpeechCueType.FASTER), types("Now go faster for me."))
        assertEquals(listOf(SpeechCueType.SLOWER), types("Slow down, nice and easy"))
        assertEquals(listOf(SpeechCueType.STOP), types("STOP. Hands"))
        assertEquals(listOf(SpeechCueType.GO), types("Don't stop now"))
        assertEquals(listOf(SpeechCueType.GO), types("don’t stop"))
        assertEquals(listOf(SpeechCueType.STOP), types("hands off"))
        assertEquals(listOf(SpeechCueType.HOLD), types("hold it right"))
        assertEquals(emptyList<SpeechCueType>(), types("what a lovely evening"))
    }

    @Test
    fun usesWordTimingWhenGivenOtherwiseSpreadsAcrossSegment() {
        val timed = SpeechCues.extract(listOf(TranscriptSegment(0, 4_000, "okay now stop", listOf(0, 500, 3_200))))
        assertEquals(3_200L, timed.single().atMillis)
        val spread = SpeechCues.extract(listOf(TranscriptSegment(10_000, 14_000, "a b c stop")))
        assertEquals(13_000L, spread.single().atMillis)
    }

    @Test
    fun detectsSpokenCountdowns() {
        val cues = SpeechCues.extract(listOf(
            TranscriptSegment(0, 5_000, "ten nine eight seven"),
            TranscriptSegment(5_000, 8_000, "6 5 4 3 2 1")
        ))
        val cd = cues.single { it.type == SpeechCueType.COUNTDOWN }
        assertEquals(0L, cd.atMillis)
        assertTrue(cd.endMillis >= 7_000L)
        assertTrue(types("one two three").none { it == SpeechCueType.COUNTDOWN })
    }

    private val sections = listOf(AudioSection(0, 60_000, AudioLevel.MID, 0.4f))
    private val tone = listOf(FlattenedStep(SessionPhase.BUILD, 60_000, TempoPattern.CONSTANT, 80, 80, HapticStyle.SUBTLE))

    @Test
    fun stopRestsUntilSpeakerSaysGo() {
        val cues = SpeechCues.extract(listOf(
            TranscriptSegment(20_000, 21_000, "stop"),
            TranscriptSegment(30_000, 31_000, "keep going")
        ))
        val steps = SpeechCues.applyCues(sections, tone, cues, 60_000)
        assertEquals(60_000L, steps.sumOf { it.durationMillis })
        assertEquals(listOf(SessionPhase.BUILD, SessionPhase.REST, SessionPhase.BUILD), steps.map { it.phase })
        assertEquals(20_000L, steps[0].durationMillis)
        assertEquals(10_000L, steps[1].durationMillis)
    }

    @Test
    fun stopWithoutGoTimesOut() {
        val cues = SpeechCues.extract(listOf(TranscriptSegment(10_000, 11_000, "stop")))
        val steps = SpeechCues.applyCues(sections, tone, cues, 60_000)
        val rest = steps.single { it.phase == SessionPhase.REST }
        assertEquals(SpeechCues.STOP_DEFAULT_MS, rest.durationMillis)
    }

    @Test
    fun fasterAndSlowerScalePaceFromThatMoment() {
        val cues = SpeechCues.extract(listOf(
            TranscriptSegment(10_000, 11_000, "faster"),
            TranscriptSegment(40_000, 41_000, "slower")
        ))
        val steps = SpeechCues.applyCues(sections, tone, cues, 60_000)
        assertEquals(listOf(80, 96, 77), steps.map { it.baseBpm })
    }

    @Test
    fun countdownRampsAndHoldHolds() {
        val cues = SpeechCues.extract(listOf(
            TranscriptSegment(10_000, 15_000, "five four three two one"),
            TranscriptSegment(30_000, 31_000, "edge")
        ))
        val steps = SpeechCues.applyCues(sections, tone, cues, 60_000)
        assertTrue(steps.any { it.tempoPattern == TempoPattern.RAMP && it.maxBpm > it.baseBpm })
        assertEquals(SpeechCues.HOLD_MS, steps.single { it.phase == SessionPhase.HOLD }.durationMillis)
        assertEquals(60_000L, steps.sumOf { it.durationMillis })
    }

    @Test
    fun noCuesKeepsTonePlan() {
        assertEquals(tone, SpeechCues.applyCues(sections, tone, emptyList(), 60_000))
    }

    @Test
    fun alignmentSkipsSilenceAndKeepsOrder() {
        // 0-10 s silence, 10-20 s speech, 20-30 s silence, 30-40 s speech (10 ms frames).
        val voiced = BooleanArray(4000) { (it in 1000 until 2000) || (it in 3000 until 4000) }
        val segs = SpeechCues.alignToVoiced(listOf("aaaa", "bbbb"), voiced, 0.01)
        assertEquals(2, segs.size)
        assertEquals(10_000L, segs[0].startMillis)
        assertTrue("second starts in second speech block: ${segs[1].startMillis}", segs[1].startMillis >= 29_000L)
        assertEquals(40_000L, segs[1].endMillis)
    }
}
