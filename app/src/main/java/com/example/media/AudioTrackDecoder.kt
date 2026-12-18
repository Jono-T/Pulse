package com.example.media

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.example.engine.AudioSyncPlanner
import com.example.engine.EnergyEnvelope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Decodes a user-picked audio file on the device with MediaExtractor/MediaCodec. Produces the
 * 10 ms loudness envelope for [AudioSyncPlanner] and, optionally, streams 16 kHz mono 16-bit
 * PCM to [pcm16kSink] for on-device speech recognition. Nothing is written to disk.
 */
class AudioTrackDecoder(private val context: Context) {

    class DecodedTrack(val envelope: EnergyEnvelope, val durationMillis: Long)

    class UnsupportedAudioException(message: String) : Exception(message)

    /** The track's length from its metadata, without decoding it. */
    fun probeDurationMillis(uri: Uri): Long? {
        val r = android.media.MediaMetadataRetriever()
        return try {
            r.setDataSource(context, uri)
            r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 }
        } catch (e: Exception) {
            null
        } finally {
            runCatching { r.release() }
        }
    }

    suspend fun decode(
        uri: Uri,
        onProgress: (Float) -> Unit = {},
        pcm16kSink: ((ShortArray, Int) -> Unit)? = null
    ): DecodedTrack {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val trackIndex = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw UnsupportedAudioException("That file has no audio track.")
            extractor.selectTrack(trackIndex)
            val format = extractor.getTrackFormat(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            if (durationUs > AudioSyncPlanner.MAX_TRACK_MINUTES * 60_000_000L) {
                throw UnsupportedAudioException("Tracks up to ${AudioSyncPlanner.MAX_TRACK_MINUTES} minutes are supported.")
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var floatPcm = false

            val rms = FloatArrayBuilder()
            var hopSamples = sampleRate / 100
            var hopSumSq = 0.0
            var hopCount = 0

            // Linear resampler to 16 kHz for the recogniser.
            val out16 = ShortArray(4096)
            var out16Len = 0
            var resamplePos = 0.0
            var lastSample = 0f

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var processedUs = 0L
            while (!outputDone) {
                currentCoroutineContext().ensureActive()
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val of = codec.outputFormat
                        sampleRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        floatPcm = of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                        hopSamples = (sampleRate / 100).coerceAtLeast(1)
                    }
                    outIdx >= 0 -> {
                        val buf = codec.getOutputBuffer(outIdx)!!
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        buf.order(ByteOrder.nativeOrder())
                        val frames = if (floatPcm) info.size / 4 / channels else info.size / 2 / channels
                        val fb = if (floatPcm) buf.asFloatBuffer() else null
                        val sb = if (!floatPcm) buf.asShortBuffer() else null
                        val step = sampleRate / 16_000.0
                        for (f in 0 until frames) {
                            var mono = 0f
                            for (c in 0 until channels) {
                                mono += if (fb != null) fb.get() else sb!!.get() / 32768f
                            }
                            mono /= channels
                            hopSumSq += mono * mono
                            if (++hopCount == hopSamples) {
                                rms.add(sqrt(hopSumSq / hopCount).toFloat())
                                hopSumSq = 0.0
                                hopCount = 0
                            }
                            if (pcm16kSink != null) {
                                // Emit every output sample that falls between lastSample and mono.
                                while (resamplePos <= 1.0) {
                                    val v = lastSample + (mono - lastSample) * resamplePos.toFloat()
                                    out16[out16Len++] = (v.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                                    if (out16Len == out16.size) {
                                        pcm16kSink(out16, out16Len)
                                        out16Len = 0
                                    }
                                    resamplePos += step
                                }
                                resamplePos -= 1.0
                                lastSample = mono
                            }
                        }
                        processedUs = info.presentationTimeUs
                        if (durationUs > 0) onProgress((processedUs.toFloat() / durationUs).coerceIn(0f, 1f))
                        codec.releaseOutputBuffer(outIdx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
            if (hopCount > 0) rms.add(sqrt(hopSumSq / hopCount).toFloat())
            if (pcm16kSink != null && out16Len > 0) pcm16kSink(out16, out16Len)
            val envelope = EnergyEnvelope(rms.toArray(), 0.01)
            return DecodedTrack(envelope, if (durationUs > 0) durationUs / 1000 else envelope.durationMillis)
        } catch (e: UnsupportedAudioException) {
            throw e
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw UnsupportedAudioException("Couldn't read that audio file (${e.javaClass.simpleName}).")
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private class FloatArrayBuilder {
        private var data = FloatArray(4096)
        private var size = 0
        fun add(v: Float) {
            if (size == data.size) data = data.copyOf(size * 2)
            data[size++] = v
        }
        fun toArray(): FloatArray = data.copyOf(size)
    }
}
