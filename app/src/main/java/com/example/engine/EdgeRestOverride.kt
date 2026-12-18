package com.example.engine

/**
 * In a Sync to audio session, tapping Edge stops the pace for a rest, then hands control
 * back to the audio's plan. The engine's own timeline keeps running underneath so the pace
 * stays lined up with the track; only what is shown and felt changes while the rest lasts.
 */
object EdgeRestOverride {
    val REST_CHOICES_SEC = listOf(15, 30, 45, 60, 90)
    const val DEFAULT_REST_SEC = 30
    const val CARD_TITLE = "Edge rest"

    fun nextChoice(currentSec: Int): Int {
        val i = REST_CHOICES_SEC.indexOf(currentSec)
        return REST_CHOICES_SEC[if (i < 0) 0 else (i + 1) % REST_CHOICES_SEC.size]
    }

    fun isActive(st: SessionLiveState, untilActiveMs: Long): Boolean =
        untilActiveMs > 0L &&
            st.totalActiveMillis < untilActiveMs &&
            st.phase != SessionPhase.PAUSED &&
            st.phase != SessionPhase.COMPLETE &&
            st.phase != SessionPhase.IDLE

    /** The state to show: a REST with no pace while the override lasts, otherwise [st] as is. */
    fun apply(st: SessionLiveState, untilActiveMs: Long, restMs: Long): SessionLiveState {
        if (!isActive(st, untilActiveMs)) return st
        return st.copy(
            phase = SessionPhase.REST,
            currentBpm = 0,
            phaseDurationMillis = restMs,
            phaseRemainingMillis = untilActiveMs - st.totalActiveMillis,
            currentCardTitle = CARD_TITLE,
            currentCardInstruction = "Pace paused. It picks back up with the audio when the rest ends."
        )
    }
}
