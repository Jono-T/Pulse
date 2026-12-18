package com.example.engine

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Loudness envelope of a decoded track: one RMS value (0..1) per hop of [hopSeconds]. */
class EnergyEnvelope(val rms: FloatArray, val hopSeconds: Double) {
    val durationMillis: Long get() = (rms.size * hopSeconds * 1000.0).toLong()
}

/** What the track mostly is. Speech drives pace from delivery; music from the beat. */
enum class AudioKind(val label: String) {
    SPEECH("Voice"),
    MUSIC("Music")
}

/** How intense a stretch of the track is, from a pause or quiet part (0) to peak (3). */
enum class AudioLevel(val label: String) {
    QUIET("Pause"),
    MID("Calm"),
    HIGH("Building"),
    PEAK("Intense")
}

data class AudioSection(
    val startMillis: Long,
    val endMillis: Long,
    val level: AudioLevel,
    /** Mean drive of the section, 0..1. */
    val intensity: Float
) {
    val durationMillis: Long get() = endMillis - startMillis
}

data class AudioAnalysis(
    val kind: AudioKind,
    /** Detected beat (music) folded into the stroke range; 0 when no steady beat was found. */
    val beatBpm: Int,
    /** 0..1; how clearly a steady beat stood out. */
    val beatConfidence: Float,
    /** Median speaking rate in syllables per second over voiced audio (0 for music). */
    val syllablesPerSec: Float,
    /** Share of the track that is silence between phrases. */
    val pauseFraction: Float,
    val durationMillis: Long,
    val sections: List<AudioSection>,
    /** Drive per [WINDOW_SEC] window, 0..1, for the preview graph. */
    val driveCurve: FloatArray
) {
    companion object {
        const val WINDOW_SEC = 2.0
    }
}

/**
 * Pure analysis and planning for "Sync to audio". The Android side only decodes the file into
 * an [EnergyEnvelope]; everything here runs on the JVM so it is unit-tested, and nothing leaves
 * the phone.
 *
 * Voice (the usual case): each 2 s window gets a drive score from how loud the speaker is and
 * how fast they are talking (syllable-like loudness peaks per voiced second), both normalised
 * against the track itself. Silences between phrases become rests, a speaker who gets louder
 * or quicker pushes the pace up (ramping into it), and calmer delivery slows it down.
 *
 * Music: autocorrelation of the onset envelope finds the beat; quiet breakdowns rest, steady
 * parts run at half time, driving and peak parts at the beat.
 */
object AudioSyncPlanner {
    const val MIN_STROKE_BPM = 45
    const val MAX_STROKE_BPM = 150
    const val MAX_TRACK_MINUTES = 90

    /** Shortest section after merging. Voice reacts faster than music. */
    const val MIN_SECTION_SEC_SPEECH = 8.0
    const val MIN_SECTION_SEC_MUSIC = 12.0

    /** A silence at least this long counts as a pause rather than a breath between words. */
    const val PAUSE_SEC = 1.2

    fun analyze(envelope: EnergyEnvelope, forceKind: AudioKind? = null): AudioAnalysis {
        val (beatBpm, beatConfidence) = estimateTempo(envelope)
        val voiced = voicedMask(envelope.rms)
        val pauseFraction = pauseFraction(voiced, envelope.hopSeconds)
        val kind = forceKind ?: if (beatConfidence >= 0.45f && pauseFraction < 0.08f) AudioKind.MUSIC else AudioKind.SPEECH

        val loud = loudnessCurve(envelope)
        val (rateCurve, medianRate) = syllableRateCurve(envelope, voiced)
        val windows = loud.size
        val drive = FloatArray(windows) { w ->
            when (kind) {
                AudioKind.MUSIC -> loud[w]
                AudioKind.SPEECH -> {
                    val voicedShare = voicedShare(voiced, w, envelope.hopSeconds)
                    if (voicedShare < 0.25f) 0f else (0.55f * loud[w] + 0.45f * rateCurve[w]) * (0.6f + 0.4f * voicedShare)
                }
            }
        }
        val smooth = smooth3(drive)
        val minSec = if (kind == AudioKind.MUSIC) MIN_SECTION_SEC_MUSIC else MIN_SECTION_SEC_SPEECH
        val sections = segment(smooth, envelope.durationMillis, minSec)
        return AudioAnalysis(
            kind = kind,
            beatBpm = if (beatConfidence > 0f) beatBpm else 0,
            beatConfidence = beatConfidence,
            syllablesPerSec = if (kind == AudioKind.SPEECH) medianRate else 0f,
            pauseFraction = pauseFraction,
            durationMillis = envelope.durationMillis,
            sections = sections,
            driveCurve = smooth
        )
    }

    /** Session steps that line up one-to-one with [AudioAnalysis.sections]. */
    fun plan(analysis: AudioAnalysis): List<FlattenedStep> =
        when (analysis.kind) {
            AudioKind.SPEECH -> planSpeech(analysis.sections)
            AudioKind.MUSIC -> planMusic(analysis.sections, analysis.beatBpm.takeIf { it > 0 } ?: 90)
        }

    /** Pace from delivery: 50 BPM for calm talk up to ~140 for the most intense parts. */
    fun speechBpm(intensity: Float): Int = (50f + 90f * intensity.coerceIn(0f, 1f)).roundToInt()

    private fun planSpeech(sections: List<AudioSection>): List<FlattenedStep> {
        val out = ArrayList<FlattenedStep>(sections.size)
        var prevBpm: Int? = null
        sections.forEachIndexed { idx, s ->
            val bpm = speechBpm(s.intensity).coerceIn(MIN_STROKE_BPM, MAX_STROKE_BPM)
            val haptic = when (s.level) {
                AudioLevel.QUIET, AudioLevel.MID -> HapticStyle.SUBTLE
                AudioLevel.HIGH -> HapticStyle.STANDARD
                AudioLevel.PEAK -> HapticStyle.STRONG
            }
            val step = if (s.level == AudioLevel.QUIET && idx > 0) {
                FlattenedStep(SessionPhase.REST, s.durationMillis, TempoPattern.CONSTANT, bpm, bpm, haptic)
            } else {
                val from = prevBpm
                if (from != null && bpm - from >= 10) {
                    // Speaker is picking up: ramp from the last pace instead of jumping.
                    FlattenedStep(SessionPhase.BUILD, s.durationMillis, TempoPattern.RAMP, from, bpm, haptic)
                } else {
                    FlattenedStep(SessionPhase.BUILD, s.durationMillis, TempoPattern.CONSTANT, bpm, bpm, haptic)
                }
            }
            out += step
            prevBpm = if (step.phase == SessionPhase.REST) null else bpm
        }
        return out
    }

    private fun planMusic(sections: List<AudioSection>, beatBpm: Int): List<FlattenedStep> {
        val full = beatBpm.coerceIn(60, MAX_STROKE_BPM)
        val half = (full / 2).coerceAtLeast(MIN_STROKE_BPM)
        val out = ArrayList<FlattenedStep>(sections.size)
        var previous: AudioLevel? = null
        sections.forEachIndexed { idx, s ->
            val rising = previous != null && s.level.ordinal > previous!!.ordinal
            out += when (s.level) {
                AudioLevel.QUIET -> FlattenedStep(
                    if (idx == 0) SessionPhase.BUILD else SessionPhase.REST,
                    s.durationMillis, TempoPattern.CONSTANT, half, half, HapticStyle.SUBTLE
                )
                AudioLevel.MID ->
                    FlattenedStep(SessionPhase.BUILD, s.durationMillis, TempoPattern.CONSTANT, half, half, HapticStyle.SUBTLE)
                AudioLevel.HIGH -> if (rising) {
                    FlattenedStep(SessionPhase.BUILD, s.durationMillis, TempoPattern.RAMP, half, full, HapticStyle.STANDARD)
                } else {
                    FlattenedStep(SessionPhase.BUILD, s.durationMillis, TempoPattern.CONSTANT, full, full, HapticStyle.STANDARD)
                }
                AudioLevel.PEAK ->
                    FlattenedStep(SessionPhase.BUILD, s.durationMillis, TempoPattern.CONSTANT, full, full, HapticStyle.STRONG)
            }
            previous = s.level
        }
        return out
    }

    // ---- features ----

    private fun toDb(x: Float): Double = 20.0 * log10(x.toDouble() + 1e-5)

    private fun percentile(sorted: DoubleArray, p: Double): Double =
        if (sorted.isEmpty()) 0.0 else sorted[((sorted.size - 1) * p).toInt()]

    /** Frames clearly above the track's noise floor (speech or sound, not room tone). */
    internal fun voicedMask(rms: FloatArray): BooleanArray {
        if (rms.isEmpty()) return BooleanArray(0)
        val db = DoubleArray(rms.size) { toDb(rms[it]) }
        val sorted = db.sortedArray()
        val floor = percentile(sorted, 0.10)
        val top = percentile(sorted, 0.95)
        val threshold = floor + 0.25 * (top - floor).coerceAtLeast(6.0)
        return BooleanArray(rms.size) { db[it] > threshold }
    }

    internal fun pauseFraction(voiced: BooleanArray, hopSeconds: Double): Float {
        if (voiced.isEmpty()) return 0f
        val minRun = (PAUSE_SEC / hopSeconds).roundToInt()
        var pauseFrames = 0
        var run = 0
        for (v in voiced) {
            if (!v) run++ else {
                if (run >= minRun) pauseFrames += run
                run = 0
            }
        }
        if (run >= minRun) pauseFrames += run
        return pauseFrames.toFloat() / voiced.size
    }

    private fun framesPerWindow(hopSeconds: Double) = max(1, (AudioAnalysis.WINDOW_SEC / hopSeconds).roundToInt())

    private fun voicedShare(voiced: BooleanArray, window: Int, hopSeconds: Double): Float {
        val per = framesPerWindow(hopSeconds)
        val from = window * per
        val to = minOf(voiced.size, from + per)
        if (to <= from) return 0f
        var c = 0
        for (i in from until to) if (voiced[i]) c++
        return c.toFloat() / (to - from)
    }

    /** Loudness per window, normalised between the track's own 10th and 95th percentiles. */
    internal fun loudnessCurve(envelope: EnergyEnvelope): FloatArray {
        val per = framesPerWindow(envelope.hopSeconds)
        val windows = (envelope.rms.size + per - 1) / per
        if (windows == 0) return FloatArray(0)
        val db = DoubleArray(windows) { w ->
            val from = w * per
            val to = minOf(envelope.rms.size, from + per)
            var sumSq = 0.0
            for (i in from until to) sumSq += envelope.rms[i].toDouble() * envelope.rms[i]
            20.0 * log10(sqrt(sumSq / (to - from)) + 1e-5)
        }
        val sorted = db.sortedArray()
        val lo = percentile(sorted, 0.10)
        val hi = percentile(sorted, 0.95)
        val span = (hi - lo).takeIf { it > 1.0 } ?: 1.0
        return FloatArray(windows) { ((db[it] - lo) / span).coerceIn(0.0, 1.0).toFloat() }
    }

    /**
     * Syllable-like loudness peaks per voiced second, per window, normalised against the
     * track's own range. Returns (normalised curve, median raw rate).
     */
    internal fun syllableRateCurve(envelope: EnergyEnvelope, voiced: BooleanArray): Pair<FloatArray, Float> {
        val n = envelope.rms.size
        val per = framesPerWindow(envelope.hopSeconds)
        val windows = (n + per - 1) / per
        if (windows == 0) return FloatArray(0) to 0f

        // ~50 ms smoothing of the dB envelope, then peaks at least 3 dB above both sides
        // within ~100 ms and at least 120 ms apart.
        val db = DoubleArray(n) { toDb(envelope.rms[it]) }
        val sm = max(1, (0.025 / envelope.hopSeconds).roundToInt())
        val smooth = DoubleArray(n)
        run {
            val prefix = DoubleArray(n + 1)
            for (i in 0 until n) prefix[i + 1] = prefix[i] + db[i]
            for (i in 0 until n) {
                val lo = max(0, i - sm)
                val hi = minOf(n, i + sm + 1)
                smooth[i] = (prefix[hi] - prefix[lo]) / (hi - lo)
            }
        }
        val reach = max(1, (0.1 / envelope.hopSeconds).roundToInt())
        val minGap = max(1, (0.12 / envelope.hopSeconds).roundToInt())
        val peaks = IntArray(windows)
        var lastPeak = -minGap
        for (i in 1 until n - 1) {
            if (!voiced[i]) continue
            if (smooth[i] < smooth[i - 1] || smooth[i] < smooth[i + 1]) continue
            if (i - lastPeak < minGap) continue
            var leftMin = smooth[i]
            for (j in max(0, i - reach) until i) leftMin = minOf(leftMin, smooth[j])
            var rightMin = smooth[i]
            for (j in i + 1..minOf(n - 1, i + reach)) rightMin = minOf(rightMin, smooth[j])
            if (smooth[i] - leftMin >= 3.0 && smooth[i] - rightMin >= 3.0) {
                peaks[i / per]++
                lastPeak = i
            }
        }
        val raw = FloatArray(windows) { w ->
            val voicedSec = voicedShare(voiced, w, envelope.hopSeconds) * AudioAnalysis.WINDOW_SEC
            if (voicedSec < 0.4) 0f else (peaks[w] / voicedSec).toFloat()
        }
        val active = raw.filter { it > 0f }.map { it.toDouble() }.sorted().toDoubleArray()
        if (active.isEmpty()) return FloatArray(windows) to 0f
        val lo = percentile(active, 0.10)
        val hi = percentile(active, 0.90)
        val span = (hi - lo).takeIf { it > 0.3 } ?: 0.3
        val median = percentile(active, 0.5).toFloat()
        return FloatArray(windows) { if (raw[it] <= 0f) 0f else ((raw[it] - lo) / span).coerceIn(0.0, 1.0).toFloat() } to median
    }

    /** Returns (stroke BPM, confidence 0..1); (90, 0) when there is no clear beat. */
    fun estimateTempo(envelope: EnergyEnvelope): Pair<Int, Float> {
        val onset = onsetEnvelope(envelope.rms, envelope.hopSeconds)
        val n = minOf(onset.size, (120.0 / envelope.hopSeconds).toInt())
        if (n < 64) return 90 to 0f
        val minLag = max(1, (60.0 / (180.0 * envelope.hopSeconds)).roundToInt())
        val maxLag = minOf(n / 2, (60.0 / (60.0 * envelope.hopSeconds)).roundToInt())
        if (maxLag <= minLag + 1) return 90 to 0f

        val ac = DoubleArray(maxLag + 2)
        for (lag in minLag..maxLag + 1) {
            var sum = 0.0
            for (i in 0 until n - lag) sum += onset[i] * onset[i + lag]
            ac[lag] = sum / (n - lag)
        }
        var bestLag = -1
        var bestScore = 0.0
        var meanScore = 0.0
        for (lag in minLag..maxLag) {
            val bpm = 60.0 / (lag * envelope.hopSeconds)
            // Gentle preference around 120 BPM so half or double tempo doesn't win on ties.
            val octaves = ln(bpm / 120.0) / ln(2.0)
            val score = ac[lag] * exp(-0.5 * (octaves / 0.9) * (octaves / 0.9))
            meanScore += score
            if (score > bestScore) {
                bestScore = score
                bestLag = lag
            }
        }
        meanScore /= (maxLag - minLag + 1)
        if (bestLag < 0 || bestScore <= 0.0 || meanScore <= 0.0) return 90 to 0f

        val y0 = if (bestLag - 1 >= minLag) ac[bestLag - 1] else ac[bestLag]
        val y1 = ac[bestLag]
        val y2 = ac[bestLag + 1]
        val denom = y0 - 2 * y1 + y2
        val offset = if (denom != 0.0) (0.5 * (y0 - y2) / denom).coerceIn(-0.5, 0.5) else 0.0
        var bpm = 60.0 / ((bestLag + offset) * envelope.hopSeconds)
        while (bpm > MAX_STROKE_BPM) bpm /= 2.0
        while (bpm < 60.0) bpm *= 2.0
        val confidence = ((bestScore / meanScore - 1.0) / 3.0).coerceIn(0.0, 1.0).toFloat()
        return bpm.roundToInt() to confidence
    }

    /** Positive change in log loudness with the local average removed, so only attacks remain. */
    internal fun onsetEnvelope(rms: FloatArray, hopSeconds: Double): DoubleArray {
        val n = rms.size
        val diff = DoubleArray(n)
        if (n < 2) return diff
        var prev = ln(1e-5 + rms[0])
        for (i in 1 until n) {
            val cur = ln(1e-5 + rms[i])
            diff[i] = max(0.0, cur - prev)
            prev = cur
        }
        val half = max(1, (0.25 / hopSeconds).roundToInt())
        val prefix = DoubleArray(n + 1)
        for (i in 0 until n) prefix[i + 1] = prefix[i] + diff[i]
        return DoubleArray(n) { i ->
            val lo = max(0, i - half)
            val hi = minOf(n, i + half + 1)
            max(0.0, diff[i] - (prefix[hi] - prefix[lo]) / (hi - lo))
        }
    }

    private fun smooth3(x: FloatArray): FloatArray = FloatArray(x.size) { i ->
        val a = max(0, i - 1)
        val b = minOf(x.size - 1, i + 1)
        var s = 0f
        for (j in a..b) s += x[j]
        s / (b - a + 1)
    }

    internal fun levelOf(drive: Float): AudioLevel = when {
        drive < 0.18f -> AudioLevel.QUIET
        drive < 0.45f -> AudioLevel.MID
        drive < 0.72f -> AudioLevel.HIGH
        else -> AudioLevel.PEAK
    }

    internal fun segment(curve: FloatArray, durationMillis: Long, minSectionSec: Double): List<AudioSection> {
        if (curve.isEmpty() || durationMillis <= 0L) return emptyList()
        val windowMs = (AudioAnalysis.WINDOW_SEC * 1000).toLong()

        class Run(var start: Int, var end: Int, val level: AudioLevel)
        val runs = mutableListOf<Run>()
        curve.forEachIndexed { i, v ->
            val lvl = levelOf(v)
            val last = runs.lastOrNull()
            if (last != null && last.level == lvl) last.end = i + 1 else runs += Run(i, i + 1, lvl)
        }

        // Fold short runs into the neighbour with the closest level, shortest first.
        val minWindows = max(1, (minSectionSec / AudioAnalysis.WINDOW_SEC).roundToInt())
        while (runs.size > 1) {
            val shortest = runs.withIndex().minByOrNull { it.value.end - it.value.start } ?: break
            if (shortest.value.end - shortest.value.start >= minWindows) break
            val i = shortest.index
            val r = shortest.value
            val left = runs.getOrNull(i - 1)
            val right = runs.getOrNull(i + 1)
            val target = when {
                left == null -> right!!
                right == null -> left
                abs(left.level.ordinal - r.level.ordinal) <= abs(right.level.ordinal - r.level.ordinal) -> left
                else -> right
            }
            target.start = minOf(target.start, r.start)
            target.end = max(target.end, r.end)
            runs.removeAt(i)
            var j = 0
            while (j < runs.size - 1) {
                if (runs[j].level == runs[j + 1].level) {
                    runs[j].end = runs[j + 1].end
                    runs.removeAt(j + 1)
                } else j++
            }
        }

        return runs.mapIndexed { idx, r ->
            val start = r.start * windowMs
            val end = if (idx == runs.lastIndex) durationMillis else minOf(durationMillis, r.end * windowMs)
            var sum = 0f
            for (w in r.start until r.end) sum += curve[w]
            AudioSection(start, end, r.level, sum / (r.end - r.start))
        }.filter { it.durationMillis > 0L }
    }
}
