package com.example.media

/**
 * Minimal RIFF/WAVE reader for the bundled cue sounds in res/raw. It walks the chunk list
 * instead of assuming a 44-byte header, so a re-exported file with extra chunks (LIST, fact)
 * or a different sample rate still plays at the right pitch. Only 16-bit PCM is accepted,
 * which is all AudioTrack's static mode needs here. Pure JVM so it is unit-tested.
 */
data class WavPcm(
    val sampleRate: Int,
    val channels: Int,
    val pcm: ByteArray
) {
    val durationMillis: Long
        get() = if (sampleRate <= 0 || channels <= 0) 0L else (pcm.size / (2L * channels)) * 1000L / sampleRate

    override fun equals(other: Any?): Boolean =
        other is WavPcm && sampleRate == other.sampleRate && channels == other.channels && pcm.contentEquals(other.pcm)

    override fun hashCode(): Int = 31 * (31 * sampleRate + channels) + pcm.contentHashCode()

    companion object {
        private const val PCM_FORMAT = 1
        private const val MAX_PCM_BYTES = 2 * 1024 * 1024

        /** Returns null for anything that is not a well-formed 16-bit PCM WAV. */
        fun parse(bytes: ByteArray): WavPcm? {
            if (bytes.size < 12 || !bytes.hasTag(0, "RIFF") || !bytes.hasTag(8, "WAVE")) return null
            var pos = 12
            var sampleRate = 0
            var channels = 0
            var bits = 0
            var format = 0
            while (pos + 8 <= bytes.size) {
                val size = bytes.le32(pos + 4)
                val body = pos + 8
                if (size < 0 || body + size > bytes.size) return null
                when {
                    bytes.hasTag(pos, "fmt ") && size >= 16 -> {
                        format = bytes.le16(body)
                        channels = bytes.le16(body + 2)
                        sampleRate = bytes.le32(body + 4)
                        bits = bytes.le16(body + 14)
                    }
                    bytes.hasTag(pos, "data") -> {
                        if (format != PCM_FORMAT || bits != 16 || channels !in 1..2 || sampleRate !in 8_000..96_000) return null
                        if (size > MAX_PCM_BYTES) return null
                        val usable = size - (size % (2 * channels))
                        return WavPcm(sampleRate, channels, bytes.copyOfRange(body, body + usable))
                    }
                }
                pos = body + size + (size and 1) // chunks are word-aligned
            }
            return null
        }

        private fun ByteArray.hasTag(at: Int, tag: String): Boolean =
            at + 4 <= size && (0 until 4).all { this[at + it] == tag[it].code.toByte() }

        private fun ByteArray.le16(at: Int): Int = (this[at].toInt() and 0xFF) or ((this[at + 1].toInt() and 0xFF) shl 8)

        private fun ByteArray.le32(at: Int): Int = le16(at) or (le16(at + 2) shl 16)
    }
}

/**
 * Fast non-cryptographic generator for the ambient noise beds. Noise needs no secrecy, and
 * a SecureRandom call per sample (22,050 per second) burned CPU for nothing.
 */
class XorShiftNoise(seed: Long = System.nanoTime()) {
    private var state: Long = if (seed == 0L) 0x9E3779B97F4A7C15uL.toLong() else seed

    /** Uniform value in [-1.0, 1.0). */
    fun nextBipolar(): Double {
        var x = state
        x = x xor (x shl 13)
        x = x xor (x ushr 7)
        x = x xor (x shl 17)
        state = x
        return ((x ushr 11).toDouble() / (1L shl 53).toDouble()) * 2.0 - 1.0
    }
}
