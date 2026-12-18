package com.example.data

/**
 * Pure rules for multi-day challenges, weekly quests and the Partner PIN. They are kept
 * out of the repository's transactions so they can be unit-tested on the JVM.
 */
object ChallengeRules {
    const val DAY_MS = 24L * 60L * 60L * 1000L
    const val ODDS_STEP_PER_SESSION = 10
    const val STATUS_ACTIVE = "ACTIVE"
    const val STATUS_COMPLETED = "COMPLETED"
    const val STATUS_ENDED_EARLY = "ENDED_EARLY"
    const val STATUS_EXPIRED = "EXPIRED"

    fun deadline(c: ChallengeEntity): Long = c.startedAt + c.targetDays.coerceAtLeast(1) * DAY_MS

    /** An ACTIVE challenge past its last day without reaching its target becomes EXPIRED. */
    fun expireIfOverdue(c: ChallengeEntity, now: Long): ChallengeEntity =
        if (c.status == STATUS_ACTIVE && now > deadline(c) && c.completedSessions < c.targetSessions) {
            c.copy(status = STATUS_EXPIRED)
        } else {
            c
        }

    /**
     * Counts a finished session toward the challenge: one more session, odds up by
     * [ODDS_STEP_PER_SESSION] (capped at 100), COMPLETED on reaching the target. A session
     * after the deadline doesn't count; the challenge expires instead.
     */
    fun applyCompletedSession(c: ChallengeEntity, now: Long, finishOutcome: String): ChallengeEntity {
        val current = expireIfOverdue(c, now)
        if (current.status != STATUS_ACTIVE) return current
        val done = current.completedSessions + 1
        return current.copy(
            completedSessions = done,
            currentOdds = (current.currentOdds + ODDS_STEP_PER_SESSION).coerceIn(0, 100),
            lastFinishAllowedAt = if (finishOutcome == "ALLOWED") now else current.lastFinishAllowedAt,
            status = if (done >= current.targetSessions) STATUS_COMPLETED else STATUS_ACTIVE
        )
    }

    /**
     * Finish odds for a session started while a challenge runs: the challenge's current odds
     * replace whatever was picked on the Train tab, so the challenge actually governs the
     * Finish Decision. With no active challenge the user's choice stands.
     */
    fun sessionOdds(active: ChallengeEntity?, chosenOdds: Int): Int =
        active?.takeIf { it.status == STATUS_ACTIVE }?.currentOdds?.coerceIn(0, 100) ?: chosenOdds

    /** At most one challenge may be ACTIVE; older extra ones are marked ENDED_EARLY. */
    fun keepNewestActive(all: List<ChallengeEntity>): List<ChallengeEntity> {
        val newest = all.filter { it.status == STATUS_ACTIVE }.maxByOrNull { it.startedAt } ?: return all
        return all.map { if (it.status == STATUS_ACTIVE && it.id != newest.id) it.copy(status = STATUS_ENDED_EARLY) else it }
    }

    fun validateNewChallenge(title: String, targetDays: Int, targetSessions: Int, initialOdds: Int): String? = when {
        title.isBlank() -> "Give the challenge a title"
        targetDays !in 1..60 -> "Days must be between 1 and 60"
        targetSessions !in 1..100 -> "Sessions must be between 1 and 100"
        targetSessions > targetDays * 3 -> "That's more than 3 sessions a day"
        initialOdds !in 0..100 -> "Odds must be 0-100%"
        else -> null
    }
}

object QuestRules {
    const val GUIDED_SESSIONS = "GUIDED_SESSIONS"
    const val FREE_SESSIONS = "FREE_SESSIONS"
    const val CLOSE_CALLS = "CLOSE_CALLS"
    const val KEGEL_DAYS = "KEGEL_DAYS"

    private val guidedModes = setOf("GUIDED", "PROTOCOL", "PROGRAM")

    /** Progress a finished Edge session adds to a quest of [goalType]. */
    fun sessionIncrement(goalType: String, mode: String, closeCalls: Int): Int = when (goalType) {
        GUIDED_SESSIONS -> if (mode in guidedModes) 1 else 0
        FREE_SESSIONS -> if (mode == "FREE") 1 else 0
        CLOSE_CALLS -> closeCalls.coerceAtLeast(0)
        else -> 0
    }

    /**
     * KEGEL_DAYS counts distinct days, so it moves only on the first Kegel routine of a day.
     * [kegelsAlreadyToday] is the count logged earlier the same day, before this one.
     */
    fun kegelIncrement(goalType: String, kegelsAlreadyToday: Int): Int =
        if (goalType == KEGEL_DAYS && kegelsAlreadyToday == 0) 1 else 0

    /** Applies [inc]; returns the updated quest and whether it just completed. */
    fun advance(q: QuestEntity, inc: Int, now: Long): Pair<QuestEntity, Boolean> {
        if (inc <= 0 || q.completedAt != null) return q to false
        val progress = (q.progressCount + inc).coerceAtMost(q.targetCount)
        val done = progress >= q.targetCount
        return q.copy(progressCount = progress, completedAt = if (done) now else null) to done
    }
}

/**
 * In-memory throttle for Partner PIN attempts. After two free misses each further miss
 * locks entry for longer (30 s, 1 min, 5 min, then 15 min), so a 4–6 digit PIN can't be
 * tried exhaustively from the device. A correct PIN clears the count.
 */
class PinAttemptThrottle(private val nowProvider: () -> Long) {
    private val failures = mutableMapOf<String, Int>()
    private val lockedUntil = mutableMapOf<String, Long>()

    fun secondsUntilAllowed(key: String): Long {
        val until = lockedUntil[key] ?: return 0L
        val remaining = until - nowProvider()
        return if (remaining <= 0L) 0L else (remaining + 999L) / 1000L
    }

    fun recordFailure(key: String) {
        val n = (failures[key] ?: 0) + 1
        failures[key] = n
        val lockSec = lockoutSeconds(n)
        if (lockSec > 0) lockedUntil[key] = nowProvider() + lockSec * 1000L
    }

    fun recordSuccess(key: String) {
        failures.remove(key)
        lockedUntil.remove(key)
    }

    companion object {
        const val MIN_PIN_DIGITS = 4
        const val MAX_PIN_DIGITS = 12

        fun lockoutSeconds(failureCount: Int): Long = when {
            failureCount <= 2 -> 0L
            failureCount == 3 -> 30L
            failureCount == 4 -> 60L
            failureCount == 5 -> 300L
            else -> 900L
        }

        fun isValidPin(pin: CharArray): Boolean = pin.size in MIN_PIN_DIGITS..MAX_PIN_DIGITS && pin.all { it in '0'..'9' }
    }
}
