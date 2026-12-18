package com.example

import com.example.media.PhotoCrypto
import com.example.security.CryptoPrimitives
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PhotoCryptoTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val wrapKey = CryptoPrimitives.randomBytes(32)
    private val image = ByteArray(4096) { (it * 31).toByte() }

    @Test
    fun `full image and thumbnail round-trip under the per-photo data key`() {
        val dataKey = PhotoCrypto.newDataKey()
        val full = PhotoCrypto.seal(dataKey, image, PhotoCrypto.fullAad("e1", "p1"))
        val thumb = PhotoCrypto.seal(dataKey, image, PhotoCrypto.thumbAad("e1", "p1"))
        assertArrayEquals(image, PhotoCrypto.open(dataKey, full, PhotoCrypto.fullAad("e1", "p1")))
        assertArrayEquals(image, PhotoCrypto.open(dataKey, thumb, PhotoCrypto.thumbAad("e1", "p1")))
    }

    @Test
    fun `AAD binds blobs to their entry, photo and role`() {
        val dataKey = PhotoCrypto.newDataKey()
        val full = PhotoCrypto.seal(dataKey, image, PhotoCrypto.fullAad("e1", "p1"))
        assertNull(PhotoCrypto.open(dataKey, full, PhotoCrypto.fullAad("e2", "p1")))
        assertNull(PhotoCrypto.open(dataKey, full, PhotoCrypto.fullAad("e1", "p2")))
        // A full-size blob can't be served as the thumbnail and vice versa.
        assertNull(PhotoCrypto.open(dataKey, full, PhotoCrypto.thumbAad("e1", "p1")))
    }

    @Test
    fun `data key wrap is bound to entry and photo and rejects wrong keys`() {
        val dataKey = PhotoCrypto.newDataKey()
        val wrapped = PhotoCrypto.wrapDataKey(wrapKey, dataKey, "e1", "p1")
        assertArrayEquals(dataKey, PhotoCrypto.unwrapDataKey(wrapKey, wrapped, "e1", "p1"))
        assertNull(PhotoCrypto.unwrapDataKey(wrapKey, wrapped, "e1", "p2"))
        assertNull(PhotoCrypto.unwrapDataKey(CryptoPrimitives.randomBytes(32), wrapped, "e1", "p1"))
    }

    @Test
    fun `truncated or tampered blobs fail closed`() {
        val dataKey = PhotoCrypto.newDataKey()
        val aad = PhotoCrypto.fullAad("e1", "p1")
        val blob = PhotoCrypto.seal(dataKey, image, aad)
        assertNull(PhotoCrypto.open(dataKey, blob.copyOf(20), aad))
        assertNull(PhotoCrypto.open(dataKey, ByteArray(0), aad))
        val flipped = blob.copyOf().also { it[30] = (it[30].toInt() xor 1).toByte() }
        assertNull(PhotoCrypto.open(dataKey, flipped, aad))
    }

    @Test
    fun `atomic write leaves only the final file`() {
        val dir = tmp.newFolder("vault_photos")
        val target = File(dir, "p1.enc")
        PhotoCrypto.writeAtomically(target, byteArrayOf(1, 2, 3))
        PhotoCrypto.writeAtomically(target, byteArrayOf(4, 5))
        assertArrayEquals(byteArrayOf(4, 5), target.readBytes())
        assertEquals(listOf("p1.enc"), dir.list()!!.toList())
    }

    @Test
    fun `sealing is randomized`() {
        val dataKey = PhotoCrypto.newDataKey()
        val aad = PhotoCrypto.fullAad("e1", "p1")
        assertFalse(PhotoCrypto.seal(dataKey, image, aad).contentEquals(PhotoCrypto.seal(dataKey, image, aad)))
        assertTrue(PhotoCrypto.seal(dataKey, image, aad).size == image.size + 28)
    }
}
