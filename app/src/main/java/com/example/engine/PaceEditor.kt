package com.example.engine

import kotlin.math.abs
import kotlin.math.roundToInt

/** The rhythm choices for a build part of a pace plan. */
object PaceRhythm {
    const val AUTO = ""
    const val STEADY = "steady"
    const val SPEED_UP = "speed_up"
    const val WAVE = "wave"
    const val STAIRS = "stairs"
    const val TEASE = "tease"

    /** (value, label, short description) in the order the editor shows them. */
    val CHOICES = listOf(
        Triple(AUTO, "Auto", "Eases up from the part before"),
        Triple(STEADY, "Steady", "One even pace"),
        Triple(SPEED_UP, "Speed up", "Climbs to the set intensity"),
        Triple(WAVE, "Wave", "Rises and falls twice"),
        Triple(STAIRS, "Stairs", "Steps up in four jumps"),
        Triple(TEASE, "Tease", "Bursts with sudden stops")
    )

    fun clean(raw: String?): String {
        val v = raw?.lowercase()?.trim()?.replace(' ', '_')?.replace('-', '_').orEmpty()
        return when (v) {
            STEADY, "constant" -> STEADY
            SPEED_UP, "ramp", "build_up" -> SPEED_UP
            WAVE -> WAVE
            STAIRS, "staircase" -> STAIRS
            TEASE -> TEASE
            else -> AUTO
        }
    }

    fun label(value: String): String = CHOICES.firstOrNull { it.first == value }?.second ?: "Auto"
}

/**
 * Pure editing operations for a track's pace plan. Every operation keeps the plan covering the
 * whole track with no gaps or overlaps, and no part shorter than [AiPacePlan.MIN_SEGMENT_MS].
 */
object PaceEditor {
    private const val MIN = AiPacePlan.MIN_SEGMENT_MS

    fun intensityForBpm(bpm: Int): Float = ((bpm - 50f) / 90f).coerceIn(0f, 1f)

    fun bpmFor(intensity: Float): Int =
        AudioSyncPlanner.speechBpm(intensity).coerceIn(AudioSyncPlanner.MIN_STROKE_BPM, AudioSyncPlanner.MAX_STROKE_BPM)

    /**
     * The plan to start editing from: your own saved pacing if there is one, otherwise the
     * planned steps turned back into parts (similar neighbours merged so the list stays short).
     */
    fun initial(own: List<AiPaceSegment>?, steps: List<FlattenedStep>, durationMillis: Long): List<AiPaceSegment> {
        val base = if (!own.isNullOrEmpty()) own else fromSteps(steps)
        return cover(AiPacePlan.normalize(base, durationMillis), durationMillis)
    }

    fun fromSteps(steps: List<FlattenedStep>): List<AiPaceSegment> {
        val out = ArrayList<AiPaceSegment>()
        var t = 0L
        for (s in steps) {
            val end = t + s.durationMillis
            val phase = when {
                s.isRelease -> "release"
                s.phase == SessionPhase.HOLD || s.phase == SessionPhase.KEGEL -> "hold"
                s.phase == SessionPhase.REST || s.phase == SessionPhase.BREATHE || s.phase == SessionPhase.SQUEEZE -> "rest"
                else -> "build"
            }
            val rhythm = if (phase != "build" && phase != "release") PaceRhythm.AUTO else when (s.tempoPattern) {
                TempoPattern.WAVE -> PaceRhythm.WAVE
                TempoPattern.STAIRCASE -> PaceRhythm.STAIRS
                TempoPattern.TEASE -> PaceRhythm.TEASE
                else -> PaceRhythm.AUTO
            }
            val intensity = if (phase == "rest") 0.2f else intensityForBpm(s.maxBpm)
            val seg = AiPaceSegment(t, end, phase, (intensity * 100).roundToInt() / 100f, "", rhythm)
            val prev = out.lastOrNull()
            if (prev != null && prev.phase == seg.phase && prev.rhythm == seg.rhythm &&
                (abs(prev.intensity - seg.intensity) < 0.06f || seg.end_ms - seg.start_ms < MIN)
            ) {
                out[out.lastIndex] = prev.copy(end_ms = end)
            } else {
                out += seg
            }
            t = end
        }
        return out
    }

    /** Fills any gap so the parts run from 0 to the end of the track (each gap joins the part before it). */
    fun cover(parts: List<AiPaceSegment>, durationMillis: Long): List<AiPaceSegment> {
        if (durationMillis <= 0L) return parts
        if (parts.isEmpty()) return listOf(AiPaceSegment(0L, durationMillis, "build", 0.3f))
        val out = parts.sortedBy { it.start_ms }.toMutableList()
        out[0] = out[0].copy(start_ms = 0L)
        for (i in 1 until out.size) {
            if (out[i - 1].end_ms != out[i].start_ms) out[i - 1] = out[i - 1].copy(end_ms = out[i].start_ms)
        }
        out[out.lastIndex] = out.last().copy(end_ms = durationMillis)
        return out
    }

    fun indexAt(parts: List<AiPaceSegment>, timeMs: Long): Int {
        if (parts.isEmpty()) return -1
        val i = parts.indexOfFirst { timeMs >= it.start_ms && timeMs < it.end_ms }
        return if (i >= 0) i else if (timeMs < parts.first().start_ms) 0 else parts.lastIndex
    }

    fun canSplit(parts: List<AiPaceSegment>, i: Int, atMs: Long): Boolean {
        val p = parts.getOrNull(i) ?: return false
        return atMs - p.start_ms >= MIN && p.end_ms - atMs >= MIN
    }

    /** Splits part [i] at [atMs]; both halves keep its settings. */
    fun split(parts: List<AiPaceSegment>, i: Int, atMs: Long): List<AiPaceSegment> {
        if (!canSplit(parts, i, atMs)) return parts
        val p = parts[i]
        return parts.toMutableList().apply {
            this[i] = p.copy(end_ms = atMs)
            add(i + 1, p.copy(start_ms = atMs))
        }
    }

    /** Joins part [i] with the one after it, keeping part [i]'s settings. */
    fun mergeWithNext(parts: List<AiPaceSegment>, i: Int): List<AiPaceSegment> {
        if (i !in 0 until parts.lastIndex) return parts
        return parts.toMutableList().apply {
            this[i] = this[i].copy(end_ms = this[i + 1].end_ms)
            removeAt(i + 1)
        }
    }

    /** Removes part [i], giving its time to the part before (or after, for the first part). */
    fun delete(parts: List<AiPaceSegment>, i: Int): List<AiPaceSegment> {
        if (parts.size <= 1 || i !in parts.indices) return parts
        return parts.toMutableList().apply {
            if (i > 0) this[i - 1] = this[i - 1].copy(end_ms = this[i].end_ms)
            else this[1] = this[1].copy(start_ms = 0L)
            removeAt(i)
        }
    }

    /** Moves the boundary between part [i] and the next one; clamped so neither gets too short. */
    fun setEnd(parts: List<AiPaceSegment>, i: Int, newEndMs: Long): List<AiPaceSegment> {
        if (i !in 0 until parts.lastIndex) return parts
        val p = parts[i]
        val next = parts[i + 1]
        val end = newEndMs.coerceIn(p.start_ms + MIN, next.end_ms - MIN)
        return parts.toMutableList().apply {
            this[i] = p.copy(end_ms = end)
            this[i + 1] = next.copy(start_ms = end)
        }
    }

    fun replace(parts: List<AiPaceSegment>, i: Int, part: AiPaceSegment): List<AiPaceSegment> {
        if (i !in parts.indices) return parts
        val p = parts[i]
        return parts.toMutableList().apply {
            this[i] = part.copy(
                start_ms = p.start_ms,
                end_ms = p.end_ms,
                intensity = part.intensity.coerceIn(0f, 1f),
                note = part.note.take(60),
                rhythm = PaceRhythm.clean(part.rhythm)
            )
        }
    }
}

/** Bounded Undo/Redo history stack for the pacing editor. */
class PaceHistory<T>(initial: T, private val maxEntries: Int = DEFAULT_MAX_ENTRIES) {
    private val undoStack = ArrayDeque<T>()
    private val redoStack = ArrayDeque<T>()
    var current: T = initial
        private set

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()
    val undoCount: Int get() = undoStack.size
    val redoCount: Int get() = redoStack.size

    fun push(next: T) {
        if (next == current) return
        undoStack.addLast(current)
        while (undoStack.size > maxEntries) undoStack.removeFirst()
        redoStack.clear()
        current = next
    }

    fun undo(): T {
        if (undoStack.isEmpty()) return current
        redoStack.addLast(current)
        current = undoStack.removeLast()
        return current
    }

    fun redo(): T {
        if (redoStack.isEmpty()) return current
        undoStack.addLast(current)
        while (undoStack.size > maxEntries) undoStack.removeFirst()
        current = redoStack.removeLast()
        return current
    }

    fun reset(value: T) {
        undoStack.clear()
        redoStack.clear()
        current = value
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 50
    }
}
