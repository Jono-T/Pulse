package com.example.data

/**
 * Pure bookkeeping for incremental rollups (no Room/Android types, unit-tested on the JVM).
 * Rollups are updated in the same transaction as the row they summarise, so Overview and
 * Insights never rescan history after unlock.
 */
/** One row of [EdgeDao.observeHourOfDayStats]. */
data class HourOfDayStat(
    val hour: Int,
    val sessionCount: Int,
    val avgControlScore: Double
)

object RollupMath {

    /** Morning 5-11, Afternoon 12-17, Evening 18-22, Late Night otherwise. */
    fun timeOfDayLabel(hour: Int): String = when (hour) {
        in 5..11 -> "Morning"
        in 12..17 -> "Afternoon"
        in 18..22 -> "Evening"
        else -> "Late Night"
    }

    /**
     * Best part of the day by session-weighted average Control Score, from hourly aggregates.
     * A bucket needs [minSessions] sessions to qualify, so one lucky session can't win.
     */
    fun bestTimeOfDay(stats: List<HourOfDayStat>, minSessions: Int = 3): String {
        val buckets = stats.groupBy { timeOfDayLabel(it.hour) }.mapValues { (_, rows) ->
            val n = rows.sumOf { it.sessionCount }
            val avg = if (n == 0) 0.0 else rows.sumOf { it.avgControlScore * it.sessionCount } / n
            n to avg
        }.filterValues { (n, _) -> n >= minSessions }
        val top = buckets.maxByOrNull { it.value.second } ?: return "Insufficient data"
        return "${top.key} (avg ${top.value.second.toInt()}/100)"
    }

    /**
     * Daily `entryCount` changes when a journal entry moves from [oldKey] to [newKey].
     * A null key means "not counted" (new entry, deleted entry, or an Edge-session entry, which
     * is counted through session rollups instead).
     */
    fun entryCountDeltas(oldKey: String?, newKey: String?): Map<String, Int> {
        if (oldKey == newKey) return emptyMap()
        val deltas = LinkedHashMap<String, Int>(2)
        if (oldKey != null) deltas[oldKey] = -1
        if (newKey != null) deltas[newKey] = (deltas[newKey] ?: 0) + 1
        return deltas
    }

    /** New entry count for a day bucket, clamped at zero; null when there's nothing to write. */
    fun nextEntryCount(previous: Int?, delta: Int): Int? {
        if (delta == 0) return null
        if (previous == null && delta < 0) return null
        return ((previous ?: 0) + delta).coerceAtLeast(0)
    }

    /** Running mean after adding one sample. */
    fun runningMean(previousMean: Float, previousCount: Int, sample: Float): Float {
        val n = previousCount + 1
        return ((previousMean * previousCount) + sample) / n
    }
}
