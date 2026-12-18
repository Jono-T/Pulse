package com.example

import com.example.engine.AudioKind
import com.example.engine.AudioLevel
import com.example.engine.AudioSyncPlanner
import com.example.engine.EnergyEnvelope
import com.example.engine.SessionPhase
import com.example.engine.TempoPattern
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class AudioSyncPlannerTest {
    private val hop = 0.01

    /** Kick drum at [bpm] with a quiet breakdown in the middle third. */
    private fun musicEnvelope(bpm: Double, seconds: Int): EnergyEnvelope {
        val rnd = Random(7)
        val n = (seconds / hop).toInt()
        val beatFrames = 60.0 / bpm / hop
        val rms = FloatArray(n) { i ->
            val t = i * hop
            val loud = if (t > seconds / 3.0 && t < 2 * seconds / 3.0) 0.04f else 0.5f
            val phase = (i % beatFrames) / beatFrames
            val kick = if (phase < 0.12) 1f else 0.35f
            loud * kick + 0.002f * rnd.nextFloat()
        }
        return EnergyEnvelope(rms, hop)
    }

    /**
     * Speech-like: syllable bursts with pauses between phrases. The first half is quiet and
     * slow (3 syllables/s), the second loud and fast (6 syllables/s).
     */
    private fun speechEnvelope(seconds: Int): EnergyEnvelope {
        val rnd = Random(11)
        val n = (seconds / hop).toInt()
        val rms = FloatArray(n)
        var t = 0.0
        var i = 0
        while (i < n) {
            val second = i * hop
            val excited = second >= seconds / 2.0
            val rate = if (excited) 6.0 else 3.0
            val amp = if (excited) 0.6f else 0.12f
            // 4 s phrase, then a 1.5 s pause.
            val phraseFrames = (4.0 / hop).toInt()
            for (k in 0 until phraseFrames) {
                if (i >= n) break
                val s = sin(2 * PI * rate * k * hop)
                rms[i] = (amp * (0.25 + 0.75 * abs(s))).toFloat() + 0.003f * rnd.nextFloat()
                i++
            }
            val pauseFrames = (1.5 / hop).toInt()
            for (k in 0 until pauseFrames) {
                if (i >= n) break
                rms[i] = 0.002f * rnd.nextFloat()
                i++
            }
            t += 5.5
        }
        return EnergyEnvelope(rms, hop)
    }

    @Test
    fun music_detectsBeatAndRestsInBreakdown() {
        val a = AudioSyncPlanner.analyze(musicEnvelope(120.0, 90))
        assertEquals(AudioKind.MUSIC, a.kind)
        assertTrue("bpm ${a.beatBpm}", abs(a.beatBpm - 120) <= 3)
        val steps = AudioSyncPlanner.plan(a)
        assertEquals(a.sections.size, steps.size)
        assertTrue(steps.any { it.phase == SessionPhase.REST })
        assertTrue(steps.drop(1).any { it.baseBpm == 120 || it.maxBpm == 120 })
    }

    @Test
    fun speech_isDetectedAsVoiceWithPauses() {
        val a = AudioSyncPlanner.analyze(speechEnvelope(120))
        assertEquals(AudioKind.SPEECH, a.kind)
        assertTrue("pauses ${a.pauseFraction}", a.pauseFraction > 0.15f)
        assertTrue("rate ${a.syllablesPerSec}", a.syllablesPerSec in 2f..8f)
    }

    @Test
    fun speech_louderFasterDeliveryRaisesPace() {
        val a = AudioSyncPlanner.analyze(speechEnvelope(120))
        val steps = AudioSyncPlanner.plan(a)
        val firstHalf = a.sections.zip(steps).filter { it.first.endMillis <= 60_000 && it.second.phase == SessionPhase.BUILD }
        val secondHalf = a.sections.zip(steps).filter { it.first.startMillis >= 60_000 && it.second.phase == SessionPhase.BUILD }
        assertTrue(firstHalf.isNotEmpty() && secondHalf.isNotEmpty())
        val slow = firstHalf.maxOf { it.second.maxBpm }
        val fast = secondHalf.maxOf { it.second.maxBpm }
        assertTrue("slow $slow fast $fast", fast >= slow + 20)
    }

    @Test
    fun plan_coversWholeTrackInOrder() {
        listOf(musicEnvelope(100.0, 75), speechEnvelope(95)).forEach { env ->
            val a = AudioSyncPlanner.analyze(env)
            val steps = AudioSyncPlanner.plan(a)
            assertEquals(env.durationMillis, steps.sumOf { it.durationMillis })
            a.sections.zipWithNext().forEach { (x, y) -> assertEquals(x.endMillis, y.startMillis) }
            steps.forEach { assertTrue(it.baseBpm in 30..160 && it.maxBpm >= it.baseBpm) }
        }
    }

    @Test
    fun speech_risingSectionRampsFromPreviousPace() {
        val sections = listOf(
            com.example.engine.AudioSection(0, 20_000, AudioLevel.MID, 0.3f),
            com.example.engine.AudioSection(20_000, 40_000, AudioLevel.PEAK, 0.9f)
        )
        val a = com.example.engine.AudioAnalysis(AudioKind.SPEECH, 0, 0f, 4f, 0.1f, 40_000, sections, FloatArray(20))
        val steps = AudioSyncPlanner.plan(a)
        assertEquals(TempoPattern.RAMP, steps[1].tempoPattern)
        assertEquals(steps[0].baseBpm, steps[1].baseBpm)
        assertEquals(AudioSyncPlanner.speechBpm(0.9f), steps[1].maxBpm)
    }

    @Test
    fun segment_absorbsShortBlips() {
        val curve = FloatArray(30) { if (it == 12) 0.95f else 0.3f }
        val s = AudioSyncPlanner.segment(curve, 60_000, 8.0)
        assertEquals(1, s.size)
        assertEquals(AudioLevel.MID, s.single().level)
    }

    @Test
    fun silenceAndTinyInputsDoNotCrash() {
        val silent = AudioSyncPlanner.analyze(EnergyEnvelope(FloatArray(3000), hop))
        assertTrue(AudioSyncPlanner.plan(silent).sumOf { it.durationMillis } == silent.durationMillis)
        val empty = AudioSyncPlanner.analyze(EnergyEnvelope(FloatArray(0), hop))
        assertTrue(empty.sections.isEmpty())
        assertEquals(AudioKind.MUSIC, AudioSyncPlanner.analyze(musicEnvelope(120.0, 30), AudioKind.MUSIC).kind)
    }
}
