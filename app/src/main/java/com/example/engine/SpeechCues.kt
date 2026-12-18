package com.example.engine

import kotlin.math.max
import kotlin.math.roundToInt

/** A stretch of transcript with its time in the track. [words] may carry their own timing. */
data class TranscriptSegment(
    val startMillis: Long,
    val endMillis: Long,
    val text: String,
    /** Per-word start times when the recogniser provides them (same order as the words). */
    val wordStartMillis: List<Long>? = null
)

enum class SpeechCueType(val label: String) {
    FASTER("Faster"),
    SLOWER("Slower"),
    STOP("Stop"),
    GO("Go"),
    HOLD("Hold"),
    COUNTDOWN("Countdown")
}

data class SpeechCue(
    val atMillis: Long,
    val type: SpeechCueType,
    val phrase: String,
    /** For a countdown, when it ends. */
    val endMillis: Long = atMillis
)

/**
 * Finds pace instructions in a transcript and turns them into session steps, layered over the
 * voice-tone plan from [AudioSyncPlanner]. Pure Kotlin, unit-tested.
 *
 * Precedence: a spoken "stop" rests until the speaker says to go again (or a sensible
 * timeout), "hold"/"edge" holds briefly, "faster"/"slower" scale the pace from then on, and a
 * spoken countdown ramps up across its length. Between cues the voice tone decides.
 */
object SpeechCues {
    const val STOP_DEFAULT_MS = 15_000L
    const val STOP_MAX_MS = 45_000L
    const val HOLD_MS = 10_000L
    const val FASTER_FACTOR = 1.2f
    const val SLOWER_FACTOR = 0.8f
    const val MIN_FACTOR = 0.5f
    const val MAX_FACTOR = 1.8f
    const val MIN_SLICE_MS = 1_000L

    private val PHRASES: List<Pair<String, SpeechCueType>> = listOf(
        // Longer phrases first so "slow down" wins over "down" and "don't stop" over "stop".
        "pick up the pace" to SpeechCueType.FASTER,
        "take it slow" to SpeechCueType.SLOWER,
        "take your hands off" to SpeechCueType.STOP,
        "hands off" to SpeechCueType.STOP,
        "don't stop" to SpeechCueType.GO,
        "do not stop" to SpeechCueType.GO,
        "dont stop" to SpeechCueType.GO,
        "keep going" to SpeechCueType.GO,
        "start again" to SpeechCueType.GO,
        "go again" to SpeechCueType.GO,
        "carry on" to SpeechCueType.GO,
        "start stroking" to SpeechCueType.GO,
        "right there" to SpeechCueType.HOLD,
        "stay there" to SpeechCueType.HOLD,
        "hold it" to SpeechCueType.HOLD,
        "hold still" to SpeechCueType.STOP,
        "don't move" to SpeechCueType.STOP,
        "let go" to SpeechCueType.STOP,
        "speed up" to SpeechCueType.FASTER,
        "slow down" to SpeechCueType.SLOWER,
        "ease off" to SpeechCueType.SLOWER,
        "deep breath" to SpeechCueType.SLOWER,
        "faster" to SpeechCueType.FASTER,
        "quicker" to SpeechCueType.FASTER,
        "harder" to SpeechCueType.FASTER,
        "slower" to SpeechCueType.SLOWER,
        "slowly" to SpeechCueType.SLOWER,
        "gently" to SpeechCueType.SLOWER,
        "relax" to SpeechCueType.SLOWER,
        "breathe" to SpeechCueType.SLOWER,
        "stop" to SpeechCueType.STOP,
        "freeze" to SpeechCueType.STOP,
        "pause" to SpeechCueType.STOP,
        "edge" to SpeechCueType.HOLD,
        "hold" to SpeechCueType.HOLD,
        "resume" to SpeechCueType.GO,
        "continue" to SpeechCueType.GO,
        "begin" to SpeechCueType.GO,
        "start" to SpeechCueType.GO
    )

    private val NUMBER_WORDS = mapOf(
        "zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
        "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10,
        "eleven" to 11, "twelve" to 12, "fifteen" to 15, "twenty" to 20
    )

    internal fun normalise(text: String): List<String> =
        text.lowercase()
            .replace('’', '\'')
            .replace(Regex("[^a-z0-9' ]"), " ")
            .split(' ')
            .filter { it.isNotBlank() }

    /**
     * Places untimed transcript pieces (in spoken order) onto the track by spreading their
     * characters across the voiced audio: piece k starts where the cumulative character count
     * reaches the same share of total voiced time. Silences are skipped, so text never lands
     * in a pause. [voiced] is one flag per [hopSeconds] frame.
     */
    fun alignToVoiced(pieces: List<String>, voiced: BooleanArray, hopSeconds: Double): List<TranscriptSegment> {
        val texts = pieces.map { it.trim() }.filter { it.isNotEmpty() }
        if (texts.isEmpty()) return emptyList()
        val voicedFrames = IntArray(voiced.count { it })
        run {
            var k = 0
            voiced.forEachIndexed { i, v -> if (v) voicedFrames[k++] = i }
        }
        val totalMs = (voiced.size * hopSeconds * 1000).toLong()
        if (voicedFrames.isEmpty()) {
            // No clear speech found: spread evenly over the track.
            val each = totalMs / texts.size
            return texts.mapIndexed { i, t -> TranscriptSegment(i * each, (i + 1) * each, t) }
        }
        val totalChars = texts.sumOf { it.length }.coerceAtLeast(1)
        fun timeAtShare(share: Double): Long {
            val idx = (share * voicedFrames.size).toInt().coerceIn(0, voicedFrames.size - 1)
            return (voicedFrames[idx] * hopSeconds * 1000).toLong()
        }
        var chars = 0
        return texts.map { t ->
            val start = timeAtShare(chars.toDouble() / totalChars)
            chars += t.length
            val end = if (chars >= totalChars) totalMs else timeAtShare(chars.toDouble() / totalChars)
            TranscriptSegment(start, end.coerceAtLeast(start + 1), t)
        }
    }

    /** Cues in time order. */
    fun extract(segments: List<TranscriptSegment>): List<SpeechCue> {
        data class Word(val text: String, val at: Long)
        val words = ArrayList<Word>()
        for (seg in segments) {
            val tokens = normalise(seg.text)
            if (tokens.isEmpty()) continue
            val span = (seg.endMillis - seg.startMillis).coerceAtLeast(1L)
            tokens.forEachIndexed { i, w ->
                val timed = seg.wordStartMillis?.getOrNull(i)
                val at = timed ?: (seg.startMillis + span * i / tokens.size)
                words += Word(w, at)
            }
        }

        val cues = ArrayList<SpeechCue>()
        val phraseTokens = PHRASES.map { (p, t) -> p.split(' ') to t }
        var i = 0
        while (i < words.size) {
            var matched = false
            for ((tokens, type) in phraseTokens) {
                if (i + tokens.size > words.size) continue
                var ok = true
                for (k in tokens.indices) if (words[i + k].text != tokens[k]) { ok = false; break }
                if (!ok) continue
                cues += SpeechCue(words[i].at, type, tokens.joinToString(" "))
                i += tokens.size
                matched = true
                break
            }
            if (!matched) i++
        }

        // Countdowns: three or more numbers counting down by one within 20 s.
        var run = ArrayList<Pair<Int, Long>>()
        fun flush() {
            if (run.size >= 3) {
                cues += SpeechCue(run.first().second, SpeechCueType.COUNTDOWN,
                    "${run.first().first} to ${run.last().first}", run.last().second)
            }
            run = ArrayList()
        }
        for (w in words) {
            val n = NUMBER_WORDS[w.text] ?: w.text.toIntOrNull()?.takeIf { it in 0..20 }
            if (n == null) continue
            val last = run.lastOrNull()
            if (last != null && last.first - 1 == n && w.at - last.second <= 20_000L) run += n to w.at
            else { flush(); run += n to w.at }
        }
        flush()
        return cues.sortedBy { it.atMillis }
    }

    /**
     * Rebuilds the session steps so cues take effect at their moment. [sections] and [toneSteps]
     * come from [AudioSyncPlanner] and line up one-to-one.
     */
    fun applyCues(
        sections: List<AudioSection>,
        toneSteps: List<FlattenedStep>,
        cues: List<SpeechCue>,
        durationMillis: Long
    ): List<FlattenedStep> {
        if (cues.isEmpty() || sections.isEmpty()) return toneSteps
        require(sections.size == toneSteps.size)

        // Windows where a cue overrides the phase.
        data class Window(val start: Long, val end: Long, val phase: SessionPhase)
        val windows = ArrayList<Window>()
        cues.forEachIndexed { idx, c ->
            when (c.type) {
                SpeechCueType.STOP -> {
                    val resume = cues.drop(idx + 1).firstOrNull {
                        it.type == SpeechCueType.GO || it.type == SpeechCueType.FASTER || it.type == SpeechCueType.COUNTDOWN
                    }?.atMillis
                    val end = when {
                        resume != null && resume - c.atMillis <= STOP_MAX_MS -> resume
                        else -> c.atMillis + STOP_DEFAULT_MS
                    }
                    windows += Window(c.atMillis, minOf(end, durationMillis), SessionPhase.REST)
                }
                SpeechCueType.HOLD -> {
                    val next = cues.drop(idx + 1).firstOrNull()?.atMillis ?: Long.MAX_VALUE
                    windows += Window(c.atMillis, minOf(c.atMillis + HOLD_MS, next, durationMillis), SessionPhase.HOLD)
                }
                else -> Unit
            }
        }

        // Cut points: section edges, cue moments and window ends.
        val cuts = sortedSetOf(0L, durationMillis)
        sections.forEach { cuts += it.startMillis; cuts += it.endMillis }
        cues.forEach { cuts += it.atMillis.coerceIn(0L, durationMillis); cuts += it.endMillis.coerceIn(0L, durationMillis) }
        windows.forEach { cuts += it.start; cuts += it.end }
        val points = cuts.filter { it in 0L..durationMillis }.toList()

        val out = ArrayList<FlattenedStep>()
        var factor = 1f
        var cueIdx = 0
        for (p in 0 until points.size - 1) {
            val a = points[p]
            val b = points[p + 1]
            if (b <= a) continue
            while (cueIdx < cues.size && cues[cueIdx].atMillis <= a) {
                when (cues[cueIdx].type) {
                    SpeechCueType.FASTER -> factor = (factor * FASTER_FACTOR).coerceAtMost(MAX_FACTOR)
                    SpeechCueType.SLOWER -> factor = (factor * SLOWER_FACTOR).coerceAtLeast(MIN_FACTOR)
                    else -> Unit
                }
                cueIdx++
            }
            val secIdx = sections.indexOfLast { it.startMillis <= a }.coerceAtLeast(0)
            val sec = sections[secIdx]
            val tone = toneSteps[secIdx]
            val override = windows.lastOrNull { a >= it.start && a < it.end }
            val countdown = cues.firstOrNull { it.type == SpeechCueType.COUNTDOWN && a >= it.atMillis && a < it.endMillis }
            val speakerSaysGo = cues.any { it.type == SpeechCueType.GO && it.atMillis in sec.startMillis..a }

            fun toneBpmAt(t: Long): Int {
                val span = (sec.endMillis - sec.startMillis).coerceAtLeast(1L)
                val f = ((t - sec.startMillis).toFloat() / span).coerceIn(0f, 1f)
                return when (tone.tempoPattern) {
                    TempoPattern.RAMP -> (tone.baseBpm + (tone.maxBpm - tone.baseBpm) * f).roundToInt()
                    else -> tone.baseBpm
                }
            }
            fun scaled(bpm: Int) = (bpm * factor).roundToInt().coerceIn(AudioSyncPlanner.MIN_STROKE_BPM, AudioSyncPlanner.MAX_STROKE_BPM)

            val step = when {
                override != null -> {
                    val bpm = scaled(toneBpmAt(a))
                    FlattenedStep(override.phase, b - a, TempoPattern.CONSTANT, bpm, bpm, HapticStyle.SUBTLE)
                }
                countdown != null -> {
                    val from = scaled(toneBpmAt(a))
                    val to = (from * 1.3f).roundToInt().coerceIn(from, AudioSyncPlanner.MAX_STROKE_BPM)
                    FlattenedStep(SessionPhase.BUILD, b - a, TempoPattern.RAMP, from, to, HapticStyle.STRONG)
                }
                // The speaker said to go during what sounded like a pause: keep moving.
                tone.phase == SessionPhase.REST && speakerSaysGo -> {
                    val bpm = scaled(tone.baseBpm)
                    FlattenedStep(SessionPhase.BUILD, b - a, TempoPattern.CONSTANT, bpm, bpm, HapticStyle.STANDARD)
                }
                tone.tempoPattern == TempoPattern.RAMP ->
                    FlattenedStep(tone.phase, b - a, TempoPattern.RAMP, scaled(toneBpmAt(a)), max(scaled(toneBpmAt(a)), scaled(toneBpmAt(b))), tone.hapticStyle)
                else -> {
                    val bpm = scaled(tone.baseBpm)
                    FlattenedStep(tone.phase, b - a, TempoPattern.CONSTANT, bpm, bpm, tone.hapticStyle)
                }
            }
            out += step
        }
        return mergeTiny(out)
    }

    /** Joins slivers into the previous step and merges identical neighbours. */
    private fun mergeTiny(steps: List<FlattenedStep>): List<FlattenedStep> {
        val out = ArrayList<FlattenedStep>()
        for (s in steps) {
            val last = out.lastOrNull()
            if (last != null && (s.durationMillis < MIN_SLICE_MS ||
                    (last.phase == s.phase && last.tempoPattern == TempoPattern.CONSTANT &&
                        s.tempoPattern == TempoPattern.CONSTANT && last.baseBpm == s.baseBpm && last.hapticStyle == s.hapticStyle))
            ) {
                out[out.lastIndex] = last.copy(durationMillis = last.durationMillis + s.durationMillis)
            } else {
                out += s
            }
        }
        return out
    }
}
