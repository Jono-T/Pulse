package com.example.engine

import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** Tempo curves for the pulse ring and haptics (the plan's "TempoCurve"). Pure and deterministic. */
object TempoCalculator {
    /** One rise and fall of a Wave lasts about this long, so it feels the same in short and long parts. */
    const val WAVE_PERIOD_MS = 20_000L
    /** Tease: a 4-second burst, then a 2-second stop. */
    const val TEASE_CYCLE_MS = 6_000L
    const val TEASE_BURST_MS = 4_000L
    /** Random Walk drifts to a new point about this often, gliding between them. */
    const val WALK_KNOT_MS = 8_000L

    /**
     * Returns current target BPM (0 means intentional tease/pause). With [stepDurationMillis]
     * the Wave, Tease and Random Walk patterns run on real time, so their feel doesn't change with
     * the length of the part; without it they fall back to fractions of the part.
     */
    fun computeBpm(
        pattern: TempoPattern,
        progressFraction: Float,
        baseBpm: Int,
        maxBpm: Int,
        stepSeed: Int = 0,
        stepDurationMillis: Long = 0L
    ): Int {
        val p = progressFraction.coerceIn(0f, 1f)
        val lo = baseBpm.coerceIn(30, 160)
        val hi = maxBpm.coerceAtLeast(lo)
        val timed = stepDurationMillis > 0L
        val elapsed = (p * stepDurationMillis).toLong()
        return when (pattern) {
            TempoPattern.CONSTANT -> lo
            TempoPattern.RAMP -> (lo + (hi - lo) * p).roundToInt()
            TempoPattern.WAVE -> {
                val phase = if (timed) {
                    // At least one full rise and fall even in a short part.
                    val period = minOf(WAVE_PERIOD_MS, stepDurationMillis).coerceAtLeast(6_000L)
                    2.0 * PI * elapsed / period
                } else {
                    p * 2.0 * PI * 2.0
                }
                val wave = (sin(phase - PI / 2.0) + 1.0) / 2.0
                (lo + (hi - lo) * wave).roundToInt()
            }
            TempoPattern.STAIRCASE -> {
                val step = (p * 4f).toInt().coerceIn(0, 3)
                (lo + ((hi - lo) * (step / 3f))).roundToInt()
            }
            TempoPattern.RANDOM_WALK -> {
                val knotMs = if (timed) WALK_KNOT_MS else 1L
                val pos = if (timed) elapsed.toDouble() / knotMs else p * 6.0
                (lo + (hi - lo) * walkValue(pos, stepSeed)).roundToInt()
            }
            TempoPattern.TEASE -> {
                val inBurst = if (timed) (elapsed % TEASE_CYCLE_MS) < TEASE_BURST_MS else ((p * 6f) % 1f) <= 0.68f
                if (inBurst) hi else 0
            }
        }
    }

    /**
     * A smooth, bounded random walk in 0..1: each knot moves at most a quarter of the range from
     * the last, and the pace glides between knots instead of jumping. Seeded, so it's repeatable.
     */
    internal fun walkValue(position: Double, seed: Int): Double {
        val k = position.toInt().coerceIn(0, 10_000)
        var v = 0.35
        var at = v
        for (i in 1..k + 1) {
            val r = ((((i * 73_856_093) xor (seed * 19_349_663) xor 0x5bd1e995) and 0x7fffffff) % 1000) / 1000.0
            at = v
            v = (v + (r - 0.5) * 0.5).coerceIn(0.0, 1.0)
        }
        // [at] is knot k, [v] is knot k + 1.
        val t = (position - k).coerceIn(0.0, 1.0)
        val smooth = t * t * (3 - 2 * t)
        return at + (v - at) * smooth
    }

    /**
     * How much to scale the pace for your reported arousal: a little quicker when you're low,
     * easing off as you climb toward the edge, and more when you're climbing fast.
     */
    fun arousalFactor(arousal: Int, risingFast: Boolean): Float {
        val base = when (arousal.coerceIn(0, 10)) {
            0, 1, 2 -> 1.08f
            3, 4 -> 1.04f
            5 -> 1.0f
            6 -> 0.95f
            7 -> 0.88f
            8 -> 0.8f
            9 -> 0.7f
            else -> 0.6f
        }
        return if (risingFast) base * 0.92f else base
    }

    /** True if arousal went up by 2 or more over the last [windowMs]. */
    fun isRisingFast(trace: List<Pair<Long, Int>>, nowMs: Long, windowMs: Long = 20_000L): Boolean {
        if (trace.size < 2) return false
        val current = trace.last().second
        val past = trace.lastOrNull { it.first <= nowMs - windowMs }?.second
            ?: trace.first().takeIf { nowMs - it.first <= windowMs * 2 }?.second
            ?: return false
        return current - past >= 2
    }

    /**
     * Free Session has no plan, so its pace eases from 60 up to 100 BPM over your usual build
     * time, then stays there. It starts over after each edge.
     */
    fun freeSessionBpm(elapsedInBuildMs: Long, targetBuildSec: Int): Int {
        val span = (targetBuildSec.coerceIn(30, 240) * 1000L).toFloat()
        val p = (elapsedInBuildMs / span).coerceIn(0f, 1f)
        val eased = p * p * (3 - 2 * p)
        return (FREE_START_BPM + (FREE_TOP_BPM - FREE_START_BPM) * eased).roundToInt()
    }

    const val FREE_START_BPM = 60
    const val FREE_TOP_BPM = 100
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
        // Lists are newest first. Recent sessions count more (each older one weighs 15% less),
        // and wild outliers are dropped, so the model follows how you're doing now.
        val edges = weighted(recentTimeToEdgeSec)
        val recs = weighted(recentRecoverySec)
        val validEdges = edges.map { it.first }.sorted()

        val medianEdge = if (edges.isEmpty()) 90 else weightedQuantile(edges, 0.5)
        val medianRec = if (recs.isEmpty()) 35 else weightedQuantile(recs, 0.5)
        val spread = if (edges.size >= 4) {
            (weightedQuantile(edges, 0.75) - weightedQuantile(edges, 0.25)).coerceAtLeast(5)
        } else 15

        val scoreWeights = recentControlScores.indices.map { RECENCY_DECAY.pow(it) }
        val avgScore = if (recentControlScores.isEmpty()) 65.0
        else recentControlScores.zip(scoreWeights).sumOf { (sc, w) -> sc * w } / scoreWeights.sum()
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

    private const val RECENCY_DECAY = 0.85

    /**
     * Pairs each positive value with its recency weight (newest first), dropping values more
     * than 3 times or less than a third of the plain median, which are almost always mis-taps.
     */
    internal fun weighted(newestFirst: List<Int>): List<Pair<Int, Double>> {
        val withW = newestFirst.mapIndexedNotNull { i, v -> if (v > 0) v to RECENCY_DECAY.pow(i) else null }
        if (withW.size < 3) return withW
        val sorted = withW.map { it.first }.sorted()
        val med = sorted[sorted.size / 2]
        return withW.filter { it.first <= med * 3 && it.first * 3 >= med }
    }

    /** The value below which [q] of the total weight lies. */
    internal fun weightedQuantile(values: List<Pair<Int, Double>>, q: Double): Int {
        val sorted = values.sortedBy { it.first }
        val total = sorted.sumOf { it.second }
        var acc = 0.0
        for ((v, w) in sorted) {
            acc += w
            if (acc >= total * q) return v
        }
        return sorted.last().first
    }
}

/**
 * Builds the rounds of a Guided / Protocol session. Rounds get gradually harder: builds run a
 * little longer and peak a little faster, and holds stretch, while rests stay put so you can
 * recover. The build length leans on your coach model more as it learns.
 */
object GuidedPlan {
    data class Round(val buildSec: Int, val holdSec: Int, val restSec: Int, val baseBpm: Int, val maxBpm: Int)

    /** Preset build time blended toward the coach's suggestion; fully the coach's after 6 sessions. */
    fun blendedBuildSec(preset: DifficultyPreset, coach: CoachSnapshot?): Int {
        if (coach == null || coach.sampleCount < 1) return preset.buildSec
        val w = (coach.sampleCount / 6f).coerceIn(0f, 1f)
        return (preset.buildSec * (1 - w) + coach.suggestedBuildSec * w).roundToInt().coerceIn(30, 240)
    }

    fun round(preset: DifficultyPreset, buildSec: Int, index: Int, total: Int): Round {
        val t = if (total <= 1) 0f else index.toFloat() / (total - 1)
        return Round(
            buildSec = (buildSec * (1f + 0.25f * t)).roundToInt(),
            holdSec = (preset.holdSec * (1f + 0.5f * t)).roundToInt(),
            restSec = preset.restSec,
            baseBpm = preset.baseBpm,
            maxBpm = (preset.maxBpm + 12 * t).roundToInt().coerceAtMost(150)
        )
    }
}
