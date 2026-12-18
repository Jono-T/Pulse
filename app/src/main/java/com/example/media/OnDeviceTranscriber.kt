package com.example.media

import android.content.Context
import android.net.Uri
import android.os.Build
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.audio.AudioSource
import com.google.mlkit.genai.speechrecognition.SpeechRecognition
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerResponse
import com.google.mlkit.genai.speechrecognition.speechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.speechRecognizerRequest
import kotlinx.coroutines.flow.collect
import java.util.Locale

/**
 * Transcribes a user-picked audio file on the device with ML Kit GenAI Speech Recognition
 * (Basic mode runs on API 31+, Advanced on newer Pixels). The audio never leaves the phone;
 * the recogniser runs inside Google Play services / AICore.
 *
 * Returns the transcript as pieces in spoken order. Timing is added afterwards by
 * [com.example.engine.SpeechCues.alignToVoiced], because word timing isn't offered for files.
 */
class OnDeviceTranscriber(private val context: Context) {

    sealed interface Result {
        data class Ok(val pieces: List<String>) : Result
        data class Unavailable(val reason: String) : Result
        data class Failed(val reason: String) : Result
    }

    suspend fun transcribe(uri: Uri, onStatus: (String) -> Unit = {}): Result {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return Result.Unavailable("On-device transcription needs Android 12 or later.")
        }
        val recognizer = runCatching {
            SpeechRecognition.getClient(speechRecognizerOptions {
                locale = Locale.US
                preferredMode = SpeechRecognizerOptions.Mode.MODE_ADVANCED
            })
        }.getOrElse { return Result.Unavailable("Speech recognition isn't available on this phone.") }

        try {
            when (runCatching { recognizer.checkStatus() }.getOrDefault(FeatureStatus.UNAVAILABLE)) {
                FeatureStatus.UNAVAILABLE ->
                    return Result.Unavailable("Speech recognition isn't available on this phone.")
                FeatureStatus.DOWNLOADABLE, FeatureStatus.DOWNLOADING -> {
                    onStatus("Downloading the speech model (Google Play services)…")
                    var failure: String? = null
                    recognizer.download().collect { st ->
                        if (st is DownloadStatus.DownloadFailed) failure = st.e.message ?: "download failed"
                    }
                    failure?.let { return Result.Unavailable("Couldn't get the speech model: $it") }
                }
                else -> Unit
            }

            onStatus("Transcribing on the phone…")
            val source = AudioSource.fromUri(context, uri)
            val pieces = ArrayList<String>()
            var error: String? = null
            try {
                recognizer.startRecognition(speechRecognizerRequest { audioSource = source }).collect { r ->
                    when (r) {
                        is SpeechRecognizerResponse.FinalTextResponse -> if (r.text.isNotBlank()) pieces += r.text
                        is SpeechRecognizerResponse.ErrorResponse -> error = r.e.message ?: "recognition error"
                        else -> Unit
                    }
                }
            } finally {
                runCatching { source.close() }
            }
            if (pieces.isEmpty() && error != null) return Result.Failed(error!!)
            return Result.Ok(pieces)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.Failed(e.message ?: e.javaClass.simpleName)
        } finally {
            runCatching { recognizer.close() }
        }
    }
}
