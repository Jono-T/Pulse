package com.example

import com.example.media.WavPcm
import com.example.media.XorShiftNoise
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class WavPcmTest {

    private fun le16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())
    private fun le32(v: Int) = le16(v) + le16(v ushr 16)

    private fun wav(sampleRate: Int, channels: Int, bits: Int, pcm: ByteArray, extraChunk: Boolean = false, format: Int = 1): ByteArray {
        val body = ByteArrayOutputStream()
        body.write("WAVE".toByteArray())
        body.write("fmt ".toByteArray()); body.write(le32(16))
        body.write(le16(format)); body.write(le16(channels)); body.write(le32(sampleRate))
        body.write(le32(sampleRate * channels * bits / 8)); body.write(le16(channels * bits / 8)); body.write(le16(bits))
        if (extraChunk) {
            body.write("LIST".toByteArray()); body.write(le32(5)); body.write(byteArrayOf(1, 2, 3, 4, 5, 0)) // odd size + pad
        }
        body.write("data".toByteArray()); body.write(le32(pcm.size)); body.write(pcm)
        val b = body.toByteArray()
        return "RIFF".toByteArray() + le32(b.size) + b
    }

    @Test
    fun parsesPlainHeader() {
        val pcm = ByteArray(44_100) { (it % 7).toByte() } // 1 s at 22,050 Hz mono
        val parsed = WavPcm.parse(wav(22_050, 1, 16, pcm))!!
        assertEquals(22_050, parsed.sampleRate)
        assertEquals(1, parsed.channels)
        assertEquals(1_000L, parsed.durationMillis)
        assertTrue(pcm.contentEquals(parsed.pcm))
    }

    @Test
    fun skipsExtraChunksAndKeepsRealSampleRate() {
        val pcm = ByteArray(16) { it.toByte() }
        val parsed = WavPcm.parse(wav(44_100, 2, 16, pcm, extraChunk = true))!!
        assertEquals(44_100, parsed.sampleRate)
        assertEquals(2, parsed.channels)
        assertTrue(pcm.contentEquals(parsed.pcm))
    }

    @Test
    fun rejectsUnsupportedOrBrokenFiles() {
        assertNull(WavPcm.parse(ByteArray(10)))
        assertNull(WavPcm.parse(wav(22_050, 1, 8, ByteArray(10))))
        assertNull(WavPcm.parse(wav(22_050, 1, 16, ByteArray(10), format = 3)))
        val truncated = wav(22_050, 1, 16, ByteArray(100)).copyOf(60)
        assertNull(WavPcm.parse(truncated))
    }

    @Test
    fun bundledCuesAllParse() {
        val dir = listOf(File("src/main/res/raw"), File("app/src/main/res/raw")).firstOrNull { it.isDirectory } ?: return
        val cues = dir.listFiles { f -> f.name.endsWith(".wav") }!!.toList()
        assertTrue(cues.isNotEmpty())
        cues.forEach { f ->
            val parsed = WavPcm.parse(f.readBytes())
            assertNotNull("${f.name} should parse", parsed)
            assertTrue("${f.name} should have audio", parsed!!.durationMillis > 0)
        }
    }

    @Test
    fun noiseStaysInRangeAndVaries() {
        val rng = XorShiftNoise(42L)
        val values = List(10_000) { rng.nextBipolar() }
        assertTrue(values.all { it >= -1.0 && it < 1.0 })
        assertTrue(values.toSet().size > 9_000)
        assertTrue(kotlin.math.abs(values.average()) < 0.05)
    }
}
