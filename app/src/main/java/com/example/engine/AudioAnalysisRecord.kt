package com.example.engine

import kotlinx.serialization.Serializable

/** One timed line of a saved transcript. */
@Serializable
data class SavedTranscriptLine(val start_ms: Long, val end_ms: Long, val text: String)

/**
 * What Pulse saves for a track (your imported pacing and/or transcript, or its analysis), so the
 * same file opens instantly next time. Stored encrypted under the vault key.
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
        // Written by earlier builds that had online AI; still readable.
        const val SOURCE_GEMINI = "gemini"
        const val SOURCE_BACKUP = "backup"
        const val SOURCE_DEEPGRAM = "deepgram"
        const val SOURCE_IMPORTED = "imported"

        fun linesFrom(segments: List<TranscriptSegment>): List<SavedTranscriptLine> =
            segments.map { SavedTranscriptLine(it.startMillis, it.endMillis, it.text) }
    }
}
