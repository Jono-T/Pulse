package com.example.security

import android.content.Context
import android.net.Uri
import com.example.engine.AudioAnalysisRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Saved track analyses (transcript and Gemini pace plan), so the same file isn't transcribed
 * or sent to Gemini again. Each record is AES-GCM encrypted under a key derived from the vault
 * master key and kept in no-backup storage. A track is recognised by its content, not its name
 * or location: the file name on disk is a keyed hash (HMAC) of the audio's SHA-256, so it
 * reveals nothing about the track without the vault key. Erased by "Reset vault".
 */
class AudioAnalysisCache(private val context: Context, private val keySession: KeyHierarchySession) {

    data class Entry(val id: String, val record: AudioAnalysisRecord)

    private val json = Json { ignoreUnknownKeys = true }
    private val dir get() = File(context.noBackupFilesDir, DIR_NAME)

    /** Content fingerprint for [uri]: a keyed hash of the whole file. Reads the file once. */
    suspend fun fingerprint(uri: Uri): String = withContext(Dispatchers.IO) {
        val sha = MessageDigest.getInstance("SHA-256")
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buf)
                if (n < 0) break
                sha.update(buf, 0, n)
            }
        } ?: throw java.io.IOException("Couldn't open the audio file.")
        val digest = sha.digest()
        withKeys { idKey, _ ->
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(idKey, "HmacSHA256"))
            mac.doFinal(digest).take(20).joinToString("") { "%02x".format(it) }
        }
    }

    suspend fun load(id: String): AudioAnalysisRecord? = withContext(Dispatchers.IO) {
        val f = fileFor(id) ?: return@withContext null
        if (!f.exists() || !keySession.isUnlocked) return@withContext null
        runCatching { decrypt(id, f.readBytes()) }.getOrNull()?.takeIf { it.version == AudioAnalysisRecord.VERSION }
    }

    suspend fun save(id: String, record: AudioAnalysisRecord) = withContext(Dispatchers.IO) {
        val f = fileFor(id) ?: return@withContext
        dir.mkdirs()
        val plain = json.encodeToString(AudioAnalysisRecord.serializer(), record).toByteArray(Charsets.UTF_8)
        try {
            val blob = withKeys { _, encKey ->
                val (iv, ct) = CryptoPrimitives.aesGcmEncrypt(encKey, plain, aad(id))
                iv + ct
            }
            val tmp = File(dir, "$id.tmp")
            tmp.writeBytes(blob)
            if (!tmp.renameTo(f)) {
                f.writeBytes(blob)
                tmp.delete()
            }
        } finally {
            plain.fill(0)
        }
    }

    /** Every saved analysis, newest first. */
    suspend fun list(): List<Entry> = withContext(Dispatchers.IO) {
        if (!keySession.isUnlocked) return@withContext emptyList()
        val files = dir.listFiles { f -> f.name.endsWith(SUFFIX) } ?: return@withContext emptyList()
        files.mapNotNull { f ->
            val id = f.name.removeSuffix(SUFFIX)
            if (!id.matches(ID)) return@mapNotNull null
            runCatching { decrypt(id, f.readBytes()) }.getOrNull()?.let { Entry(id, it) }
        }.sortedByDescending { it.record.savedAtMillis }
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        fileFor(id)?.delete()
        Unit
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        dir.deleteRecursively()
        Unit
    }

    private fun decrypt(id: String, blob: ByteArray): AudioAnalysisRecord {
        require(blob.size > 12)
        val plain = withKeys { _, encKey ->
            CryptoPrimitives.aesGcmDecrypt(encKey, blob.copyOfRange(0, 12), blob.copyOfRange(12, blob.size), aad(id))
        }
        try {
            return json.decodeFromString(AudioAnalysisRecord.serializer(), plain.toString(Charsets.UTF_8))
        } finally {
            plain.fill(0)
        }
    }

    private inline fun <T> withKeys(block: (idKey: ByteArray, encKey: ByteArray) -> T): T {
        val root = keySession.deriveAppSecretsKeyCopy()
        val idKey = CryptoPrimitives.hkdfSha256(root, SALT, "id".toByteArray())
        val encKey = CryptoPrimitives.hkdfSha256(root, SALT, "enc".toByteArray())
        root.fill(0)
        try {
            return block(idKey, encKey)
        } finally {
            idKey.fill(0)
            encKey.fill(0)
        }
    }

    private fun fileFor(id: String): File? = if (id.matches(ID)) File(dir, id + SUFFIX) else null
    private fun aad(id: String) = "pulse-audio-cache-v1:$id".toByteArray(Charsets.US_ASCII)

    companion object {
        const val DIR_NAME = "audio_analysis"
        private const val SUFFIX = ".enc"
        private val ID = Regex("[0-9a-f]{40}")
        private val SALT = "pulse-audio-cache-v1".toByteArray(Charsets.US_ASCII)
    }
}
