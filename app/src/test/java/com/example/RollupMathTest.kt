package com.example

import com.example.data.RollupMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RollupMathTest {

    @Test
    fun `new entry adds one to its day`() {
        assertEquals(mapOf("2026-12-18" to 1), RollupMath.entryCountDeltas(null, "2026-12-18"))
    }

    @Test
    fun `deleted entry removes one from its day`() {
        assertEquals(mapOf("2026-12-18" to -1), RollupMath.entryCountDeltas("2026-12-18", null))
    }

    @Test
    fun `re-dated entry moves between days`() {
        assertEquals(
            mapOf("2026-12-17" to -1, "2026-12-18" to 1),
            RollupMath.entryCountDeltas("2026-12-17", "2026-12-18")
        )
    }

    @Test
    fun `unchanged day or uncounted entry is a no-op`() {
        assertTrue(RollupMath.entryCountDeltas("2026-12-18", "2026-12-18").isEmpty())
        assertTrue(RollupMath.entryCountDeltas(null, null).isEmpty())
    }

    @Test
    fun `entry counts clamp at zero and skip pointless writes`() {
        assertEquals(1, RollupMath.nextEntryCount(null, 1))
        assertEquals(4, RollupMath.nextEntryCount(3, 1))
        assertEquals(0, RollupMath.nextEntryCount(0, -1))
        assertNull(RollupMath.nextEntryCount(null, -1))
        assertNull(RollupMath.nextEntryCount(5, 0))
    }

    @Test
    fun `running mean matches the batch mean`() {
        var mean = 0f
        listOf(80f, 60f, 100f, 40f).forEachIndexed { i, x -> mean = RollupMath.runningMean(mean, i, x) }
        assertEquals(70f, mean, 1e-4f)
    }
}
