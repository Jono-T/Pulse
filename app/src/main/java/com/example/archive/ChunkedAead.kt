package com.example.archive

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Streaming AES-256-GCM framing for `.pulsevault` v3 bodies.
 *
 * Each frame is `flag(1) | ctLen(4, big-endian) | ciphertext+tag`. The flag is 1 only on the
 * final frame. Every frame's AAD is `header | counter | flag` and its nonce is the base nonce
 * with the counter and final flag mixed in, so frames can't be reordered, dropped, replayed
 * from another file, or turned into a fake ending.
 *
 * A reader must see the authenticated final frame. [ChunkedAeadInputStream.verifyComplete]
 * drains whatever the consumer (a ZipInputStream, which may stop at the central directory)
 * left unread, then checks that the final frame arrived and that nothing follows it. Without
 * that check an archive cut short after its last zip entry would import silently.
 *
 * Pure JVM, so it is unit-tested directly.
 */
internal object ChunkedAead {
    const val CHUNK_SIZE = 64 * 1024
    const val TAG_BYTES = 16
    private const val FLAG_MORE: Int = 0
    private const val FLAG_LAST: Int = 1

    fun chunkNonce(baseNonce: ByteArray, counter: Int, isLast: Boolean): ByteArray {
        require(baseNonce.size == 12) { "GCM base nonce must be 12 bytes" }
        val nonce = baseNonce.copyOf()
        nonce[7] = (nonce[7].toInt() xor (counter ushr 24)).toByte()
        nonce[8] = (nonce[8].toInt() xor (counter ushr 16)).toByte()
        nonce[9] = (nonce[9].toInt() xor (counter ushr 8)).toByte()
        nonce[10] = (nonce[10].toInt() xor counter).toByte()
        if (isLast) nonce[11] = (nonce[11].toInt() xor 0x01).toByte()
        return nonce
    }

    fun frameAad(headerAad: ByteArray, counter: Int, isLast: Boolean): ByteArray {
        val out = headerAad.copyOf(headerAad.size + 5)
        out[headerAad.size] = (counter ushr 24).toByte()
        out[headerAad.size + 1] = (counter ushr 16).toByte()
        out[headerAad.size + 2] = (counter ushr 8).toByte()
        out[headerAad.size + 3] = counter.toByte()
        out[headerAad.size + 4] = if (isLast) FLAG_LAST.toByte() else FLAG_MORE.toByte()
        return out
    }

    fun cipher(mode: Int, key: ByteArray, baseNonce: ByteArray, headerAad: ByteArray, counter: Int, isLast: Boolean): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BYTES * 8, chunkNonce(baseNonce, counter, isLast)))
            updateAAD(frameAad(headerAad, counter, isLast))
        }

    fun isLastFlag(flag: Int): Boolean = when (flag) {
        FLAG_LAST -> true
        FLAG_MORE -> false
        else -> throw IllegalArgumentException("Corrupt archive frame flag")
    }

    fun flagByte(isLast: Boolean): Int = if (isLast) FLAG_LAST else FLAG_MORE
}

internal class ChunkedAeadOutputStream(
    private val out: OutputStream,
    private val keyBytes: ByteArray,
    private val baseNonce: ByteArray,
    private val headerAad: ByteArray,
    chunkSize: Int = ChunkedAead.CHUNK_SIZE
) : OutputStream() {
    private val buffer = ByteArray(chunkSize)
    private val dos = DataOutputStream(out)
    private var pos = 0
    private var chunkCounter = 0
    private var closed = false

    override fun write(b: Int) {
        check(!closed) { "Stream closed" }
        if (pos == buffer.size) flushChunk(isLast = false)
        buffer[pos++] = b.toByte()
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        check(!closed) { "Stream closed" }
        var remaining = len
        var offset = off
        while (remaining > 0) {
            if (pos == buffer.size) flushChunk(isLast = false)
            val copy = minOf(remaining, buffer.size - pos)
            System.arraycopy(b, offset, buffer, pos, copy)
            pos += copy
            offset += copy
            remaining -= copy
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            flushChunk(isLast = true)
            dos.flush()
        } finally {
            buffer.fill(0)
            out.close()
        }
    }

    private fun flushChunk(isLast: Boolean) {
        val plain = buffer.copyOfRange(0, pos)
        pos = 0
        val ct = try {
            ChunkedAead.cipher(Cipher.ENCRYPT_MODE, keyBytes, baseNonce, headerAad, chunkCounter, isLast).doFinal(plain)
        } finally {
            plain.fill(0)
        }
        dos.writeByte(ChunkedAead.flagByte(isLast))
        dos.writeInt(ct.size)
        dos.write(ct)
        chunkCounter++
    }
}

internal class ChunkedAeadInputStream(
    private val input: DataInputStream,
    private val keyBytes: ByteArray,
    private val baseNonce: ByteArray,
    private val headerAad: ByteArray,
    private val maxChunkSize: Int = ChunkedAead.CHUNK_SIZE
) : InputStream() {
    private var currentChunk = ByteArray(0)
    private var currentPos = 0
    private var chunkCounter = 0
    private var reachedLast = false

    override fun read(): Int {
        if (!ensureAvailable()) return -1
        return currentChunk[currentPos++].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (!ensureAvailable()) return -1
        val avail = minOf(len, currentChunk.size - currentPos)
        System.arraycopy(currentChunk, currentPos, b, off, avail)
        currentPos += avail
        return avail
    }

    /**
     * Reads and authenticates every remaining frame, then confirms the final frame was seen
     * and the file ends right after it. Call once the consumer is done.
     */
    fun verifyComplete() {
        val sink = ByteArray(8 * 1024)
        while (read(sink, 0, sink.size) >= 0) { /* authenticate and discard */ }
        if (!reachedLast) throw IllegalArgumentException("Truncated archive stream")
        if (input.read() != -1) throw IllegalArgumentException("Unexpected data after end of archive")
    }

    override fun close() {
        currentChunk.fill(0)
        input.close()
    }

    private fun ensureAvailable(): Boolean {
        while (currentPos >= currentChunk.size) {
            if (reachedLast) return false
            val flag = input.read()
            if (flag < 0) throw IllegalArgumentException("Truncated archive stream")
            val isLast = ChunkedAead.isLastFlag(flag)
            val ctLen = try {
                input.readInt()
            } catch (_: EOFException) {
                throw IllegalArgumentException("Truncated archive stream")
            }
            if (ctLen < ChunkedAead.TAG_BYTES || ctLen > maxChunkSize + ChunkedAead.TAG_BYTES) {
                throw IllegalArgumentException("Corrupt archive chunk size")
            }
            val ct = ByteArray(ctLen)
            try {
                input.readFully(ct)
            } catch (_: EOFException) {
                throw IllegalArgumentException("Truncated archive stream")
            }
            val plain = ChunkedAead.cipher(Cipher.DECRYPT_MODE, keyBytes, baseNonce, headerAad, chunkCounter, isLast).doFinal(ct)
            currentChunk.fill(0)
            currentChunk = plain
            currentPos = 0
            chunkCounter++
            if (isLast) reachedLast = true
        }
        return true
    }
}
