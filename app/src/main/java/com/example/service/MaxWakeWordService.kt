package com.example.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.assistant.MicBeepSilencer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class MaxWakeWordService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var beepSilencer: MicBeepSilencer
    private var speechRecognizer: SpeechRecognizer? = null
    private var isListeningNow = false
    private var isDestroyed = false
    private var lastTriggerMs = 0L
    private var highSensitivity = true
    private var languageTag = "hi-IN"

    private val restartRunnable = Runnable {
        if (!isDestroyed && !_isPaused.value) {
            startWakeListening()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        beepSilencer = MicBeepSilencer(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent?.hasExtra(EXTRA_HIGH_SENSITIVITY) == true) {
            highSensitivity = intent.getBooleanExtra(EXTRA_HIGH_SENSITIVITY, true)
        }
        intent?.getStringExtra(EXTRA_LANGUAGE_TAG)?.takeIf { it.isNotBlank() }?.let {
            languageTag = it
        }

        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            Log.w(TAG, "Cannot start wake word service without RECORD_AUDIO permission")
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.e(TAG, "startForeground failed", e)
            stopSelf()
            return START_NOT_STICKY
        }

        _isRunning.value = true
        scheduleRestart(180L)
        return START_STICKY
    }

    private fun startWakeListening() {
        if (isDestroyed || _isPaused.value || isListeningNow) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Log.w(TAG, "SpeechRecognizer unavailable on device")
            return
        }

        try {
            if (speechRecognizer == null) {
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                    setRecognitionListener(createListener())
                }
            }

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageTag)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 700L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 800L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 600L)
            }

            isListeningNow = true
            // Silence Google SpeechRecognizer open beep in background wake loop
            beepSilencer.suppressBeep(includeMusicIfSilent = false)
            speechRecognizer?.startListening(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Wake startListening failed", e)
            beepSilencer.restore()
            isListeningNow = false
            resetRecognizer()
            scheduleRestart(900L)
        }
    }

    private fun stopWakeListeningInternal() {
        mainHandler.removeCallbacks(restartRunnable)
        isListeningNow = false
        try {
            speechRecognizer?.cancel()
        } catch (_: Exception) {
            // Ignore
        }
    }

    private fun resetRecognizer() {
        try {
            speechRecognizer?.destroy()
        } catch (_: Exception) {
            // Ignore
        }
        speechRecognizer = null
    }

    private fun scheduleRestart(delayMs: Long) {
        mainHandler.removeCallbacks(restartRunnable)
        if (!isDestroyed && !_isPaused.value) {
            mainHandler.postDelayed(restartRunnable, delayMs)
        }
    }

    private fun createListener() = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            isListeningNow = true
            beepSilencer.restore(delayMs = 260L)
        }

        override fun onBeginningOfSpeech() {
            beepSilencer.restore()
        }
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            isListeningNow = false
            beepSilencer.suppressBeep(includeMusicIfSilent = false)
        }

        override fun onError(error: Int) {
            isListeningNow = false
            beepSilencer.restore(delayMs = 200L)
            val delay = when (error) {
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 800L
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> 1400L
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    stopSelf()
                    return
                }
                else -> 160L
            }
            if (error == SpeechRecognizer.ERROR_CLIENT || error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
                resetRecognizer()
            }
            scheduleRestart(delay)
        }

        override fun onResults(results: Bundle?) {
            isListeningNow = false
            beepSilencer.restore(delayMs = 160L)
            val candidates = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            if (handleCandidates(candidates, isPartial = false)) {
                return
            }
            scheduleRestart(140L)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val candidates = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            handleCandidates(candidates, isPartial = true)
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun handleCandidates(candidates: List<String>, isPartial: Boolean): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastTriggerMs < TRIGGER_COOLDOWN_MS) return false

        for (raw in candidates) {
            val match = extractWakeCommand(raw, highSensitivity) ?: continue
            // For partial results, fire immediately on bare "max" or once inline command is ready
            if (isPartial && match.inlineCommand.isNotBlank() && match.inlineCommand.length < 4) {
                continue
            }
            lastTriggerMs = now
            Log.d(TAG, "Wake word detected! raw='$raw' inline='${match.inlineCommand}'")
            triggerMaxAssistant(match.inlineCommand)
            return true
        }
        return false
    }

    private fun triggerMaxAssistant(inlineCommand: String) {
        stopWakeListeningInternal()
        playWakeFeedback()

        // Pause briefly while foreground Max takes the microphone
        _isPaused.value = true

        val wakeIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            )
            putExtra(EXTRA_WAKE_TRIGGERED, true)
            putExtra(EXTRA_START_LIVE, true)
            if (inlineCommand.isNotBlank()) {
                putExtra(EXTRA_INLINE_COMMAND, inlineCommand)
            }
        }
        startActivity(wakeIntent)
    }

    private fun playWakeFeedback() {
        // Silent haptic pulse only — no click or beep chime sound
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createOneShot(45L, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(45L)
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Max Wake Word",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Listens in background for 'Hey Max' wake word"
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, MaxWakeWordService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Max AI Wake Word Active")
            .setContentText("Say \"Hey Max\" from Home or any app")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPending)
            .addAction(0, "Stop", stopPending)
            .build()
    }

    override fun onDestroy() {
        isDestroyed = true
        stopWakeListeningInternal()
        beepSilencer.restore()
        resetRecognizer()
        _isRunning.value = false
        _isPaused.value = false
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    private data class WakeMatch(val inlineCommand: String)

    companion object {
        private const val TAG = "MaxWakeWordSvc"
        private const val CHANNEL_ID = "max_wake_word_channel"
        private const val NOTIFICATION_ID = 4107
        private const val TRIGGER_COOLDOWN_MS = 1100L

        const val ACTION_STOP = "com.example.ACTION_STOP_WAKE_WORD"
        const val EXTRA_HIGH_SENSITIVITY = "com.example.EXTRA_HIGH_SENSITIVITY"
        const val EXTRA_LANGUAGE_TAG = "com.example.EXTRA_LANGUAGE_TAG"
        const val EXTRA_WAKE_TRIGGERED = "com.example.EXTRA_WAKE_TRIGGERED"
        const val EXTRA_START_LIVE = "com.example.EXTRA_START_LIVE"
        const val EXTRA_INLINE_COMMAND = "com.example.EXTRA_INLINE_COMMAND"

        private val STRICT_WAKE_REGEX = Regex(
            "(?:^|\\s)(?:hey\\s+|ok\\s+|hello\\s+|hi\\s+|sun\\s+|suno\\s+|सुनो\\s+|अरे\\s+|हे\\s+)?(max|maxx|macs|macks|मैक्स|मॅक्स|मेक्स|माक्स)(?:\\b|[\\s,!.?]+)(.*)$",
            RegexOption.IGNORE_CASE
        )

        private val HIGH_SENS_WAKE_REGEX = Regex(
            "(?:^|\\s)(?:hey\\s+|ok\\s+|hello\\s+|hi\\s+|sun\\s+|suno\\s+|सुनो\\s+|अरे\\s+|हे\\s+)?(max|maxx|macs|macks|mack|mac|mex|marks|mag|mags|mix|matt|maths|मैक्स|मॅक्स|मेक्स|मक्स|माक्स|मैक्स्|मैक|मेक्स्|मिक्स|मॅक्स्)(?:\\b|[\\s,!.?]+)(.*)$",
            RegexOption.IGNORE_CASE
        )

        @Volatile
        private var instance: MaxWakeWordService? = null

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _isPaused = MutableStateFlow(false)

        fun setPaused(paused: Boolean) {
            _isPaused.value = paused
            val svc = instance ?: return
            svc.mainHandler.post {
                if (paused) {
                    svc.stopWakeListeningInternal()
                    svc.resetRecognizer()
                } else {
                    svc.scheduleRestart(550L)
                }
            }
        }

        fun updateConfig(highSensitivity: Boolean, languageTag: String) {
            val svc = instance ?: return
            svc.highSensitivity = highSensitivity
            svc.languageTag = languageTag
        }

        private fun extractWakeCommand(raw: String, highSensitivity: Boolean): WakeMatch? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val regex = if (highSensitivity) HIGH_SENS_WAKE_REGEX else STRICT_WAKE_REGEX
            val result = regex.find(trimmed) ?: return null
            val after = result.groupValues.getOrNull(2)?.trim()?.trim(',', '.', '!', '?').orEmpty()
            return WakeMatch(inlineCommand = after)
        }
    }
}
