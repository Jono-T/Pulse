package com.example.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * Pulse's own analysis file, for bringing in a transcript and/or pace plan made elsewhere
 * (by hand, or by any AI) and for exporting one. Also reads plain subtitle files (.srt / .vtt)
 * as a transcript. Pure Kotlin, unit-tested.
 *
 * JSON format (version 1); every part is optional except that there must be a transcript or a
 * pace plan. Times are seconds (12.5) or clock strings ("1:23", "1:23.5", "0:01:23.500").
 *
 * ```
 * {
 *   "format": "pulse-audio-analysis",
 *   "version": 1,
 *   "track": "My track",
 *   "transcript": [ { "start": "0:00", "end": "0:04.2", "text": "Take it slow." } ],
 *   "pace": [
 *     { "start": "0:00", "end": "0:45", "phase": "build", "intensity": 0.3, "note": "slow tease" },
 *     { "start": "0:45", "end": "1:00", "phase": "rest", "note": "told to stop" },
 *     { "start": "1:00", "end": "1:30", "phase": "build", "bpm": 120 }
 *   ]
 * }
 * ```
 * phase: "build" (keep going), "rest" (stop / hands off) or "hold" (stay still at the edge).
 * intensity: 0 = slowest, 1 = fastest. Or give "bpm" (strokes per minute, 45 to 150) instead.
 */
object AnalysisFile {

    data class Imported(
        val trackName: String?,
        val transcript: List<TranscriptSegment>,
        val pace: List<AiPaceSegment>,
        val warnings: List<String>
    )

    sealed interface Result {
        data class Ok(val analysis: Imported) : Result
        data class Error(val message: String) : Result
    }

    const val FORMAT = "pulse-audio-analysis"
    const val VERSION = 1
    const val MAX_FILE_BYTES = 5 * 1024 * 1024

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val pretty = Json { prettyPrint = true }

    fun parse(text: String, durationMillis: Long): Result {
        val body = text.removePrefix("\uFEFF").trim()
            .removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        if (body.isEmpty()) return Result.Error("The file is empty.")
        return if (body.startsWith("{")) parseJson(body, durationMillis) else parseSubtitles(body, durationMillis)
    }

    private fun parseJson(body: String, durationMillis: Long): Result {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrElse {
            return Result.Error("That isn't valid JSON (${it.message?.take(80) ?: "parse error"}).")
        }
        val version = (root["version"] as? JsonPrimitive)?.doubleOrNull?.toInt() ?: VERSION
        if (version > VERSION) return Result.Error("This file is format version $version; this Pulse reads version $VERSION.")
        val warnings = mutableListOf<String>()

        val transcript = (root["transcript"] as? JsonArray).orEmpty().mapIndexedNotNull { i, el ->
            val o = el as? JsonObject ?: return@mapIndexedNotNull null.also { warnings += "Transcript line ${i + 1} isn't an object." }
            val start = time(o["start"] ?: o["start_sec"]) ?: return@mapIndexedNotNull null.also { warnings += "Transcript line ${i + 1} has no start time." }
            val text = (o["text"] as? JsonPrimitive)?.content?.trim().orEmpty()
            if (text.isEmpty()) return@mapIndexedNotNull null
            val end = time(o["end"] ?: o["end_sec"])
            Triple(start, end, text.take(1000))
        }.sortedBy { it.first }.let { lines ->
            lines.mapIndexed { i, (s, e, t) ->
                val start = s.coerceIn(0, durationMillis)
                val next = lines.getOrNull(i + 1)?.first ?: durationMillis
                val end = (e ?: minOf(next, s + 30_000)).coerceIn(start + 1, maxOf(durationMillis, start + 1))
                TranscriptSegment(start, end, t)
            }
        }

        val rawPace = (root["pace"] as? JsonArray).orEmpty().mapIndexedNotNull { i, el ->
            val o = el as? JsonObject ?: return@mapIndexedNotNull null.also { warnings += "Pace part ${i + 1} isn't an object." }
            val start = time(o["start"] ?: o["start_sec"])
            val end = time(o["end"] ?: o["end_sec"])
            if (start == null || end == null || end <= start) {
                warnings += "Pace part ${i + 1} needs a start before its end."
                return@mapIndexedNotNull null
            }
            val phase = (o["phase"] as? JsonPrimitive)?.content ?: "build"
            val bpm = (o["bpm"] as? JsonPrimitive)?.doubleOrNull
            val intensity = (o["intensity"] as? JsonPrimitive)?.doubleOrNull?.toFloat()
                ?: bpm?.let { ((it - AudioSyncPlanner.MIN_STROKE_BPM) / (AudioSyncPlanner.MAX_STROKE_BPM - AudioSyncPlanner.MIN_STROKE_BPM)).toFloat() }
                ?: 0.4f
            AiPaceSegment(start, end, phase, intensity.coerceIn(0f, 1f), (o["note"] as? JsonPrimitive)?.content.orEmpty())
        }
        val pace = AiPacePlan.normalize(rawPace, durationMillis)
        if (rawPace.size > pace.size) warnings += "${rawPace.size - pace.size} pace part(s) were shorter than 2 seconds, overlapped, or ran past the end, and were skipped."
        if (transcript.isEmpty() && pace.isEmpty()) {
            return Result.Error("The file has no usable transcript or pace plan.")
        }
        val track = (root["track"] as? JsonPrimitive)?.content?.trim()?.take(120)?.ifEmpty { null }
        return Result.Ok(Imported(track, transcript, pace, warnings))
    }

    /** SubRip (.srt) or WebVTT (.vtt): cue timings plus text become the transcript. */
    private fun parseSubtitles(body: String, durationMillis: Long): Result {
        val arrow = Regex("""^\s*([\d:.,]+)\s*-->\s*([\d:.,]+)""")
        val lines = body.lines()
        val out = mutableListOf<TranscriptSegment>()
        var i = 0
        while (i < lines.size) {
            val m = arrow.find(lines[i])
            if (m == null) { i++; continue }
            val start = clock(m.groupValues[1].replace(',', '.'))
            val end = clock(m.groupValues[2].replace(',', '.'))
            i++
            val text = StringBuilder()
            while (i < lines.size && lines[i].isNotBlank()) {
                text.append(lines[i].replace(Regex("<[^>]+>"), "").trim()).append(' ')
                i++
            }
            val t = text.toString().trim()
            if (start != null && t.isNotEmpty()) {
                val s = start.coerceIn(0, durationMillis)
                out += TranscriptSegment(s, (end ?: s + 3_000).coerceIn(s + 1, maxOf(durationMillis, s + 1)), t.take(1000))
            }
        }
        if (out.isEmpty()) return Result.Error("That file isn't Pulse JSON, .srt or .vtt.")
        return Result.Ok(Imported(null, out.sortedBy { it.startMillis }, emptyList(), emptyList()))
    }

    private fun time(el: JsonElement?): Long? {
        val p = el as? JsonPrimitive ?: return null
        p.doubleOrNull?.let { return if (it.isNaN() || it < 0) null else (it * 1000).toLong() }
        return clock(p.content)
    }

    /** "83.5", "1:23", "1:23.5", "0:01:23.500" → milliseconds. */
    internal fun clock(text: String): Long? {
        val parts = text.trim().split(':')
        if (parts.isEmpty() || parts.size > 3) return null
        val nums = parts.map { it.toDoubleOrNull() ?: return null }
        if (nums.any { it < 0 }) return null
        val sec = nums.fold(0.0) { acc, v -> acc * 60 + v }
        return (sec * 1000).toLong()
    }

    internal fun formatClock(ms: Long): String {
        val totalSec = ms / 1000.0
        val h = (totalSec / 3600).toInt()
        val m = ((totalSec % 3600) / 60).toInt()
        val s = totalSec % 60
        return if (h > 0) String.format(java.util.Locale.US, "%d:%02d:%04.1f", h, m, s) else String.format(java.util.Locale.US, "%d:%04.1f", m, s)
    }

    /** Writes [record] in the same format, so it can be edited and imported again. */
    fun export(record: AudioAnalysisRecord): String = pretty.encodeToString(JsonElement.serializer(), buildJsonObject {
        put("format", FORMAT)
        put("version", VERSION)
        put("track", record.trackName)
        put("duration", formatClock(record.durationMillis))
        put("transcript", buildJsonArray {
            record.transcript.forEach { l ->
                add(buildJsonObject { put("start", formatClock(l.start_ms)); put("end", formatClock(l.end_ms)); put("text", l.text) })
            }
        })
        record.pace?.let { pace ->
            put("pace", buildJsonArray {
                pace.forEach { p ->
                    add(buildJsonObject {
                        put("start", formatClock(p.start_ms)); put("end", formatClock(p.end_ms))
                        put("phase", p.phase); put("intensity", (p.intensity * 100).toInt() / 100.0); put("note", p.note)
                    })
                }
            })
        }
    })

    /** A prompt to give any AI, together with the audio or its transcript, to get a file Pulse can import. */
    const val AI_PROMPT = """Make a pace plan for my Pulse training app from this audio (or transcript). Reply with only JSON in this exact format:
{
  "format": "pulse-audio-analysis",
  "version": 1,
  "transcript": [ { "start": "0:00", "end": "0:04.2", "text": "what is said" } ],
  "pace": [ { "start": "0:00", "end": "0:45", "phase": "build", "intensity": 0.3, "note": "slow tease" } ]
}
Rules: times are m:ss or m:ss.s from the start of the audio. "phase" is "build" (keep going), "rest" (told to stop) or "hold" (stay still at the edge). "intensity" goes from 0 (slowest) to 1 (fastest). Follow the scene and what the speaker asks for, changing pace every 10 to 60 seconds. Pace parts must not overlap and should cover the whole track. Keep each note under 8 words. The transcript is optional if you only have a pace plan."""
}
