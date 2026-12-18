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

    /**
     * Decoded ~256 px thumbnails only (about 256 KiB each), sized in KiB and evicted on lock.
     * Full-size images are decoded on demand and never cached, so one large photo can't flush
     * the History thumbnails.
     */
    private val thumbnailCache = object : LruCache<String, ImageBitmap>(THUMB_CACHE_KIB) {
        override fun sizeOf(key: String, value: ImageBitmap): Int =
            ((value.width * value.height * 4) / 1024).coerceAtLeast(1)
    }

    init {
        keySession.registerLockCallback {
            thumbnailCache.evictAll()
        }
    }

    fun clearMemoryCache() {
        thumbnailCache.evictAll()
    }

    fun hasEncryptedFiles(photo: PhotoAttachmentEntity): Boolean =
        File(vaultDir, photo.encryptedFileName).exists() &&
            File(vaultDir, photo.encryptedThumbName).exists()

    suspend fun ingestFromUri(entryId: String, uri: Uri): PhotoAttachmentEntity = withContext(Dispatchers.IO) {
        val rawBytes = context.contentResolver.openInputStream(uri)?.use { readCapped(it, MAX_SOURCE_BYTES) }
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
                inSampleSize = calculateInSampleSize(srcW, srcH, FULL_EDGE_PX, FULL_EDGE_PX)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
                ?: throw IllegalArgumentException("Unsupported or malformed image")

            val oriented = applyOrientation(decoded, orientation)
            if (oriented !== decoded) decoded.recycle()

            val fullBitmap = scaleDownIfNeeded(oriented, FULL_EDGE_PX)
            if (fullBitmap !== oriented) oriented.recycle()

            val fullOut = ByteArrayOutputStream()
            fullBitmap.compress(Bitmap.CompressFormat.JPEG, 88, fullOut)
            val cleanFullBytes = fullOut.toByteArray()
            val finalW = fullBitmap.width
            val finalH = fullBitmap.height

            val thumbBitmap = scaleDownIfNeeded(fullBitmap, THUMB_EDGE_PX)
            val thumbOut = ByteArrayOutputStream()
            thumbBitmap.compress(Bitmap.CompressFormat.JPEG, 80, thumbOut)
            val cleanThumbBytes = thumbOut.toByteArray()
            if (thumbBitmap !== fullBitmap) thumbBitmap.recycle()
            fullBitmap.recycle()

            val photoId = overridePhotoId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
            val fullFileName = "$photoId.enc"
            val thumbFileName = "thumb_$photoId.enc"

            // If the caller never persists the returned row (e.g. the composer is cancelled), the
            // data key is never stored anywhere, so these files are already crypto-shredded.
            val photoDataKey = PhotoCrypto.newDataKey()
            val wrapKey = keySession.derivePhotoWrapKeyCopy()
            try {
                PhotoCrypto.writeAtomically(
                    File(vaultDir, fullFileName),
                    PhotoCrypto.seal(photoDataKey, cleanFullBytes, PhotoCrypto.fullAad(entryId, photoId))
                )
                PhotoCrypto.writeAtomically(
                    File(vaultDir, thumbFileName),
                    PhotoCrypto.seal(photoDataKey, cleanThumbBytes, PhotoCrypto.thumbAad(entryId, photoId))
                )
                val wrappedDataKey = PhotoCrypto.wrapDataKey(wrapKey, photoDataKey, entryId, photoId)

                PhotoAttachmentEntity(
                    id = photoId,
                    entryId = entryId,
                    encryptedFileName = fullFileName,
                    encryptedThumbName = thumbFileName,
                    wrappedDataKey = wrappedDataKey,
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
        thumbnailCache.get(cacheKey)?.let { return@withContext it }

        val file = File(vaultDir, thumbFileName)
        if (!file.exists()) return@withContext null

        val photoKey = unwrapPhotoKey(entryId, photoId, wrappedDataKey) ?: return@withContext null
        val opened: ByteArray? = try {
            PhotoCrypto.open(photoKey, file.readBytes(), PhotoCrypto.thumbAad(entryId, photoId))
        } catch (_: Exception) {
            null
        } finally {
            photoKey.fill(0)
        }
        val plain = opened ?: return@withContext null
        try {
            val bmp = BitmapFactory.decodeByteArray(plain, 0, plain.size) ?: return@withContext null
            val img = bmp.asImageBitmap()
            thumbnailCache.put(cacheKey, img)
            img
        } finally {
            plain.fill(0)
        }
    }

    /** Decoded on demand for the detail view; intentionally not cached (see [thumbnailCache]). */
    suspend fun loadFullImage(photo: PhotoAttachmentEntity): ImageBitmap? = withContext(Dispatchers.IO) {
        val plain = decryptFullImageBytes(photo) ?: return@withContext null
        try {
            val opts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(photo.width, photo.height, 1440, 1440)
            }
            BitmapFactory.decodeByteArray(plain, 0, plain.size, opts)?.asImageBitmap()
        } finally {
            plain.fill(0)
        }
    }

    suspend fun decryptFullImageBytes(photo: PhotoAttachmentEntity): ByteArray? = withContext(Dispatchers.IO) {
        val file = File(vaultDir, photo.encryptedFileName)
        if (!file.exists()) return@withContext null
        val photoKey = unwrapPhotoKey(photo.entryId, photo.id, photo.wrappedDataKey) ?: return@withContext null
        try {
            PhotoCrypto.open(photoKey, file.readBytes(), PhotoCrypto.fullAad(photo.entryId, photo.id))
        } catch (_: Exception) {
            null
        } finally {
            photoKey.fill(0)
        }
    }

    fun deleteEncryptedFiles(photo: PhotoAttachmentEntity) {
        thumbnailCache.remove("t:${photo.id}")
        runCatching { File(vaultDir, photo.encryptedFileName).delete() }
        runCatching { File(vaultDir, photo.encryptedThumbName).delete() }
    }

    private fun unwrapPhotoKey(entryId: String, photoId: String, wrapped: ByteArray): ByteArray? {
        val wrapKey = keySession.derivePhotoWrapKeyCopy()
        return try {
            PhotoCrypto.unwrapDataKey(wrapKey, wrapped, entryId, photoId)
        } finally {
            wrapKey.fill(0)
        }
    }

    private fun readCapped(input: java.io.InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) {
                buf.fill(0)
                throw IllegalArgumentException("Image is larger than ${maxBytes / (1024 * 1024)} MB")
            }
            out.write(buf, 0, n)
        }
        buf.fill(0)
        return out.toByteArray()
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

    private companion object {
        const val FULL_EDGE_PX = 2048
        const val THUMB_EDGE_PX = 256
        const val THUMB_CACHE_KIB = 16 * 1024
        const val MAX_SOURCE_BYTES = 40 * 1024 * 1024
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
