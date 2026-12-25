package com.example.assistant

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import com.example.model.LanguageMode
import com.example.model.MaxSettings
import com.example.model.VoiceOption
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.UUID

class MaxVoiceEngine(
    context: Context,
    private val onSpeechPartial: (String) -> Unit,
    private val onSpeechFinal: (String) -> Unit,
    private val onSpeechError: (String) -> Unit,
    private val onSpeakingStateChanged: (Boolean) -> Unit
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val beepSilencer = MicBeepSilencer(appContext)

    private var tts: TextToSpeech? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var currentSettings: MaxSettings = MaxSettings()
    private var pendingStartRunnable: Runnable? = null
    private var activeLanguageTag: String = "hi-IN"
    private var clientRetryDone: Boolean = false
    private var useDefaultLocaleFallback: Boolean = false

    private val _isTtsReady = MutableStateFlow(false)
    val isTtsReady: StateFlow<Boolean> = _isTtsReady.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _audioLevel = MutableStateFlow(0f)
    val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    private val _availableVoices = MutableStateFlow<List<VoiceOption>>(emptyList())
    val availableVoices: StateFlow<List<VoiceOption>> = _availableVoices.asStateFlow()

    private val _activeVoiceName = MutableStateFlow("")
    val activeVoiceName: StateFlow<String> = _activeVoiceName.asStateFlow()

    private val _activeVoiceLocale = MutableStateFlow("")
    val activeVoiceLocale: StateFlow<String> = _activeVoiceLocale.asStateFlow()

    init {
        initTts()
    }

    private fun initTts() {
        tts = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                _isTtsReady.value = true
                setupTtsListener()
                refreshVoicesAndApply(currentSettings)
                Log.d(TAG, "TTS initialized successfully")
            } else {
                _isTtsReady.value = false
                Log.e(TAG, "TTS initialization failed with status $status")
            }
        }
    }

    private fun setupTtsListener() {
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                mainHandler.post {
                    _isSpeaking.value = true
                    onSpeakingStateChanged(true)
                }
            }

            override fun onDone(utteranceId: String?) {
                mainHandler.post {
                    _isSpeaking.value = false
                    _audioLevel.value = 0f
                    onSpeakingStateChanged(false)
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                mainHandler.post {
                    _isSpeaking.value = false
                    _audioLevel.value = 0f
                    onSpeakingStateChanged(false)
                }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                mainHandler.post {
                    _isSpeaking.value = false
                    _audioLevel.value = 0f
                    onSpeakingStateChanged(false)
                }
            }
        })
    }

    fun applySettings(settings: MaxSettings) {
        currentSettings = settings
        if (_isTtsReady.value) {
            refreshVoicesAndApply(settings)
        }
    }

    private fun refreshVoicesAndApply(settings: MaxSettings) {
        val engine = tts ?: return
        val rawVoices = runCatching { engine.voices?.toList().orEmpty() }.getOrDefault(emptyList())

        val preferredLocales = when (settings.languageMode) {
            LanguageMode.HINGLISH -> listOf("hi-in", "en-in", "en-us", "en-gb")
            LanguageMode.ENGLISH_IN -> listOf("en-in", "hi-in", "en-gb", "en-us")
            LanguageMode.ENGLISH_US -> listOf("en-us", "en-gb", "en-in", "hi-in")
        }

        val options = rawVoices
            .filter { voice ->
                val tag = voice.locale.toLanguageTag().lowercase()
                tag.startsWith("hi") || tag.startsWith("en")
            }
            .map { voice ->
                VoiceOption(
                    name = voice.name,
                    displayName = buildReadableVoiceName(voice),
                    localeTag = voice.locale.toLanguageTag(),
                    isLikelyMale = isLikelyMaleVoice(voice.name),
                    isNetwork = voice.isNetworkConnectionRequired
                )
            }
            .sortedWith(
                compareByDescending<VoiceOption> { it.isLikelyMale }
                    .thenBy { preferredLocaleRank(it.localeTag, preferredLocales) }
                    .thenBy { it.isNetwork }
                    .thenBy { it.displayName }
            )

        _availableVoices.value = options

        val chosenVoice: Voice? = if (settings.selectedVoiceName.isNotBlank()) {
            rawVoices.firstOrNull { it.name == settings.selectedVoiceName }
        } else {
            pickBestMaleVoice(rawVoices, preferredLocales)
        }

        if (chosenVoice != null) {
            runCatching { engine.voice = chosenVoice }
            _activeVoiceName.value = buildReadableVoiceName(chosenVoice)
            _activeVoiceLocale.value = chosenVoice.locale.toLanguageTag()
        } else {
            val fallbackLocale = Locale.forLanguageTag(settings.languageMode.tag)
            engine.language = fallbackLocale
            _activeVoiceName.value = "Male Baritone (${fallbackLocale.displayLanguage})"
            _activeVoiceLocale.value = fallbackLocale.toLanguageTag()
        }

        engine.setPitch(settings.voicePitch.coerceIn(0.55f, 1.35f))
        engine.setSpeechRate(settings.voiceRate.coerceIn(0.65f, 1.5f))
    }

    private fun pickBestMaleVoice(voices: List<Voice>, preferredLocales: List<String>): Voice? {
        if (voices.isEmpty()) return null
        return voices.maxByOrNull { voice ->
            val name = voice.name.lowercase()
            val localeTag = voice.locale.toLanguageTag().lowercase()
            var score = 0

            val rank = preferredLocaleRank(localeTag, preferredLocales)
            score += (100 - rank * 22).coerceAtLeast(0)

            if (isLikelyMaleVoice(name)) score += 60
            if (isLikelyFemaleVoice(name)) score -= 50
            if (!voice.isNetworkConnectionRequired) score += 12
            if (voice.quality >= Voice.QUALITY_HIGH) score += 10

            score
        }
    }

    private fun preferredLocaleRank(localeTag: String, preferredLocales: List<String>): Int {
        val normalized = localeTag.lowercase()
        val exact = preferredLocales.indexOf(normalized)
        if (exact >= 0) return exact
        val langPrefix = normalized.substringBefore("-")
        val langIdx = preferredLocales.indexOfFirst { it.startsWith("$langPrefix-") }
        return if (langIdx >= 0) langIdx + 1 else 10
    }

    private fun isLikelyMaleVoice(rawName: String): Boolean {
        val n = rawName.lowercase()
        if (isLikelyFemaleVoice(n)) return false
        return MALE_HINTS.any { hint -> n.contains(hint) }
    }

    private fun isLikelyFemaleVoice(rawName: String): Boolean {
        val n = rawName.lowercase()
        return FEMALE_HINTS.any { hint -> n.contains(hint) }
    }

    private fun buildReadableVoiceName(voice: Voice): String {
        val localeLabel = voice.locale.toLanguageTag()
        val genderBadge = when {
            isLikelyMaleVoice(voice.name) -> "Male"
            isLikelyFemaleVoice(voice.name) -> "Standard"
            else -> "Neural"
        }
        val shortCode = voice.name
            .substringAfterLast("-")
            .replace("#", " ")
            .replace("_", " ")
            .take(16)
        return "$genderBadge · $localeLabel ($shortCode)"
    }

    fun speak(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val engine = tts ?: return
        if (!_isTtsReady.value) return

        // Always make sure Max's voice stream is unmuted before speaking
        beepSilencer.restore()
        engine.setPitch(currentSettings.voicePitch.coerceIn(0.55f, 1.35f))
        engine.setSpeechRate(currentSettings.voiceRate.coerceIn(0.65f, 1.5f))
        engine.speak(clean, TextToSpeech.QUEUE_FLUSH, null, UUID.randomUUID().toString())
    }

    /**
     * Stops TTS without triggering onSpeakingStateChanged(false),
     * preventing recursive auto-relisten races when switching to listening or executing.
     */
    fun stopSpeakingSilent() {
        tts?.stop()
        _isSpeaking.value = false
        _audioLevel.value = 0f
    }

    fun stopSpeaking() {
        stopSpeakingSilent()
        onSpeakingStateChanged(false)
    }

    fun startListening(languageTag: String, handoffDelayMs: Long = 160L) {
        activeLanguageTag = languageTag
        clientRetryDone = false
        useDefaultLocaleFallback = false
        scheduleFreshListen(handoffDelayMs)
    }

    private fun scheduleFreshListen(delayMs: Long) {
        pendingStartRunnable?.let { mainHandler.removeCallbacks(it) }
        val task = Runnable { beginFreshListening() }
        pendingStartRunnable = task
        mainHandler.postDelayed(task, delayMs)
    }

    private fun beginFreshListening() {
        stopSpeakingSilent()
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
            _isListening.value = false
            _audioLevel.value = 0f
            onSpeechError("Speech recognition service is not available on this device.")
            return
        }

        // Always reset the SpeechRecognizer instance to eliminate ERROR_CLIENT (5) stale state races
        destroyRecognizerInternal()

        try {
            val recognizer = SpeechRecognizer.createSpeechRecognizer(appContext).apply {
                setRecognitionListener(createRecognitionListener())
            }
            speechRecognizer = recognizer

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
                if (!useDefaultLocaleFallback && activeLanguageTag.isNotBlank()) {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, activeLanguageTag)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, activeLanguageTag)
                }
            }

            _isListening.value = true
            _audioLevel.value = 0.2f
            // Suppress Google SpeechRecognizer start chime without muting ongoing media/TTS
            beepSilencer.suppressBeep(includeMusicIfSilent = true)
            recognizer.startListening(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start listening", e)
            beepSilencer.restore()
            destroyRecognizerInternal()
            _isListening.value = false
            _audioLevel.value = 0f
            onSpeechError("Mic start error: ${e.localizedMessage ?: "unknown"}")
        }
    }

    private fun destroyRecognizerInternal() {
        val current = speechRecognizer
        speechRecognizer = null
        if (current != null) {
            runCatching { current.cancel() }
            runCatching { current.destroy() }
        }
    }

    fun stopListening() {
        mainHandler.post {
            pendingStartRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingStartRunnable = null
            runCatching { speechRecognizer?.stopListening() }
            beepSilencer.restore(delayMs = 260L)
            _isListening.value = false
            _audioLevel.value = 0f
        }
    }

    fun cancelListening() {
        mainHandler.post {
            pendingStartRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingStartRunnable = null
            destroyRecognizerInternal()
            beepSilencer.restore()
            _isListening.value = false
            _audioLevel.value = 0f
        }
    }

    private fun createRecognitionListener() = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            _isListening.value = true
            beepSilencer.restore(delayMs = 250L)
        }

        override fun onBeginningOfSpeech() {
            _isListening.value = true
            beepSilencer.restore()
        }

        override fun onRmsChanged(rmsdB: Float) {
            val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            _audioLevel.value = normalized
        }

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            _isListening.value = false
            _audioLevel.value = 0f
            beepSilencer.suppressBeep(includeMusicIfSilent = true)
        }

        override fun onError(error: Int) {
            Log.w(TAG, "SpeechRecognizer onError code=$error retryDone=$clientRetryDone")
            _isListening.value = false
            _audioLevel.value = 0f
            beepSilencer.restore(delayMs = 220L)
            destroyRecognizerInternal()

            // Automatically recover ONCE from ERROR_CLIENT (5) or ERROR_RECOGNIZER_BUSY (8)
            // using a fresh recognizer and device-default locale fallback.
            if (!clientRetryDone && (error == SpeechRecognizer.ERROR_CLIENT || error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY)) {
                clientRetryDone = true
                useDefaultLocaleFallback = (error == SpeechRecognizer.ERROR_CLIENT)
                scheduleFreshListen(320L)
                return
            }

            val msg = when (error) {
                SpeechRecognizer.ERROR_AUDIO -> "Audio recording issue. Please check mic."
                SpeechRecognizer.ERROR_CLIENT -> "Mic busy tha, Sir. Ek baar phir tap karke bolein."
                SpeechRecognizer.ERROR_NO_MATCH -> "Kuch sunayi nahi diya, Sir. Phir se bolein."
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Awaaz nahi aayi. Mic tap karke phir bolein."
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission required."
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                    "Network issue during voice recognition."
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Voice engine busy tha. Phir se try karein."
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                    "Selected language pack missing. Try English (US) in Systems."
                else -> "Voice recognition failed ($error)."
            }
            onSpeechError(msg)
        }

        override fun onResults(results: Bundle?) {
            _isListening.value = false
            _audioLevel.value = 0f
            beepSilencer.restore(delayMs = 220L)
            destroyRecognizerInternal()
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (text.isNotEmpty()) {
                onSpeechFinal(text)
            } else {
                onSpeechError("Kuch samajh nahi aaya, Sir. Phir se try karein.")
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (partial.isNotEmpty()) {
                onSpeechPartial(partial)
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    fun release() {
        mainHandler.post {
            pendingStartRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingStartRunnable = null
            beepSilencer.restore()
            destroyRecognizerInternal()
            runCatching {
                tts?.stop()
                tts?.shutdown()
            }
            tts = null
            _isTtsReady.value = false
            _isListening.value = false
            _isSpeaking.value = false
        }
    }

    private companion object {
        const val TAG = "MaxVoiceEngine"

        val MALE_HINTS = listOf(
            "male", "man", "rishi", "aaron", "daniel", "arjun", "madhav",
            "prabhat", "david", "mark", "guy", "matthew", "george", "oliver",
            "james", "john", "alex", "tom", "en-in-x-ene", "en-in-x-end",
            "hi-in-x-hie", "hi-in-x-hid", "en-us-x-iol", "en-us-x-iom",
            "en-us-x-tpd", "en-gb-x-rjs", "en-gb-x-gbd", "en-gb-x-fis"
        )

        val FEMALE_HINTS = listOf(
            "female", "woman", "samantha", "heera", "priya", "kalpana",
            "zira", "karen", "tessa", "victoria", "moira", "neerja",
            "en-in-x-ena", "en-in-x-enc", "hi-in-x-hia", "hi-in-x-hic",
            "hi-in-x-cfn", "en-us-x-sfg", "en-us-x-tpf", "en-us-x-iob"
        )
    }
}
