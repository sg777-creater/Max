package com.example.assistant

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Temporarily suppresses Android / Google SpeechRecognizer mic-open & mic-close beep chimes
 * while safely restoring original stream mute state (including a timeout guard).
 */
class MicBeepSilencer(context: Context) {

    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var isSuppressed = false
    private val mutedStreamsByUs = mutableSetOf<Int>()

    private val safetyRestoreRunnable = Runnable {
        restore()
    }

    fun suppressBeep(includeMusicIfSilent: Boolean = false) {
        val manager = audioManager ?: return
        mainHandler.removeCallbacks(safetyRestoreRunnable)

        val candidateStreams = mutableListOf(
            AudioManager.STREAM_NOTIFICATION,
            AudioManager.STREAM_SYSTEM
        )
        if (includeMusicIfSilent && !manager.isMusicActive) {
            candidateStreams.add(AudioManager.STREAM_MUSIC)
        }

        for (stream in candidateStreams) {
            try {
                if (!manager.isStreamMute(stream)) {
                    manager.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, 0)
                    mutedStreamsByUs.add(stream)
                }
            } catch (e: SecurityException) {
                // Device DND policy may block modifying notification/system mute
                Log.d(TAG, "Stream $stream mute blocked by DND policy")
            } catch (e: Exception) {
                Log.d(TAG, "Unable to mute stream $stream", e)
            }
        }

        isSuppressed = mutedStreamsByUs.isNotEmpty()
        // Always restore automatically within 1.8s even if a callback never arrives
        if (isSuppressed) {
            mainHandler.postDelayed(safetyRestoreRunnable, SAFETY_RESTORE_MS)
        }
    }

    fun restore(delayMs: Long = 0L) {
        mainHandler.removeCallbacks(safetyRestoreRunnable)
        if (delayMs > 0L && isSuppressed) {
            mainHandler.postDelayed(safetyRestoreRunnable, delayMs)
            return
        }
        val manager = audioManager ?: return
        if (mutedStreamsByUs.isEmpty()) {
            isSuppressed = false
            return
        }

        val toRestore = mutedStreamsByUs.toList()
        mutedStreamsByUs.clear()
        isSuppressed = false

        for (stream in toRestore) {
            try {
                manager.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0)
            } catch (e: Exception) {
                Log.d(TAG, "Unable to unmute stream $stream", e)
            }
        }
    }

    private companion object {
        const val TAG = "MicBeepSilencer"
        const val SAFETY_RESTORE_MS = 1800L
    }
}
