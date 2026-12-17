package com.example.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.example.data.PhotoAttachmentEntity
import com.example.security.CryptoPrimitives
import com.example.security.KeyHierarchySession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

class PhotoVaultManager(
    private val context: android.content.Context,
    private val keySession: KeyHierarchySession
) {
    private val vaultDir: File
        get() = File(context.filesDir, "vault_photos").apply { mkdirs() }

    private val bitmapCache = object : LruCache<String, ImageBitmap>(16 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int {
            return ((value.width * value.height * 4) / 1024).coerceAtLeast(1)
        }
    }

    init {
        keySession.registerLockCallback {
            bitmapCache.evictAll()
        }
    }

    fun clearMemoryCache() {
        bitmapCache.evictAll()
    }

    fun hasEncryptedFiles(photo: PhotoAttachmentEntity): Boolean =
        File(vaultDir, photo.encryptedFileName).exists() &&
            File(vaultDir, photo.encryptedThumbName).exists()

    suspend fun ingestFromUri(entryId: String, uri: Uri): PhotoAttachmentEntity = withContext(Dispatchers.IO) {
        val rawBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("Unable to read selected image")
        try {
            ingestRawImageBytes(entryId, rawBytes)
        } finally {
            rawBytes.fill(0)
        }
    }

    suspend fun ingestRawImageBytes(
        entryId: String,
        rawBytes: ByteArray,
        overridePhotoId: String? = null,
        createdAtMillis: Long? = null
    ): PhotoAttachmentEntity =
        withContext(Dispatchers.IO) {
            val orientation = runCatching {
                ExifInterface(ByteArrayInputStream(rawBytes))
                    .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, boundsOpts)
            val srcW = boundsOpts.outWidth.coerceAtLeast(1)
            val srcH = boundsOpts.outHeight.coerceAtLeast(1)

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(srcW, srcH, 2048, 2048)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
                ?: throw IllegalArgumentException("Unsupported or malformed image")

            val oriented = applyOrientation(decoded, orientation)
            if (oriented !== decoded) decoded.recycle()

            val fullBitmap = scaleDownIfNeeded(oriented, 2048)
            if (fullBitmap !== oriented) oriented.recycle()

            val fullOut = ByteArrayOutputStream()
            fullBitmap.compress(Bitmap.CompressFormat.JPEG, 88, fullOut)
            val cleanFullBytes = fullOut.toByteArray()
            val finalW = fullBitmap.width
            val finalH = fullBitmap.height

            val thumbBitmap = scaleDownIfNeeded(fullBitmap, 256)
            val thumbOut = ByteArrayOutputStream()
            thumbBitmap.compress(Bitmap.CompressFormat.JPEG, 80, thumbOut)
            val cleanThumbBytes = thumbOut.toByteArray()
            if (thumbBitmap !== fullBitmap) thumbBitmap.recycle()
            fullBitmap.recycle()

            val photoId = overridePhotoId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
            val fullFileName = "$photoId.enc"
            val thumbFileName = "thumb_$photoId.enc"

            val photoDataKey = CryptoPrimitives.randomBytes(32)
            val wrapKey = keySession.derivePhotoWrapKeyCopy()
            try {
                val fullAad = "$entryId:$photoId".toByteArray()
                val thumbAad = "$entryId:$photoId:thumb".toByteArray()

                val (fIv, fCt) = CryptoPrimitives.aesGcmEncrypt(photoDataKey, cleanFullBytes, fullAad)
                File(vaultDir, fullFileName).writeBytes(fIv + fCt)

                val (tIv, tCt) = CryptoPrimitives.aesGcmEncrypt(photoDataKey, cleanThumbBytes, thumbAad)
                File(vaultDir, thumbFileName).writeBytes(tIv + tCt)

                val (wIv, wCt) = CryptoPrimitives.aesGcmEncrypt(wrapKey, photoDataKey, fullAad)

                PhotoAttachmentEntity(
                    id = photoId,
                    entryId = entryId,
                    encryptedFileName = fullFileName,
                    encryptedThumbName = thumbFileName,
                    wrappedDataKey = wIv + wCt,
                    mimeType = "image/jpeg",
                    width = finalW,
                    height = finalH,
                    createdAt = createdAtMillis ?: System.currentTimeMillis()
                )
            } finally {
                photoDataKey.fill(0)
                wrapKey.fill(0)
                cleanFullBytes.fill(0)
                cleanThumbBytes.fill(0)
            }
        }

    suspend fun loadThumbnail(
        photoId: String,
        entryId: String,
        thumbFileName: String,
        wrappedDataKey: ByteArray
    ): ImageBitmap? = withContext(Dispatchers.IO) {
        val cacheKey = "t:$photoId"
        bitmapCache.get(cacheKey)?.let { return@withContext it }

        val file = File(vaultDir, thumbFileName)
        if (!file.exists()) return@withContext null

        val photoKey = unwrapPhotoKey(entryId, photoId, wrappedDataKey) ?: return@withContext null
        try {
            val blob = file.readBytes()
            if (blob.size < 13) return@withContext null
            val iv = blob.copyOfRange(0, 12)
            val ct = blob.copyOfRange(12, blob.size)
            val plain = CryptoPrimitives.aesGcmDecrypt(photoKey, iv, ct, "$entryId:$photoId:thumb".toByteArray())
            try {
                val bmp = BitmapFactory.decodeByteArray(plain, 0, plain.size) ?: return@withContext null
                val img = bmp.asImageBitmap()
                bitmapCache.put(cacheKey, img)
                img
            } finally {
                plain.fill(0)
            }
        } catch (_: Exception) {
            null
        } finally {
            photoKey.fill(0)
        }
    }

    suspend fun loadFullImage(photo: PhotoAttachmentEntity): ImageBitmap? = withContext(Dispatchers.IO) {
        val cacheKey = "f:${photo.id}"
        bitmapCache.get(cacheKey)?.let { return@withContext it }

        val plain = decryptFullImageBytes(photo) ?: return@withContext null
        try {
            val opts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(photo.width, photo.height, 1440, 1440)
            }
            val bmp = BitmapFactory.decodeByteArray(plain, 0, plain.size, opts) ?: return@withContext null
            val img = bmp.asImageBitmap()
            bitmapCache.put(cacheKey, img)
            img
        } finally {
            plain.fill(0)
        }
    }

    suspend fun decryptFullImageBytes(photo: PhotoAttachmentEntity): ByteArray? = withContext(Dispatchers.IO) {
        val file = File(vaultDir, photo.encryptedFileName)
        if (!file.exists()) return@withContext null
        val photoKey = unwrapPhotoKey(photo.entryId, photo.id, photo.wrappedDataKey) ?: return@withContext null
        try {
            val blob = file.readBytes()
            if (blob.size < 13) return@withContext null
            val iv = blob.copyOfRange(0, 12)
            val ct = blob.copyOfRange(12, blob.size)
            CryptoPrimitives.aesGcmDecrypt(photoKey, iv, ct, "${photo.entryId}:${photo.id}".toByteArray())
        } catch (_: Exception) {
            null
        } finally {
            photoKey.fill(0)
        }
    }

    suspend fun rewrapAllPhotosForMasterRotation(
        photos: List<PhotoAttachmentEntity>,
        oldMasterKey: ByteArray,
        newMasterKey: ByteArray
    ): List<PhotoAttachmentEntity> = withContext(Dispatchers.IO) {
        val oldWrap = CryptoPrimitives.hkdfSha256(oldMasterKey, "pulse-photo-wrap-salt".toByteArray(), "pulse-photo-wrap-v1".toByteArray(), 32)
        val newWrap = CryptoPrimitives.hkdfSha256(newMasterKey, "pulse-photo-wrap-salt".toByteArray(), "pulse-photo-wrap-v1".toByteArray(), 32)
        try {
            photos.map { p ->
                if (p.wrappedDataKey.size < 13) return@map p
                val aad = "${p.entryId}:${p.id}".toByteArray()
                val iv = p.wrappedDataKey.copyOfRange(0, 12)
                val ct = p.wrappedDataKey.copyOfRange(12, p.wrappedDataKey.size)
                val dataKey = CryptoPrimitives.aesGcmDecrypt(oldWrap, iv, ct, aad)
                try {
                    val (nIv, nCt) = CryptoPrimitives.aesGcmEncrypt(newWrap, dataKey, aad)
                    p.copy(wrappedDataKey = nIv + nCt)
                } finally {
                    dataKey.fill(0)
                }
            }
        } finally {
            oldWrap.fill(0)
            newWrap.fill(0)
        }
    }

    fun deleteEncryptedFiles(photo: PhotoAttachmentEntity) {
        bitmapCache.remove("t:${photo.id}")
        bitmapCache.remove("f:${photo.id}")
        runCatching { File(vaultDir, photo.encryptedFileName).delete() }
        runCatching { File(vaultDir, photo.encryptedThumbName).delete() }
    }

    private fun unwrapPhotoKey(entryId: String, photoId: String, wrapped: ByteArray): ByteArray? {
        if (wrapped.size < 13) return null
        val wrapKey = keySession.derivePhotoWrapKeyCopy()
        return try {
            val iv = wrapped.copyOfRange(0, 12)
            val ct = wrapped.copyOfRange(12, wrapped.size)
            CryptoPrimitives.aesGcmDecrypt(wrapKey, iv, ct, "$entryId:$photoId".toByteArray())
        } catch (_: Exception) {
            null
        } finally {
            wrapKey.fill(0)
        }
    }

    private fun calculateInSampleSize(width: Int, height: Int, reqW: Int, reqH: Int): Int {
        var inSampleSize = 1
        if (height > reqH || width > reqW) {
            val halfH = height / 2
            val halfW = width / 2
            while ((halfH / inSampleSize) >= reqH && (halfW / inSampleSize) >= reqW) {
                inSampleSize *= 2
            }
        }
        return inSampleSize
    }

    private fun scaleDownIfNeeded(bmp: Bitmap, maxEdge: Int): Bitmap {
        val w = bmp.width
        val h = bmp.height
        val longest = maxOf(w, h)
        if (longest <= maxEdge) return bmp
        val ratio = maxEdge.toFloat() / longest.toFloat()
        val targetW = (w * ratio).toInt().coerceAtLeast(1)
        val targetH = (h * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bmp, targetW, targetH, true)
    }

    private fun applyOrientation(bmp: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            else -> return bmp
        }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
    }
}
