package com.example

import com.example.engine.AnalysisFile
import com.example.engine.AudioAnalysisRecord
import com.example.engine.SavedTranscriptLine
import com.example.engine.AiPaceSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnalysisFileTest {

    @Test
    fun readsClockStrings() {
        assertEquals(83_500L, AnalysisFile.clock("1:23.5"))
        assertEquals(83_500L, AnalysisFile.clock("0:01:23.500"))
        assertEquals(12_000L, AnalysisFile.clock("12"))
        assertEquals(null, AnalysisFile.clock("abc"))
    }

    @Test
    fun parsesJsonWithTranscriptPaceAndBpm() {
        val r = AnalysisFile.parse(
            """
            {"format":"pulse-audio-analysis","version":1,"track":"t",
             "transcript":[{"start":"0:05","end":"0:07","text":"stop"},{"start":1,"text":"hi"}],
             "pace":[{"start":"0:00","end":"0:45","phase":"build","intensity":0.3,"note":"slow"},
                     {"start":"0:45","end":"1:00","phase":"stop"},
                     {"start":"1:00","end":"1:30","bpm":150},
                     {"start":"1:30","end":"1:31","phase":"build"}]}
            """.trimIndent(), 120_000
        )
        r as AnalysisFile.Result.Ok
        assertEquals(listOf("hi", "stop"), r.analysis.transcript.map { it.text })
        assertEquals(5_000L, r.analysis.transcript[0].endMillis) // runs to the next line
        assertEquals(listOf("build", "rest", "build"), r.analysis.pace.map { it.phase })
        assertEquals(1f, r.analysis.pace[2].intensity)
        assertTrue(r.analysis.warnings.isNotEmpty()) // the 1-second part was skipped
    }

    @Test
    fun parsesSrtAndVtt() {
        val srt = "1\n00:00:01,000 --> 00:00:03,500\nSlow <i>down</i>\n\n2\n00:00:04,000 --> 00:00:05,000\nStop.\n"
        val a = (AnalysisFile.parse(srt, 10_000) as AnalysisFile.Result.Ok).analysis
        assertEquals(listOf("Slow down", "Stop."), a.transcript.map { it.text })
        assertEquals(3_500L, a.transcript[0].endMillis)
        val vtt = "WEBVTT\n\n00:01.000 --> 00:02.000\nGo\n"
        assertEquals("Go", (AnalysisFile.parse(vtt, 10_000) as AnalysisFile.Result.Ok).analysis.transcript.single().text)
    }

    @Test
    fun rejectsEmptyOrUnknownFiles() {
        assertTrue(AnalysisFile.parse("", 1_000) is AnalysisFile.Result.Error)
        assertTrue(AnalysisFile.parse("{\"pace\":[]}", 1_000) is AnalysisFile.Result.Error)
        assertTrue(AnalysisFile.parse("hello", 1_000) is AnalysisFile.Result.Error)
        assertTrue(AnalysisFile.parse("{\"version\":9,\"pace\":[]}", 1_000) is AnalysisFile.Result.Error)
    }

    @Test
    fun exportRoundTrips() {
        val rec = AudioAnalysisRecord(
            trackName = "t", durationMillis = 90_000, savedAtMillis = 0, transcriptSource = "phone",
            transcript = listOf(SavedTranscriptLine(1_000, 3_500, "slow down")),
            pace = listOf(AiPaceSegment(0, 45_000, "build", 0.25f, "tease"), AiPaceSegment(45_000, 60_000, "rest", 0f, "stop"))
        )
        val back = (AnalysisFile.parse(AnalysisFile.export(rec), 90_000) as AnalysisFile.Result.Ok).analysis
        assertEquals(1_000L, back.transcript.single().startMillis)
        assertEquals(3_500L, back.transcript.single().endMillis)
        assertEquals(listOf(0L to 45_000L, 45_000L to 60_000L), back.pace.map { it.start_ms to it.end_ms })
        assertEquals("tease", back.pace[0].note)
    }
}

class PacingCsvTest {
    @Test
    fun parsesPacingCsvWithHeaderBpmAndQuotes() {
        val csv = "start,end,phase,intensity,note\n0:00,0:45,build,0.3,slow tease\n0:45,1:00,rest,0,\"told to stop, now\"\n1:00,1:30,build,150,faster\n1:30,1:45,hold,,\n"
        val a = (AnalysisFile.parse(csv, 120_000) as AnalysisFile.Result.Ok).analysis
        assertEquals(listOf("build", "rest", "build", "hold"), a.pace.map { it.phase })
        assertEquals("told to stop, now", a.pace[1].note)
        assertEquals(1f, a.pace[2].intensity)
        assertEquals(0.4f, a.pace[3].intensity)
        assertTrue(a.transcript.isEmpty())
        assertTrue(a.warnings.isEmpty())
    }

    @Test
    fun semicolonsWorkAndJunkIsRejected() {
        val a = (AnalysisFile.parse("0:00;0:30;build;0.5", 60_000) as AnalysisFile.Result.Ok).analysis
        assertEquals(30_000L, a.pace.single().end_ms)
        assertTrue(AnalysisFile.parse("just some words", 60_000) is AnalysisFile.Result.Error)
    }
}
