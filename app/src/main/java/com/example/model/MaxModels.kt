package com.example.model

enum class AssistantPhase {
    STANDBY,
    LISTENING,
    DICTATING,
    THINKING,
    SPEAKING,
    EXECUTING,
    ERROR
}

enum class MaxActionType {
    CHAT_ONLY,
    YOUTUBE_SEARCH_PLAY,
    CALL_CONTACT,
    CALL_NUMBER,
    DIAL_NUMBER,
    OPEN_APP,
    OPEN_URL,
    SCROLL_DOWN,
    SCROLL_UP,
    CLICK_TEXT,
    TYPE_TEXT,
    PRESS_ENTER,
    GLOBAL_BACK,
    GLOBAL_HOME,
    GLOBAL_RECENTS,
    GLOBAL_NOTIFICATIONS,
    TOGGLE_FLASHLIGHT,
    VOLUME_UP,
    VOLUME_DOWN,
    VOLUME_MUTE,
    ANALYZE_SCREEN,
    START_LIVE_TYPING;

    companion object {
        fun fromWire(value: String?): MaxActionType {
            if (value.isNullOrBlank()) return CHAT_ONLY
            return entries.firstOrNull { it.name.equals(value.trim(), ignoreCase = true) }
                ?: CHAT_ONLY
        }
    }
}

data class MaxActionCommand(
    val type: MaxActionType,
    val target: String = "",
    val extra: String = "",
    val autoSubmit: Boolean = false
)

data class MaxAiDecision(
    val replyText: String,
    val actions: List<MaxActionCommand>
)

data class ActionExecutionResult(
    val summary: String,
    val succeeded: Boolean
)

data class ScreenSnapshot(
    val packageName: String = "",
    val elementsSummary: String = "",
    val clickableLabels: List<String> = emptyList(),
    val editableFields: List<String> = emptyList(),
    val capturedAtMs: Long = 0L
)

data class VoiceOption(
    val name: String,
    val displayName: String,
    val localeTag: String,
    val isLikelyMale: Boolean,
    val isNetwork: Boolean
)

data class SystemStatus(
    val isFirebaseReady: Boolean = false,
    val hasGeminiApiKey: Boolean = false,
    val hasMicPermission: Boolean = false,
    val hasCallPermission: Boolean = false,
    val hasContactsPermission: Boolean = false,
    val hasNotificationPermission: Boolean = false,
    val hasAccessibilityEnabled: Boolean = false,
    val hasOverlayPermission: Boolean = false,
    val isOverlayRunning: Boolean = false,
    val isWakeWordRunning: Boolean = false,
    val isTtsReady: Boolean = false,
    val activeVoiceName: String = "",
    val activeVoiceLocale: String = ""
) {
    val hasAnyAiEngine: Boolean
        get() = isFirebaseReady || hasGeminiApiKey
}

enum class LanguageMode(val tag: String, val label: String) {
    HINGLISH("hi-IN", "Hinglish"),
    ENGLISH_IN("en-IN", "English (IN)"),
    ENGLISH_US("en-US", "English (US)")
}

enum class GeminiMaleVoice(
    val id: String,
    val title: String,
    val styleTag: String
) {
    ORUS("Orus", "Orus", "JARVIS Firm"),
    CHARON("Charon", "Charon", "Deep Calm"),
    RASALGETHI("Rasalgethi", "Rasalgethi", "Narrator"),
    ALNILAM("Alnilam", "Alnilam", "Confident"),
    SCHEDAR("Schedar", "Schedar", "Steady"),
    IAPETUS("Iapetus", "Iapetus", "Crystal Clear"),
    ALGIEBA("Algieba", "Algieba", "Smooth"),
    ALGENIB("Algenib", "Algenib", "Gravelly Deep"),
    ENCELADUS("Enceladus", "Enceladus", "Soft Warm"),
    UMBRIEL("Umbriel", "Umbriel", "Relaxed"),
    PUCK("Puck", "Puck", "Upbeat"),
    FENRIR("Fenrir", "Fenrir", "Energetic"),
    ACHIRD("Achird", "Achird", "Friendly"),
    ZUBENELGENUBI("Zubenelgenubi", "Zubenelgenubi", "Casual"),
    SADACHBIA("Sadachbia", "Sadachbia", "Lively"),
    SADALTAGER("Sadaltager", "Sadaltager", "Knowledgeable");

    companion object {
        fun fromId(value: String?): GeminiMaleVoice {
            if (value.isNullOrBlank()) return ORUS
            return entries.firstOrNull { it.id.equals(value.trim(), ignoreCase = true) } ?: ORUS
        }
    }
}

data class MaxSettings(
    val voicePitch: Float = 0.88f,
    val voiceRate: Float = 1.05f,
    val selectedVoiceName: String = GeminiMaleVoice.ORUS.id,
    val languageMode: LanguageMode = LanguageMode.HINGLISH,
    val autoSpeakReplies: Boolean = true,
    val autoPlayFirstYouTubeResult: Boolean = true,
    val wakeWordEnabled: Boolean = false,
    val liveConversationEnabled: Boolean = true,
    val highWakeSensitivity: Boolean = true
)
