package com.example.viewmodel

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.GeminiLiveSession
import com.example.ai.LiveToolCall
import com.example.ai.MaxAiRepository
import com.example.ai.isFirebaseConfigured
import com.example.assistant.MaxActionExecutor
import com.example.assistant.MaxFastCommandRouter
import com.example.assistant.MaxVoiceEngine
import com.example.data.CommandLogEntity
import com.example.data.MaxDatabase
import com.example.data.MaxPreferences
import com.example.data.QuickMacroEntity
import com.example.model.AssistantPhase
import com.example.model.LanguageMode
import com.example.model.MaxActionCommand
import com.example.model.MaxActionType
import com.example.model.MaxAiDecision
import com.example.model.MaxMood
import com.example.model.MaxSettings
import com.example.model.ScreenSnapshot
import com.example.model.SystemStatus
import com.example.model.VoiceOption
import com.example.service.MaxAccessibilityService
import com.example.service.MaxOverlayService
import com.example.service.MaxWakeWordService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class MaxUiState(
    val phase: AssistantPhase = AssistantPhase.STANDBY,
    val liveTranscript: String = "",
    val lastUserCommand: String = "",
    val assistantReply: String = "अरे आ गया मेरा दोस्त! बोल भाई, आज क्या चल रहा है?",
    val currentMood: MaxMood = MaxMood.FRIENDLY,
    val lastActionBadge: String = "",
    val lastActionSucceeded: Boolean = true,
    val errorMessage: String? = null,
    val isLiveTypingMode: Boolean = false,
    val isLiveChatActive: Boolean = false,
    val isGeminiLiveActive: Boolean = false,
    val liveModelLabel: String = "",
    val settings: MaxSettings = MaxSettings(),
    val status: SystemStatus = SystemStatus(),
    val availableVoices: List<VoiceOption> = emptyList(),
    val screenSnapshot: ScreenSnapshot = ScreenSnapshot(),
    val showAccessibilityDisclosure: Boolean = false,
    val showOverlayDisclosure: Boolean = false,
    val isAnalyzingVision: Boolean = false,
    val visionResultText: String = "",
    val commandDraft: String = ""
)

class MaxViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val database = MaxDatabase.getInstance(appContext)
    private val logDao = database.commandLogDao()
    private val macroDao = database.quickMacroDao()
    private val prefs = MaxPreferences(appContext)
    private val aiRepository = MaxAiRepository()
    private val actionExecutor = MaxActionExecutor(appContext)

    private val _uiState = MutableStateFlow(MaxUiState(settings = prefs.load()))
    val uiState: StateFlow<MaxUiState> = _uiState.asStateFlow()

    val commandLogs: StateFlow<List<CommandLogEntity>> = logDao.observeRecent()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val quickMacros: StateFlow<List<QuickMacroEntity>> = macroDao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val voiceEngine = MaxVoiceEngine(
        context = appContext,
        onSpeechPartial = ::handleSpeechPartial,
        onSpeechFinal = ::handleSpeechFinal,
        onSpeechError = ::handleSpeechError,
        onSpeakingStateChanged = ::handleSpeakingChanged
    )

    private val _liveAudioLevel = MutableStateFlow(0f)
    val audioLevel: StateFlow<Float> = combine(
        _uiState,
        voiceEngine.audioLevel,
        _liveAudioLevel
    ) { state, classicLevel, liveLevel ->
        if (state.isGeminiLiveActive) liveLevel else classicLevel
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0f)

    private val geminiLiveSession = GeminiLiveSession(
        context = appContext,
        onConnected = { modelName ->
            _uiState.update {
                it.copy(
                    isGeminiLiveActive = true,
                    isLiveChatActive = true,
                    liveModelLabel = modelName,
                    errorMessage = null,
                    phase = AssistantPhase.LISTENING
                )
            }
        },
        onPhaseChanged = { nextPhase ->
            _uiState.update { state ->
                if (state.isLiveChatActive || nextPhase == AssistantPhase.THINKING) {
                    state.copy(phase = nextPhase)
                } else {
                    state
                }
            }
        },
        onAudioLevel = { level ->
            _liveAudioLevel.value = level
        },
        onUserTranscript = { text ->
            val mood = MaxMood.detectFrom(text)
            _uiState.update {
                it.copy(
                    liveTranscript = text,
                    lastUserCommand = text,
                    currentMood = mood
                )
            }
        },
        onAssistantTranscript = { text ->
            _uiState.update {
                it.copy(
                    assistantReply = text,
                    lastActionBadge = "LIVE_HD",
                    lastActionSucceeded = true
                )
            }
        },
        onToolCall = ::handleLiveToolCall,
        onFallbackNeeded = { reason ->
            viewModelScope.launch(Dispatchers.Main.immediate) {
                Log.w(TAG, "Falling back from Gemini Live: $reason")
                _uiState.update {
                    it.copy(
                        isGeminiLiveActive = false,
                        liveModelLabel = "",
                        errorMessage = reason
                    )
                }
                if (_uiState.value.isLiveChatActive && _uiState.value.status.hasMicPermission) {
                    voiceEngine.startListening(_uiState.value.settings.languageMode.tag)
                } else {
                    _uiState.update { it.copy(phase = AssistantPhase.STANDBY) }
                    MaxWakeWordService.setPaused(false)
                }
            }
        },
        onClosed = {
            viewModelScope.launch(Dispatchers.Main.immediate) {
                _liveAudioLevel.value = 0f
                _uiState.update {
                    it.copy(
                        isGeminiLiveActive = false,
                        isLiveChatActive = false,
                        liveModelLabel = "",
                        phase = if (it.phase == AssistantPhase.ERROR) it.phase else AssistantPhase.STANDBY
                    )
                }
                MaxWakeWordService.setPaused(false)
            }
        }
    )

    private val recentConversation = ArrayDeque<Pair<String, String>>()
    private var autoRelistenJob: Job? = null
    private var shouldEndLiveAfterSpeech = false

    init {
        voiceEngine.setGeminiApiKeyProvider { prefs.loadGeminiApiKey() }
        voiceEngine.applySettings(_uiState.value.settings)
        seedStarterMacros()
        observeSystemStreams()
        refreshSystemStatus()
    }

    private fun seedStarterMacros() {
        viewModelScope.launch(Dispatchers.IO) {
            if (macroDao.count() == 0) {
                macroDao.insert(
                    QuickMacroEntity(
                        title = "YouTube Play",
                        commandText = "YouTube par Kesariya gana chala do",
                        category = "MEDIA"
                    )
                )
                macroDao.insert(
                    QuickMacroEntity(
                        title = "Scroll Down",
                        commandText = "Screen niche scroll karo",
                        category = "CONTROL"
                    )
                )
                macroDao.insert(
                    QuickMacroEntity(
                        title = "Scan Screen",
                        commandText = "Screen par kya dikh raha hai batao",
                        category = "VISION"
                    )
                )
                macroDao.insert(
                    QuickMacroEntity(
                        title = "Torch ON",
                        commandText = "Flashlight on karo",
                        category = "DEVICE"
                    )
                )
            }
        }
    }

    private fun observeSystemStreams() {
        viewModelScope.launch {
            combine(
                MaxAccessibilityService.isConnected,
                MaxOverlayService.isRunning,
                voiceEngine.isTtsReady,
                voiceEngine.activeVoiceName,
                voiceEngine.activeVoiceLocale
            ) { accConnected, overlayRunning, ttsReady, voiceName, voiceLocale ->
                _uiState.value.status.copy(
                    hasAccessibilityEnabled = accConnected,
                    isOverlayRunning = overlayRunning,
                    isTtsReady = ttsReady,
                    activeVoiceName = voiceName,
                    activeVoiceLocale = voiceLocale
                )
            }.collect { merged ->
                _uiState.update { it.copy(status = merged) }
                refreshSystemStatus()
            }
        }

        viewModelScope.launch {
            voiceEngine.availableVoices.collect { voices ->
                _uiState.update { it.copy(availableVoices = voices) }
            }
        }

        viewModelScope.launch {
            MaxWakeWordService.isRunning.collect { running ->
                _uiState.update { state ->
                    state.copy(status = state.status.copy(isWakeWordRunning = running))
                }
            }
        }

        viewModelScope.launch {
            MaxAccessibilityService.latestSnapshot.collect { snapshot ->
                _uiState.update { it.copy(screenSnapshot = snapshot) }
            }
        }
    }

    fun refreshSystemStatus() {
        val hasMic = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        val hasCall = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED

        val hasContacts = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED

        val hasNotif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val hasOverlay = Settings.canDrawOverlays(appContext)
        val hasAcc = MaxAccessibilityService.isConnected.value
        val firebaseReady = isFirebaseConfigured(appContext)
        val hasApiKey = prefs.loadGeminiApiKey().isNotBlank()
        val wakeRunning = MaxWakeWordService.isRunning.value

        _uiState.update { state ->
            state.copy(
                status = state.status.copy(
                    isFirebaseReady = firebaseReady,
                    hasGeminiApiKey = hasApiKey,
                    hasMicPermission = hasMic,
                    hasCallPermission = hasCall,
                    hasContactsPermission = hasContacts,
                    hasNotificationPermission = hasNotif,
                    hasOverlayPermission = hasOverlay,
                    hasAccessibilityEnabled = hasAcc,
                    isOverlayRunning = MaxOverlayService.isRunning.value,
                    isWakeWordRunning = wakeRunning
                )
            )
        }
    }

    fun updateCommandDraft(text: String) {
        _uiState.update { it.copy(commandDraft = text) }
    }

    fun toggleListening(
        liveTyping: Boolean = _uiState.value.isLiveTypingMode,
        keepLiveChat: Boolean = _uiState.value.settings.liveConversationEnabled && !liveTyping
    ) {
        autoRelistenJob?.cancel()
        if (geminiLiveSession.isRunning) {
            geminiLiveSession.stop()
            _uiState.update {
                it.copy(
                    phase = AssistantPhase.STANDBY,
                    isLiveTypingMode = false,
                    isLiveChatActive = false,
                    isGeminiLiveActive = false,
                    liveModelLabel = ""
                )
            }
            MaxWakeWordService.setPaused(false)
            return
        }
        if (voiceEngine.isListening.value) {
            voiceEngine.stopListening()
            _uiState.update {
                it.copy(
                    phase = AssistantPhase.STANDBY,
                    isLiveTypingMode = false,
                    isLiveChatActive = false
                )
            }
            MaxWakeWordService.setPaused(false)
            return
        }

        if (!_uiState.value.status.hasMicPermission) {
            _uiState.update {
                it.copy(
                    phase = AssistantPhase.ERROR,
                    errorMessage = "Microphone permission required. Please allow mic access."
                )
            }
            return
        }

        shouldEndLiveAfterSpeech = false
        MaxWakeWordService.setPaused(true)
        _uiState.update {
            it.copy(
                phase = if (liveTyping) AssistantPhase.DICTATING else AssistantPhase.LISTENING,
                isLiveTypingMode = liveTyping,
                isLiveChatActive = keepLiveChat,
                liveTranscript = "",
                errorMessage = null
            )
        }
        // Upgrade directly to full-duplex Gemini Live WebSocket when user has an API key
        val apiKey = prefs.loadGeminiApiKey().trim()
        if (keepLiveChat && !liveTyping && apiKey.isNotEmpty()) {
            startGeminiLiveMode(apiKey, initialPrompt = null)
            return
        }
        voiceEngine.startListening(_uiState.value.settings.languageMode.tag)
    }

    private fun startGeminiLiveMode(apiKey: String, initialPrompt: String?) {
        autoRelistenJob?.cancel()
        voiceEngine.cancelListening()
        voiceEngine.stopSpeakingSilent()
        MaxWakeWordService.setPaused(true)
        _uiState.update {
            it.copy(
                phase = AssistantPhase.THINKING,
                isLiveChatActive = true,
                isLiveTypingMode = false,
                isGeminiLiveActive = true,
                liveTranscript = "",
                errorMessage = null
            )
        }
        geminiLiveSession.start(
            apiKey = apiKey,
            voiceName = _uiState.value.settings.selectedVoiceName,
            languageMode = _uiState.value.settings.languageMode,
            personality = _uiState.value.settings.personality,
            userNickname = _uiState.value.settings.userNickname,
            initialPrompt = initialPrompt
        )
    }

    private fun handleLiveToolCall(call: LiveToolCall) {
        viewModelScope.launch {
            val action = when (call.name) {
                "play_youtube" -> MaxActionCommand(
                    type = MaxActionType.YOUTUBE_SEARCH_PLAY,
                    target = call.args.optString("query")
                )
                "call_contact" -> MaxActionCommand(
                    type = MaxActionType.CALL_CONTACT,
                    target = call.args.optString("name")
                )
                "call_number" -> MaxActionCommand(
                    type = MaxActionType.CALL_NUMBER,
                    target = call.args.optString("number")
                )
                "open_app" -> MaxActionCommand(
                    type = MaxActionType.OPEN_APP,
                    target = call.args.optString("appName")
                )
                "scroll_screen" -> MaxActionCommand(
                    type = if (call.args.optString("direction").equals("up", true)) {
                        MaxActionType.SCROLL_UP
                    } else {
                        MaxActionType.SCROLL_DOWN
                    }
                )
                "toggle_flashlight" -> MaxActionCommand(
                    type = MaxActionType.TOGGLE_FLASHLIGHT,
                    target = call.args.optString("state", "toggle")
                )
                "volume_control" -> MaxActionCommand(
                    type = when (call.args.optString("action").lowercase()) {
                        "up" -> MaxActionType.VOLUME_UP
                        "down" -> MaxActionType.VOLUME_DOWN
                        else -> MaxActionType.VOLUME_MUTE
                    }
                )
                "system_nav" -> MaxActionCommand(
                    type = when (call.args.optString("target").lowercase()) {
                        "home" -> MaxActionType.GLOBAL_HOME
                        "recents" -> MaxActionType.GLOBAL_RECENTS
                        "notifications" -> MaxActionType.GLOBAL_NOTIFICATIONS
                        else -> MaxActionType.GLOBAL_BACK
                    }
                )
                "check_battery" -> MaxActionCommand(type = MaxActionType.CHECK_BATTERY)
                "open_settings_panel" -> MaxActionCommand(
                    type = MaxActionType.OPEN_SETTINGS_PANEL,
                    target = call.args.optString("panel", "settings")
                )
                "set_alarm" -> MaxActionCommand(
                    type = MaxActionType.SET_ALARM,
                    target = call.args.optString("time"),
                    extra = call.args.optString("label")
                )
                "web_search" -> MaxActionCommand(
                    type = MaxActionType.WEB_SEARCH,
                    target = call.args.optString("query")
                )
                "media_control" -> MaxActionCommand(
                    type = MaxActionType.MEDIA_CONTROL,
                    target = call.args.optString("action", "play_pause")
                )
                "send_whatsapp" -> MaxActionCommand(
                    type = MaxActionType.SEND_WHATSAPP,
                    target = call.args.optString("recipient"),
                    extra = call.args.optString("message")
                )
                "open_camera" -> MaxActionCommand(type = MaxActionType.OPEN_CAMERA)
                else -> null
            }

            if (action == null) {
                geminiLiveSession.sendToolResponse(call.id, call.name, "Unsupported action", false)
                return@launch
            }

            val result = actionExecutor.execute(
                command = action,
                autoPlayYouTube = _uiState.value.settings.autoPlayFirstYouTubeResult
            )
            saveLog("Live: ${call.name}", result.summary, action.type.name, result.succeeded)
            _uiState.update {
                it.copy(
                    lastActionBadge = action.type.name,
                    lastActionSucceeded = result.succeeded
                )
            }
            geminiLiveSession.sendToolResponse(call.id, call.name, result.summary, result.succeeded)
        }
    }

    fun toggleLiveChat() {
        val next = !_uiState.value.isLiveChatActive
        if (next) {
            shouldEndLiveAfterSpeech = false
            if (!_uiState.value.status.hasMicPermission) {
                _uiState.update {
                    it.copy(
                        phase = AssistantPhase.ERROR,
                        errorMessage = "Microphone permission required. Please allow mic access."
                    )
                }
                return
            }
            val apiKey = prefs.loadGeminiApiKey().trim()
            if (apiKey.isNotEmpty()) {
                startGeminiLiveMode(apiKey, initialPrompt = null)
            } else {
                _uiState.update { it.copy(isLiveChatActive = true, isLiveTypingMode = false) }
                if (!voiceEngine.isListening.value && !voiceEngine.isSpeaking.value) {
                    toggleListening(liveTyping = false, keepLiveChat = true)
                }
            }
        } else {
            autoRelistenJob?.cancel()
            geminiLiveSession.stop()
            voiceEngine.cancelListening()
            voiceEngine.stopSpeaking()
            _uiState.update {
                it.copy(
                    isLiveChatActive = false,
                    isGeminiLiveActive = false,
                    liveModelLabel = "",
                    phase = AssistantPhase.STANDBY
                )
            }
            MaxWakeWordService.setPaused(false)
        }
    }

    fun handleWakeWordTrigger(inlineCommand: String?) {
        refreshSystemStatus()
        autoRelistenJob?.cancel()
        shouldEndLiveAfterSpeech = false
        MaxWakeWordService.setPaused(true)

        val cleanInline = inlineCommand?.trim().orEmpty()
        val apiKey = prefs.loadGeminiApiKey().trim()

        // If Gemini Live is already active, shoot the inline question straight down the open socket!
        if (geminiLiveSession.isReady && cleanInline.isNotEmpty()) {
            _uiState.update { it.copy(lastUserCommand = cleanInline, errorMessage = null) }
            geminiLiveSession.sendTextTurn(cleanInline)
            return
        }

        if (apiKey.isNotEmpty() && _uiState.value.status.hasMicPermission) {
            val fast = if (cleanInline.isNotEmpty()) MaxFastCommandRouter.tryRoute(cleanInline) else null
            if (fast != null) {
                submitCommand(cleanInline)
                return
            }
            startGeminiLiveMode(
                apiKey = apiKey,
                initialPrompt = cleanInline.ifEmpty { null }
            )
            return
        }

        if (cleanInline.isNotEmpty()) {
            _uiState.update {
                it.copy(
                    isLiveChatActive = _uiState.value.settings.liveConversationEnabled,
                    isLiveTypingMode = false,
                    errorMessage = null
                )
            }
            submitCommand(cleanInline)
        } else {
            val greet = when (_uiState.value.settings.languageMode) {
                LanguageMode.HINGLISH -> "जी सर, सुन रहा हूँ।"
                LanguageMode.ENGLISH_IN -> "Yes Sir, listening."
                LanguageMode.ENGLISH_US -> "Yes Sir, I am listening."
            }
            _uiState.update {
                it.copy(
                    isLiveChatActive = true,
                    isLiveTypingMode = false,
                    assistantReply = greet,
                    errorMessage = null,
                    phase = AssistantPhase.SPEAKING
                )
            }
            if (_uiState.value.settings.autoSpeakReplies) {
                voiceEngine.speak(greet)
            } else {
                scheduleAutoRelisten(100L)
            }
        }
    }

    fun toggleLiveTypingMode() {
        val next = !_uiState.value.isLiveTypingMode
        _uiState.update { it.copy(isLiveTypingMode = next) }
        if (next) {
            if (!_uiState.value.status.hasAccessibilityEnabled) {
                _uiState.update {
                    it.copy(
                        assistantReply = "Live Type ke liye Screen Control enable karein, Sir.",
                        showAccessibilityDisclosure = true
                    )
                }
            } else {
                toggleListening(liveTyping = true, keepLiveChat = false)
            }
        } else if (voiceEngine.isListening.value) {
            voiceEngine.stopListening()
            _uiState.update { it.copy(phase = AssistantPhase.STANDBY) }
            MaxWakeWordService.setPaused(false)
        }
    }

    private fun handleSpeechPartial(partial: String) {
        _uiState.update { it.copy(liveTranscript = partial) }
        if (_uiState.value.isLiveTypingMode) {
            val service = MaxAccessibilityService.instance
            if (service != null) {
                service.typeText(partial)
            }
        }
    }

    private fun handleSpeechFinal(finalText: String) {
        if (_uiState.value.isLiveTypingMode) {
            val service = MaxAccessibilityService.instance
            val typedOk = service?.typeText(finalText) ?: false
            val reply = if (typedOk) {
                "Typed: \"$finalText\""
            } else {
                "No editable field active right now. Text ready: \"$finalText\""
            }
            _uiState.update {
                it.copy(
                    phase = AssistantPhase.STANDBY,
                    isLiveTypingMode = false,
                    liveTranscript = finalText,
                    lastUserCommand = finalText,
                    assistantReply = reply,
                    lastActionBadge = "LIVE_TYPE",
                    lastActionSucceeded = typedOk
                )
            }
            saveLog(finalText, reply, "LIVE_TYPE", typedOk)
            if (_uiState.value.settings.autoSpeakReplies && typedOk) {
                voiceEngine.speak("Type ho gaya, Sir.")
            } else {
                MaxWakeWordService.setPaused(false)
            }
            return
        }

        _uiState.update { it.copy(liveTranscript = finalText) }
        submitCommand(finalText)
    }

    private fun handleSpeechError(message: String) {
        // In live conversation mode, retry promptly on silence timeout
        if (_uiState.value.isLiveChatActive && message.contains("sunayi", ignoreCase = true)) {
            scheduleAutoRelisten(200L)
            return
        }
        _uiState.update {
            it.copy(
                phase = AssistantPhase.ERROR,
                isLiveTypingMode = false,
                isLiveChatActive = false,
                errorMessage = message
            )
        }
        MaxWakeWordService.setPaused(false)
    }

    private fun handleSpeakingChanged(speaking: Boolean) {
        if (speaking) {
            MaxWakeWordService.setPaused(true)
            _uiState.update { it.copy(phase = AssistantPhase.SPEAKING) }
            return
        }

        if (shouldEndLiveAfterSpeech) {
            shouldEndLiveAfterSpeech = false
            _uiState.update {
                it.copy(phase = AssistantPhase.STANDBY, isLiveChatActive = false)
            }
            MaxWakeWordService.setPaused(false)
            return
        }

        if (_uiState.value.isLiveChatActive) {
            scheduleAutoRelisten(280L)
        } else {
            _uiState.update { state ->
                val nextPhase = if (state.phase == AssistantPhase.SPEAKING) {
                    AssistantPhase.STANDBY
                } else {
                    state.phase
                }
                state.copy(phase = nextPhase)
            }
            MaxWakeWordService.setPaused(false)
        }
    }

    private fun scheduleAutoRelisten(delayMs: Long) {
        autoRelistenJob?.cancel()
        autoRelistenJob = viewModelScope.launch {
            delay(delayMs)
            if (_uiState.value.isLiveChatActive && _uiState.value.status.hasMicPermission) {
                MaxWakeWordService.setPaused(true)
                _uiState.update {
                    it.copy(
                        phase = AssistantPhase.LISTENING,
                        liveTranscript = "",
                        errorMessage = null
                    )
                }
                voiceEngine.startListening(_uiState.value.settings.languageMode.tag)
            } else {
                MaxWakeWordService.setPaused(false)
            }
        }
    }

    fun stopSpeaking() {
        autoRelistenJob?.cancel()
        geminiLiveSession.stop()
        voiceEngine.stopSpeaking()
        if (_uiState.value.isLiveChatActive || _uiState.value.isGeminiLiveActive) {
            _uiState.update {
                it.copy(
                    isLiveChatActive = false,
                    isGeminiLiveActive = false,
                    liveModelLabel = "",
                    phase = AssistantPhase.STANDBY
                )
            }
        }
        MaxWakeWordService.setPaused(false)
    }

    fun submitCommand(rawInput: String) {
        val commandText = rawInput.trim()
        if (commandText.isEmpty()) return

        autoRelistenJob?.cancel()
        voiceEngine.stopSpeakingSilent()
        MaxWakeWordService.setPaused(true)

        val isExit = MaxFastCommandRouter.isExitPhrase(commandText)
        if (isExit) {
            shouldEndLiveAfterSpeech = true
        }

        val mood = MaxMood.detectFrom(commandText)
        _uiState.update {
            it.copy(
                phase = AssistantPhase.EXECUTING,
                lastUserCommand = commandText,
                liveTranscript = commandText,
                currentMood = mood,
                commandDraft = "",
                errorMessage = null
            )
        }

        viewModelScope.launch {
            // FAST PATH (<5ms): Execute deterministic Hindi/Hinglish/English device commands immediately!
            val instantDecision = MaxFastCommandRouter.tryRoute(commandText)
            if (instantDecision != null) {
                if (isExit && geminiLiveSession.isRunning) {
                    geminiLiveSession.stop()
                }
                executeDecision(commandText, instantDecision, badgeOverride = if (isExit) "STANDBY" else "INSTANT")
                return@launch
            }

            // If full-duplex Gemini Live WebSocket is open, send straight down the wire (<1s reply!)
            if (geminiLiveSession.isReady) {
                _uiState.update { it.copy(phase = AssistantPhase.THINKING) }
                geminiLiveSession.sendTextTurn(commandText)
                return@launch
            }

            _uiState.update { it.copy(phase = AssistantPhase.THINKING) }

            val firebaseReady = isFirebaseConfigured(appContext)
            val fallbackKey = prefs.loadGeminiApiKey()
            if (!firebaseReady && fallbackKey.isBlank()) {
                val msg = "Ji Sir, offline commands (call, YouTube, apps, scroll, time) ready hain. Full AI chat ke liye Systems → AI Brain mein apni Gemini API Key daalein."
                _uiState.update {
                    it.copy(
                        phase = AssistantPhase.ERROR,
                        isLiveChatActive = false,
                        errorMessage = msg,
                        status = it.status.copy(isFirebaseReady = false, hasGeminiApiKey = false)
                    )
                }
                MaxWakeWordService.setPaused(false)
                saveLog(commandText, msg, "AI_KEY_NEEDED", false)
                return@launch
            }
            try {
                val snapshot = MaxAccessibilityService.instance?.captureSnapshot()
                    ?: ScreenSnapshot()

                val decision = aiRepository.interpretCommand(
                    userText = commandText,
                    languageMode = _uiState.value.settings.languageMode,
                    screenSnapshot = snapshot,
                    recentContext = recentConversation.toList(),
                    personality = _uiState.value.settings.personality,
                    userNickname = _uiState.value.settings.userNickname,
                    useFirebase = firebaseReady,
                    fallbackApiKey = fallbackKey
                )

                executeDecision(commandText, decision, badgeOverride = null)
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Command interpretation timed out", e)
                val msg = "Max ka AI response timeout ho gaya. Dobara try karein."
                _uiState.update {
                    it.copy(phase = AssistantPhase.ERROR, errorMessage = msg)
                }
                saveLog(commandText, msg, "TIMEOUT", false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Command execution failed", e)
                val msg = e.localizedMessage ?: "AI request failed. Please check connection."
                _uiState.update {
                    it.copy(phase = AssistantPhase.ERROR, errorMessage = msg)
                }
                saveLog(commandText, msg, "ERROR", false)
            }
        }
    }

    fun analyzeActiveScreen(question: String = "Is screen par kya dikh raha hai? Short mein batao.") {
        val service = MaxAccessibilityService.instance
        if (service == null) {
            _uiState.update {
                it.copy(
                    phase = AssistantPhase.ERROR,
                    errorMessage = "Screen Control enable karein taaki Max aapki screen dekh sake.",
                    showAccessibilityDisclosure = true
                )
            }
            return
        }
        val firebaseReady = isFirebaseConfigured(appContext)
        val fallbackKey = prefs.loadGeminiApiKey()
        if (!firebaseReady && fallbackKey.isBlank()) {
            _uiState.update {
                it.copy(
                    phase = AssistantPhase.ERROR,
                    isAnalyzingVision = false,
                    errorMessage = "Screen dekhne ke liye Systems → AI Brain mein apni Gemini API Key daalein.",
                    status = it.status.copy(isFirebaseReady = false, hasGeminiApiKey = false)
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                phase = AssistantPhase.THINKING,
                isAnalyzingVision = true,
                visionResultText = "",
                errorMessage = null
            )
        }

        viewModelScope.launch {
            try {
                val snapshot = service.captureSnapshot()
                val bitmap = service.captureScreenBitmap()
                val reply = if (bitmap != null) {
                    try {
                        aiRepository.analyzeImageStream(
                            bitmap = bitmap,
                            promptText = question,
                            languageMode = _uiState.value.settings.languageMode,
                            onPartialText = { partial ->
                                _uiState.update {
                                    it.copy(
                                        visionResultText = partial,
                                        assistantReply = partial
                                    )
                                }
                            },
                            useFirebase = firebaseReady,
                            fallbackApiKey = fallbackKey
                        )
                    } finally {
                        bitmap.recycle()
                    }
                } else {
                    val textDecision = aiRepository.interpretCommand(
                        userText = "Describe this screen clearly: $question",
                        languageMode = _uiState.value.settings.languageMode,
                        screenSnapshot = snapshot,
                        recentContext = emptyList(),
                        useFirebase = firebaseReady,
                        fallbackApiKey = fallbackKey
                    )
                    textDecision.replyText
                }

                saveLog(question, reply, "SCREEN_VISION", true)
                _uiState.update {
                    it.copy(
                        phase = AssistantPhase.STANDBY,
                        isAnalyzingVision = false,
                        visionResultText = reply,
                        assistantReply = reply,
                        lastActionBadge = "SCREEN_VISION",
                        lastActionSucceeded = true
                    )
                }
                if (_uiState.value.settings.autoSpeakReplies) {
                    voiceEngine.speak(reply)
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Screen analysis timed out", e)
                _uiState.update {
                    it.copy(
                        phase = AssistantPhase.ERROR,
                        isAnalyzingVision = false,
                        errorMessage = "Screen scan timed out. Please try again."
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Screen analysis failed", e)
                _uiState.update {
                    it.copy(
                        phase = AssistantPhase.ERROR,
                        isAnalyzingVision = false,
                        errorMessage = e.localizedMessage ?: "Screen analysis failed."
                    )
                }
            }
        }
    }

    fun analyzePickedImage(uri: Uri, question: String = "Is image mein kya hai? Short mein batao.") {
        val firebaseReady = isFirebaseConfigured(appContext)
        val fallbackKey = prefs.loadGeminiApiKey()
        if (!firebaseReady && fallbackKey.isBlank()) {
            _uiState.update {
                it.copy(
                    phase = AssistantPhase.ERROR,
                    isAnalyzingVision = false,
                    errorMessage = "Photo analyze karne ke liye Systems → AI Brain mein apni Gemini API Key daalein.",
                    status = it.status.copy(isFirebaseReady = false, hasGeminiApiKey = false)
                )
            }
            return
        }
        _uiState.update {
            it.copy(
                phase = AssistantPhase.THINKING,
                isAnalyzingVision = true,
                visionResultText = "",
                errorMessage = null
            )
        }

        viewModelScope.launch {
            var bitmap: Bitmap? = null
            try {
                bitmap = withContext(Dispatchers.IO) {
                    decodeScaledBitmap(uri, maxDim = 1024)
                }
                if (bitmap == null) {
                    _uiState.update {
                        it.copy(
                            phase = AssistantPhase.ERROR,
                            isAnalyzingVision = false,
                            errorMessage = "Could not open selected image."
                        )
                    }
                    return@launch
                }

                val reply = aiRepository.analyzeImageStream(
                    bitmap = bitmap,
                    promptText = question,
                    languageMode = _uiState.value.settings.languageMode,
                    onPartialText = { partial ->
                        _uiState.update {
                            it.copy(
                                visionResultText = partial,
                                assistantReply = partial
                            )
                        }
                    },
                    useFirebase = firebaseReady,
                    fallbackApiKey = fallbackKey
                )
                saveLog("Photo Q&A", reply, "VISION_IMAGE", true)
                _uiState.update {
                    it.copy(
                        phase = AssistantPhase.STANDBY,
                        isAnalyzingVision = false,
                        visionResultText = reply,
                        assistantReply = reply,
                        lastActionBadge = "VISION_IMAGE",
                        lastActionSucceeded = true
                    )
                }
                if (_uiState.value.settings.autoSpeakReplies) {
                    voiceEngine.speak(reply)
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Image vision timed out", e)
                _uiState.update {
                    it.copy(
                        phase = AssistantPhase.ERROR,
                        isAnalyzingVision = false,
                        errorMessage = "Image analysis timed out."
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Image vision failed", e)
                _uiState.update {
                    it.copy(
                        phase = AssistantPhase.ERROR,
                        isAnalyzingVision = false,
                        errorMessage = e.localizedMessage ?: "Image analysis failed."
                    )
                }
            } finally {
                bitmap?.recycle()
            }
        }
    }

    private fun decodeScaledBitmap(uri: Uri, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        appContext.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (longest / sample > maxDim * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return appContext.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, opts)
        }
    }

    fun executeDirectAction(type: MaxActionType, label: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(phase = AssistantPhase.EXECUTING) }
            val result = actionExecutor.execute(
                com.example.model.MaxActionCommand(type = type),
                autoPlayYouTube = _uiState.value.settings.autoPlayFirstYouTubeResult
            )
            _uiState.update {
                it.copy(
                    phase = AssistantPhase.STANDBY,
                    assistantReply = result.summary,
                    lastActionBadge = type.name,
                    lastActionSucceeded = result.succeeded
                )
            }
            saveLog(label, result.summary, type.name, result.succeeded)
            if (_uiState.value.settings.autoSpeakReplies) {
                voiceEngine.speak(result.summary)
            }
        }
    }

    private suspend fun executeDecision(
        commandText: String,
        decision: MaxAiDecision,
        badgeOverride: String?
    ) {
        var finalReply = decision.replyText
        val rawBadge = badgeOverride ?: decision.actions.firstOrNull()?.type?.name ?: "CHAT_ONLY"
        var allSucceeded = true
        val needsVision = decision.actions.any { it.type == MaxActionType.ANALYZE_SCREEN }
        val needsLiveType = decision.actions.any { it.type == MaxActionType.START_LIVE_TYPING }

        _uiState.update {
            it.copy(
                phase = AssistantPhase.EXECUTING,
                assistantReply = finalReply,
                lastActionBadge = rawBadge
            )
        }

        if (needsVision) {
            analyzeActiveScreen(commandText)
            return
        }

        val executionNotes = mutableListOf<String>()
        var batterySpeechOverride: String? = null
        for (action in decision.actions) {
            if (action.type == MaxActionType.CHAT_ONLY) continue
            val result = actionExecutor.execute(
                command = action,
                autoPlayYouTube = _uiState.value.settings.autoPlayFirstYouTubeResult
            )
            if (!result.succeeded) {
                allSucceeded = false
            }
            if (action.type == MaxActionType.CHECK_BATTERY && result.succeeded) {
                batterySpeechOverride = "भाई, ${result.summary}।"
            }
            executionNotes.add(result.summary)
        }

        val spokenReply = batterySpeechOverride ?: decision.replyText
        finalReply = if (batterySpeechOverride != null) {
            batterySpeechOverride
        } else if (executionNotes.isNotEmpty() && !allSucceeded) {
            "${decision.replyText}\n(${executionNotes.joinToString("; ")})"
        } else {
            finalReply
        }

        rememberTurn(commandText, spokenReply)
        saveLog(commandText, finalReply, rawBadge, allSucceeded)

        _uiState.update {
            it.copy(
                phase = AssistantPhase.STANDBY,
                assistantReply = finalReply,
                lastActionBadge = if (rawBadge == "CHAT_ONLY") "REPLY" else rawBadge,
                lastActionSucceeded = allSucceeded
            )
        }

        if (_uiState.value.settings.autoSpeakReplies) {
            voiceEngine.speak(spokenReply)
        } else if (shouldEndLiveAfterSpeech) {
            shouldEndLiveAfterSpeech = false
            _uiState.update { it.copy(isLiveChatActive = false) }
            MaxWakeWordService.setPaused(false)
        } else if (_uiState.value.isLiveChatActive) {
            scheduleAutoRelisten(300L)
        } else {
            MaxWakeWordService.setPaused(false)
        }

        if (needsLiveType) {
            toggleLiveTypingMode()
        }
    }

    fun updateSettings(transform: (MaxSettings) -> MaxSettings) {
        val updated = transform(_uiState.value.settings)
        prefs.save(updated)
        voiceEngine.applySettings(updated)
        MaxWakeWordService.updateConfig(
            highSensitivity = updated.highWakeSensitivity,
            languageTag = updated.languageMode.tag
        )
        _uiState.update { it.copy(settings = updated) }
    }

    fun saveGeminiApiKey(apiKey: String) {
        val cleaned = apiKey.trim()
        if (cleaned.isEmpty()) return
        prefs.saveGeminiApiKey(cleaned)
        _uiState.update {
            it.copy(
                phase = AssistantPhase.STANDBY,
                errorMessage = null,
                assistantReply = "Ji Sir, Gemini API Key save ho gayi. Ab full AI online hai!",
                status = it.status.copy(hasGeminiApiKey = true)
            )
        }
        if (_uiState.value.settings.autoSpeakReplies) {
            voiceEngine.speak("Ji Sir, Gemini API Key save ho gayi. Ab main poori tarah online hoon.")
        }
    }

    fun clearGeminiApiKey() {
        prefs.clearGeminiApiKey()
        _uiState.update {
            it.copy(
                assistantReply = "Ji Sir, Gemini API Key hata di gayi hai.",
                status = it.status.copy(hasGeminiApiKey = false)
            )
        }
    }

    fun testMaxVoice() {
        val voice = com.example.model.GeminiMaleVoice.fromId(_uiState.value.settings.selectedVoiceName)
        val sample = when (_uiState.value.settings.languageMode) {
            LanguageMode.HINGLISH ->
                "नमस्ते सर, मैं मैक्स हूँ — आपकी सेवा में हाज़िर। अभी मेरी आवाज़ ${voice.title} मोड में है, हुकुम कीजिए।"
            LanguageMode.ENGLISH_IN ->
                "Good evening Sir. Max systems are online in ${voice.title} voice, ready for your orders."
            LanguageMode.ENGLISH_US ->
                "Systems online, Sir. Speaking with ${voice.title} voice. What are your orders?"
        }
        _uiState.update { it.copy(assistantReply = sample) }
        voiceEngine.speak(sample)
    }

    fun addMacro(title: String, commandText: String) {
        val cleanTitle = title.trim()
        val cleanCmd = commandText.trim()
        if (cleanTitle.isEmpty() || cleanCmd.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            macroDao.insert(QuickMacroEntity(title = cleanTitle, commandText = cleanCmd))
        }
    }

    fun deleteMacro(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            macroDao.deleteById(id)
        }
    }

    fun clearLogs() {
        viewModelScope.launch(Dispatchers.IO) {
            logDao.clearAll()
        }
    }

    fun setAccessibilityDisclosureVisible(visible: Boolean) {
        _uiState.update { it.copy(showAccessibilityDisclosure = visible) }
    }

    fun setOverlayDisclosureVisible(visible: Boolean) {
        _uiState.update { it.copy(showOverlayDisclosure = visible) }
    }

    fun toggleWakeWord(enable: Boolean) {
        updateSettings { it.copy(wakeWordEnabled = enable) }
        val serviceIntent = Intent(appContext, MaxWakeWordService::class.java).apply {
            putExtra(MaxWakeWordService.EXTRA_HIGH_SENSITIVITY, _uiState.value.settings.highWakeSensitivity)
            putExtra(MaxWakeWordService.EXTRA_LANGUAGE_TAG, _uiState.value.settings.languageMode.tag)
        }
        if (enable) {
            if (!_uiState.value.status.hasMicPermission) {
                _uiState.update {
                    it.copy(
                        phase = AssistantPhase.ERROR,
                        errorMessage = "Wake Word ke liye Microphone permission zaroori hai."
                    )
                }
                return
            }
            ContextCompat.startForegroundService(appContext, serviceIntent)
        } else {
            appContext.stopService(serviceIntent)
        }
        refreshSystemStatus()
    }

    fun toggleFloatingOverlay(enable: Boolean) {
        if (enable && !Settings.canDrawOverlays(appContext)) {
            setOverlayDisclosureVisible(true)
            return
        }
        val intent = Intent(appContext, MaxOverlayService::class.java)
        if (enable) {
            appContext.startService(intent)
        } else {
            appContext.stopService(intent)
        }
        refreshSystemStatus()
    }

    fun refreshSnapshotNow() {
        val snap = MaxAccessibilityService.instance?.captureSnapshot()
        if (snap != null) {
            _uiState.update { it.copy(screenSnapshot = snap) }
        }
    }

    fun dismissError() {
        _uiState.update {
            it.copy(
                errorMessage = null,
                phase = if (it.phase == AssistantPhase.ERROR) AssistantPhase.STANDBY else it.phase
            )
        }
    }

    private fun rememberTurn(user: String, assistant: String) {
        recentConversation.addLast(user to assistant)
        while (recentConversation.size > 6) {
            recentConversation.removeFirst()
        }
    }

    private fun saveLog(prompt: String, reply: String, badge: String, succeeded: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            logDao.insert(
                CommandLogEntity(
                    userPrompt = prompt,
                    assistantReply = reply,
                    actionBadge = badge,
                    succeeded = succeeded
                )
            )
        }
    }

    override fun onCleared() {
        super.onCleared()
        autoRelistenJob?.cancel()
        MaxWakeWordService.setPaused(false)
        geminiLiveSession.release()
        voiceEngine.release()
    }

    private companion object {
        const val TAG = "MaxViewModel"
    }
}
