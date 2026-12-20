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
        onPrepared: (sessionId: Long) -> Unit,
        onStateChange: (sessionId: Long, playing: Boolean) -> Unit
    ): Long {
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
                    onPrepared(sessionId)
                }.onFailure {
                    releaseCurrent(expectedSessionId = sessionId)
                    onStateChange(sessionId, false)
                }
            }
            mp.setOnCompletionListener {
                releaseCurrent(expectedSessionId = sessionId)
                onStateChange(sessionId, false)
            }
            mp.setOnErrorListener { _, _, _ ->
                releaseCurrent(expectedSessionId = sessionId)
                onStateChange(sessionId, false)
                true
            }
            mp.prepareAsync()
        }

        if (started.isFailure) {
            releaseCurrent(expectedSessionId = sessionId)
            safeRelease(mp)
            onStateChange(sessionId, false)
            return 0L
        }
        return sessionId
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

    fun isPlaying(sessionId: Long): Boolean = synchronized(lock) {
        sessionId != 0L && sessionId == activeSessionId &&
            runCatching { player?.isPlaying == true }.getOrDefault(false)
    }

    private fun releaseCurrent(expectedSessionId: Long?) {
        val toRelease = synchronized(lock) {
            if (expectedSessionId != null && expectedSessionId != activeSessionId) {
                return
            }
            val current = player
            player = null
            if (expectedSessionId != null) {
                activeSessionId = 0L
            }
            current
        }
        if (toRelease != null) safeRelease(toRelease)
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
