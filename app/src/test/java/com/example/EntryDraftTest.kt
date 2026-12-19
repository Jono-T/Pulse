package com.example

import com.example.data.PulseEntryEntity
import com.example.data.TagEntity
import com.example.ui.composer.EntryDraft
import com.example.ui.composer.findTagByName
import com.example.ui.composer.localDateAsUtcMidnight
import com.example.ui.composer.withDate
import com.example.ui.composer.withTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class EntryDraftTest {
    private val previous = PulseEntryEntity(
        id = "old", timestampMillis = 1_000L, durationMinutes = 42, intensityScore = 5,
        moodRating = 2, energyLevel = 1, contextType = "PARTNERED", notes = "secret",
        createdAt = 1L, updatedAt = 1L
    )

    @Test
    fun blankDraftIsUnchangedUntilEdited() {
        val d = EntryDraft.blank(500L)
        assertEquals(d, d.copy())
        assertNotEquals(d, d.copy(mood = 4))
    }

    @Test
    fun sameAsLastTimeCopiesHabitsButNotNotesOrTime() {
        val d = EntryDraft.blank(9_999L).copyHabitsFrom(previous, listOf("a", "gone"), setOf("a", "b"))
        assertEquals("PARTNERED", d.contextType)
        assertEquals(42, d.durationMinutes)
        assertEquals(5, d.intensity)
        assertEquals(2, d.mood)
        assertEquals(1, d.energy)
        assertEquals(setOf("a"), d.tagIds)
        assertEquals("", d.notes)
        assertEquals(9_999L, d.timestampMillis)
    }

    @Test
    fun sameAsLastTimeKeepsContextWhenPreviousWasEdgeSession() {
        val d = EntryDraft.blank(0L).copyHabitsFrom(previous.copy(contextType = "EDGE_SESSION"), emptyList(), emptySet())
        assertEquals("SOLO", d.contextType)
    }

    @Test
    fun toEntityKeepsCreatedAtWhenEditingAndClampsValues() {
        val d = EntryDraft.fromExisting(previous, listOf("a")).copy(durationMinutes = 999, mood = 9)
        val e = d.toEntity("old", createdAt = 1L, now = 77L)
        assertEquals(1L, e.createdAt)
        assertEquals(77L, e.updatedAt)
        assertEquals(EntryDraft.MAX_DURATION, e.durationMinutes)
        assertEquals(5, e.moodRating)
        assertEquals("secret", e.notes)
        assertEquals(77L, EntryDraft.blank(0L).toEntity("n", null, 77L).createdAt)
    }

    @Test
    fun findsExistingTagIgnoringCaseAndSpaces() {
        val tags = listOf(TagEntity("t1", "Morning", "#fff", true), TagEntity("t2", "Relaxed", "#fff", false))
        assertEquals("t1", findTagByName(tags, "  morning ")?.id)
        assertNull(findTagByName(tags, "evening"))
        assertNull(findTagByName(tags, "   "))
    }

    @Test
    fun dateAndTimeEditsKeepTheOtherPart() {
        val tz = TimeZone.getTimeZone("America/New_York")
        fun cal() = Calendar.getInstance(tz)
        val base = cal().apply { clear(); set(2026, Calendar.MARCH, 3, 21, 15) }.timeInMillis
        val pickedUtc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { clear(); set(2026, Calendar.FEBRUARY, 14) }.timeInMillis

        val moved = cal().apply { timeInMillis = withDate(base, pickedUtc, cal()) }
        assertEquals(14, moved.get(Calendar.DAY_OF_MONTH))
        assertEquals(Calendar.FEBRUARY, moved.get(Calendar.MONTH))
        assertEquals(21, moved.get(Calendar.HOUR_OF_DAY))
        assertEquals(15, moved.get(Calendar.MINUTE))

        val retimed = cal().apply { timeInMillis = withTime(base, 7, 5, cal()) }
        assertEquals(3, retimed.get(Calendar.DAY_OF_MONTH))
        assertEquals(7, retimed.get(Calendar.HOUR_OF_DAY))
        assertEquals(5, retimed.get(Calendar.MINUTE))

        // 21:15 in New York is already the next day in UTC; the picker must still show March 3.
        val utcMidnight = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { clear(); set(2026, Calendar.MARCH, 3) }.timeInMillis
        assertEquals(utcMidnight, localDateAsUtcMidnight(base, cal()))
    }
}
