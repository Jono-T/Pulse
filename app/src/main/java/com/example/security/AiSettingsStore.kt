package com.example.security

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** Opt-in online context analysis settings. Off unless the user turns it on. */
@Serializable
data class AiSettings(
    val enabled: Boolean = false,
    val apiKey: String = "",
    val model: String = DEFAULT_MODEL,
    /** Who transcribes: [TRANSCRIBE_AUTO], [TRANSCRIBE_GEMINI] or [TRANSCRIBE_PHONE]. */
    val transcribeMode: String = TRANSCRIBE_AUTO,
    /** Save each track's transcript and pace plan (encrypted) so it isn't analysed again. */
    val saveResults: Boolean = true,
    /** Backup service (OpenAI-compatible API) tried when Gemini refuses or fails. */
    val backupBaseUrl: String = "",
    val backupApiKey: String = "",
    /** Chat model for scene pacing; blank skips the backup for pacing. */
    val backupChatModel: String = "",
    /** Speech-to-text model (e.g. whisper-1); blank skips the backup for transcription. */
    val backupTranscribeModel: String = "",
    /** Deepgram speech-to-text (api.deepgram.com). */
    val deepgramApiKey: String = "",
    val deepgramModel: String = DEFAULT_DEEPGRAM_MODEL,
    /** Which service transcribes first: [PROVIDER_GEMINI], [PROVIDER_DEEPGRAM] or [PROVIDER_BACKUP]. */
    val transcribeProvider: String = PROVIDER_GEMINI,
    /** Which service plans the pace first: [PROVIDER_GEMINI] or [PROVIDER_BACKUP]. */
    val paceProvider: String = PROVIDER_GEMINI
) {
    /** Gemini is on and has a key. */
    val isUsable: Boolean get() = enabled && apiKey.isNotBlank() && model.isNotBlank()

    val backupHost: String? get() = backupBaseUrl.trim().takeIf { it.isNotEmpty() }?.let { validBackupHost(it) }
    private val backupReady: Boolean get() = enabled && backupApiKey.isNotBlank() && backupHost != null
    val backupChatUsable: Boolean get() = backupReady && backupChatModel.isNotBlank()
    val backupTranscribeUsable: Boolean get() = backupReady && backupTranscribeModel.isNotBlank()

    val deepgramUsable: Boolean get() = enabled && deepgramApiKey.isNotBlank() && deepgramModel.isNotBlank()

    /** Some online service can plan the pace from a transcript. */
    val canPlanOnline: Boolean get() = isUsable || backupChatUsable

    /** Some online service may receive the audio itself for transcription. */
    val mayUploadAudio: Boolean get() = transcribeMode != TRANSCRIBE_PHONE && transcriptionOrder.isNotEmpty()

    /** Transcription services to try, chosen one first, then any other that is set up. */
    val transcriptionOrder: List<String> get() {
        val ready = listOf(PROVIDER_GEMINI to isUsable, PROVIDER_DEEPGRAM to deepgramUsable, PROVIDER_BACKUP to backupTranscribeUsable)
            .filter { it.second }.map { it.first }
        return ready.sortedBy { if (it == transcribeProvider) 0 else 1 }
    }

    /** Pacing services to try, chosen one first. */
    val paceOrder: List<String> get() {
        val ready = listOf(PROVIDER_GEMINI to isUsable, PROVIDER_BACKUP to backupChatUsable).filter { it.second }.map { it.first }
        return ready.sortedBy { if (it == paceProvider) 0 else 1 }
    }

    companion object {
        const val DEFAULT_MODEL = "gemini-flash-latest"
        const val DEFAULT_DEEPGRAM_MODEL = "nova-3"
        const val PROVIDER_GEMINI = "gemini"
        const val PROVIDER_DEEPGRAM = "deepgram"
        const val PROVIDER_BACKUP = "backup"
        /** Phone first; Gemini transcribes only when the phone can't. */
        const val TRANSCRIBE_AUTO = "auto"
        /** Always let Gemini transcribe (skips the phone's recogniser). */
        const val TRANSCRIBE_GEMINI = "gemini"
        /** Never send audio; the phone transcribes or nothing does. */
        const val TRANSCRIBE_PHONE = "phone"

        /** The host of an https base URL with no credentials or custom port, or null. */
        fun validBackupHost(url: String): String? = runCatching {
            val u = java.net.URI(url.trim())
            val host = u.host?.lowercase()
            if (u.scheme != "https" || host.isNullOrBlank() || u.rawUserInfo != null ||
                (u.port != -1 && u.port != 443) || u.rawQuery != null || u.rawFragment != null
            ) null else host
        }.getOrNull()
    }
}

/**
 * Keeps [AiSettings] encrypted with AES-GCM under a key derived from the vault master key, in
 * no-backup storage. Readable only while the vault is unlocked; erased by "Reset vault".
 */
class AiSettingsStore(private val context: Context, private val keySession: KeyHierarchySession) {
    private val json = Json { ignoreUnknownKeys = true }
    private val file get() = File(context.noBackupFilesDir, FILE_NAME)

    suspend fun load(): AiSettings = withContext(Dispatchers.IO) {
        val f = file
        if (!f.exists() || !keySession.isUnlocked) return@withContext AiSettings()
        val key = keySession.deriveAppSecretsKeyCopy()
        try {
            val blob = f.readBytes()
            if (blob.size < 13) return@withContext AiSettings()
            val plain = CryptoPrimitives.aesGcmDecrypt(key, blob.copyOfRange(0, 12), blob.copyOfRange(12, blob.size), AAD)
            try {
                json.decodeFromString(AiSettings.serializer(), plain.toString(Charsets.UTF_8))
            } finally {
                plain.fill(0)
            }
        } catch (e: Exception) {
            AiSettings()
        } finally {
            key.fill(0)
        }
    }

    suspend fun save(settings: AiSettings) = withContext(Dispatchers.IO) {
        val key = keySession.deriveAppSecretsKeyCopy()
        val plain = json.encodeToString(AiSettings.serializer(), settings.copy(apiKey = settings.apiKey.trim(), model = settings.model.trim()))
            .toByteArray(Charsets.UTF_8)
        try {
            val (iv, ct) = CryptoPrimitives.aesGcmEncrypt(key, plain, AAD)
            val tmp = File(context.noBackupFilesDir, "$FILE_NAME.tmp")
            tmp.writeBytes(iv + ct)
            if (!tmp.renameTo(file)) {
                file.writeBytes(iv + ct)
                tmp.delete()
            }
        } finally {
            plain.fill(0)
            key.fill(0)
        }
    }

    companion object {
        const val FILE_NAME = "ai_settings.enc"
        private val AAD = "pulse-ai-settings-v1".toByteArray(Charsets.US_ASCII)
    }
}
