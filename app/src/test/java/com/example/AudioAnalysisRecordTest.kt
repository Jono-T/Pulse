package com.example

import com.example.engine.AudioAnalysisRecord
import com.example.engine.TranscriptSegment
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class AudioAnalysisRecordTest {
    @Test
    fun recordRoundTripsThroughJson() {
        val segs = listOf(TranscriptSegment(0, 1_000, "one"), TranscriptSegment(1_000, 2_500, "two"))
        val rec = AudioAnalysisRecord(
            trackName = "t", durationMillis = 2_500, savedAtMillis = 1,
            transcriptSource = AudioAnalysisRecord.SOURCE_IMPORTED, transcript = AudioAnalysisRecord.linesFrom(segs)
        )
        val back = Json.decodeFromString(AudioAnalysisRecord.serializer(), Json.encodeToString(AudioAnalysisRecord.serializer(), rec))
        assertEquals(segs, back.transcriptSegments())
        assertEquals(null, back.pace)
    }
}
