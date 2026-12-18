package com.example.ai

import com.example.engine.GeminiTranscript
import com.example.engine.TranscriptSegment
import com.example.security.AiSettings
import com.example.security.NetworkGate
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File

/**
 * Has Gemini transcribe a track when the phone can't (or when the user chose "always Gemini").
 * Pulse re-encodes the audio to small 16 kHz mono AAC first, so the original file and its name
 * are never sent. The upload goes through the Gemini Files API on the same host as every other
 * request, and the uploaded copy is deleted from Google's side as soon as the transcript is back.
 */
class GeminiTranscriber {

    sealed interface Result {
        data class Ok(val segments: List<TranscriptSegment>) : Result
        data class Blocked(val reason: String) : Result
        data class Failed(val reason: String) : Result
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val base = "https://${NetworkGate.ALLOWED_HOST}"

    suspend fun transcribe(
        settings: AiSettings,
        audio: File,
        mime: String,
        durationMillis: Long,
        onStatus: (String, Float?) -> Unit
    ): Result {
        if (!settings.isUsable || settings.transcribeMode == AiSettings.TRANSCRIBE_PHONE) {
            return Result.Failed("Sending audio to Gemini is off.")
        }
        val model = GeminiPaceClient.validModel(settings) ?: return Result.Failed("That model name isn't valid.")
        val auth = mapOf("x-goog-api-key" to settings.apiKey.trim())
        var fileName: String? = null
        try {
            onStatus("Uploading audio to Gemini…", 0f)
            val start = NetworkGate.request(
                "POST", "$base/upload/v1beta/files",
                auth + mapOf(
                    "X-Goog-Upload-Protocol" to "resumable",
                    "X-Goog-Upload-Command" to "start",
                    "X-Goog-Upload-Header-Content-Length" to audio.length().toString(),
                    "X-Goog-Upload-Header-Content-Type" to mime
                ),
                """{"file":{"display_name":"pulse-audio"}}""".toByteArray(), "application/json"
            )
            val uploadUrl = start.header("X-Goog-Upload-URL") ?: return Result.Failed("Gemini didn't accept the upload.")
            val uploaded = NetworkGate.uploadFile(
                uploadUrl,
                auth + mapOf("X-Goog-Upload-Offset" to "0", "X-Goog-Upload-Command" to "upload, finalize"),
                audio
            ) { p -> onStatus("Uploading audio to Gemini…", p) }
            val fileObj = runCatching { json.parseToJsonElement(uploaded.body).jsonObject["file"]!!.jsonObject }.getOrNull()
                ?: return Result.Failed("Gemini's upload reply wasn't readable.")
            val name = (fileObj["name"] as? JsonPrimitive)?.content?.takeIf { it.matches(FILE_NAME) }
                ?: return Result.Failed("Gemini's upload reply wasn't readable.")
            fileName = name
            var uri = (fileObj["uri"] as? JsonPrimitive)?.content
            var state = (fileObj["state"] as? JsonPrimitive)?.content

            // Audio is usually ready at once; wait up to about a minute if it's still processing.
            var waited = 0
            while (state == "PROCESSING" && waited < 60) {
                onStatus("Gemini is preparing the audio…", null)
                delay(2_000)
                waited += 2
                val f = runCatching { json.parseToJsonElement(NetworkGate.request("GET", "$base/v1beta/$name", auth).body).jsonObject }.getOrNull()
                state = (f?.get("state") as? JsonPrimitive)?.content
                uri = (f?.get("uri") as? JsonPrimitive)?.content ?: uri
            }
            if (state == "FAILED") return Result.Failed("Gemini couldn't process the audio.")
            val fileUri = uri ?: return Result.Failed("Gemini's upload reply wasn't readable.")

            onStatus("Gemini is transcribing…", null)
            val response = NetworkGate.postJson(
                "$base/v1beta/models/$model:generateContent", auth,
                requestBody(fileUri, mime, durationMillis), readTimeoutMs = 600_000
            )
            return parseResponse(response, durationMillis)
        } catch (e: NetworkGate.HttpError) {
            return Result.Failed(GeminiPaceClient.httpErrorMessage(e.code, model))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.Failed("Couldn't reach Gemini (${e.javaClass.simpleName}).")
        } finally {
            fileName?.let { n ->
                // Best effort: Google also deletes uploads after 48 hours.
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    runCatching { NetworkGate.request("DELETE", "$base/v1beta/$n", auth) }
                }
            }
        }
    }

    internal fun parseResponse(response: String, durationMillis: Long): Result {
        val root = runCatching { json.parseToJsonElement(response).jsonObject }.getOrElse {
            return Result.Failed("Gemini's transcript wasn't readable.")
        }
        (root["promptFeedback"] as? JsonObject)?.get("blockReason")?.let {
            return Result.Blocked("Gemini declined to transcribe this (${it.jsonPrimitive.content.lowercase()}).")
        }
        val candidate = (root["candidates"] as? JsonArray)?.firstOrNull()?.jsonObject
            ?: return Result.Blocked("Gemini returned no transcript.")
        val finish = (candidate["finishReason"] as? JsonPrimitive)?.content
        val text = (candidate["content"] as? JsonObject)?.get("parts")?.jsonArray
            ?.mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.content }
            ?.joinToString("") ?: ""
        if (text.isBlank()) {
            return Result.Blocked("Gemini declined to transcribe this (${finish?.lowercase() ?: "no reason given"}).")
        }
        val segments = GeminiTranscript.parse(text, durationMillis)
        if (segments.isEmpty()) {
            return if (finish == "MAX_TOKENS") Result.Failed("The transcript was too long for Gemini's reply.")
            else Result.Failed("Gemini heard no speech in this track.")
        }
        return Result.Ok(segments)
    }

    private fun requestBody(fileUri: String, mime: String, durationMillis: Long): String = buildJsonObject {
        putJsonArray("contents") {
            add(buildJsonObject {
                put("role", "user")
                putJsonArray("parts") {
                    add(buildJsonObject {
                        putJsonObject("file_data") { put("mime_type", mime); put("file_uri", fileUri) }
                    })
                    add(buildJsonObject { put("text", prompt(durationMillis)) })
                }
            })
        }
        putJsonObject("generationConfig") {
            put("responseMimeType", "application/json")
            put("temperature", 0.0)
            put("maxOutputTokens", 65_536)
            put("responseJsonSchema", RESPONSE_SCHEMA)
        }
        put("safetySettings", GeminiPaceClient.safetyOff())
    }.toString()

    companion object {
        private val FILE_NAME = Regex("files/[A-Za-z0-9_-]{1,100}")

        private fun prompt(durationMillis: Long) = """
            Transcribe the speech in this audio, which the user chose for a private adult training app.
            The track is ${durationMillis / 1000} seconds long. Return every spoken line in order as a
            segment with its start and end time in seconds from the start of the audio, measured from
            the audio itself. Keep each segment to one sentence or phrase (roughly 2 to 12 seconds).
            Write the words as spoken, without descriptions of sounds. Return only the JSON.
        """.trimIndent()

        private val RESPONSE_SCHEMA = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("segments") {
                    put("type", "array")
                    putJsonObject("items") {
                        put("type", "object")
                        putJsonObject("properties") {
                            putJsonObject("start_sec") { put("type", "number") }
                            putJsonObject("end_sec") { put("type", "number") }
                            putJsonObject("text") { put("type", "string") }
                        }
                        put("required", buildJsonArray { listOf("start_sec", "end_sec", "text").forEach { add(JsonPrimitive(it)) } })
                    }
                }
            }
            put("required", buildJsonArray { add(JsonPrimitive("segments")) })
        }
    }
}
