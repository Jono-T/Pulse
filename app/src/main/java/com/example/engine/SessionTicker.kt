package com.example.engine

/**
 * Pure scheduling rules for the active session screen. The view model runs a single coroutine
 * that sleeps until whichever comes first: the next whole second on the visible timer, or the
 * engine's next boundary (phase end, approach cue, break nudge, session cap). There is no
 * fixed-rate polling loop, and nothing wakes while the session is paused.
 */
object SessionTicker {
    const val MIN_WAKE_MS = 16L
    const val SECOND_MS = 1_000L

    /**
     * Milliseconds to sleep before the next tick, or null when nothing needs to tick
     * (paused, idle or complete); the loop then waits for the user to resume.
     */
    fun nextWakeDelayMillis(state: SessionLiveState, boundaryDelayMillis: Long): Long? {
        if (!state.phase.isTicking()) return null
        val toNextSecond = SECOND_MS - (state.totalActiveMillis % SECOND_MS)
        return minOf(toNextSecond, boundaryDelayMillis).coerceIn(MIN_WAKE_MS, SECOND_MS)
    }

    /**
     * The parts of [SessionLiveState] the main session layout draws. The clock fields change
     * every tick and are published through separate one-second flows, and BPM is bucketed to
     * the step the pulse ring uses, so the large layout recomposes only when something it
     * shows actually changes.
     */
    fun layoutKey(state: SessionLiveState): SessionLiveState = state.copy(
        totalActiveMillis = 0L,
        phaseRemainingMillis = 0L,
        nextPhaseInSec = 0L,
        currentBpm = bpmBucket(state.currentBpm)
    )

    fun bpmBucket(bpm: Int): Int = ((bpm.coerceIn(40, 150) + 5) / 10) * 10

    private fun SessionPhase.isTicking(): Boolean =
        this != SessionPhase.PAUSED && this != SessionPhase.IDLE && this != SessionPhase.COMPLETE
}

/**
 * When to write the crash-recovery checkpoint. Writes are batched every [INTERVAL_MS]
 * (inside the 3–5 s budget) and skipped when nothing changed, so a paused session does not
 * keep rewriting the same SQLCipher row.
 */
object CheckpointPolicy {
    const val INTERVAL_MS = 4_000L

    fun shouldFlush(lastWritten: SessionCheckpoint?, next: SessionCheckpoint, pendingEventCount: Int): Boolean =
        pendingEventCount > 0 || lastWritten != next
}
