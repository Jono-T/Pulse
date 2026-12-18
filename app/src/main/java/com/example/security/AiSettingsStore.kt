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
    val model: String = DEFAULT_MODEL
) {
    val isUsable: Boolean get() = enabled && apiKey.isNotBlank() && model.isNotBlank()

    companion object {
        const val DEFAULT_MODEL = "gemini-flash-latest"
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
