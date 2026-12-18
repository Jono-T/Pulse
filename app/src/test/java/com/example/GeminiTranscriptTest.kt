package com.example

import com.example.ai.GeminiTranscriber
import com.example.engine.AudioAnalysisRecord
import com.example.engine.GeminiTranscript
import com.example.engine.TranscriptSegment
import com.example.media.AacAdtsEncoder
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiTranscriptTest {

    @Test
    fun parsesSortsAndClampsSegments() {
        val text = """
            ```json
            {"segments":[
              {"start_sec":12.5,"end_sec":15,"text":" slow down now "},
              {"start_sec":2,"end_sec":6.25,"text":"hello"},
              {"start_sec":30,"end_sec":999,"text":"past the end"},
              {"start_sec":20,"end_sec":21,"text":"   "}
            ]}
            ```
        """.trimIndent()
        val segs = GeminiTranscript.parse(text, durationMillis = 40_000)
        assertEquals(listOf("hello", "slow down now", "past the end"), segs.map { it.text })
        assertEquals(2_000L, segs[0].startMillis)
        assertEquals(6_250L, segs[0].endMillis)
        assertEquals(40_000L, segs[2].endMillis)
    }

    @Test
    fun missingEndRunsToNextLine() {
        val segs = GeminiTranscript.parse(
            """{"segments":[{"start_sec":1,"text":"a"},{"start_sec":4,"end_sec":5,"text":"b"}]}""", 10_000
        )
        assertEquals(4_000L, segs[0].endMillis)
    }

    @Test
    fun garbageGivesNothing() {
        assertTrue(GeminiTranscript.parse("not json", 10_000).isEmpty())
        assertTrue(GeminiTranscript.parse("""{"other":1}""", 10_000).isEmpty())
    }

    @Test
    fun transcriberReadsBlockedAndOkResponses() {
        val t = GeminiTranscriber()
        val blocked = t.parseResponse("""{"promptFeedback":{"blockReason":"PROHIBITED_CONTENT"}}""", 10_000)
        assertTrue(blocked is GeminiTranscriber.Result.Blocked)
        val inner = """{\"segments\":[{\"start_sec\":1,\"end_sec\":2,\"text\":\"stop\"}]}"""
        val ok = t.parseResponse("""{"candidates":[{"content":{"parts":[{"text":"$inner"}]},"finishReason":"STOP"}]}""", 10_000)
        assertTrue(ok is GeminiTranscriber.Result.Ok)
        assertEquals("stop", (ok as GeminiTranscriber.Result.Ok).segments.single().text)
        val cut = t.parseResponse("""{"candidates":[{"content":{"parts":[{"text":"{\"segments\":["}]},"finishReason":"MAX_TOKENS"}]}""", 10_000)
        assertTrue(cut is GeminiTranscriber.Result.Failed)
    }

    @Test
    fun recordRoundTripsThroughJson() {
        val segs = listOf(TranscriptSegment(0, 1_000, "one"), TranscriptSegment(1_000, 2_500, "two"))
        val rec = AudioAnalysisRecord(
            trackName = "t", durationMillis = 2_500, savedAtMillis = 1,
            transcriptSource = AudioAnalysisRecord.SOURCE_GEMINI, transcript = AudioAnalysisRecord.linesFrom(segs)
        )
        val back = Json.decodeFromString(AudioAnalysisRecord.serializer(), Json.encodeToString(AudioAnalysisRecord.serializer(), rec))
        assertEquals(segs, back.transcriptSegments())
        assertEquals(null, back.pace)
    }

    @Test
    fun adtsHeaderEncodesLcMono16kAndLength() {
        val h = AacAdtsEncoder.adtsHeader(100)
        assertEquals(7, h.size)
        assertEquals(0xFF, h[0].toInt() and 0xFF)
        assertEquals(0xF1, h[1].toInt() and 0xFF)
        assertEquals(1, (h[2].toInt() and 0xC0) shr 6) // LC
        assertEquals(8, (h[2].toInt() and 0x3C) shr 2) // 16 kHz
        val len = ((h[3].toInt() and 0x03) shl 11) or ((h[4].toInt() and 0xFF) shl 3) or ((h[5].toInt() and 0xE0) shr 5)
        assertEquals(107, len)
        assertEquals(1, ((h[2].toInt() and 1) shl 2) or ((h[3].toInt() and 0xC0) shr 6)) // mono
    }
}
