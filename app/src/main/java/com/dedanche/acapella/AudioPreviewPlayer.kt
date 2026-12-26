package com.dedanche.acapella

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import java.util.concurrent.atomic.AtomicLong

class AudioPreviewPlayer {
    private val lock = Any()
    private var player: MediaPlayer? = null
    private val sessionCounter = AtomicLong(0L)
    @Volatile
    private var activeSessionId: Long = 0L

    fun playUriAsync(
        context: Context,
        uri: Uri,
        onPrepared: () -> Unit,
        onStopped: () -> Unit
    ): Boolean {
        stop()
        val sessionId = sessionCounter.incrementAndGet()
        val mp = MediaPlayer()
        synchronized(lock) {
            activeSessionId = sessionId
            player = mp
        }

        val started = runCatching {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build()
            )
            mp.setDataSource(context, uri)
            mp.setOnPreparedListener { playerInstance ->
                val isCurrent = synchronized(lock) { sessionId == activeSessionId }
                if (!isCurrent) {
                    safeRelease(playerInstance)
                    return@setOnPreparedListener
                }
                runCatching {
                    playerInstance.start()
                    onPrepared()
                }.onFailure {
                    if (releaseIfCurrent(sessionId)) onStopped()
                }
            }
            mp.setOnCompletionListener {
                if (releaseIfCurrent(sessionId)) onStopped()
            }
            mp.setOnErrorListener { _, _, _ ->
                if (releaseIfCurrent(sessionId)) onStopped()
                true
            }
            mp.prepareAsync()
        }

        if (started.isFailure) {
            releaseIfCurrent(sessionId)
            safeRelease(mp)
            onStopped()
            return false
        }
        return true
    }

    fun stop() {
        val toRelease = synchronized(lock) {
            activeSessionId = 0L
            val current = player
            player = null
            current
        }
        if (toRelease != null) safeRelease(toRelease)
    }

    fun isPlaying(): Boolean = synchronized(lock) {
        activeSessionId != 0L && runCatching { player?.isPlaying == true }.getOrDefault(false)
    }

    private fun releaseIfCurrent(expectedSessionId: Long): Boolean {
        val toRelease = synchronized(lock) {
            if (expectedSessionId != activeSessionId) {
                return false
            }
            val current = player
            player = null
            activeSessionId = 0L
            current
        }
        if (toRelease != null) safeRelease(toRelease)
        return true
    }

    private fun safeRelease(mp: MediaPlayer) {
        runCatching {
            mp.setOnPreparedListener(null)
            mp.setOnCompletionListener(null)
            mp.setOnErrorListener(null)
        }
        runCatching { if (mp.isPlaying) mp.stop() }
        runCatching { mp.release() }
    }
}
