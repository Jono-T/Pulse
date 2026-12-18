package com.example.ui.edge

import com.example.engine.ArousalTempoResponse

/** What the live visual in the middle of the session screen looks like. */
enum class SessionVisualStyle(val label: String) {
    RING("Pulse ring"),
    ORB("Glow orb"),
    WAVE("Wave")
}

/** How much of the free space the live visual fills. */
enum class SessionVisualSize(val label: String, val fraction: Float) {
    SMALL("Small", 0.62f),
    MEDIUM("Medium", 0.8f),
    LARGE("Large", 0.96f)
}

/**
 * Edge Mode display and feel preferences. Non-sensitive UI choices, kept in the same
 * DataStore as the theme so they apply before the first session of an unlock.
 */
data class SessionDisplayPrefs(
    val visualStyle: SessionVisualStyle = SessionVisualStyle.RING,
    val visualSize: SessionVisualSize = SessionVisualSize.MEDIUM,
    val arousalColors: Boolean = true,
    val arousalTempo: ArousalTempoResponse = ArousalTempoResponse.EASE_OFF,
    val zoneHaptics: Boolean = true,
    val zonePrompts: Boolean = true,
    val showSparkline: Boolean = true,
    val compactControls: Boolean = false
)
