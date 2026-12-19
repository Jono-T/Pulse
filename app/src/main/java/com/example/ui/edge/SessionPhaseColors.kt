package com.example.ui.edge

import androidx.compose.ui.graphics.Color
import com.example.engine.SessionPhase

/**
 * A fixed colour for each phase, so the session screen reads at a glance whatever the
 * Material You palette is: warm for build, pink for hold, blue for rest, green for breathe.
 * [dark] picks the lighter tone that reads on a dark background. [release] marks Orgasm
 * Mode's final climb and peak hold, which get their own red.
 */
internal fun sessionPhaseColor(phase: SessionPhase, dark: Boolean, release: Boolean = false): Color {
    if (release) return if (dark) Color(0xFFFF6E6E) else Color(0xFFC62828)
    return when (phase) {
        SessionPhase.BUILD -> if (dark) Color(0xFFFFA270) else Color(0xFFD84315)
        SessionPhase.HOLD -> if (dark) Color(0xFFF48FB1) else Color(0xFFC2185B)
        SessionPhase.REST -> if (dark) Color(0xFF64B5F6) else Color(0xFF1565C0)
        SessionPhase.BREATHE -> if (dark) Color(0xFF81C784) else Color(0xFF2E7D32)
        SessionPhase.SQUEEZE -> if (dark) Color(0xFFCE93D8) else Color(0xFF7B1FA2)
        SessionPhase.KEGEL -> if (dark) Color(0xFF9FA8DA) else Color(0xFF3949AB)
        SessionPhase.DECISION -> if (dark) Color(0xFFFFD54F) else Color(0xFFB26A00)
        SessionPhase.PAUSED, SessionPhase.IDLE, SessionPhase.COMPLETE ->
            if (dark) Color(0xFFB0BEC5) else Color(0xFF546E7A)
    }
}

/** Arousal after a vertical swipe of [travelPx] (up is positive) from [start], kept to 0..10. */
internal fun arousalAfterSwipe(start: Int, travelPx: Float, stepPx: Float): Int {
    if (stepPx <= 0f) return start.coerceIn(0, 10)
    return (start + (travelPx / stepPx).toInt()).coerceIn(0, 10)
}
