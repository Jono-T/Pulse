package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** Material 3 shape scale. */
val PulseShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

/** Wallpaper-based colour needs Android 12 (API 31). */
val supportsDynamicColor: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/** Whether the app is currently drawn dark, for code that sets system bar icon colours. */
val LocalPulseIsDark = compositionLocalOf { false }

/** Pushes every surface of a dark scheme to true black for OLED screens. */
private fun ColorScheme.toOledBlack(): ColorScheme = copy(
    background = OledBlack,
    surface = OledBlack,
    surfaceDim = OledBlack,
    surfaceContainerLowest = OledBlack,
    surfaceContainerLow = Color(0xFF0B0B0C),
    surfaceContainer = Color(0xFF111113),
    surfaceContainerHigh = Color(0xFF19191B),
    surfaceContainerHighest = Color(0xFF222225),
    surfaceBright = Color(0xFF26262A),
    surfaceVariant = Color(0xFF1E1F22)
)

@Composable
fun pulseColorScheme(preset: ThemePreset, accent: AccentPalette, dark: Boolean): ColorScheme {
    val base = if (accent == AccentPalette.DYNAMIC && supportsDynamicColor) {
        val context = LocalContext.current
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        accent.seedScheme(dark)
    }
    return if (preset == ThemePreset.BLACKOUT_OLED) base.toOledBlack() else base
}

@Composable
fun PulseTheme(
    preset: ThemePreset = ThemePreset.SYSTEM_AUTO,
    accent: AccentPalette = AccentPalette.DYNAMIC,
    content: @Composable () -> Unit
) {
    val dark = preset.isDarkDefault ?: isSystemInDarkTheme()
    CompositionLocalProvider(LocalPulseIsDark provides dark) {
        MaterialTheme(
            colorScheme = pulseColorScheme(preset, accent, dark),
            typography = PulseTypography,
            shapes = PulseShapes,
            content = content
        )
    }
}
