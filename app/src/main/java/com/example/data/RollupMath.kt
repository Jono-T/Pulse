package com.example.data

/**
 * Pure bookkeeping for incremental rollups (no Room/Android types, unit-tested on the JVM).
 * Rollups are updated in the same transaction as the row they summarise, so Overview and
 * Insights never rescan history after unlock.
 */
object RollupMath {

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
