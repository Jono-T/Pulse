package com.example.media

import com.example.security.CryptoPrimitives
import java.io.File

/**
 * Pure envelope format for the photo vault (no Android types, unit-tested on the JVM).
 *
 * Each photo has its own random 256-bit `photoDataKey`. The full image (long edge <= 2048 px)
 * and its ~256 px thumbnail are each sealed with AES-256-GCM under that key, bound by AAD to
 * `entryId:photoId` (`:thumb` for the thumbnail) so files can't be swapped between entries.
 * The data key itself is wrapped by the vault's `photoWrapKey` and stored only in the database
 * row: deleting the row crypto-shreds the photo.
 *
 * Blob layout everywhere: `iv(12) || ciphertext || tag(16)`.
 */
object PhotoCrypto {
    private const val IV_BYTES = 12
    private const val TAG_BYTES = 16
    const val DATA_KEY_BYTES = 32

    fun fullAad(entryId: String, photoId: String): ByteArray = "$entryId:$photoId".toByteArray(Charsets.UTF_8)
    fun thumbAad(entryId: String, photoId: String): ByteArray = "$entryId:$photoId:thumb".toByteArray(Charsets.UTF_8)

    fun newDataKey(): ByteArray = CryptoPrimitives.randomBytes(DATA_KEY_BYTES)

    fun seal(key: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray {
        val (iv, ct) = CryptoPrimitives.aesGcmEncrypt(key, plaintext, aad)
        return iv + ct
    }

    /** Returns null for a wrong key/AAD, truncated or tampered blob. */
    fun open(key: ByteArray, blob: ByteArray, aad: ByteArray): ByteArray? {
        if (blob.size < IV_BYTES + TAG_BYTES) return null
        return try {
            CryptoPrimitives.aesGcmDecrypt(
                key,
                blob.copyOfRange(0, IV_BYTES),
                blob.copyOfRange(IV_BYTES, blob.size),
                aad
            )
        } catch (_: Exception) {
            null
        }
    }

    fun wrapDataKey(photoWrapKey: ByteArray, dataKey: ByteArray, entryId: String, photoId: String): ByteArray =
        seal(photoWrapKey, dataKey, fullAad(entryId, photoId))

    fun unwrapDataKey(photoWrapKey: ByteArray, wrapped: ByteArray, entryId: String, photoId: String): ByteArray? =
        open(photoWrapKey, wrapped, fullAad(entryId, photoId))?.takeIf { it.size == DATA_KEY_BYTES }

    /** Write-then-rename so a crash never leaves a half-written ciphertext under the final name. */
    fun writeAtomically(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, ".${target.name}.tmp")
        tmp.outputStream().use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        if (!tmp.renameTo(target)) {
            tmp.delete()
            throw java.io.IOException("Could not commit ${target.name}")
        }
    }
}
