package com.example

import com.example.data.ChallengeEntity
import com.example.data.ChallengeRules
import com.example.data.HourOfDayStat
import com.example.data.PinAttemptThrottle
import com.example.data.QuestEntity
import com.example.data.QuestRules
import com.example.data.RollupMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChallengeQuestRulesTest {

    private val day = ChallengeRules.DAY_MS
    private fun challenge(
        id: String = "c1",
        startedAt: Long = 0L,
        days: Int = 7,
        done: Int = 0,
        target: Int = 3,
        odds: Int = 20,
        status: String = ChallengeRules.STATUS_ACTIVE
    ) = ChallengeEntity(id, "t", "d", "{}", false, null, null, startedAt, days, done, target, odds, null, status)

    @Test
    fun sessionAdvancesOddsAndCompletesAtTarget() {
        var c = challenge(target = 2, odds = 95)
        c = ChallengeRules.applyCompletedSession(c, now = day, finishOutcome = "DENIED")
        assertEquals(1, c.completedSessions)
        assertEquals(100, c.currentOdds) // capped
        assertEquals(ChallengeRules.STATUS_ACTIVE, c.status)
        c = ChallengeRules.applyCompletedSession(c, now = 2 * day, finishOutcome = "ALLOWED")
        assertEquals(ChallengeRules.STATUS_COMPLETED, c.status)
        assertEquals(2 * day, c.lastFinishAllowedAt)
        // Finished challenges don't move again.
        assertEquals(c, ChallengeRules.applyCompletedSession(c, 3 * day, "ALLOWED"))
    }

    @Test
    fun overdueChallengeExpiresInsteadOfCounting() {
        val c = challenge(days = 3, done = 1, target = 3)
        assertEquals(c, ChallengeRules.expireIfOverdue(c, 3 * day)) // last moment still counts
        val late = ChallengeRules.applyCompletedSession(c, 3 * day + 1, "ALLOWED")
        assertEquals(ChallengeRules.STATUS_EXPIRED, late.status)
        assertEquals(1, late.completedSessions)
    }

    @Test
    fun challengeOddsOverrideChosenOdds() {
        assertEquals(40, ChallengeRules.sessionOdds(challenge(odds = 40), chosenOdds = -1))
        assertEquals(40, ChallengeRules.sessionOdds(challenge(odds = 40), chosenOdds = 90))
        assertEquals(90, ChallengeRules.sessionOdds(null, chosenOdds = 90))
        assertEquals(-1, ChallengeRules.sessionOdds(challenge(status = ChallengeRules.STATUS_COMPLETED), -1))
    }

    @Test
    fun onlyNewestActiveChallengeSurvivesMerge() {
        val list = listOf(
            challenge(id = "old", startedAt = 1),
            challenge(id = "new", startedAt = 5),
            challenge(id = "done", startedAt = 9, status = ChallengeRules.STATUS_COMPLETED)
        )
        val out = ChallengeRules.keepNewestActive(list).associateBy { it.id }
        assertEquals(ChallengeRules.STATUS_ENDED_EARLY, out.getValue("old").status)
        assertEquals(ChallengeRules.STATUS_ACTIVE, out.getValue("new").status)
        assertEquals(ChallengeRules.STATUS_COMPLETED, out.getValue("done").status)
    }

    @Test
    fun newChallengeValidation() {
        assertNull(ChallengeRules.validateNewChallenge("Week", 7, 5, 20))
        assertTrue(ChallengeRules.validateNewChallenge(" ", 7, 5, 20) != null)
        assertTrue(ChallengeRules.validateNewChallenge("x", 0, 5, 20) != null)
        assertTrue(ChallengeRules.validateNewChallenge("x", 1, 5, 20) != null) // 5 a day
        assertTrue(ChallengeRules.validateNewChallenge("x", 7, 5, 120) != null)
    }

    @Test
    fun questIncrementsByGoal() {
        assertEquals(1, QuestRules.sessionIncrement(QuestRules.GUIDED_SESSIONS, "PROTOCOL", 0))
        assertEquals(0, QuestRules.sessionIncrement(QuestRules.GUIDED_SESSIONS, "FREE", 0))
        assertEquals(1, QuestRules.sessionIncrement(QuestRules.FREE_SESSIONS, "FREE", 0))
        assertEquals(4, QuestRules.sessionIncrement(QuestRules.CLOSE_CALLS, "DECK", 4))
        assertEquals(0, QuestRules.sessionIncrement(QuestRules.KEGEL_DAYS, "GUIDED", 2))
        assertEquals(1, QuestRules.kegelIncrement(QuestRules.KEGEL_DAYS, kegelsAlreadyToday = 0))
        assertEquals(0, QuestRules.kegelIncrement(QuestRules.KEGEL_DAYS, kegelsAlreadyToday = 1))
    }

    @Test
    fun questAdvanceCapsAndReportsCompletionOnce() {
        val q = QuestEntity("q", "2026-W51", "t", QuestRules.CLOSE_CALLS, 6, 4, "badge", null)
        val (done, justDone) = QuestRules.advance(q, 5, now = 99L)
        assertEquals(6, done.progressCount)
        assertEquals(99L, done.completedAt)
        assertTrue(justDone)
        val (again, again2) = QuestRules.advance(done, 1, now = 100L)
        assertEquals(done, again)
        assertFalse(again2)
        assertEquals(q to false, QuestRules.advance(q, 0, 5L))
    }

    @Test
    fun pinThrottleBacksOffAndResets() {
        var now = 0L
        val t = PinAttemptThrottle { now }
        t.recordFailure("c"); t.recordFailure("c")
        assertEquals(0L, t.secondsUntilAllowed("c"))
        t.recordFailure("c")
        assertEquals(30L, t.secondsUntilAllowed("c"))
        now += 29_500L
        assertEquals(1L, t.secondsUntilAllowed("c"))
        now += 600L
        assertEquals(0L, t.secondsUntilAllowed("c"))
        t.recordFailure("c")
        assertEquals(60L, t.secondsUntilAllowed("c"))
        assertEquals(0L, t.secondsUntilAllowed("other"))
        t.recordSuccess("c")
        assertEquals(0L, t.secondsUntilAllowed("c"))
        assertEquals(900L, PinAttemptThrottle.lockoutSeconds(9))
    }

    @Test
    fun pinFormat() {
        assertTrue(PinAttemptThrottle.isValidPin("1234".toCharArray()))
        assertFalse(PinAttemptThrottle.isValidPin("123".toCharArray()))
        assertFalse(PinAttemptThrottle.isValidPin("12a4".toCharArray()))
        assertFalse(PinAttemptThrottle.isValidPin("1".repeat(13).toCharArray()))
    }

    @Test
    fun bestTimeOfDayUsesWeightedHourlyAggregates() {
        val stats = listOf(
            HourOfDayStat(7, 2, 90.0), HourOfDayStat(9, 2, 70.0),   // Morning: 4 sessions avg 80
            HourOfDayStat(20, 3, 85.0),                              // Evening: 3 sessions avg 85
            HourOfDayStat(2, 1, 100.0)                               // Late Night: too few
        )
        assertEquals("Evening (avg 85/100)", RollupMath.bestTimeOfDay(stats))
        assertEquals("Insufficient data", RollupMath.bestTimeOfDay(listOf(HourOfDayStat(2, 1, 100.0))))
        assertEquals("Late Night", RollupMath.timeOfDayLabel(23))
        assertEquals("Morning", RollupMath.timeOfDayLabel(5))
    }
}
