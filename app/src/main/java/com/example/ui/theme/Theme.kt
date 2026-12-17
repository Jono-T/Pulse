package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

val PulseShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp)
)

fun buildPulseColorScheme(
    preset: ThemePreset,
    accent: AccentPalette,
    systemDark: Boolean
): ColorScheme {
    val isDark = preset.isDarkDefault ?: systemDark
    return when {
        preset == ThemePreset.BLACKOUT_OLED -> darkColorScheme(
            primary = accent.primaryDark.copy(alpha = 0.72f),
            onPrimary = OledBlack,
            primaryContainer = OledDimSurface,
            onPrimaryContainer = OledDimText,
            secondary = accent.secondary.copy(alpha = 0.65f),
            onSecondary = OledBlack,
            background = OledBlack,
            onBackground = OledDimText,
            surface = OledBlack,
            onSurface = OledDimText,
            surfaceVariant = OledDimSurface,
            onSurfaceVariant = Color(0xFF484F58),
            outline = Color(0xFF1A1E24),
            error = Color(0xFFCF6679)
        )
        isDark && preset == ThemePreset.MIDNIGHT_INDIGO -> darkColorScheme(
            primary = accent.primaryDark,
            onPrimary = Color(0xFF061114),
            primaryContainer = accent.primaryDark.copy(alpha = 0.16f),
            onPrimaryContainer = accent.primaryDark,
            secondary = accent.secondary,
            onSecondary = Color(0xFF111827),
            background = MidnightBackground,
            onBackground = ObsidianOnSurface,
            surface = MidnightSurface,
            onSurface = ObsidianOnSurface,
            surfaceVariant = MidnightSurfaceVariant,
            onSurfaceVariant = ObsidianOnSurfaceVariant,
            outline = Color(0xFF283354),
            error = Color(0xFFF87171)
        )
        isDark -> darkColorScheme(
            primary = accent.primaryDark,
            onPrimary = Color(0xFF061114),
            primaryContainer = accent.primaryDark.copy(alpha = 0.16f),
            onPrimaryContainer = accent.primaryDark,
            secondary = accent.secondary,
            onSecondary = Color(0xFF111827),
            background = ObsidianBackground,
            onBackground = ObsidianOnSurface,
            surface = ObsidianSurface,
            onSurface = ObsidianOnSurface,
            surfaceVariant = ObsidianSurfaceVariant,
            onSurfaceVariant = ObsidianOnSurfaceVariant,
            outline = ObsidianOutline,
            error = Color(0xFFF87171)
        )
        preset == ThemePreset.WARM_SAGE -> lightColorScheme(
            primary = accent.primaryLight,
            onPrimary = Color.White,
            primaryContainer = accent.primaryLight.copy(alpha = 0.12f),
            onPrimaryContainer = accent.primaryLight,
            secondary = accent.secondary,
            onSecondary = Color(0xFF111827),
            background = SageBackground,
            onBackground = StoneOnSurface,
            surface = SageSurface,
            onSurface = StoneOnSurface,
            surfaceVariant = SageSurfaceVariant,
            onSurfaceVariant = StoneOnSurfaceVariant,
            outline = Color(0xFFC5D2CA),
            error = Color(0xFFDC2626)
        )
        else -> lightColorScheme(
            primary = accent.primaryLight,
            onPrimary = Color.White,
            primaryContainer = accent.primaryLight.copy(alpha = 0.12f),
            onPrimaryContainer = accent.primaryLight,
            secondary = accent.secondary,
            onSecondary = Color(0xFF111827),
            background = StoneBackground,
            onBackground = StoneOnSurface,
            surface = StoneSurface,
            onSurface = StoneOnSurface,
            surfaceVariant = StoneSurfaceVariant,
            onSurfaceVariant = StoneOnSurfaceVariant,
            outline = StoneOutline,
            error = Color(0xFFDC2626)
        )
    }
}

@Composable
fun PulseTheme(
    preset: ThemePreset = ThemePreset.OBSIDIAN_VAULT,
    accent: AccentPalette = AccentPalette.SURGICAL_TEAL,
    content: @Composable () -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val scheme = buildPulseColorScheme(preset, accent, systemDark)
    MaterialTheme(
        colorScheme = scheme,
        typography = PulseTypography,
        shapes = PulseShapes,
        content = content
    )
}
