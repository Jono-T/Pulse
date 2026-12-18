package com.example.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

/** One stretch of the AI's pace timeline. */
@Serializable
data class AiPaceSegment(
    val start_ms: Long,
    val end_ms: Long,
    /** "build", "rest" or "hold". */
    val phase: String,
    /** 0 = very slow and gentle, 1 = as fast and intense as the scene gets. */
    val intensity: Float,
    /** Short, neutral description of what's happening, shown during the session. */
    val note: String = ""
)

@Serializable
data class AiPaceTimeline(val segments: List<AiPaceSegment> = emptyList())

/** A planned step together with the note to show while it plays. */
data class PlannedStep(val step: FlattenedStep, val note: String?)

/**
 * Turns the AI's pace timeline into session steps. Anything the AI leaves uncovered (or a
 * response that doesn't parse) falls back to the offline plan, so a partial or failed answer
 * never leaves the session without a pace. Pure Kotlin, unit-tested.
 */
object AiPacePlan {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    const val MIN_SEGMENT_MS = 2_000L

    /** Parses and cleans the model's JSON: sorted, clipped to the track, overlaps trimmed. */
    fun parse(text: String, durationMillis: Long): List<AiPaceSegment> {
        val body = text.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val raw = runCatching { json.decodeFromString(AiPaceTimeline.serializer(), body).segments }
            .getOrElse { return emptyList() }
        return normalize(raw, durationMillis)
    }

    /** Sorts, trims overlaps, drops tiny pieces and cleans phase names, intensity and notes. */
    fun normalize(raw: List<AiPaceSegment>, durationMillis: Long): List<AiPaceSegment> {
        val out = ArrayList<AiPaceSegment>()
        var cursor = 0L
        for (s in raw.sortedBy { it.start_ms }) {
            val start = maxOf(s.start_ms, cursor, 0L)
            val end = minOf(s.end_ms, durationMillis)
            if (end - start < MIN_SEGMENT_MS) continue
            val phase = when (s.phase.lowercase().trim()) {
                "rest", "stop", "pause" -> "rest"
                "hold", "edge" -> "hold"
                else -> "build"
            }
            out += s.copy(
                start_ms = start,
                end_ms = end,
                phase = phase,
                intensity = s.intensity.takeIf { !it.isNaN() }?.coerceIn(0f, 1f) ?: 0.4f,
                note = s.note.replace(Regex("\\s+"), " ").trim().take(60)
            )
            cursor = end
        }
        return out
    }

    fun toSteps(
        ai: List<AiPaceSegment>,
        sections: List<AudioSection>,
        offlineSteps: List<FlattenedStep>,
        durationMillis: Long
    ): List<PlannedStep> {
        val offline = timeline(offlineSteps)
        if (ai.isEmpty()) return offline.map { PlannedStep(it.second, null) }
        val out = ArrayList<PlannedStep>()
        var cursor = 0L
        var prevBpm: Int? = null
        for (seg in ai) {
            if (seg.start_ms > cursor) {
                sliceOffline(offline, cursor, seg.start_ms).forEach { out += PlannedStep(it, null) }
                prevBpm = out.lastOrNull()?.step?.maxBpm
            }
            val bpm = AudioSyncPlanner.speechBpm(seg.intensity).coerceIn(AudioSyncPlanner.MIN_STROKE_BPM, AudioSyncPlanner.MAX_STROKE_BPM)
            val dur = seg.end_ms - seg.start_ms
            val haptic = when {
                seg.intensity >= 0.75f -> HapticStyle.STRONG
                seg.intensity >= 0.45f -> HapticStyle.STANDARD
                else -> HapticStyle.SUBTLE
            }
            val step = when (seg.phase) {
                "rest" -> FlattenedStep(SessionPhase.REST, dur, TempoPattern.CONSTANT, bpm, bpm, HapticStyle.SUBTLE)
                "hold" -> FlattenedStep(SessionPhase.HOLD, dur, TempoPattern.CONSTANT, bpm, bpm, haptic)
                else -> {
                    val from = prevBpm
                    if (from != null && bpm - from >= 10) FlattenedStep(SessionPhase.BUILD, dur, TempoPattern.RAMP, from, bpm, haptic)
                    else FlattenedStep(SessionPhase.BUILD, dur, TempoPattern.CONSTANT, bpm, bpm, haptic)
                }
            }
            out += PlannedStep(step, seg.note.ifBlank { null })
            prevBpm = if (step.phase == SessionPhase.BUILD) bpm else null
            cursor = seg.end_ms
        }
        if (cursor < durationMillis) sliceOffline(offline, cursor, durationMillis).forEach { out += PlannedStep(it, null) }
        return out
    }

    /** A gentle steady pace over the whole track, for gaps when there's no voice analysis. */
    fun fillerSteps(durationMillis: Long): List<FlattenedStep> =
        if (durationMillis <= 0) emptyList()
        else listOf(FlattenedStep(SessionPhase.BUILD, durationMillis, TempoPattern.CONSTANT, FILLER_BPM, FILLER_BPM, HapticStyle.SUBTLE))

    const val FILLER_BPM = 60

    private fun timeline(steps: List<FlattenedStep>): List<Pair<Long, FlattenedStep>> {
        var t = 0L
        return steps.map { s -> (t to s).also { t += s.durationMillis } }
    }

    /** The offline steps between [from] and [to], cut at the edges (ramps keep their slope). */
    private fun sliceOffline(offline: List<Pair<Long, FlattenedStep>>, from: Long, to: Long): List<FlattenedStep> {
        val out = ArrayList<FlattenedStep>()
        for ((start, s) in offline) {
            val end = start + s.durationMillis
            val a = maxOf(start, from)
            val b = minOf(end, to)
            if (b <= a) continue
            if (a == start && b == end) {
                out += s
            } else if (s.tempoPattern == TempoPattern.RAMP) {
                fun at(t: Long) = (s.baseBpm + (s.maxBpm - s.baseBpm) * ((t - start).toFloat() / s.durationMillis)).roundToInt()
                out += s.copy(durationMillis = b - a, baseBpm = at(a), maxBpm = maxOf(at(a), at(b)))
            } else {
                out += s.copy(durationMillis = b - a)
            }
        }
        return out
    }

    /** Transcript lines the model reads, with the offline voice reading for context. */
    fun buildTranscriptPrompt(segments: List<TranscriptSegment>, sections: List<AudioSection>, durationMillis: Long): String {
        fun ts(ms: Long): String {
            val s = ms / 1000
            return "%02d:%02d".format(s / 60, s % 60)
        }
        val sb = StringBuilder()
        sb.append("Track length: ").append(durationMillis).append(" ms (").append(ts(durationMillis)).append(")\n\n")
        sb.append("Voice delivery by section (from on-device audio analysis):\n")
        sections.forEach { sb.append("[").append(it.startMillis).append("-").append(it.endMillis).append(" ms] ").append(it.level.label.lowercase()).append('\n') }
        sb.append("\nTranscript (start ms, then text):\n")
        segments.forEach { sb.append("[").append(it.startMillis).append(" ms] ").append(it.text.replace('\n', ' ')).append('\n') }
        return sb.toString()
    }
}
