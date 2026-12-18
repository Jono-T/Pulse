package com.example.ai

import com.example.engine.AiPacePlan
import com.example.engine.AiPaceSegment
import com.example.security.AiSettings
import com.example.security.NetworkGate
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

/**
 * Asks Gemini to read a timestamped transcript and lay out a pace timeline that follows the
 * scene and what the speaker is asking for. Only the transcript text and the coarse voice
 * reading are sent; never file names or anything from the vault. (Audio is sent only by
 * [GeminiTranscriber], and only when the user's transcription setting allows it.)
 */
class GeminiPaceClient {

    sealed interface Result {
        data class Ok(val segments: List<AiPaceSegment>) : Result
        data class Blocked(val reason: String) : Result
        data class Failed(val reason: String) : Result
    }

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun planPace(settings: AiSettings, transcriptPrompt: String, durationMillis: Long): Result {
        if (!settings.isUsable) return Result.Failed("Online analysis is off.")
        val model = validModel(settings) ?: return Result.Failed("That model name isn't valid.")
        val url = "https://${NetworkGate.ALLOWED_HOST}/v1beta/models/$model:generateContent"
        val body = requestBody(transcriptPrompt)
        val response = try {
            NetworkGate.postJson(url, mapOf("x-goog-api-key" to settings.apiKey.trim()), body)
        } catch (e: NetworkGate.HttpError) {
            return Result.Failed(httpErrorMessage(e.code, model))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.Failed("Couldn't reach Gemini (${e.javaClass.simpleName}).")
        }
        return parseResponse(response, durationMillis)
    }

    internal fun parseResponse(response: String, durationMillis: Long): Result {
        val root = runCatching { json.parseToJsonElement(response).jsonObject }.getOrElse {
            return Result.Failed("Gemini's answer wasn't readable.")
        }
        (root["promptFeedback"] as? JsonObject)?.get("blockReason")?.let {
            return Result.Blocked("Gemini declined this transcript (${it.jsonPrimitive.content.lowercase()}).")
        }
        val candidate = (root["candidates"] as? JsonArray)?.firstOrNull()?.jsonObject
            ?: return Result.Blocked("Gemini returned no answer for this transcript.")
        val finish = (candidate["finishReason"] as? JsonPrimitive)?.content
        val text = (candidate["content"] as? JsonObject)?.get("parts")?.jsonArray
            ?.mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.content }
            ?.joinToString("") ?: ""
        if (text.isBlank()) {
            return Result.Blocked("Gemini declined this transcript (${finish?.lowercase() ?: "no reason given"}).")
        }
        val segments = AiPacePlan.parse(text, durationMillis)
        if (segments.isEmpty()) return Result.Failed("Gemini's pace plan was empty.")
        return Result.Ok(segments)
    }

    private fun requestBody(transcriptPrompt: String): String {
        val obj = buildJsonObject {
            putJsonObject("systemInstruction") {
                putJsonArray("parts") { add(buildJsonObject { put("text", SYSTEM_PROMPT) }) }
            }
            putJsonArray("contents") {
                add(buildJsonObject {
                    put("role", "user")
                    putJsonArray("parts") { add(buildJsonObject { put("text", transcriptPrompt) }) }
                })
            }
            putJsonObject("generationConfig") {
                put("responseMimeType", "application/json")
                put("temperature", 0.2)
                put("responseJsonSchema", RESPONSE_SCHEMA)
            }
            put("safetySettings", safetyOff())
        }
        return obj.toString()
    }

    companion object {
        internal fun validModel(settings: AiSettings): String? =
            settings.model.trim().removePrefix("models/").takeIf { it.matches(Regex("[A-Za-z0-9._-]{1,80}")) }

        internal fun httpErrorMessage(code: Int, model: String): String = when (code) {
            400 -> "Gemini rejected the request (check the model name)."
            401, 403 -> "Gemini refused the API key."
            404 -> "Gemini doesn't know the model \"$model\"."
            413 -> "The audio was too large for Gemini."
            429 -> "Gemini's rate limit was hit. Try again in a minute."
            else -> "Gemini returned HTTP $code."
        }

        internal fun safetyOff() = buildJsonArray {
            listOf(
                "HARM_CATEGORY_HARASSMENT", "HARM_CATEGORY_HATE_SPEECH",
                "HARM_CATEGORY_SEXUALLY_EXPLICIT", "HARM_CATEGORY_DANGEROUS_CONTENT"
            ).forEach { cat ->
                add(buildJsonObject { put("category", cat); put("threshold", "BLOCK_NONE") })
            }
        }

        internal val SYSTEM_PROMPT = """
            You plan the pace for a private stamina and arousal-control training app for consenting adults.
            You get a timestamped transcript of a spoken audio track the user chose, plus how intense the
            speaker's delivery sounds in each part. Lay out a pace timeline covering the whole track.

            Follow the meaning, not just keywords: the scene, what the speaker is asking the listener to
            do, build-ups, teasing, slowing down, instructions to stop or hold, countdowns and the most
            intense moments. Map them to:
            - phase "build": keep going; intensity 0 (very slow, gentle) to 1 (fastest, most intense)
            - phase "rest": the speaker says to stop, let go or take a break
            - phase "hold": hold still at the edge or stay right there
            Change pace where the meaning changes, usually every 10 to 60 seconds; segments must not overlap
            and should together cover 0 to the track length. Keep each note neutral and under 8 words
            (for example "slow tease", "told to stop", "countdown to the edge"). Return only the JSON.
        """.trimIndent()

        private val RESPONSE_SCHEMA = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("segments") {
                    put("type", "array")
                    putJsonObject("items") {
                        put("type", "object")
                        putJsonObject("properties") {
                            putJsonObject("start_ms") { put("type", "integer") }
                            putJsonObject("end_ms") { put("type", "integer") }
                            putJsonObject("phase") {
                                put("type", "string")
                                put("enum", buildJsonArray { add(JsonPrimitive("build")); add(JsonPrimitive("rest")); add(JsonPrimitive("hold")) })
                            }
                            putJsonObject("intensity") { put("type", "number") }
                            putJsonObject("note") { put("type", "string") }
                        }
                        put("required", buildJsonArray {
                            listOf("start_ms", "end_ms", "phase", "intensity", "note").forEach { add(JsonPrimitive(it)) }
                        })
                    }
                }
            }
            put("required", buildJsonArray { add(JsonPrimitive("segments")) })
        }
    }
}
