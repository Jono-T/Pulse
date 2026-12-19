package com.example.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.example.R

val PlusJakartaSansFamily = FontFamily(
    Font(R.font.plus_jakarta_sans, FontWeight.Normal),
    Font(R.font.plus_jakarta_sans, FontWeight.Medium),
    Font(R.font.plus_jakarta_sans, FontWeight.SemiBold),
    Font(R.font.plus_jakarta_sans, FontWeight.Bold)
)

val JetBrainsMonoFamily = FontFamily(
    Font(R.font.jetbrains_mono, FontWeight.Normal),
    Font(R.font.jetbrains_mono, FontWeight.Medium),
    Font(R.font.jetbrains_mono, FontWeight.Bold)
)

private fun pulseStyle(
    weight: FontWeight,
    size: Int,
    line: Int,
    tracking: Double,
    tabularNumbers: Boolean = false
) = TextStyle(
    fontFamily = PlusJakartaSansFamily,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = line.sp,
    letterSpacing = tracking.sp,
    // Timers and counters use tabular figures so digits don't shift as they tick.
    fontFeatureSettings = if (tabularNumbers) "tnum" else null
)

/** The Material 3 type scale, set in Plus Jakarta Sans. */
val PulseTypography = Typography(
    displayLarge = pulseStyle(FontWeight.Normal, 57, 64, -0.25, tabularNumbers = true),
    displayMedium = pulseStyle(FontWeight.Normal, 36, 44, 0.0, tabularNumbers = true),
    displaySmall = pulseStyle(FontWeight.Normal, 32, 40, 0.0, tabularNumbers = true),
    headlineLarge = pulseStyle(FontWeight.Normal, 32, 40, 0.0),
    headlineMedium = pulseStyle(FontWeight.Normal, 26, 34, 0.0),
    headlineSmall = pulseStyle(FontWeight.Normal, 24, 32, 0.0),
    titleLarge = pulseStyle(FontWeight.Normal, 22, 28, 0.0),
    titleMedium = pulseStyle(FontWeight.Medium, 16, 24, 0.15),
    titleSmall = pulseStyle(FontWeight.Medium, 14, 20, 0.1),
    bodyLarge = pulseStyle(FontWeight.Normal, 16, 24, 0.5),
    bodyMedium = pulseStyle(FontWeight.Normal, 14, 20, 0.25),
    bodySmall = pulseStyle(FontWeight.Normal, 12, 16, 0.4),
    labelLarge = pulseStyle(FontWeight.Medium, 14, 20, 0.1),
    labelMedium = pulseStyle(FontWeight.Medium, 12, 16, 0.5, tabularNumbers = true),
    labelSmall = pulseStyle(FontWeight.Medium, 11, 16, 0.5, tabularNumbers = true)
)
