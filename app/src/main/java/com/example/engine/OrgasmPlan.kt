package com.example.engine

/** How quickly an Orgasm Mode session climbs to its peak. */
enum class OrgasmPace(
    val label: String,
    val summary: String,
    val warmupSec: Int,
    val edgeBuildSec: Int,
    val releaseSec: Int,
    val baseBpm: Int,
    val peakBpm: Int
) {
    SLOW_BURN("Slow burn", "A long, gentle climb.", 180, 120, 240, 50, 110),
    STEADY("Steady", "A balanced build to the finish.", 120, 90, 180, 58, 125),
    QUICK("Quick", "Gets there fast.", 60, 60, 120, 66, 140)
}

/**
 * Orgasm Mode: a session that is meant to end in release. It warms up, optionally edges a few
 * times first, then ramps all the way to peak pace and holds there until you finish.
 */
object OrgasmPlan {
    const val MAX_EDGES_FIRST = 5
    const val EDGE_REST_SEC = 30
    /** How long the peak pace is held once reached, so the session never stops mid-climax. */
    const val PEAK_HOLD_SEC = 300

    fun steps(pace: OrgasmPace, edgesFirst: Int, edgeRhythm: TempoPattern = TempoPattern.WAVE): List<FlattenedStep> {
        val edges = edgesFirst.coerceIn(0, MAX_EDGES_FIRST)
        val edgeTop = (pace.baseBpm + (pace.peakBpm - pace.baseBpm) * 0.75f).toInt()
        return buildList {
            add(
                FlattenedStep(
                    SessionPhase.BUILD, pace.warmupSec * 1000L, TempoPattern.RAMP,
                    (pace.baseBpm - 8).coerceAtLeast(40), pace.baseBpm, HapticStyle.SUBTLE
                )
            )
            repeat(edges) { i ->
                // Each edge climbs a little higher than the one before.
                val top = (edgeTop + i * 3).coerceAtMost(pace.peakBpm)
                add(FlattenedStep(SessionPhase.BUILD, pace.edgeBuildSec * 1000L, edgeRhythm, pace.baseBpm, top, HapticStyle.STANDARD))
                add(FlattenedStep(SessionPhase.REST, EDGE_REST_SEC * 1000L, TempoPattern.CONSTANT, pace.baseBpm, pace.baseBpm, HapticStyle.SUBTLE))
            }
            add(FlattenedStep(SessionPhase.BUILD, pace.releaseSec * 1000L, TempoPattern.RAMP, pace.baseBpm + 6, pace.peakBpm, HapticStyle.STRONG))
            add(FlattenedStep(SessionPhase.BUILD, PEAK_HOLD_SEC * 1000L, TempoPattern.CONSTANT, pace.peakBpm, pace.peakBpm, HapticStyle.STRONG))
        }
    }

    fun totalMinutes(pace: OrgasmPace, edgesFirst: Int): Int {
        val ms = steps(pace, edgesFirst).sumOf { it.durationMillis }
        return ((ms + 59_999L) / 60_000L).toInt()
    }

    fun takeaway(totalActiveMillis: Long, edgeCount: Int): String {
        val min = (totalActiveMillis / 60_000L).coerceAtLeast(1)
        val edges = when (edgeCount) {
            0 -> "no edges first"
            1 -> "1 edge first"
            else -> "$edgeCount edges first"
        }
        return "Orgasm reached after $min min, with $edges."
    }
}
