package com.example.archive

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import javax.crypto.AEADBadTagException

class ChunkedAeadTest {
    private val key = ByteArray(32) { it.toByte() }
    private val nonce = ByteArray(12) { (it * 3).toByte() }
    private val header = "PULSEV3-header".toByteArray()
    private val chunk = 64

    private fun encrypt(plain: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        ChunkedAeadOutputStream(out, key, nonce, header, chunkSize = chunk).use { it.write(plain) }
        return out.toByteArray()
    }

    private fun decrypt(ct: ByteArray, readOnly: Int = Int.MAX_VALUE, hdr: ByteArray = header): ByteArray {
        val input = ChunkedAeadInputStream(DataInputStream(ByteArrayInputStream(ct)), key, nonce, hdr, maxChunkSize = chunk)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(17)
        while (out.size() < readOnly) {
            val n = input.read(buf, 0, minOf(buf.size, readOnly - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        input.verifyComplete()
        return out.toByteArray()
    }

    /** Byte offsets where each frame starts. */
    private fun frameStarts(ct: ByteArray): List<Int> {
        val starts = mutableListOf<Int>()
        var p = 0
        while (p < ct.size) {
            starts += p
            val len = ((ct[p + 1].toInt() and 0xFF) shl 24) or ((ct[p + 2].toInt() and 0xFF) shl 16) or
                ((ct[p + 3].toInt() and 0xFF) shl 8) or (ct[p + 4].toInt() and 0xFF)
            p += 5 + len
        }
        return starts
    }

    private val plain = ByteArray(300) { (it * 7).toByte() }

    @Test
    fun roundTripsAcrossManyFrames() {
        val ct = encrypt(plain)
        assertEquals(5, frameStarts(ct).size) // 4 full + final partial frame
        assertArrayEquals(plain, decrypt(ct))
        assertArrayEquals(ByteArray(0), decrypt(encrypt(ByteArray(0))))
    }

    @Test
    fun consumerStoppingEarlyStillVerifiesTheEnd() {
        val ct = encrypt(plain)
        decrypt(ct, readOnly = 10) // like a zip reader that stops at the central directory
    }

    @Test
    fun droppingTheFinalFrameIsDetected() {
        val ct = encrypt(plain)
        val cut = ct.copyOf(frameStarts(ct).last())
        expectFailure("Truncated") { decrypt(cut, readOnly = 10) }
    }

    @Test
    fun partialFrameIsDetected() {
        val ct = encrypt(plain)
        expectFailure("Truncated") { decrypt(ct.copyOf(ct.size - 3)) }
    }

    @Test
    fun trailingBytesAreRejected() {
        expectFailure("after end") { decrypt(encrypt(plain) + byteArrayOf(0)) }
    }

    @Test
    fun forgedFinalFlagFailsAuthentication() {
        val ct = encrypt(plain)
        val forged = ct.copyOf(frameStarts(ct)[2]) // first two frames only...
        forged[frameStarts(ct)[1]] = 1             // ...with the second relabelled as final
        expectAuthFailure { decrypt(forged) }
    }

    @Test
    fun reorderedFramesFailAuthentication() {
        val ct = encrypt(plain)
        val s = frameStarts(ct)
        val a = ct.copyOfRange(s[0], s[1]); val b = ct.copyOfRange(s[1], s[2])
        val swapped = b + a + ct.copyOfRange(s[2], ct.size)
        expectAuthFailure { decrypt(swapped) }
    }

    @Test
    fun headerIsBoundToEveryFrame() {
        expectAuthFailure { decrypt(encrypt(plain), hdr = "PULSEV3-other!".toByteArray()) }
    }

    @Test
    fun unknownFlagByteIsRejected() {
        val ct = encrypt(plain)
        ct[0] = 7
        expectFailure("flag") { decrypt(ct) }
    }

    @Test
    fun noncesAreUniquePerFrameAndFinality() {
        val seen = HashSet<String>()
        for (i in 0 until 1000) for (last in listOf(false, true)) {
            assertTrue(seen.add(ChunkedAead.chunkNonce(nonce, i, last).joinToString(",")))
        }
    }

    private fun expectFailure(fragment: String, block: () -> Unit) {
        try {
            block(); fail("expected failure containing '$fragment'")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message, e.message!!.contains(fragment))
        }
    }

    private fun expectAuthFailure(block: () -> Unit) {
        try {
            block(); fail("expected authentication failure")
        } catch (_: AEADBadTagException) {
        }
    }
}
