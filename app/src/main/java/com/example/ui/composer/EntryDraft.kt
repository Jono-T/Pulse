package com.example.ui.composer

import com.example.data.PulseEntryEntity
import com.example.data.TagEntity
import java.util.Calendar

/**
 * Editable state of the wellness entry composer. Kept free of Compose and Android types so
 * the rules (what counts as an unsaved change, how "Same as last time" copies values,
 * how custom tags are matched) can be unit tested.
 */
data class EntryDraft(
    val timestampMillis: Long,
    val contextType: String,
    val durationMinutes: Int,
    val intensity: Int,
    val mood: Int,
    val energy: Int,
    val notes: String,
    val tagIds: Set<String>
) {
    fun toEntity(id: String, createdAt: Long?, now: Long): PulseEntryEntity = PulseEntryEntity(
        id = id,
        timestampMillis = timestampMillis,
        durationMinutes = durationMinutes.coerceIn(MIN_DURATION, MAX_DURATION),
        intensityScore = intensity.coerceIn(1, 5),
        moodRating = mood.coerceIn(1, 5),
        energyLevel = energy.coerceIn(1, 5),
        contextType = contextType,
        notes = notes,
        createdAt = createdAt ?: now,
        updatedAt = now
    )

    /**
     * Copies what usually repeats from [previous]: context, duration, ratings and tags.
     * Time stays as it is, and notes are never copied because they are private reflections
     * about one specific entry.
     */
    fun copyHabitsFrom(previous: PulseEntryEntity, previousTagIds: Collection<String>, knownTagIds: Set<String>): EntryDraft =
        copy(
            contextType = if (previous.contextType in MANUAL_CONTEXTS) previous.contextType else contextType,
            durationMinutes = previous.durationMinutes.coerceIn(MIN_DURATION, MAX_DURATION),
            intensity = previous.intensityScore.coerceIn(1, 5),
            mood = previous.moodRating.coerceIn(1, 5),
            energy = previous.energyLevel.coerceIn(1, 5),
            tagIds = previousTagIds.filter { it in knownTagIds }.toSet()
        )

    companion object {
        const val MIN_DURATION = 1
        const val MAX_DURATION = 240
        val MANUAL_CONTEXTS = listOf("SOLO", "PARTNERED", "OTHER")
        val DURATION_PRESETS = listOf(5, 10, 15, 30, 45, 60)

        fun blank(now: Long): EntryDraft = EntryDraft(
            timestampMillis = now,
            contextType = "SOLO",
            durationMinutes = 15,
            intensity = 3,
            mood = 3,
            energy = 3,
            notes = "",
            tagIds = emptySet()
        )

        fun fromExisting(entry: PulseEntryEntity, tagIds: Collection<String>): EntryDraft = EntryDraft(
            timestampMillis = entry.timestampMillis,
            contextType = entry.contextType,
            durationMinutes = entry.durationMinutes,
            intensity = entry.intensityScore,
            mood = entry.moodRating,
            energy = entry.energyLevel,
            notes = entry.notes,
            tagIds = tagIds.toSet()
        )
    }
}

/** Finds an existing tag with the same name, ignoring case and surrounding spaces. */
fun findTagByName(tags: List<TagEntity>, name: String): TagEntity? {
    val wanted = name.trim()
    if (wanted.isEmpty()) return null
    return tags.firstOrNull { it.name.trim().equals(wanted, ignoreCase = true) }
}

/** Returns [baseMillis] with its calendar date replaced by the date of [dateUtcMillis], keeping the local time of day. */
fun withDate(baseMillis: Long, dateUtcMillis: Long, calendar: Calendar = Calendar.getInstance()): Long {
    val utc = Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply { timeInMillis = dateUtcMillis }
    calendar.timeInMillis = baseMillis
    calendar.set(utc.get(Calendar.YEAR), utc.get(Calendar.MONTH), utc.get(Calendar.DAY_OF_MONTH))
    return calendar.timeInMillis
}

/** Returns [baseMillis] with its local time of day set to [hour]:[minute]. */
fun withTime(baseMillis: Long, hour: Int, minute: Int, calendar: Calendar = Calendar.getInstance()): Long {
    calendar.timeInMillis = baseMillis
    calendar.set(Calendar.HOUR_OF_DAY, hour)
    calendar.set(Calendar.MINUTE, minute)
    calendar.set(Calendar.SECOND, 0)
    calendar.set(Calendar.MILLISECOND, 0)
    return calendar.timeInMillis
}

/** Local midnight of [millis], expressed as the UTC midnight of the same calendar date (what DatePicker expects). */
fun localDateAsUtcMidnight(millis: Long, calendar: Calendar = Calendar.getInstance()): Long {
    calendar.timeInMillis = millis
    val utc = Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))
    utc.clear()
    utc.set(calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH), calendar.get(Calendar.DAY_OF_MONTH))
    return utc.timeInMillis
}

val MOOD_LABELS = listOf("Low", "Meh", "Okay", "Good", "Great")
val ENERGY_LABELS = listOf("Drained", "Tired", "Steady", "Alert", "Wired")
val INTENSITY_LABELS = listOf("Gentle", "Light", "Medium", "Strong", "Peak")
val MOOD_FACES = listOf("😞", "😕", "😐", "🙂", "😄")
