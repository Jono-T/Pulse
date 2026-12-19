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
    QUICK("Quick", "Gets there fast.", 60, 60, 120, 66, 140),
    CUSTOM("Custom", "Your own timing and pace curve.", 120, 90, 180, 56, 124)
}

/** How long Orgasm Mode holds peak pace after the release climb. */
enum class PeakHoldMode(val label: String, val holdSec: Int) {
    MIN_1("1 min", 60),
    MIN_3("3 min", 180),
    MIN_5("5 min", 300),
    UNTIL_FINISH("Until I finish", 1800)
}

/** Persistent customization settings for Orgasm Mode sessions. */
data class OrgasmConfig(
    val pace: OrgasmPace = OrgasmPace.STEADY,
    val edgesFirst: Int = 2,
    val edgeRhythm: TempoPattern = TempoPattern.WAVE,
    val edgeRestSec: Int = OrgasmPlan.EDGE_REST_SEC,
    val customWarmupSec: Int = 120,
    val customEdgeBuildSec: Int = 90,
    val customReleaseSec: Int = 180,
    val customBaseBpm: Int = 56,
    val customPeakBpm: Int = 124,
    val peakHoldMode: PeakHoldMode = PeakHoldMode.MIN_5,
    val pauseAudioOnEdgeRest: Boolean = false,
    val useLinkedAudio: Boolean = false
) {
    fun clamped(): OrgasmConfig {
        val base = customBaseBpm.coerceIn(OrgasmPlan.MIN_BASE_BPM, OrgasmPlan.MAX_BASE_BPM)
        val peak = customPeakBpm.coerceIn(maxOf(base + 10, OrgasmPlan.MIN_PEAK_BPM), OrgasmPlan.MAX_PEAK_BPM)
        return copy(
            edgesFirst = edgesFirst.coerceIn(0, OrgasmPlan.MAX_EDGES_FIRST),
            edgeRestSec = edgeRestSec.coerceIn(OrgasmPlan.MIN_EDGE_REST_SEC, OrgasmPlan.MAX_EDGE_REST_SEC),
            customWarmupSec = customWarmupSec.coerceIn(OrgasmPlan.MIN_WARMUP_SEC, OrgasmPlan.MAX_WARMUP_SEC),
            customEdgeBuildSec = customEdgeBuildSec.coerceIn(OrgasmPlan.MIN_EDGE_BUILD_SEC, OrgasmPlan.MAX_EDGE_BUILD_SEC),
            customReleaseSec = customReleaseSec.coerceIn(OrgasmPlan.MIN_RELEASE_SEC, OrgasmPlan.MAX_RELEASE_SEC),
            customBaseBpm = base,
            customPeakBpm = peak
        )
    }

    val effectiveWarmupSec: Int get() = if (pace == OrgasmPace.CUSTOM) clamped().customWarmupSec else pace.warmupSec
    val effectiveEdgeBuildSec: Int get() = if (pace == OrgasmPace.CUSTOM) clamped().customEdgeBuildSec else pace.edgeBuildSec
    val effectiveReleaseSec: Int get() = if (pace == OrgasmPace.CUSTOM) clamped().customReleaseSec else pace.releaseSec
    val effectiveBaseBpm: Int get() = if (pace == OrgasmPace.CUSTOM) clamped().customBaseBpm else pace.baseBpm
    val effectivePeakBpm: Int get() = if (pace == OrgasmPace.CUSTOM) clamped().customPeakBpm else pace.peakBpm
}

/**
 * Orgasm Mode: a session that is meant to end in release. It warms up, optionally edges a few
 * times first, then ramps all the way to peak pace and holds there until you finish.
 */
object OrgasmPlan {
    const val MAX_EDGES_FIRST = 5
    const val EDGE_REST_SEC = 30
    const val MIN_EDGE_REST_SEC = 15
    const val MAX_EDGE_REST_SEC = 120
    const val MIN_WARMUP_SEC = 30
    const val MAX_WARMUP_SEC = 600
    const val MIN_EDGE_BUILD_SEC = 30
    const val MAX_EDGE_BUILD_SEC = 300
    const val MIN_RELEASE_SEC = 45
    const val MAX_RELEASE_SEC = 600
    const val MIN_BASE_BPM = 40
    const val MAX_BASE_BPM = 95
    const val MIN_PEAK_BPM = 75
    const val MAX_PEAK_BPM = 150

    /** How long the peak pace is held once reached, so the session never stops mid-climax. */
    const val PEAK_HOLD_SEC = 300

    fun steps(pace: OrgasmPace, edgesFirst: Int, edgeRhythm: TempoPattern = TempoPattern.WAVE): List<FlattenedStep> =
        steps(OrgasmConfig(pace = pace, edgesFirst = edgesFirst, edgeRhythm = edgeRhythm))

    fun steps(config: OrgasmConfig): List<FlattenedStep> {
        val c = config.clamped()
        val warmupSec = c.effectiveWarmupSec
        val edgeBuildSec = c.effectiveEdgeBuildSec
        val releaseSec = c.effectiveReleaseSec
        val baseBpm = c.effectiveBaseBpm
        val peakBpm = c.effectivePeakBpm
        val edges = c.edgesFirst
        val edgeTop = (baseBpm + (peakBpm - baseBpm) * 0.75f).toInt()
        return buildList {
            add(
                FlattenedStep(
                    SessionPhase.BUILD, warmupSec * 1000L, TempoPattern.RAMP,
                    (baseBpm - 8).coerceAtLeast(40), baseBpm, HapticStyle.SUBTLE
                )
            )
            repeat(edges) { i ->
                // Each edge climbs a little higher than the one before.
                val top = (edgeTop + i * 3).coerceAtMost(peakBpm)
                add(FlattenedStep(SessionPhase.BUILD, edgeBuildSec * 1000L, c.edgeRhythm, baseBpm, top, HapticStyle.STANDARD))
                add(FlattenedStep(SessionPhase.REST, c.edgeRestSec * 1000L, TempoPattern.CONSTANT, baseBpm, baseBpm, HapticStyle.SUBTLE))
            }
            add(
                FlattenedStep(
                    SessionPhase.BUILD, releaseSec * 1000L, TempoPattern.RAMP,
                    (baseBpm + 6).coerceAtMost(peakBpm), peakBpm, HapticStyle.STRONG,
                    isRelease = true
                )
            )
            add(
                FlattenedStep(
                    SessionPhase.BUILD, c.peakHoldMode.holdSec * 1000L, TempoPattern.CONSTANT,
                    peakBpm, peakBpm, HapticStyle.STRONG,
                    isRelease = true
                )
            )
        }
    }

    /**
     * Appends a Peak Hold step to an audio-synced Orgasm Mode timeline so the session never ends
     * mid-finish if the audio track finishes before the user taps "I came".
     */
    fun withAudioTail(
        trackSteps: List<FlattenedStep>,
        peakHoldMode: PeakHoldMode,
        fallbackPeakBpm: Int = 120
    ): List<FlattenedStep> {
        val peakBpm = (trackSteps.maxOfOrNull { it.maxBpm } ?: fallbackPeakBpm).coerceIn(MIN_PEAK_BPM, MAX_PEAK_BPM)
        val tail = FlattenedStep(
            phase = SessionPhase.BUILD,
            durationMillis = peakHoldMode.holdSec * 1000L,
            tempoPattern = TempoPattern.CONSTANT,
            baseBpm = peakBpm,
            maxBpm = peakBpm,
            hapticStyle = HapticStyle.STRONG,
            isRelease = true
        )
        return trackSteps + tail
    }

    fun totalMinutes(pace: OrgasmPace, edgesFirst: Int): Int =
        totalMinutes(OrgasmConfig(pace = pace, edgesFirst = edgesFirst))

    fun totalMinutes(config: OrgasmConfig): Int {
        val ms = steps(config).sumOf { it.durationMillis }
        return ((ms + 59_999L) / 60_000L).toInt()
    }

    /** Normalized 0..1 curve preview points for the Orgasm Mode custom builder chart. */
    fun previewCurve(config: OrgasmConfig, sampleCount: Int = 48): List<Float> {
        val plan = steps(config)
        val totalMs = plan.sumOf { it.durationMillis }.coerceAtLeast(1L)
        if (sampleCount <= 1) return listOf(0.3f)
        val out = ArrayList<Float>(sampleCount)
        for (i in 0 until sampleCount) {
            val t = (totalMs * i) / (sampleCount - 1)
            var cursor = 0L
            var chosenIdx = plan.lastIndex
            for (idx in plan.indices) {
                val end = cursor + plan[idx].durationMillis
                if (t < end || idx == plan.lastIndex) {
                    chosenIdx = idx
                    break
                }
                cursor = end
            }
            val s = plan[chosenIdx]
            val local = if (s.durationMillis > 0L) ((t - cursor).toFloat() / s.durationMillis.toFloat()).coerceIn(0f, 1f) else 0f
            val bpm = if (s.phase == SessionPhase.REST) 42 else TempoCalculator.computeBpm(
                s.tempoPattern, local, s.baseBpm, s.maxBpm, chosenIdx, s.durationMillis
            )
            out += ((bpm - 40f) / 110f).coerceIn(0f, 1f)
        }
        return out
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
