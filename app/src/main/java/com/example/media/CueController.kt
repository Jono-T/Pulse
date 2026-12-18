package com.example.media

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.example.R
import com.example.engine.HapticStyle
import com.example.engine.SessionPhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.sin

enum class AmbientSoundType(val label: String) {
    NONE("Silent"),
    BROWN_NOISE("Brown Noise"),
    LOW_DRONE("Low Drone"),
    RAIN("Soft Rain")
}

/** How much the phone vibrates during a session. */
enum class HapticsMode(val label: String) {
    ALL("All"),
    CUES_ONLY("Cues only"),
    OFF("Off");

    fun next(): HapticsMode = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromName(name: String?): HapticsMode = entries.firstOrNull { it.name == name } ?: ALL
    }
}

class CueController(private val context: Context) {

    /** ALL: pace ticks and cues. CUES_ONLY: phase and edge cues, no pace ticks. OFF: no vibration. */
    @Volatile
    var hapticsMode: HapticsMode = HapticsMode.ALL

    /** When on, an audible click plays on every pace beat (needs headphones or speaker override). */
    @Volatile
    var metronomeEnabled: Boolean = false

    private var clickTrack: AudioTrack? = null

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    private val _headphonesConnected = MutableStateFlow(checkHeadphones())
    val headphonesConnected: StateFlow<Boolean> = _headphonesConnected.asStateFlow()

    @Volatile
    private var speakerOverrideForSession = false
    private var callbackRegistered = false
    private var ambientJob: Job? = null
    private var tempoJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Parsed cue sounds, read from res/raw once per process instead of on every cue. */
    private val cueCache = ConcurrentHashMap<Int, WavPcm>()

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            _headphonesConnected.value = checkHeadphones()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            _headphonesConnected.value = checkHeadphones()
            if (!_headphonesConnected.value && !speakerOverrideForSession) {
                stopAmbient()
            }
        }
    }

    fun startObservingAudioDevices() {
        if (callbackRegistered) return
        audioManager.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
        callbackRegistered = true
        _headphonesConnected.value = checkHeadphones()
    }

    fun stopAllAndResetOverrides() {
        speakerOverrideForSession = false
        stopAmbient()
        stopTempoLoop()
        runCatching { vibrator?.cancel() }
        if (callbackRegistered) {
            runCatching { audioManager.unregisterAudioDeviceCallback(deviceCallback) }
            callbackRegistered = false
        }
    }

    fun setSpeakerOverrideForCurrentSession(enabled: Boolean) {
        speakerOverrideForSession = enabled
    }

    fun canPlayAudio(): Boolean = _headphonesConnected.value || speakerOverrideForSession

    private fun checkHeadphones(): Boolean {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return outputs.any { d ->
            d.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                d.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                d.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                d.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && d.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
    }

    fun triggerPhaseCue(phase: SessionPhase, hapticStyle: HapticStyle, playAudioCue: Boolean) {
        if (hapticsMode != HapticsMode.OFF) vibratePhase(phase, hapticStyle)
        if (playAudioCue && canPlayAudio()) {
            val rawId = when (phase) {
                SessionPhase.BUILD -> R.raw.cue_build
                SessionPhase.HOLD, SessionPhase.KEGEL -> R.raw.cue_hold
                SessionPhase.REST -> R.raw.cue_rest
                SessionPhase.BREATHE -> R.raw.cue_breathe
                SessionPhase.SQUEEZE -> R.raw.cue_squeeze
                else -> null
            }
            if (rawId != null) playBundledWavAsync(rawId)
        }
    }

    fun triggerApproachCue(playAudioCue: Boolean) {
        if (hapticsMode != HapticsMode.OFF) {
            vibrateWaveform(longArrayOf(0, 45, 70, 45), intArrayOf(0, 120, 0, 180))
        }
        if (playAudioCue && canPlayAudio()) playBundledWavAsync(R.raw.cue_approach)
    }

    fun triggerEdgeTapCue(playAudioCue: Boolean) {
        if (hapticsMode != HapticsMode.OFF) vibrateWaveform(longArrayOf(0, 70), intArrayOf(0, 210))
        if (playAudioCue && canPlayAudio()) playBundledWavAsync(R.raw.cue_edge)
    }

    fun startTempoHaptics(bpmProvider: () -> Int, isActiveProvider: () -> Boolean, style: HapticStyle) {
        stopTempoLoop()
        tempoJob = scope.launch {
            while (isActive && isActiveProvider()) {
                val bpm = bpmProvider()
                if (bpm > 0) {
                    if (hapticsMode == HapticsMode.ALL) vibrateTick(style)
                    if (metronomeEnabled && canPlayAudio()) playClick()
                    val intervalMs = (60_000L / bpm).coerceIn(320L, 2500L)
                    delay(intervalMs)
                } else {
                    delay(350L)
                }
            }
        }
    }

    fun stopTempoLoop() {
        tempoJob?.cancel()
        tempoJob = null
        releaseClick()
    }

    /** Plays one short metronome click. The track is built once and replayed for tight timing. */
    private fun playClick() {
        val track = clickTrack ?: buildClickTrack()?.also { clickTrack = it } ?: return
        runCatching {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) track.stop()
            track.reloadStaticData()
            track.play()
        }.onFailure { releaseClick() }
    }

    private fun buildClickTrack(): AudioTrack? = runCatching {
        val pcm = MetronomeClick.pcm()
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(MetronomeClick.SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(pcm.size * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        track.write(pcm, 0, pcm.size)
        track
    }.getOrNull()

    private fun releaseClick() {
        clickTrack?.let { t ->
            runCatching { t.stop() }
            runCatching { t.release() }
        }
        clickTrack = null
    }

    fun startAmbient(type: AmbientSoundType) {
        stopAmbient()
        if (type == AmbientSoundType.NONE || !canPlayAudio()) return
        ambientJob = scope.launch(Dispatchers.IO) {
            val sr = 22050
            val bufSamples = 4096
            val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf, bufSamples * 2))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            val pcm = ShortArray(bufSamples)
            val rng = XorShiftNoise()
            var brownState = 0.0
            var phase = 0.0
            try {
                track.play()
                while (isActive && canPlayAudio()) {
                    for (i in pcm.indices) {
                        val sample = when (type) {
                            AmbientSoundType.BROWN_NOISE -> {
                                val white = rng.nextBipolar()
                                brownState = (brownState + 0.03 * white) / 1.03
                                brownState * 0.65
                            }
                            AmbientSoundType.LOW_DRONE -> {
                                phase += (2.0 * PI * 68.0) / sr
                                if (phase > 2.0 * PI) phase -= 2.0 * PI
                                (0.7 * sin(phase) + 0.3 * sin(phase * 1.5)) * 0.18
                            }
                            AmbientSoundType.RAIN -> {
                                val white = rng.nextBipolar()
                                brownState = (brownState + 0.12 * white) / 1.12
                                (brownState * 0.35 + white * 0.05)
                            }
                            AmbientSoundType.NONE -> 0.0
                        }
                        pcm[i] = (sample.coerceIn(-1.0, 1.0) * 32767.0).toInt().toShort()
                    }
                    track.write(pcm, 0, pcm.size)
                }
            } finally {
                runCatching {
                    track.stop()
                    track.release()
                }
            }
        }
    }

    fun stopAmbient() {
        ambientJob?.cancel()
        ambientJob = null
    }

    private fun loadCue(rawResId: Int): WavPcm? {
        cueCache[rawResId]?.let { return it }
        val parsed = runCatching {
            context.resources.openRawResource(rawResId).use { WavPcm.parse(it.readBytes()) }
        }.getOrNull() ?: return null
        cueCache[rawResId] = parsed
        return parsed
    }

    private fun playBundledWavAsync(rawResId: Int) {
        scope.launch(Dispatchers.IO) {
            val wav = loadCue(rawResId) ?: return@launch
            var track: AudioTrack? = null
            try {
                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(wav.sampleRate)
                            .setChannelMask(
                                if (wav.channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
                            )
                            .build()
                    )
                    .setBufferSizeInBytes(wav.pcm.size.coerceAtLeast(2048))
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(wav.pcm, 0, wav.pcm.size)
                track.play()
                delay(wav.durationMillis + 120L)
            } catch (_: Exception) {
                // A cue that can't play is skipped; haptics already fired.
            } finally {
                track?.let { t ->
                    runCatching { t.stop() }
                    t.release()
                }
            }
        }
    }

    private fun vibrateTick(style: HapticStyle) {
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK)
        ) {
            val scale = when (style) {
                HapticStyle.SUBTLE -> 0.35f
                HapticStyle.STANDARD -> 0.6f
                HapticStyle.STRONG -> 0.9f
            }
            vib.vibrate(
                VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, scale)
                    .compose()
            )
        } else {
            val amp = when (style) {
                HapticStyle.SUBTLE -> 60
                HapticStyle.STANDARD -> 120
                HapticStyle.STRONG -> 200
            }
            vibrateWaveform(longArrayOf(0, 22), intArrayOf(0, amp))
        }
    }

    private fun vibratePhase(phase: SessionPhase, style: HapticStyle) {
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return
        val mult = when (style) {
            HapticStyle.SUBTLE -> 0.55f
            HapticStyle.STANDARD -> 0.85f
            HapticStyle.STRONG -> 1.0f
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            vib.areAllPrimitivesSupported(
                VibrationEffect.Composition.PRIMITIVE_QUICK_RISE,
                VibrationEffect.Composition.PRIMITIVE_QUICK_FALL,
                VibrationEffect.Composition.PRIMITIVE_THUD
            )
        ) {
            val comp = VibrationEffect.startComposition()
            when (phase) {
                SessionPhase.BUILD -> comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_RISE, mult)
                SessionPhase.HOLD, SessionPhase.KEGEL -> comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, mult)
                SessionPhase.REST, SessionPhase.BREATHE -> comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_FALL, mult)
                SessionPhase.SQUEEZE -> comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, mult)
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, mult, 90)
                else -> comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, mult)
            }
            vib.vibrate(comp.compose())
        } else {
            val amp = (200 * mult).toInt().coerceIn(40, 255)
            when (phase) {
                SessionPhase.BUILD -> vibrateWaveform(longArrayOf(0, 40, 40, 70), intArrayOf(0, amp / 2, 0, amp))
                SessionPhase.HOLD, SessionPhase.KEGEL -> vibrateWaveform(longArrayOf(0, 140), intArrayOf(0, amp))
                SessionPhase.REST, SessionPhase.BREATHE -> vibrateWaveform(longArrayOf(0, 80, 60, 40), intArrayOf(0, amp, 0, amp / 2))
                SessionPhase.SQUEEZE -> vibrateWaveform(longArrayOf(0, 90, 60, 90), intArrayOf(0, amp, 0, amp))
                else -> vibrateWaveform(longArrayOf(0, 45), intArrayOf(0, amp))
            }
        }
    }

    private fun vibrateWaveform(timings: LongArray, amplitudes: IntArray) {
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vib.vibrate(VibrationEffect.createWaveform(timings, amplitudes, -1))
        } else {
            @Suppress("DEPRECATION")
            vib.vibrate(timings, -1)
        }
    }
}

/** A short wood-block style click: a fast-decaying 1.6 kHz tone with a little body at 800 Hz. */
internal object MetronomeClick {
    const val SAMPLE_RATE = 22050
    private const val DURATION_MS = 28

    fun pcm(): ShortArray {
        val n = SAMPLE_RATE * DURATION_MS / 1000
        return ShortArray(n) { i ->
            val t = i.toDouble() / SAMPLE_RATE
            val env = kotlin.math.exp(-t * 180.0)
            val v = (0.75 * sin(2.0 * PI * 1600.0 * t) + 0.25 * sin(2.0 * PI * 800.0 * t)) * env * 0.7
            (v.coerceIn(-1.0, 1.0) * 32767.0).toInt().toShort()
        }
    }
}
