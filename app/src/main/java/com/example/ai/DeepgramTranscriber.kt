package com.example.ai

import com.example.engine.TranscriptSegment
import com.example.security.AiSettings
import com.example.security.NetworkGate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import java.io.File

/**
 * Deepgram speech-to-text (pre-recorded audio API). Sends the re-encoded .m4a copy to
 * api.deepgram.com only, and asks for utterances so each line has its own timing.
 */
class DeepgramTranscriber {

    sealed interface Result {
        data class Ok(val segments: List<TranscriptSegment>) : Result
        data class Failed(val reason: String) : Result
    }

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun transcribe(settings: AiSettings, m4a: File, durationMillis: Long, onStatus: (String, Float?) -> Unit): Result {
        if (!settings.deepgramUsable || settings.transcribeMode == AiSettings.TRANSCRIBE_PHONE) {
            return Result.Failed("Deepgram isn't set up.")
        }
        val model = settings.deepgramModel.trim().takeIf { it.matches(Regex("[A-Za-z0-9._-]{1,60}")) }
            ?: return Result.Failed("The Deepgram model name isn't valid.")
        val url = "https://$HOST/v1/listen?model=$model&smart_format=true&punctuate=true&utterances=true"
        val response = try {
            NetworkGate.uploadFile(
                url,
                mapOf("Authorization" to "Token ${settings.deepgramApiKey.trim()}"),
                m4a,
                host = HOST,
                contentType = "audio/mp4"
            ) { p -> onStatus(if (p < 1f) "Uploading audio to Deepgram…" else "Deepgram is transcribing…", if (p < 1f) p else null) }
        } catch (e: NetworkGate.HttpError) {
            return Result.Failed(
                when (e.code) {
                    400 -> "Deepgram rejected the request (check the model name)."
                    401, 403 -> "Deepgram refused the API key."
                    402 -> "Deepgram says the account is out of credit."
                    413 -> "The audio was too large for Deepgram."
                    429 -> "Deepgram's rate limit was hit. Try again in a minute."
                    else -> "Deepgram returned HTTP ${e.code}."
                }
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.Failed("Couldn't reach Deepgram (${e.javaClass.simpleName}).")
        }
        return parse(response.body, durationMillis)
    }

    internal fun parse(body: String, durationMillis: Long): Result {
        val results = runCatching { json.parseToJsonElement(body).jsonObject["results"] as? JsonObject }.getOrNull()
            ?: return Result.Failed("Deepgram's answer wasn't readable.")
        val segs = (results["utterances"] as? JsonArray)?.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val start = (o["start"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
            val end = (o["end"] as? JsonPrimitive)?.doubleOrNull ?: start
            val text = (o["transcript"] as? JsonPrimitive)?.content?.trim().orEmpty()
            if (text.isEmpty()) return@mapNotNull null
            val s = (start * 1000).toLong().coerceIn(0, durationMillis)
            TranscriptSegment(s, (end * 1000).toLong().coerceIn(s + 1, maxOf(durationMillis, s + 1)), text)
        }?.sortedBy { it.startMillis }.orEmpty()
        return if (segs.isEmpty()) Result.Failed("Deepgram heard no speech.") else Result.Ok(segs)
    }

    companion object {
        const val HOST = "api.deepgram.com"
    }
}
