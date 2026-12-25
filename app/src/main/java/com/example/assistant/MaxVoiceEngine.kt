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
import com.example.ai.GeminiTtsEngine
import com.example.model.GeminiMaleVoice
import com.example.model.LanguageMode
import com.example.model.MaxSettings
import com.example.model.VoiceOption
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var tts: TextToSpeech? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var currentSettings: MaxSettings = MaxSettings()
    private var pendingStartRunnable: Runnable? = null
    private var activeLanguageTag: String = "hi-IN"
    private var clientRetryDone: Boolean = false
    private var useDefaultLocaleFallback: Boolean = false
    private var geminiSpeakJob: Job? = null
    private var geminiApiKeyProvider: () -> String = { "" }

    private val geminiTtsEngine = GeminiTtsEngine(
        onSpeakingChanged = { speaking ->
            mainHandler.post {
                _isSpeaking.value = speaking
                if (!speaking) _audioLevel.value = 0f
                onSpeakingStateChanged(speaking)
            }
        },
        onAudioLevel = { level ->
            _audioLevel.value = level
        }
    )

    private val _isTtsReady = MutableStateFlow(false)
    val isTtsReady: StateFlow<Boolean> = _isTtsReady.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _audioLevel = MutableStateFlow(0f)
    val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    // Exclusively exposes the 16 official Gemini male voices (old Android TTS list removed)
    private val _availableVoices = MutableStateFlow<List<VoiceOption>>(
        GeminiMaleVoice.entries.map { voice ->
            VoiceOption(
                name = voice.id,
                displayName = "${voice.title} · ${voice.styleTag}",
                localeTag = "hi-IN",
                isLikelyMale = true,
                isNetwork = true
            )
        }
    )
    val availableVoices: StateFlow<List<VoiceOption>> = _availableVoices.asStateFlow()

    private val _activeVoiceName = MutableStateFlow("Orus · JARVIS Firm")
    val activeVoiceName: StateFlow<String> = _activeVoiceName.asStateFlow()

    private val _activeVoiceLocale = MutableStateFlow("hi-IN")
    val activeVoiceLocale: StateFlow<String> = _activeVoiceLocale.asStateFlow()

    init {
        initFallbackTts()
    }

    fun setGeminiApiKeyProvider(provider: () -> String) {
        geminiApiKeyProvider = provider
    }

    private fun initFallbackTts() {
        tts = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                _isTtsReady.value = true
                setupTtsListener()
                applyFallbackHindiMaleVoice(currentSettings)
                Log.d(TAG, "Backup on-device Hindi TTS initialized")
            } else {
                _isTtsReady.value = false
                Log.e(TAG, "Backup TTS initialization failed with status $status")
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
        val geminiVoice = GeminiMaleVoice.fromId(settings.selectedVoiceName)
        _activeVoiceName.value = "${geminiVoice.title} · ${geminiVoice.styleTag}"
        _activeVoiceLocale.value = settings.languageMode.tag
        if (_isTtsReady.value) {
            applyFallbackHindiMaleVoice(settings)
        }
    }

    private fun applyFallbackHindiMaleVoice(settings: MaxSettings) {
        val engine = tts ?: return
        val rawVoices = runCatching { engine.voices?.toList().orEmpty() }.getOrDefault(emptyList())
        val preferredLocales = when (settings.languageMode) {
            LanguageMode.HINGLISH -> listOf("hi-in", "en-in", "en-us", "en-gb")
            LanguageMode.ENGLISH_IN -> listOf("en-in", "hi-in", "en-gb", "en-us")
            LanguageMode.ENGLISH_US -> listOf("en-us", "en-gb", "en-in", "hi-in")
        }

        val chosenVoice = pickBestMaleVoice(rawVoices, preferredLocales)
        if (chosenVoice != null) {
            runCatching { engine.voice = chosenVoice }
        } else {
            engine.language = Locale.forLanguageTag(settings.languageMode.tag)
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
            score += (100 - rank * 24).coerceAtLeast(0)
            if (isLikelyMaleVoice(name)) score += 70
            if (isLikelyFemaleVoice(name)) score -= 55
            if (voice.quality >= Voice.QUALITY_HIGH) score += 12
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

    fun speak(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return

        beepSilencer.restore()
        stopSpeakingSilent()

        val selectedGemini = GeminiMaleVoice.fromId(currentSettings.selectedVoiceName)
        val apiKey = geminiApiKeyProvider().trim()

        if (apiKey.isNotEmpty()) {
            _isSpeaking.value = true
            geminiSpeakJob = engineScope.launch {
                val played = geminiTtsEngine.speakBlocking(
                    apiKey = apiKey,
                    text = clean,
                    voiceName = selectedGemini.id,
                    speechRate = currentSettings.voiceRate
                )
                if (!played) {
                    speakWithDeviceFallback(clean)
                }
            }
        } else {
            speakWithDeviceFallback(clean)
        }
    }

    private fun speakWithDeviceFallback(text: String) {
        val engine = tts
        if (engine == null || !_isTtsReady.value) {
            _isSpeaking.value = false
            _audioLevel.value = 0f
            onSpeakingStateChanged(false)
            return
        }
        engine.setPitch(currentSettings.voicePitch.coerceIn(0.55f, 1.35f))
        engine.setSpeechRate(currentSettings.voiceRate.coerceIn(0.65f, 1.5f))
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, UUID.randomUUID().toString())
    }

    /**
     * Stops active Gemini TTS or device TTS without firing onSpeakingStateChanged(false),
     * preventing recursive auto-relisten races when switching to listening or executing.
     */
    fun stopSpeakingSilent() {
        geminiSpeakJob?.cancel()
        geminiSpeakJob = null
        geminiTtsEngine.stop()
        tts?.stop()
        _isSpeaking.value = false
        _audioLevel.value = 0f
    }

    fun stopSpeaking() {
        stopSpeakingSilent()
        onSpeakingStateChanged(false)
    }

    fun startListening(languageTag: String, handoffDelayMs: Long = 90L) {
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

        // Always reset recognizer instance to eliminate ERROR_CLIENT (5) stale state races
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
                // Collect top 5 hypotheses so smart command scoring eliminates mishears
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 700L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 650L)
                if (!useDefaultLocaleFallback && activeLanguageTag.isNotBlank()) {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, activeLanguageTag)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, activeLanguageTag)
                }
            }

            _isListening.value = true
            _audioLevel.value = 0.22f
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
            beepSilencer.restore(delayMs = 240L)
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
            beepSilencer.restore(delayMs = 220L)
        }

        override fun onBeginningOfSpeech() {
            _isListening.value = true
            beepSilencer.restore()
        }

        override fun onRmsChanged(rmsdB: Float) {
            // Boosted sensitivity curve so soft Hindi speech visually pulses the orb cleanly
            val normalized = ((rmsdB + 2.5f) / 10f).coerceIn(0f, 1f)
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
            beepSilencer.restore(delayMs = 180L)
            destroyRecognizerInternal()

            if (!clientRetryDone && (error == SpeechRecognizer.ERROR_CLIENT || error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY)) {
                clientRetryDone = true
                useDefaultLocaleFallback = (error == SpeechRecognizer.ERROR_CLIENT)
                scheduleFreshListen(220L)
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
                    "Selected language pack missing. Try English (IN) in Systems."
                else -> "Voice recognition failed ($error)."
            }
            onSpeechError(msg)
        }

        override fun onResults(results: Bundle?) {
            _isListening.value = false
            _audioLevel.value = 0f
            beepSilencer.restore(delayMs = 180L)
            destroyRecognizerInternal()

            val candidates = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            val confidences = results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
            val best = pickBestTranscript(candidates, confidences)

            if (best.isNotEmpty()) {
                onSpeechFinal(best)
            } else {
                onSpeechError("Kuch samajh nahi aaya, Sir. Phir se try karein.")
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val candidates = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            val partial = pickBestTranscript(candidates, null)
            if (partial.isNotEmpty()) {
                onSpeechPartial(partial)
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    /**
     * Scores up to 5 SpeechRecognizer hypotheses using recognizer confidence plus
     * command-vocabulary & router matching so misheard Hinglish/Hindi commands resolve accurately.
     */
    private fun pickBestTranscript(
        candidates: List<String>,
        confidences: FloatArray?
    ): String {
        if (candidates.isEmpty()) return ""
        if (candidates.size == 1) return candidates.first().trim()

        var bestText = candidates.first().trim()
        var bestScore = Float.NEGATIVE_INFINITY

        candidates.forEachIndexed { idx, raw ->
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return@forEachIndexed

            val baseConf = confidences?.getOrNull(idx)?.takeIf { it >= 0f }
                ?: (1f - idx * 0.14f).coerceAtLeast(0.2f)
            var score = baseConf * 100f

            // Strong boost if this exact hypothesis resolves cleanly as a Max command
            if (MaxFastCommandRouter.tryRoute(trimmed) != null) {
                score += 48f
            }

            val lower = trimmed.lowercase()
            val keywordHits = COMMAND_ACCURACY_KEYWORDS.count { lower.contains(it) }
            score += keywordHits * 10f

            if (score > bestScore) {
                bestScore = score
                bestText = trimmed
            }
        }

        return bestText
    }

    fun release() {
        mainHandler.post {
            pendingStartRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingStartRunnable = null
            geminiSpeakJob?.cancel()
            geminiSpeakJob = null
            geminiTtsEngine.stop()
            beepSilencer.restore()
            destroyRecognizerInternal()
            runCatching {
                tts?.stop()
                tts?.shutdown()
            }
            tts = null
            engineScope.cancel()
            _isTtsReady.value = false
            _isListening.value = false
            _isSpeaking.value = false
        }
    }

    private companion object {
        const val TAG = "MaxVoiceEngine"

        val COMMAND_ACCURACY_KEYWORDS = listOf(
            "youtube", "call", "phone", "dad", "papa", "mummy", "mom", "bhai",
            "scroll", "open", "kholo", "chalao", "play", "song", "gana", "video",
            "whatsapp", "chrome", "camera", "settings", "torch", "flashlight",
            "volume", "back", "home", "mute", "click", "type", "screen",
            "कॉल", "फोन", "पापा", "मम्मी", "यूट्यूब", "खोलो", "चलाओ",
            "नीचे", "ऊपर", "टॉर्च", "फ्लैशलाइट", "वॉल्यूम", "बैक", "होम"
        )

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
