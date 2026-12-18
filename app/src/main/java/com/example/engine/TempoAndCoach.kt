package com.example.engine

import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/** Tempo curves for the pulse ring and haptics (the plan's "TempoCurve"). Pure and deterministic. */
object TempoCalculator {
    /**
     * Returns current target BPM (0 means intentional tease/pause).
     */
    fun computeBpm(
        pattern: TempoPattern,
        progressFraction: Float,
        baseBpm: Int,
        maxBpm: Int,
        stepSeed: Int = 0
    ): Int {
        val p = progressFraction.coerceIn(0f, 1f)
        val lo = baseBpm.coerceIn(30, 160)
        val hi = maxBpm.coerceAtLeast(lo)
        return when (pattern) {
            TempoPattern.CONSTANT -> lo
            TempoPattern.RAMP -> (lo + (hi - lo) * p).roundToInt()
            TempoPattern.WAVE -> {
                val wave = (sin(p * 2.0 * PI * 2.0 - PI / 2.0) + 1.0) / 2.0
                (lo + (hi - lo) * wave).roundToInt()
            }
            TempoPattern.STAIRCASE -> {
                val step = (p * 4f).toInt().coerceIn(0, 3)
                (lo + ((hi - lo) * (step / 3f))).roundToInt()
            }
            TempoPattern.RANDOM_WALK -> {
                val bucket = (p * 6f).toInt()
                val pseudo = ((bucket * 37 + stepSeed * 13) % 11) / 10f
                (lo + (hi - lo) * pseudo).roundToInt()
            }
            TempoPattern.TEASE -> {
                // Burst 4s, sudden stop 2s within 6s cycle
                val cyclePos = (p * 6f) % 1f
                if (cyclePos > 0.68f) 0 else hi
            }
        }
    }
}

data class SessionMetricsSummary(
    val edgeCount: Int,
    val closeCallCount: Int,
    val totalDurationSec: Int,
    val avgTimeToEdgeSec: Int,
    val avgRecoverySec: Int,
    val lostControl: Boolean,
    val cleanHoldRatio: Float,
    val controlScore: Int
)

object ScoringEngine {
    fun summarizeAndScore(
        events: List<LoggedEdgeEvent>,
        totalActiveMillis: Long,
        targetBuildSec: Int,
        lostControl: Boolean
    ): SessionMetricsSummary {
        val edgeTimes = events.filter { it.type == "EDGE" }.map { it.elapsedMillis }
        val closeCalls = events.count { it.type == "CLOSE_CALL" }
        val pauseTimes = events.filter { it.type == "PAUSE" }.map { it.elapsedMillis }
        val resumeTimes = events.filter { it.type == "RESUME" }.map { it.elapsedMillis }

        // Time-to-edge is measured from the start of the current build segment (session start,
        // a Build phase starting, or resuming from a pause), so rest/recovery time is excluded.
        val timeToEdgesSec = mutableListOf<Int>()
        var segmentStart = 0L
        for (ev in events) {
            when {
                ev.type == "EDGE" -> {
                    timeToEdgesSec.add(((ev.elapsedMillis - segmentStart) / 1000L).toInt().coerceAtLeast(1))
                    segmentStart = ev.elapsedMillis
                }
                ev.type == "RESUME" || (ev.type == "PHASE_CHANGE" && ev.payload == SessionPhase.BUILD.name) ->
                    segmentStart = ev.elapsedMillis
            }
        }
        val avgTimeToEdge = if (timeToEdgesSec.isNotEmpty()) timeToEdgesSec.average().roundToInt() else 0

        val explicitRecoveries = events.mapNotNull { ev ->
            val payload = ev.payload ?: return@mapNotNull null
            if (payload.startsWith("RECOVERY_SEC:")) {
                payload.removePrefix("RECOVERY_SEC:").toIntOrNull()?.takeIf { it > 0 }
            } else null
        }

        val recoveries = if (explicitRecoveries.isNotEmpty()) {
            explicitRecoveries
        } else {
            val fallback = mutableListOf<Int>()
            for (i in pauseTimes.indices) {
                val pTime = pauseTimes[i]
                val rTime = resumeTimes.firstOrNull { it > pTime }
                if (rTime != null) {
                    val deltaSec = ((rTime - pTime) / 1000L).toInt()
                    if (deltaSec > 0) fallback.add(deltaSec)
                }
            }
            fallback
        }
        val avgRecovery = if (recoveries.isNotEmpty()) recoveries.average().roundToInt() else 0

        // Score components (0-100):
        // Base 55 + timing consistency (up to +20) + close calls (+4 each up to +16) + duration/clean holds (+15) - overshoot (-25)
        var score = 55f
        if (timeToEdgesSec.isNotEmpty() && targetBuildSec > 0) {
            val avgErrRatio = timeToEdgesSec.map { kotlin.math.abs(it - targetBuildSec).toFloat() / targetBuildSec }.average().toFloat()
            score += ((1f - avgErrRatio.coerceIn(0f, 1f)) * 20f)
        } else if (!lostControl && totalActiveMillis >= 120_000L) {
            score += 12f
        }

        score += (closeCalls * 4).coerceAtMost(16)

        val cleanHoldRatio = if (edgeTimes.isEmpty() && closeCalls == 0) {
            if (lostControl) 0f else 0.75f
        } else {
            val positives = edgeTimes.size + closeCalls
            (positives.toFloat() / (positives + if (lostControl) 2 else 0)).coerceIn(0f, 1f)
        }
        score += cleanHoldRatio * 15f

        if (avgRecovery in 10..60) score += 6f
        if (lostControl) score -= 28f

        val finalScore = score.roundToInt().coerceIn(0, 100)
        return SessionMetricsSummary(
            edgeCount = edgeTimes.size,
            closeCallCount = closeCalls,
            totalDurationSec = (totalActiveMillis / 1000L).toInt(),
            avgTimeToEdgeSec = avgTimeToEdge,
            avgRecoverySec = avgRecovery,
            lostControl = lostControl,
            cleanHoldRatio = cleanHoldRatio,
            controlScore = finalScore
        )
    }
}

data class CoachSnapshot(
    val medianTimeToEdgeSec: Int,
    val medianRecoverySec: Int,
    val spreadTimeToEdgeSec: Int,
    val sampleCount: Int,
    val suggestedBuildSec: Int
)

object AdaptiveCoachEngine {
    fun updateModel(
        recentTimeToEdgeSec: List<Int>,
        recentRecoverySec: List<Int>,
        recentControlScores: List<Int>
    ): CoachSnapshot {
        val validEdges = recentTimeToEdgeSec.filter { it > 0 }.sorted()
        val validRec = recentRecoverySec.filter { it > 0 }.sorted()

        val medianEdge = if (validEdges.isEmpty()) 90 else median(validEdges)
        val medianRec = if (validRec.isEmpty()) 35 else median(validRec)
        val spread = if (validEdges.size >= 4) {
            val q1 = validEdges[validEdges.size / 4]
            val q3 = validEdges[(validEdges.size * 3) / 4]
            (q3 - q1).coerceAtLeast(5)
        } else 15

        val avgScore = if (recentControlScores.isEmpty()) 65.0 else recentControlScores.average()
        val ratio = when {
            avgScore >= 85.0 -> 0.85
            avgScore >= 72.0 -> 0.80
            else -> 0.75
        }
        val suggestedBuild = (medianEdge * ratio).roundToInt().coerceIn(30, 240)
        return CoachSnapshot(
            medianTimeToEdgeSec = medianEdge,
            medianRecoverySec = medianRec,
            spreadTimeToEdgeSec = spread,
            sampleCount = validEdges.size,
            suggestedBuildSec = suggestedBuild
        )
    }

    fun generateTakeaway(
        summary: SessionMetricsSummary,
        previousModel: CoachSnapshot?
    ): String {
        if (summary.lostControl) {
            return "Logged as data for your pacing model. Try lowering Build tempo by 10% or pausing at 6/10 arousal next session."
        }
        if (previousModel != null && previousModel.sampleCount >= 3) {
            if (summary.avgRecoverySec in 1 until previousModel.medianRecoverySec) {
                val pct = (((previousModel.medianRecoverySec - summary.avgRecoverySec).toFloat() / previousModel.medianRecoverySec) * 100f).roundToInt()
                if (pct >= 10) {
                    return "Recovery was $pct% faster than your rolling median (${summary.avgRecoverySec}s vs ${previousModel.medianRecoverySec}s). Try extending Hold by 5s next time."
                }
            }
            if (summary.avgTimeToEdgeSec > previousModel.medianTimeToEdgeSec + 10) {
                return "Time-to-edge stretched to ${summary.avgTimeToEdgeSec}s (above your ${previousModel.medianTimeToEdgeSec}s median). Your pacing control is expanding."
            }
        }
        if (summary.closeCallCount >= 2) {
            return "${summary.closeCallCount} Close Calls logged cleanly before overshoot. Strong threshold awareness."
        }
        if (summary.controlScore >= 85) {
            return "High-control session (${summary.controlScore}/100). Auto-tuned Build phases will nudge slightly longer next session."
        }
        return "Steady session (${summary.edgeCount} edges, ${summary.totalDurationSec / 60}m). Consistency across sessions builds durable control."
    }

    private fun median(sorted: List<Int>): Int {
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2 else sorted[mid]
    }
}
