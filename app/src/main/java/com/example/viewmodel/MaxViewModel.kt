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
import com.example.ai.MaxAiRepository
import com.example.assistant.MaxActionExecutor
import com.example.assistant.MaxVoiceEngine
import com.example.data.CommandLogEntity
import com.example.data.MaxDatabase
import com.example.data.MaxPreferences
import com.example.data.QuickMacroEntity
import com.example.model.AssistantPhase
import com.example.model.LanguageMode
import com.example.model.MaxActionType
import com.example.model.MaxSettings
import com.example.model.ScreenSnapshot
import com.example.model.SystemStatus
import com.example.model.VoiceOption
import com.example.service.MaxAccessibilityService
import com.example.service.MaxOverlayService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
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
    val assistantReply: String = "Namaste Sir, main Max hoon. Hukum kijiye — kya karna hai?",
    val lastActionBadge: String = "",
    val lastActionSucceeded: Boolean = true,
    val errorMessage: String? = null,
    val isLiveTypingMode: Boolean = false,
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

    val audioLevel: StateFlow<Float> = voiceEngine.audioLevel

    private val recentConversation = ArrayDeque<Pair<String, String>>()

    init {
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

        _uiState.update { state ->
            state.copy(
                status = state.status.copy(
                    hasMicPermission = hasMic,
                    hasCallPermission = hasCall,
                    hasContactsPermission = hasContacts,
                    hasNotificationPermission = hasNotif,
                    hasOverlayPermission = hasOverlay,
                    hasAccessibilityEnabled = hasAcc,
                    isOverlayRunning = MaxOverlayService.isRunning.value
                )
            )
        }
    }

    fun updateCommandDraft(text: String) {
        _uiState.update { it.copy(commandDraft = text) }
    }

    fun toggleListening(liveTyping: Boolean = _uiState.value.isLiveTypingMode) {
        if (voiceEngine.isListening.value) {
            voiceEngine.stopListening()
            _uiState.update {
                it.copy(
                    phase = AssistantPhase.STANDBY,
                    isLiveTypingMode = false
                )
            }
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

        _uiState.update {
            it.copy(
                phase = if (liveTyping) AssistantPhase.DICTATING else AssistantPhase.LISTENING,
                isLiveTypingMode = liveTyping,
                liveTranscript = "",
                errorMessage = null
            )
        }
        voiceEngine.startListening(_uiState.value.settings.languageMode.tag)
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
                toggleListening(liveTyping = true)
            }
        } else if (voiceEngine.isListening.value) {
            voiceEngine.stopListening()
            _uiState.update { it.copy(phase = AssistantPhase.STANDBY) }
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
            }
            return
        }

        _uiState.update { it.copy(liveTranscript = finalText) }
        submitCommand(finalText)
    }

    private fun handleSpeechError(message: String) {
        _uiState.update {
            it.copy(
                phase = AssistantPhase.ERROR,
                isLiveTypingMode = false,
                errorMessage = message
            )
        }
    }

    private fun handleSpeakingChanged(speaking: Boolean) {
        _uiState.update { state ->
            val nextPhase = when {
                speaking -> AssistantPhase.SPEAKING
                state.phase == AssistantPhase.SPEAKING -> AssistantPhase.STANDBY
                else -> state.phase
            }
            state.copy(phase = nextPhase)
        }
    }

    fun stopSpeaking() {
        voiceEngine.stopSpeaking()
    }

    fun submitCommand(rawInput: String) {
        val commandText = rawInput.trim()
        if (commandText.isEmpty()) return

        voiceEngine.stopSpeaking()
        _uiState.update {
            it.copy(
                phase = AssistantPhase.THINKING,
                lastUserCommand = commandText,
                liveTranscript = commandText,
                commandDraft = "",
                errorMessage = null
            )
        }

        viewModelScope.launch {
            try {
                val snapshot = MaxAccessibilityService.instance?.captureSnapshot()
                    ?: ScreenSnapshot()

                val decision = aiRepository.interpretCommand(
                    userText = commandText,
                    languageMode = _uiState.value.settings.languageMode,
                    screenSnapshot = snapshot,
                    recentContext = recentConversation.toList()
                )

                var finalReply = decision.replyText
                var badge = decision.actions.firstOrNull()?.type?.name ?: "CHAT_ONLY"
                var allSucceeded = true
                val needsVision = decision.actions.any { it.type == MaxActionType.ANALYZE_SCREEN }
                val needsLiveType = decision.actions.any { it.type == MaxActionType.START_LIVE_TYPING }

                _uiState.update {
                    it.copy(
                        phase = AssistantPhase.EXECUTING,
                        assistantReply = finalReply,
                        lastActionBadge = badge
                    )
                }

                if (needsVision) {
                    analyzeActiveScreen(commandText)
                    return@launch
                }

                val executionNotes = mutableListOf<String>()
                for (action in decision.actions) {
                    if (action.type == MaxActionType.CHAT_ONLY) continue
                    val result = actionExecutor.execute(
                        command = action,
                        autoPlayYouTube = _uiState.value.settings.autoPlayFirstYouTubeResult
                    )
                    if (!result.succeeded) {
                        allSucceeded = false
                    }
                    executionNotes.add(result.summary)
                }

                if (executionNotes.isNotEmpty() && !allSucceeded) {
                    finalReply = "${decision.replyText}\n(${executionNotes.joinToString("; ")})"
                }

                rememberTurn(commandText, decision.replyText)
                saveLog(commandText, finalReply, badge, allSucceeded)

                _uiState.update {
                    it.copy(
                        phase = AssistantPhase.STANDBY,
                        assistantReply = finalReply,
                        lastActionBadge = if (badge == "CHAT_ONLY") "REPLY" else badge,
                        lastActionSucceeded = allSucceeded
                    )
                }

                if (_uiState.value.settings.autoSpeakReplies) {
                    voiceEngine.speak(decision.replyText)
                }

                if (needsLiveType) {
                    toggleLiveTypingMode()
                }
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
                            }
                        )
                    } finally {
                        bitmap.recycle()
                    }
                } else {
                    val textDecision = aiRepository.interpretCommand(
                        userText = "Describe this screen clearly: $question",
                        languageMode = _uiState.value.settings.languageMode,
                        screenSnapshot = snapshot,
                        recentContext = emptyList()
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
                    }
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

    fun updateSettings(transform: (MaxSettings) -> MaxSettings) {
        val updated = transform(_uiState.value.settings)
        prefs.save(updated)
        voiceEngine.applySettings(updated)
        _uiState.update { it.copy(settings = updated) }
    }

    fun testMaxVoice() {
        val sample = when (_uiState.value.settings.languageMode) {
            LanguageMode.HINGLISH ->
                "Namaste Sir, main Max hoon. Aapka personal AI assistant online hai. Hukum kijiye!"
            LanguageMode.ENGLISH_IN ->
                "Good evening Sir. Max systems are online and ready for your command."
            LanguageMode.ENGLISH_US ->
                "Systems online, Sir. I am Max, your personal assistant. What are your orders?"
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
        voiceEngine.release()
    }

    private companion object {
        const val TAG = "MaxViewModel"
    }
}
