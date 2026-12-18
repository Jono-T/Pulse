package com.example.engine

/** How the live tempo (metronome, haptic pulse and ring speed) reacts to reported arousal. */
enum class ArousalTempoResponse(val label: String, val description: String) {
    OFF("Fixed", "Tempo follows the session plan only."),
    EASE_OFF("Ease off", "Tempo slows as arousal climbs, to help you hold near the edge."),
    BUILD_WITH("Build with me", "Tempo speeds up as arousal climbs.")
}

/** Arousal bands used for colour, prompts and zone-change haptics. */
enum class ArousalZone(val label: String, val prompt: String) {
    CALM("Calm", "Settle in and build slowly."),
    BUILDING("Building", "Nice and steady."),
    HIGH("High", "Getting close. Slow down and breathe."),
    EDGE("Edge", "Right at the edge. Ease off now.")
}

/** Pure tempo and zone rules; no Android types, so they are unit-tested on the JVM. */
object ArousalTempo {
    const val MIN_BPM = 30
    const val MAX_BPM = 180

    /** Arousal at or below this level never changes the tempo. */
    const val NEUTRAL_AROUSAL = 4

    /** Largest slow-down (at arousal 10) for [ArousalTempoResponse.EASE_OFF]. */
    const val MAX_EASE_FRACTION = 0.40f

    /** Largest speed-up (at arousal 10) for [ArousalTempoResponse.BUILD_WITH]. */
    const val MAX_BUILD_FRACTION = 0.30f

    fun adjust(baseBpm: Int, arousal: Int, response: ArousalTempoResponse): Int {
        if (response == ArousalTempoResponse.OFF) return baseBpm
        val level = arousal.coerceIn(0, 10)
        if (level <= NEUTRAL_AROUSAL) return baseBpm
        val t = (level - NEUTRAL_AROUSAL).toFloat() / (10 - NEUTRAL_AROUSAL).toFloat()
        val factor = when (response) {
            ArousalTempoResponse.EASE_OFF -> 1f - MAX_EASE_FRACTION * t
            ArousalTempoResponse.BUILD_WITH -> 1f + MAX_BUILD_FRACTION * t
            ArousalTempoResponse.OFF -> 1f
        }
        return Math.round(baseBpm * factor).coerceIn(MIN_BPM, MAX_BPM)
    }

    fun zone(arousal: Int): ArousalZone = when (arousal.coerceIn(0, 10)) {
        in 0..3 -> ArousalZone.CALM
        in 4..6 -> ArousalZone.BUILDING
        in 7..8 -> ArousalZone.HIGH
        else -> ArousalZone.EDGE
    }

    /** 0..1 intensity used for glow, ring amplitude and colour blending. */
    fun intensity(arousal: Int): Float = arousal.coerceIn(0, 10) / 10f
}
