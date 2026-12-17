package com.example.ui.theme

import androidx.compose.ui.graphics.Color

enum class ThemePreset(val label: String, val isDarkDefault: Boolean?) {
    OBSIDIAN_VAULT("Obsidian Vault", true),
    CLINICAL_STONE("Clinical Stone", false),
    MIDNIGHT_INDIGO("Midnight Indigo", true),
    WARM_SAGE("Warm Sage", false),
    SYSTEM_AUTO("System Auto", null),
    BLACKOUT_OLED("Blackout OLED", true)
}

enum class AccentPalette(val label: String, val primaryDark: Color, val primaryLight: Color, val secondary: Color) {
    SURGICAL_TEAL("Teal", Color(0xFF2DD4BF), Color(0xFF0D9488), Color(0xFFF59E0B)),
    WARM_AMBER("Amber", Color(0xFFF59E0B), Color(0xFFD97706), Color(0xFF2DD4BF)),
    SOFT_CORAL("Coral", Color(0xFFFB7185), Color(0xFFE11D48), Color(0xFF38BDF8)),
    DEEP_COBALT("Cobalt", Color(0xFF60A5FA), Color(0xFF2563EB), Color(0xFF34D399))
}

val ObsidianBackground = Color(0xFF0D1117)
val ObsidianSurface = Color(0xFF161B22)
val ObsidianSurfaceVariant = Color(0xFF1F2733)
val ObsidianOnSurface = Color(0xFFE6EDF3)
val ObsidianOnSurfaceVariant = Color(0xFF8B949E)
val ObsidianOutline = Color(0xFF30363D)

val MidnightBackground = Color(0xFF090D1A)
val MidnightSurface = Color(0xFF12182B)
val MidnightSurfaceVariant = Color(0xFF1C2540)

val StoneBackground = Color(0xFFF6F7F9)
val StoneSurface = Color(0xFFFFFFFF)
val StoneSurfaceVariant = Color(0xFFEAEEF3)
val StoneOnSurface = Color(0xFF111827)
val StoneOnSurfaceVariant = Color(0xFF4B5563)
val StoneOutline = Color(0xFFD1D5DB)

val SageBackground = Color(0xFFF3F6F4)
val SageSurface = Color(0xFFFFFFFF)
val SageSurfaceVariant = Color(0xFFE3EBE6)

val OledBlack = Color(0xFF000000)
val OledDimSurface = Color(0xFF080A0D)
val OledDimText = Color(0xFF6E7781)
