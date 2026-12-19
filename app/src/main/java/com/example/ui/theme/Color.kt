package com.example.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color

/**
 * Light / dark mode. Names from the pre-Material You themes are still read back from storage
 * (see [fromStored]) so an existing vault keeps its light or dark choice.
 */
enum class ThemePreset(val label: String, val isDarkDefault: Boolean?) {
    SYSTEM_AUTO("System", null),
    LIGHT("Light", false),
    DARK("Dark", true),
    BLACKOUT_OLED("Black", true);

    companion object {
        /** Preset names written before the Material You restyle. */
        private val legacy = mapOf(
            "OBSIDIAN_VAULT" to DARK,
            "MIDNIGHT_INDIGO" to DARK,
            "CLINICAL_STONE" to LIGHT,
            "WARM_SAGE" to LIGHT
        )

        fun isLegacyName(name: String?): Boolean = name != null && name in legacy

        fun fromStored(name: String?): ThemePreset? =
            name?.let { legacy[it] ?: entries.firstOrNull { e -> e.name == it } }
    }
}

/**
 * Colour source. [DYNAMIC] takes the colours from the wallpaper (Android 12+); the others are
 * seed colours expanded into full Material 3 tonal schemes in SeedSchemes.kt.
 */
enum class AccentPalette(val label: String, val seed: Color) {
    DYNAMIC("Wallpaper", Color(0xFF0D9488)),
    SURGICAL_TEAL("Teal", Color(0xFF0D9488)),
    WARM_AMBER("Amber", Color(0xFFD97706)),
    SOFT_CORAL("Coral", Color(0xFFE11D48)),
    DEEP_COBALT("Cobalt", Color(0xFF2563EB)),
    VIOLET("Violet", Color(0xFF6750A4));

    fun seedScheme(dark: Boolean): ColorScheme = when (this) {
        DYNAMIC, SURGICAL_TEAL -> if (dark) tealDarkScheme else tealLightScheme
        WARM_AMBER -> if (dark) amberDarkScheme else amberLightScheme
        SOFT_CORAL -> if (dark) coralDarkScheme else coralLightScheme
        DEEP_COBALT -> if (dark) cobaltDarkScheme else cobaltLightScheme
        VIOLET -> if (dark) violetDarkScheme else violetLightScheme
    }
}

/** Fixed colours for the active session's blackout and low-light modes, which ignore the theme. */
val OledBlack = Color(0xFF000000)
