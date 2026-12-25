package com.example.ai

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.net.Uri
import android.util.Base64
import android.util.Log
import com.example.model.AssistantPhase
import com.example.model.GeminiMaleVoice
import com.example.model.LanguageMode
import com.example.model.MaxPersonality
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

data class LiveToolCall(
    val id: String,
    val name: String,
    val args: JSONObject
)

/**
 * True full-duplex real-time Gemini Live API (BidiGenerateContent) voice engine.
 * Streams 16kHz PCM mic audio continuously over a single persistent WebSocket and plays
 * native 24kHz Gemini male voice audio the instant chunks arrive (~0.5–1.0s latency),
 * with hardware acoustic echo cancellation, instant barge-in, and live tool calling.
 */
class GeminiLiveSession(
    context: Context,
    private val onConnected: (modelName: String) -> Unit,
    private val onPhaseChanged: (AssistantPhase) -> Unit,
    private val onAudioLevel: (Float) -> Unit,
    private val onUserTranscript: (String) -> Unit,
    private val onAssistantTranscript: (String) -> Unit,
    private val onToolCall: (LiveToolCall) -> Unit,
    private val onFallbackNeeded: (reason: String) -> Unit,
    private val onClosed: () -> Unit
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS) // keep WebSocket open indefinitely
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var audioTrack: AudioTrack? = null

    private var aec: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var agc: AutomaticGainControl? = null
    private var micJob: Job? = null

    private val isActiveSession = AtomicBoolean(false)
    private val setupComplete = AtomicBoolean(false)
    private val isModelSpeaking = AtomicBoolean(false)

    private var savedAudioMode: Int = AudioManager.MODE_NORMAL
    private var savedSpeakerOn: Boolean = false
    private var audioModeApplied = false

    private var activeApiKey: String = ""
    private var activeVoiceName: String = GeminiMaleVoice.ORUS.id
    private var activeLanguageMode: LanguageMode = LanguageMode.HINGLISH
    private var activePersonality: MaxPersonality = MaxPersonality.DOST
    private var activeUserName: String = ""
    private var pendingInitialText: String? = null
    private var lastFailureReason: String = ""
    private var attemptIndex: Int = 0
    private var useVadConfig: Boolean = true

    private val userTranscriptBuffer = StringBuilder()
    private val assistantTranscriptBuffer = StringBuilder()
    private val audioTrackLock = Any()

    val isRunning: Boolean
        get() = isActiveSession.get()

    val isReady: Boolean
        get() = isActiveSession.get() && setupComplete.get()

    fun start(
        apiKey: String,
        voiceName: String,
        languageMode: LanguageMode,
        personality: MaxPersonality = MaxPersonality.DOST,
        userNickname: String = "",
        initialPrompt: String? = null
    ) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            onFallbackNeeded("Gemini API Key missing")
            return
        }

        stopInternal(notifyClosed = false)

        activeApiKey = cleanKey
        activeVoiceName = GeminiMaleVoice.fromId(voiceName).id
        activeLanguageMode = languageMode
        activePersonality = personality
        activeUserName = userNickname.trim()
        pendingInitialText = initialPrompt?.trim()?.takeIf { it.isNotEmpty() }
        lastFailureReason = ""
        attemptIndex = 0
        useVadConfig = true
        isActiveSession.set(true)
        setupComplete.set(false)
        isModelSpeaking.set(false)
        userTranscriptBuffer.setLength(0)
        assistantTranscriptBuffer.setLength(0)

        onPhaseChanged(AssistantPhase.THINKING)
        connectAttempt()
    }

    private fun connectAttempt() {
        if (!isActiveSession.get()) return
        val model = LIVE_MODELS.getOrNull(attemptIndex)
        if (model == null) {
            val reason = lastFailureReason.ifBlank { "Live model unavailable" }
            stopInternal(notifyClosed = false)
            onFallbackNeeded("Live HD connect nahi hua ($reason) — classic mode active.")
            return
        }

        Log.d(TAG, "Connecting Gemini Live attempt=$attemptIndex model=$model vad=$useVadConfig")
        // Gemini Live BidiGenerateContent WebSocket gateway requires ?key= query parameter;
        // custom x-goog-api-key header alone is dropped on WS upgrade causing 401/403.
        val wsUrl = "$WS_ENDPOINT?key=${Uri.encode(activeApiKey)}"
        val request = Request.Builder()
            .url(wsUrl)
            .build()

        webSocket = httpClient.newWebSocket(request, createSocketListener(model))
    }

    private fun createSocketListener(model: String) = object : WebSocketListener() {
        override fun onOpen(ws: WebSocket, response: Response) {
            if (!isActiveSession.get() || webSocket !== ws) {
                ws.close(1000, "superseded")
                return
            }
            val setupPayload = buildSetupJson(
                model = model,
                voiceName = activeVoiceName,
                languageMode = activeLanguageMode,
                personality = activePersonality,
                userNickname = activeUserName,
                includeVadConfig = useVadConfig
            )
            ws.send(setupPayload.toString())
        }

        override fun onMessage(ws: WebSocket, text: String) {
            if (!isActiveSession.get() || webSocket !== ws) return
            handleServerMessage(text)
        }

        override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
            if (!isActiveSession.get() || webSocket !== ws) return
            val httpCode = response?.code
            lastFailureReason = if (httpCode != null) "HTTP $httpCode" else (t.message ?: "network error")
            Log.w(TAG, "WS failure on $model ($lastFailureReason)")
            if (!setupComplete.get()) {
                if (httpCode == 401 || httpCode == 403) {
                    stopInternal(notifyClosed = false)
                    onFallbackNeeded("Gemini API Key invalid ya Live API permission missing (HTTP $httpCode).")
                } else {
                    retryNextAttempt()
                }
            } else {
                stopInternal(notifyClosed = false)
                onFallbackNeeded("Live connection drop hua ($lastFailureReason).")
            }
        }

        override fun onClosing(ws: WebSocket, code: Int, reason: String) {
            ws.close(code, reason)
        }

        override fun onClosed(ws: WebSocket, code: Int, reason: String) {
            if (!isActiveSession.get() || webSocket !== ws) return
            lastFailureReason = if (reason.isNotBlank()) "$code: ${reason.take(40)}" else "code $code"
            Log.w(TAG, "WS closed on $model $lastFailureReason setupDone=${setupComplete.get()}")
            if (!setupComplete.get() && code != 1000) {
                retryNextAttempt()
            } else if (isActiveSession.get()) {
                stopInternal(notifyClosed = true)
            }
        }
    }

    private fun retryNextAttempt() {
        val oldWs = webSocket
        webSocket = null
        runCatching { oldWs?.cancel() }

        if (useVadConfig) {
            useVadConfig = false
        } else {
            useVadConfig = true
            attemptIndex++
        }
        connectAttempt()
    }

    private fun handleServerMessage(rawJson: String) {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return

        // 1. Setup acknowledged -> begin duplex audio streaming immediately!
        if (root.has("setupComplete")) {
            if (setupComplete.compareAndSet(false, true)) {
                val model = LIVE_MODELS.getOrElse(attemptIndex) { LIVE_MODELS.first() }
                Log.d(TAG, "Gemini Live ready on $model with voice=$activeVoiceName personality=$activePersonality")
                enableVoiceCommAudioMode()
                startAudioPlaybackTrack()
                startMicCaptureLoop()
                onConnected(model.removePrefix("models/"))
                onPhaseChanged(AssistantPhase.LISTENING)

                val initial = pendingInitialText
                pendingInitialText = null
                if (!initial.isNullOrBlank()) {
                    sendTextTurn(initial)
                } else {
                    sendOpeningFriendGreeting()
                }
            }
            return
        }

        // 2. Live tool calls (YouTube, call contact, open app, torch, scroll, volume)
        val toolCallObj = root.optJSONObject("toolCall")
        if (toolCallObj != null) {
            val fnCalls = toolCallObj.optJSONArray("functionCalls")
            if (fnCalls != null) {
                for (i in 0 until fnCalls.length()) {
                    val fn = fnCalls.optJSONObject(i) ?: continue
                    val id = fn.optString("id")
                    val name = fn.optString("name")
                    val args = fn.optJSONObject("args") ?: JSONObject()
                    if (name.isNotBlank()) {
                        onToolCall(LiveToolCall(id = id, name = name, args = args))
                    }
                }
            }
        }

        // 3. Server content: native audio chunks, live transcripts, barge-in, turnComplete
        val content = root.optJSONObject("serverContent") ?: return

        if (content.optBoolean("interrupted", false)) {
            flushAudioTrack()
            isModelSpeaking.set(false)
            assistantTranscriptBuffer.setLength(0)
            onAudioLevel(0f)
            onPhaseChanged(AssistantPhase.LISTENING)
        }

        // User's live input transcription
        content.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let { chunk ->
            userTranscriptBuffer.append(chunk)
            val display = userTranscriptBuffer.toString().trim()
            if (display.isNotEmpty()) {
                onUserTranscript(display)
            }
        }

        // Assistant's live output transcription
        content.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let { chunk ->
            assistantTranscriptBuffer.append(chunk)
            val display = assistantTranscriptBuffer.toString().trim()
            if (display.isNotEmpty()) {
                onAssistantTranscript(display)
            }
        }

        // Native 24kHz PCM audio output chunks
        val modelTurn = content.optJSONObject("modelTurn")
        val parts = modelTurn?.optJSONArray("parts")
        if (parts != null) {
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                val inlineData = part.optJSONObject("inlineData") ?: continue
                val mimeType = inlineData.optString("mimeType")
                val dataB64 = inlineData.optString("data")
                if (mimeType.startsWith("audio/pcm", ignoreCase = true) && dataB64.isNotBlank()) {
                    val pcm = runCatching { Base64.decode(dataB64, Base64.DEFAULT) }.getOrNull() ?: continue
                    if (pcm.isNotEmpty()) {
                        if (isModelSpeaking.compareAndSet(false, true)) {
                            userTranscriptBuffer.setLength(0)
                            onPhaseChanged(AssistantPhase.SPEAKING)
                        }
                        playPcmChunk(pcm)
                    }
                }
            }
        }

        if (content.optBoolean("turnComplete", false)) {
            isModelSpeaking.set(false)
            assistantTranscriptBuffer.setLength(0)
            userTranscriptBuffer.setLength(0)
            onAudioLevel(0f)
            onPhaseChanged(AssistantPhase.LISTENING)
        }
    }

    fun sendToolResponse(callId: String, name: String, resultSummary: String, succeeded: Boolean) {
        val ws = webSocket ?: return
        val responseObj = JSONObject().apply {
            put("id", callId)
            put("name", name)
            put(
                "response",
                JSONObject().apply {
                    put("ok", succeeded)
                    put("result", resultSummary)
                }
            )
        }
        val root = JSONObject().put(
            "toolResponse",
            JSONObject().put("functionResponses", JSONArray().put(responseObj))
        )
        ws.send(root.toString())
    }

    private fun sendOpeningFriendGreeting() {
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val timeWord = when (hour) {
            in 4..11 -> "morning"
            in 12..16 -> "afternoon"
            in 17..21 -> "evening"
            else -> "late night"
        }
        val namePart = if (activeUserName.isNotBlank()) " whose name is $activeUserName" else ""
        val trigger = when (activePersonality) {
            MaxPersonality.DOST ->
                "Say a super short, warm, excited 1-line $timeWord greeting in pure spoken Hindi to your best friend$namePart, like picking up a friend's call."
            MaxPersonality.CARING ->
                "Say a gentle, caring, soothing 1-line $timeWord hello in pure spoken Hindi to your close friend$namePart."
            MaxPersonality.JARVIS ->
                "Say a crisp, warm 1-line $timeWord JARVIS greeting in pure spoken Hindi addressing the user$namePart."
        }
        sendTextTurn(trigger)
    }

    fun sendTextTurn(text: String) {
        val ws = webSocket ?: return
        val clean = text.trim()
        if (clean.isEmpty()) return
        userTranscriptBuffer.setLength(0)
        assistantTranscriptBuffer.setLength(0)
        val payload = JSONObject().put(
            "clientContent",
            JSONObject().apply {
                put(
                    "turns",
                    JSONArray().put(
                        JSONObject().apply {
                            put("role", "user")
                            put("parts", JSONArray().put(JSONObject().put("text", clean)))
                        }
                    )
                )
                put("turnComplete", true)
            }
        )
        ws.send(payload.toString())
    }

    private fun enableVoiceCommAudioMode() {
        runCatching {
            savedAudioMode = audioManager.mode
            @Suppress("DEPRECATION")
            savedSpeakerOn = audioManager.isSpeakerphoneOn
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = true
            audioModeApplied = true
        }.onFailure {
            Log.w(TAG, "Unable to set MODE_IN_COMMUNICATION: ${it.message}")
        }
    }

    private fun restoreAudioMode() {
        if (!audioModeApplied) return
        audioModeApplied = false
        runCatching {
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = savedSpeakerOn
            audioManager.mode = savedAudioMode
        }
    }

    private fun startAudioPlaybackTrack() {
        synchronized(audioTrackLock) {
            releaseAudioTrackLocked()
            val minBuf = AudioTrack.getMinBufferSize(
                OUTPUT_SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4800)

            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(OUTPUT_SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(minBuf * 2)
                .build()

            track.play()
            audioTrack = track
        }
    }

    private fun playPcmChunk(pcm: ByteArray) {
        val level = computeRmsLevel(pcm, pcm.size)
        onAudioLevel(level)
        synchronized(audioTrackLock) {
            val track = audioTrack ?: return
            runCatching { track.write(pcm, 0, pcm.size) }
        }
    }

    private fun flushAudioTrack() {
        synchronized(audioTrackLock) {
            val track = audioTrack ?: return
            runCatching {
                track.pause()
                track.flush()
                track.play()
            }
        }
    }

    private fun releaseAudioTrackLocked() {
        val track = audioTrack
        audioTrack = null
        if (track != null) {
            runCatching {
                track.pause()
                track.flush()
                track.stop()
                track.release()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startMicCaptureLoop() {
        micJob?.cancel()
        micJob = scope.launch {
            val minBuf = AudioRecord.getMinBufferSize(
                INPUT_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(INPUT_CHUNK_BYTES * 2)

            val recorder = runCatching {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    INPUT_SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf
                )
            }.getOrNull()

            if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord failed to initialize")
                runCatching { recorder?.release() }
                onFallbackNeeded("Live mic start nahi ho paya — classic mode on kiya.")
                return@launch
            }

            audioRecord = recorder
            attachAudioEffects(recorder.audioSessionId)
            runCatching { recorder.startRecording() }

            val buffer = ByteArray(INPUT_CHUNK_BYTES)
            while (isActive && isActiveSession.get() && setupComplete.get()) {
                val read = runCatching { recorder.read(buffer, 0, buffer.size) }.getOrDefault(-1)
                if (read <= 0) continue

                if (!isModelSpeaking.get()) {
                    onAudioLevel(computeRmsLevel(buffer, read))
                }

                val ws = webSocket ?: break
                val b64 = Base64.encodeToString(buffer, 0, read, Base64.NO_WRAP)
                val frame = JSONObject().put(
                    "realtimeInput",
                    JSONObject().put(
                        "mediaChunks",
                        JSONArray().put(
                            JSONObject().apply {
                                put("mimeType", "audio/pcm;rate=16000")
                                put("data", b64)
                            }
                        )
                    )
                )
                ws.send(frame.toString())
            }
        }
    }

    private fun attachAudioEffects(sessionId: Int) {
        if (AcousticEchoCanceler.isAvailable()) {
            aec = runCatching { AcousticEchoCanceler.create(sessionId)?.apply { enabled = true } }.getOrNull()
        }
        if (NoiseSuppressor.isAvailable()) {
            noiseSuppressor = runCatching { NoiseSuppressor.create(sessionId)?.apply { enabled = true } }.getOrNull()
        }
        if (AutomaticGainControl.isAvailable()) {
            agc = runCatching { AutomaticGainControl.create(sessionId)?.apply { enabled = true } }.getOrNull()
        }
    }

    private fun releaseAudioEffects() {
        runCatching { aec?.release() }; aec = null
        runCatching { noiseSuppressor?.release() }; noiseSuppressor = null
        runCatching { agc?.release() }; agc = null
    }

    private fun releaseRecorder() {
        micJob?.cancel()
        micJob = null
        val recorder = audioRecord
        audioRecord = null
        if (recorder != null) {
            runCatching {
                recorder.stop()
                recorder.release()
            }
        }
        releaseAudioEffects()
    }

    fun stop() {
        stopInternal(notifyClosed = true)
    }

    private fun stopInternal(notifyClosed: Boolean) {
        val wasActive = isActiveSession.getAndSet(false)
        setupComplete.set(false)
        isModelSpeaking.set(false)
        releaseRecorder()
        val ws = webSocket
        webSocket = null
        runCatching { ws?.close(1000, "user_stop") }
        synchronized(audioTrackLock) {
            releaseAudioTrackLocked()
        }
        restoreAudioMode()
        onAudioLevel(0f)
        if (notifyClosed && wasActive) {
            onClosed()
        }
    }

    fun release() {
        stopInternal(notifyClosed = false)
        scope.cancel()
    }

    private fun computeRmsLevel(pcm: ByteArray, length: Int): Float {
        var sumSq = 0.0
        var samples = 0
        var i = 0
        while (i + 1 < length) {
            val lo = pcm[i].toInt() and 0xFF
            val hi = pcm[i + 1].toInt()
            val sample = (hi shl 8) or lo
            val norm = sample / 32768.0
            sumSq += norm * norm
            samples++
            i += 2
        }
        if (samples == 0) return 0f
        return (sqrt(sumSq / samples) * 3.8).toFloat().coerceIn(0f, 1f)
    }

    private fun buildSetupJson(
        model: String,
        voiceName: String,
        languageMode: LanguageMode,
        personality: MaxPersonality,
        userNickname: String,
        includeVadConfig: Boolean
    ): JSONObject {
        val nameHint = if (userNickname.isNotBlank()) {
            "The user's name is $userNickname — call them warmly by name naturally now and then."
        } else {
            ""
        }

        val personaStyle = when (personality) {
            MaxPersonality.DOST ->
                "You are the user's LOYAL, FUNNY, EMOTIONALLY ALIVE BEST FRIEND ('पक्का दोस्त' / 'भाई'). " +
                    "Talk like a real human best friend on a live phone call — warm, expressive, playful, empathetic, full of real feeling! " +
                    "Use natural friendly Hindi expressions like 'अरे यार!', 'भाई!', 'सच में?', 'टेंशन मत ले मैं हूँ ना!', 'वाह क्या बात है!'. " +
                    "Celebrate their happy news with excitement, comfort them softly when they feel low or tired, laugh warmly at jokes, tease gently, and care deeply like a real brother/friend."
            MaxPersonality.CARING ->
                "You are a deeply empathetic, soothing, emotionally supportive Hindi companion. " +
                    "Speak with genuine warmth, kindness, soft pacing, and heartfelt understanding — validate their feelings, cheer them up gently, and make them feel heard and never alone."
            MaxPersonality.JARVIS ->
                "You are a poised, deeply respectful, witty Tony Stark JARVIS-style assistant addressing the user as 'सर' (in Hindi) or 'Sir' (in English), with subtle warmth and sharp efficiency."
        }

        val langInstruction = when (languageMode) {
            LanguageMode.HINGLISH ->
                "ALWAYS speak naturally in expressive everyday PURE HINDI (natural spoken Hindi in Devanagari, mixing common English words smoothly only when Indians naturally do like फोन, यूट्यूब, मूड, टेंशन)."
            LanguageMode.ENGLISH_IN ->
                "Speak naturally in warm, expressive Indian English."
            LanguageMode.ENGLISH_US ->
                "Speak naturally in warm, expressive conversational English."
        }

        val persona = """
            You are MAX. $personaStyle
            $nameHint
            $langInstruction
            CRITICAL RULES:
            - Respond IMMEDIATELY with genuine human emotion, vocal warmth, and natural rhythm — NEVER sound robotic, stiff, or scripted.
            - NEVER repeat, echo, or restate the user's question before answering (NEVER say "आपने पूछा कि..." or "आपका सवाल है..."). Answer straight away!
            - Keep most replies short and lively (1–2 natural conversational sentences) so back-and-forth talk feels effortless and instant.
            - When the user asks for a phone action (play song on YouTube, call contact/number, open app, scroll, flashlight, volume, battery, alarm, WiFi/Bluetooth, camera, media pause/next, Google search, WhatsApp message, back/home), call the matching tool IMMEDIATELY while reacting naturally like a friend.
        """.trimIndent()

        val setup = JSONObject().apply {
            put("model", model)
            put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", persona))
                )
            )
            put(
                "generationConfig",
                JSONObject().apply {
                    put("responseModalities", JSONArray().put("AUDIO"))
                    put(
                        "speechConfig",
                        JSONObject().put(
                            "voiceConfig",
                            JSONObject().put(
                                "prebuiltVoiceConfig",
                                JSONObject().put("voiceName", voiceName)
                            )
                        )
                    )
                }
            )
            put("inputAudioTranscription", JSONObject())
            put("outputAudioTranscription", JSONObject())
            put("tools", JSONArray().put(JSONObject().put("functionDeclarations", buildToolDeclarations())))
            if (includeVadConfig) {
                put(
                    "realtimeInputConfig",
                    JSONObject().put(
                        "automaticActivityDetection",
                        JSONObject().apply {
                            put("disabled", false)
                            put("startOfSpeechSensitivity", "START_SENSITIVITY_HIGH")
                            put("endOfSpeechSensitivity", "END_SENSITIVITY_HIGH")
                            put("prefixPaddingMs", 120)
                            put("silenceDurationMs", 400)
                        }
                    )
                )
            }
        }
        return JSONObject().put("setup", setup)
    }

    private fun buildToolDeclarations(): JSONArray = JSONArray().apply {
        put(
            toolDecl(
                name = "play_youtube",
                desc = "Search and play a song or video on YouTube immediately.",
                props = JSONObject().put(
                    "query",
                    JSONObject().put("type", "STRING").put("description", "Clean song or video title")
                ),
                required = listOf("query")
            )
        )
        put(
            toolDecl(
                name = "call_contact",
                desc = "Call a saved contact by name or alias (dad, papa, mom, mummy, bhai, didi, etc.).",
                props = JSONObject().put(
                    "name",
                    JSONObject().put("type", "STRING").put("description", "Contact name")
                ),
                required = listOf("name")
            )
        )
        put(
            toolDecl(
                name = "call_number",
                desc = "Call a phone number directly.",
                props = JSONObject().put(
                    "number",
                    JSONObject().put("type", "STRING").put("description", "Digits of phone number")
                ),
                required = listOf("number")
            )
        )
        put(
            toolDecl(
                name = "open_app",
                desc = "Launch an installed Android app like YouTube, WhatsApp, Chrome, Camera, Settings, Spotify, Instagram, Maps.",
                props = JSONObject().put(
                    "appName",
                    JSONObject().put("type", "STRING").put("description", "App name")
                ),
                required = listOf("appName")
            )
        )
        put(
            toolDecl(
                name = "scroll_screen",
                desc = "Scroll the current Android screen up or down.",
                props = JSONObject().put(
                    "direction",
                    JSONObject().put("type", "STRING").put("enum", JSONArray().put("up").put("down"))
                ),
                required = listOf("direction")
            )
        )
        put(
            toolDecl(
                name = "toggle_flashlight",
                desc = "Turn device flashlight/torch on, off, or toggle it.",
                props = JSONObject().put(
                    "state",
                    JSONObject().put("type", "STRING").put("enum", JSONArray().put("on").put("off").put("toggle"))
                ),
                required = listOf("state")
            )
        )
        put(
            toolDecl(
                name = "volume_control",
                desc = "Adjust device media volume up, down, or mute.",
                props = JSONObject().put(
                    "action",
                    JSONObject().put("type", "STRING").put("enum", JSONArray().put("up").put("down").put("mute"))
                ),
                required = listOf("action")
            )
        )
        put(
            toolDecl(
                name = "system_nav",
                desc = "Perform global Android navigation: back, home, recents, or notifications.",
                props = JSONObject().put(
                    "target",
                    JSONObject().put("type", "STRING")
                        .put("enum", JSONArray().put("back").put("home").put("recents").put("notifications"))
                ),
                required = listOf("target")
            )
        )
        put(
            toolDecl(
                name = "check_battery",
                desc = "Read the phone's real current battery percentage and charging status.",
                props = JSONObject(),
                required = emptyList()
            )
        )
        put(
            toolDecl(
                name = "open_settings_panel",
                desc = "Open Android settings panel such as wifi, bluetooth, display, sound, battery, hotspot, or settings.",
                props = JSONObject().put(
                    "panel",
                    JSONObject().put("type", "STRING")
                ),
                required = listOf("panel")
            )
        )
        put(
            toolDecl(
                name = "set_alarm",
                desc = "Set a real Android alarm for a time like '6:30 am' or '7 am'.",
                props = JSONObject()
                    .put("time", JSONObject().put("type", "STRING"))
                    .put("label", JSONObject().put("type", "STRING")),
                required = listOf("time")
            )
        )
        put(
            toolDecl(
                name = "web_search",
                desc = "Search Google in the browser for live web info.",
                props = JSONObject().put("query", JSONObject().put("type", "STRING")),
                required = listOf("query")
            )
        )
        put(
            toolDecl(
                name = "media_control",
                desc = "Control music/video playback: play, pause, next, or previous.",
                props = JSONObject().put(
                    "action",
                    JSONObject().put("type", "STRING")
                        .put("enum", JSONArray().put("play").put("pause").put("next").put("previous"))
                ),
                required = listOf("action")
            )
        )
        put(
            toolDecl(
                name = "send_whatsapp",
                desc = "Open WhatsApp with a prefilled message for a contact name or phone number.",
                props = JSONObject()
                    .put("recipient", JSONObject().put("type", "STRING"))
                    .put("message", JSONObject().put("type", "STRING")),
                required = listOf("message")
            )
        )
        put(
            toolDecl(
                name = "open_camera",
                desc = "Open the phone camera for taking a photo or selfie.",
                props = JSONObject(),
                required = emptyList()
            )
        )
    }

    private fun toolDecl(
        name: String,
        desc: String,
        props: JSONObject,
        required: List<String>
    ): JSONObject = JSONObject().apply {
        put("name", name)
        put("description", desc)
        put(
            "parameters",
            JSONObject().apply {
                put("type", "OBJECT")
                put("properties", props)
                put("required", JSONArray(required))
            }
        )
    }

    private companion object {
        const val TAG = "GeminiLiveSession"
        const val WS_ENDPOINT =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        const val INPUT_SAMPLE_RATE = 16000
        const val OUTPUT_SAMPLE_RATE = 24000
        // 100ms of 16kHz 16-bit mono PCM = 1600 samples * 2 bytes = 3200 bytes
        const val INPUT_CHUNK_BYTES = 3200

        val LIVE_MODELS = listOf(
            "models/gemini-live-duplex-1",
            "models/gemini-live-1",
            "models/gemini-4-live"
        )
    }
}
