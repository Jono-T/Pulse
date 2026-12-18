package com.example.ai

import com.example.engine.AiPacePlan
import com.example.engine.AiPaceSegment
import com.example.engine.TranscriptSegment
import com.example.security.AiSettings
import com.example.security.NetworkGate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.util.UUID

/**
 * Backup AI used when Gemini refuses or fails: any service with an OpenAI-compatible API
 * (for example Groq, OpenRouter, xAI or OpenAI), on the one https host the user typed into
 * Settings and with its own key. Speech-to-text uses `/audio/transcriptions` and scene pacing
 * uses `/chat/completions`.
 */
class BackupAiClient {

    sealed interface TranscribeResult {
        /** Timed lines from the service. */
        data class Segments(val segments: List<TranscriptSegment>) : TranscribeResult
        /** Text only, in spoken order; the caller places it on the voiced parts of the track. */
        data class TextOnly(val pieces: List<String>) : TranscribeResult
        data class Failed(val reason: String) : TranscribeResult
    }

    sealed interface PaceResult {
        data class Ok(val segments: List<AiPaceSegment>) : PaceResult
        data class Failed(val reason: String) : PaceResult
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun transcribe(settings: AiSettings, m4a: File, durationMillis: Long, onStatus: (String, Float?) -> Unit): TranscribeResult {
        if (!settings.backupTranscribeUsable || settings.transcribeMode == AiSettings.TRANSCRIBE_PHONE) {
            return TranscribeResult.Failed("The backup service isn't set up for transcription.")
        }
        val host = settings.backupHost!!
        val model = validModel(settings.backupTranscribeModel) ?: return TranscribeResult.Failed("The backup transcription model name isn't valid.")
        val boundary = "pulse-" + UUID.randomUUID().toString().replace("-", "")
        fun field(name: String, value: String) =
            "--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n"
        val prefix = (
            field("model", model) +
                field("response_format", "verbose_json") +
                field("timestamp_granularities[]", "segment") +
                "--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio.m4a\"\r\n" +
                "Content-Type: audio/mp4\r\n\r\n"
            ).toByteArray(Charsets.UTF_8)
        val suffix = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        val response = try {
            NetworkGate.uploadFile(
                "${base(settings)}/audio/transcriptions",
                auth(settings),
                m4a,
                host = host,
                prefix = prefix,
                suffix = suffix,
                contentType = "multipart/form-data; boundary=$boundary"
            ) { p -> onStatus(if (p < 1f) "Uploading audio to $host…" else "$host is transcribing…", if (p < 1f) p else null) }
        } catch (e: NetworkGate.HttpError) {
            return TranscribeResult.Failed(httpMessage(e.code, host))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return TranscribeResult.Failed("Couldn't reach $host (${e.javaClass.simpleName}).")
        }
        return parseTranscription(response.body, durationMillis)
    }

    suspend fun planPace(settings: AiSettings, transcriptPrompt: String, durationMillis: Long): PaceResult {
        if (!settings.backupChatUsable) return PaceResult.Failed("The backup service isn't set up for pacing.")
        val host = settings.backupHost!!
        val model = validModel(settings.backupChatModel) ?: return PaceResult.Failed("The backup chat model name isn't valid.")
        suspend fun call(jsonMode: Boolean) = NetworkGate.postJson(
            "${base(settings)}/chat/completions", auth(settings), chatBody(model, transcriptPrompt, jsonMode),
            readTimeoutMs = 300_000, host = host
        )
        val response = try {
            try {
                call(jsonMode = true)
            } catch (e: NetworkGate.HttpError) {
                // Some services don't support JSON mode; the prompt still asks for JSON.
                if (e.code == 400 || e.code == 422) call(jsonMode = false) else throw e
            }
        } catch (e: NetworkGate.HttpError) {
            return PaceResult.Failed(httpMessage(e.code, host))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return PaceResult.Failed("Couldn't reach $host (${e.javaClass.simpleName}).")
        }
        return parseChat(response, durationMillis, host)
    }

    /** Model ids the service offers (`GET /models`), sorted, for picking one in Settings. */
    suspend fun listModels(baseUrl: String, apiKey: String): kotlin.Result<List<String>> {
        val host = AiSettings.validBackupHost(baseUrl) ?: return kotlin.Result.failure(IllegalArgumentException("Enter a valid https base URL first."))
        if (apiKey.isBlank()) return kotlin.Result.failure(IllegalArgumentException("Enter the API key first."))
        return try {
            val r = NetworkGate.request(
                "GET", baseUrl.trim().trimEnd('/') + "/models",
                mapOf("Authorization" to "Bearer ${apiKey.trim()}"), host = host
            )
            kotlin.Result.success(parseModels(r.body))
        } catch (e: NetworkGate.HttpError) {
            kotlin.Result.failure(IllegalStateException(httpMessage(e.code, host)))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            kotlin.Result.failure(IllegalStateException("Couldn't reach $host (${e.javaClass.simpleName})."))
        }
    }

    internal fun parseModels(body: String): List<String> {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
        val data = (root["data"] as? JsonArray) ?: (root["models"] as? JsonArray) ?: return emptyList()
        return data.mapNotNull { ((it as? JsonObject)?.get("id") as? JsonPrimitive)?.content }
            .filter { validModel(it) != null }.distinct().sorted()
    }

    internal fun parseTranscription(body: String, durationMillis: Long): TranscribeResult {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return TranscribeResult.Failed("The backup transcript wasn't readable.")
        val segs = (root["segments"] as? JsonArray)?.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val start = (o["start"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
            val end = (o["end"] as? JsonPrimitive)?.doubleOrNull ?: start
            val text = (o["text"] as? JsonPrimitive)?.content?.trim().orEmpty()
            if (text.isEmpty()) return@mapNotNull null
            val s = (start * 1000).toLong().coerceIn(0, durationMillis)
            TranscriptSegment(s, (end * 1000).toLong().coerceIn(s + 1, maxOf(durationMillis, s + 1)), text)
        }?.sortedBy { it.startMillis }.orEmpty()
        if (segs.isNotEmpty()) return TranscribeResult.Segments(segs)
        val text = (root["text"] as? JsonPrimitive)?.content?.trim().orEmpty()
        if (text.isEmpty()) return TranscribeResult.Failed("The backup service heard no speech.")
        val pieces = text.split(Regex("(?<=[.!?])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
        return TranscribeResult.TextOnly(pieces)
    }

    internal fun parseChat(body: String, durationMillis: Long, host: String): PaceResult {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return PaceResult.Failed("$host's answer wasn't readable.")
        val choice = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
            ?: return PaceResult.Failed("$host returned no answer.")
        val content = ((choice["message"] as? JsonObject)?.get("content") as? JsonPrimitive)?.content.orEmpty()
        val segments = AiPacePlan.parse(content, durationMillis)
        if (segments.isEmpty()) {
            val finish = (choice["finish_reason"] as? JsonPrimitive)?.content
            return PaceResult.Failed(
                if (finish == "content_filter") "$host declined this transcript." else "$host didn't return a usable pace plan."
            )
        }
        return PaceResult.Ok(segments)
    }

    private fun chatBody(model: String, prompt: String, jsonMode: Boolean): String = buildJsonObject {
        put("model", model)
        put("temperature", 0.2)
        put("messages", buildJsonArray {
            add(buildJsonObject { put("role", "system"); put("content", GeminiPaceClient.SYSTEM_PROMPT + "\n\n" + JSON_SHAPE) })
            add(buildJsonObject { put("role", "user"); put("content", prompt) })
        })
        if (jsonMode) putJsonObject("response_format") { put("type", "json_object") }
    }.toString()

    private fun base(settings: AiSettings) = settings.backupBaseUrl.trim().trimEnd('/')
    private fun auth(settings: AiSettings) = mapOf("Authorization" to "Bearer ${settings.backupApiKey.trim()}")

    companion object {
        private val MODEL = Regex("[A-Za-z0-9._:/-]{1,100}")
        fun validModel(name: String): String? = name.trim().takeIf { it.matches(MODEL) }

        internal fun httpMessage(code: Int, host: String) = when (code) {
            400, 422 -> "$host rejected the request (check the model name)."
            401, 403 -> "$host refused the API key."
            404 -> "$host doesn't have that model or address (check the base URL)."
            413 -> "The audio was too large for $host."
            429 -> "$host's rate limit was hit. Try again in a minute."
            else -> "$host returned HTTP $code."
        }

        private const val JSON_SHAPE = "Answer with one JSON object only, shaped like " +
            "{\"segments\":[{\"start_ms\":0,\"end_ms\":30000,\"phase\":\"build\",\"intensity\":0.4,\"note\":\"slow tease\"}]}."
    }
}
