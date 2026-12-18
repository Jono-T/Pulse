package com.example.media

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri

/**
 * Plays the chosen track in step with an Audio Sync session. The session clock is the source
 * of truth: on every resume the track seeks to the session's active time, so pauses, locks and
 * long holds never let the two drift apart.
 */
class SyncedAudioPlayer(private val context: Context) {
    private var player: MediaPlayer? = null
    private var preparedUri: Uri? = null

    val isLoaded: Boolean get() = player != null

    fun load(uri: Uri): Boolean {
        if (preparedUri == uri && player != null) return true
        release()
        return runCatching {
            player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(context, uri)
                prepare()
            }
            preparedUri = uri
            true
        }.getOrElse {
            release()
            false
        }
    }

    fun playFrom(positionMillis: Long) {
        val p = player ?: return
        runCatching {
            val target = positionMillis.coerceIn(0L, p.duration.toLong().coerceAtLeast(0L)).toInt()
            if (kotlin.math.abs(p.currentPosition - target) > 250) {
                if (android.os.Build.VERSION.SDK_INT >= 26) p.seekTo(target.toLong(), MediaPlayer.SEEK_CLOSEST) else p.seekTo(target)
            }
            p.start()
        }
    }

    /** Where the track is now, or null when nothing is loaded. */
    fun positionMillis(): Long? = runCatching { player?.currentPosition?.toLong() }.getOrNull()

    val isPlaying: Boolean get() = runCatching { player?.isPlaying == true }.getOrDefault(false)

    fun pause() {
        runCatching { player?.takeIf { it.isPlaying }?.pause() }
    }

    fun release() {
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        preparedUri = null
    }
}
