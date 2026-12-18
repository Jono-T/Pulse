package com.example.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject

/** One timed line of a saved transcript. */
@Serializable
data class SavedTranscriptLine(val start_ms: Long, val end_ms: Long, val text: String)

/**
 * What Pulse saves after analysing a track, so the same file opens instantly next time without
 * transcribing again or asking Gemini again. Stored encrypted under the vault key.
 */
@Serializable
data class AudioAnalysisRecord(
    val version: Int = VERSION,
    val trackName: String,
    val durationMillis: Long,
    val savedAtMillis: Long,
    /** "phone", "gemini", "deepgram" or "backup": who made the transcript. Empty transcript means none was possible. */
    val transcriptSource: String,
    val transcript: List<SavedTranscriptLine> = emptyList(),
    /** The online pace timeline, if Gemini or the backup service planned this track. */
    val pace: List<AiPaceSegment>? = null,
    /** Who planned [pace]: "Gemini" or the backup service's host. */
    val paceModel: String? = null
) {
    fun transcriptSegments(): List<TranscriptSegment> =
        transcript.map { TranscriptSegment(it.start_ms, it.end_ms, it.text) }

    companion object {
        const val VERSION = 1
        const val SOURCE_PHONE = "phone"
        const val SOURCE_GEMINI = "gemini"
        const val SOURCE_BACKUP = "backup"
        const val SOURCE_DEEPGRAM = "deepgram"
        const val SOURCE_IMPORTED = "imported"

        fun linesFrom(segments: List<TranscriptSegment>): List<SavedTranscriptLine> =
            segments.map { SavedTranscriptLine(it.startMillis, it.endMillis, it.text) }
    }
}

/**
 * Reads the JSON transcript Gemini returns when it transcribes audio:
 * `{"segments":[{"start_sec":12.5,"end_sec":18,"text":"..."}]}`. Sorts, clamps to the track,
 * drops blank lines and fixes overlaps so later steps can trust the timing. Pure, unit-tested.
 */
object GeminiTranscript {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(text: String, durationMillis: Long): List<TranscriptSegment> {
        val cleaned = text.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val root = runCatching { json.parseToJsonElement(cleaned).jsonObject }.getOrNull() ?: return emptyList()
        val items = root["segments"] as? JsonArray ?: return emptyList()
        val raw = items.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val start = (o["start_sec"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
            val end = (o["end_sec"] as? JsonPrimitive)?.doubleOrNull ?: start
            val t = (o["text"] as? JsonPrimitive)?.content?.trim().orEmpty()
            if (t.isEmpty() || start.isNaN()) return@mapNotNull null
            val s = (start * 1000).toLong().coerceIn(0, durationMillis)
            val e = (end * 1000).toLong().coerceIn(s, durationMillis)
            TranscriptSegment(s, e, t.take(MAX_LINE_CHARS))
        }.sortedBy { it.startMillis }
        val out = ArrayList<TranscriptSegment>(raw.size)
        raw.forEachIndexed { i, seg ->
            val nextStart = raw.getOrNull(i + 1)?.startMillis ?: durationMillis
            // A line with no usable end runs until the next one starts (capped at 30 s).
            val end = if (seg.endMillis <= seg.startMillis) minOf(nextStart, seg.startMillis + 30_000) else seg.endMillis
            out += seg.copy(endMillis = end.coerceAtLeast(seg.startMillis + 1).coerceAtMost(maxOf(durationMillis, seg.startMillis + 1)))
        }
        return out
    }

    private const val MAX_LINE_CHARS = 1000
}
