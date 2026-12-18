package com.example.media

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Encodes 16 kHz mono PCM into a compact AAC (ADTS) file, about 4 KB per second, so a long
 * track can be sent to Gemini for transcription without uploading the original file. ADTS is
 * one of the audio formats the Gemini API accepts as "audio/aac".
 */
class AacAdtsEncoder(file: File, m4aFile: File? = null) : Closeable {
    private val out = BufferedOutputStream(file.outputStream())
    /** Optional second copy in an MP4 (.m4a) container, which OpenAI-style speech APIs accept. */
    private val muxer: MediaMuxer? = m4aFile?.let { MediaMuxer(it.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4) }
    private var muxTrack = -1
    private val codec: MediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    private val info = MediaCodec.BufferInfo()
    private var samplesQueued = 0L
    private var released = false

    init {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
    }

    /** Adds [len] samples of 16 kHz mono PCM. */
    fun write(pcm: ShortArray, len: Int) {
        var offset = 0
        while (offset < len) {
            val inIdx = codec.dequeueInputBuffer(10_000)
            if (inIdx >= 0) {
                val buf = codec.getInputBuffer(inIdx)!!
                buf.clear()
                buf.order(ByteOrder.nativeOrder())
                val n = minOf(len - offset, buf.capacity() / 2)
                buf.asShortBuffer().put(pcm, offset, n)
                codec.queueInputBuffer(inIdx, 0, n * 2, samplesQueued * 1_000_000L / SAMPLE_RATE, 0)
                samplesQueued += n
                offset += n
            }
            drain(false)
        }
    }

    /** Flushes the encoder and closes the file. */
    fun finish() {
        while (true) {
            val inIdx = codec.dequeueInputBuffer(10_000)
            if (inIdx >= 0) {
                codec.queueInputBuffer(inIdx, 0, 0, samplesQueued * 1_000_000L / SAMPLE_RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                break
            }
            drain(false)
        }
        drain(true)
        close()
    }

    private fun drain(untilEos: Boolean) {
        while (true) {
            val outIdx = codec.dequeueOutputBuffer(info, if (untilEos) 10_000 else 0)
            when {
                outIdx >= 0 -> {
                    val buf: ByteBuffer = codec.getOutputBuffer(outIdx)!!
                    val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (!isConfig && info.size > 0) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val frame = ByteArray(info.size)
                        buf.get(frame)
                        out.write(adtsHeader(frame.size))
                        out.write(frame)
                        val m = muxer
                        if (m != null && muxTrack >= 0) {
                            m.writeSampleData(muxTrack, ByteBuffer.wrap(frame), MediaCodec.BufferInfo().also {
                                it.set(0, frame.size, info.presentationTimeUs, info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv())
                            })
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
                outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!untilEos) return
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val m = muxer
                    if (m != null && muxTrack < 0) {
                        muxTrack = m.addTrack(codec.outputFormat)
                        m.start()
                    }
                }
                else -> Unit
            }
        }
    }

    override fun close() {
        if (released) return
        released = true
        runCatching { codec.stop() }
        runCatching { codec.release() }
        runCatching { out.close() }
        muxer?.let { m ->
            if (muxTrack >= 0) runCatching { m.stop() }
            runCatching { m.release() }
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val BIT_RATE = 32_000
        const val MIME = "audio/aac"
        const val M4A_MIME = "audio/mp4"

        /** 7-byte ADTS header: AAC LC, 16 kHz (index 8), mono. */
        internal fun adtsHeader(payloadSize: Int): ByteArray {
            val len = payloadSize + 7
            val profile = 2 // AAC LC
            val freqIdx = 8 // 16000 Hz
            val chan = 1
            return byteArrayOf(
                0xFF.toByte(),
                0xF1.toByte(),
                (((profile - 1) shl 6) or (freqIdx shl 2) or (chan shr 2)).toByte(),
                (((chan and 3) shl 6) or (len shr 11)).toByte(),
                ((len and 0x7FF) shr 3).toByte(),
                (((len and 7) shl 5) or 0x1F).toByte(),
                0xFC.toByte()
            )
        }
    }
}
