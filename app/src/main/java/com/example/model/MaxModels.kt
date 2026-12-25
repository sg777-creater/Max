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
    START_LIVE_TYPING,
    CHECK_BATTERY,
    OPEN_SETTINGS_PANEL,
    SET_ALARM,
    WEB_SEARCH,
    MEDIA_CONTROL,
    SEND_WHATSAPP,
    OPEN_CAMERA;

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

enum class MaxPersonality(
    val label: String,
    val subtitle: String
) {
    DOST("Dost (Best Friend)", "Warm, playful, emotional Hindi friend"),
    CARING("Caring", "Soft, empathetic & deeply supportive"),
    JARVIS("JARVIS Pro", "Crisp, witty, formal Tony Stark butler")
}

enum class MaxMood(val label: String) {
    FRIENDLY("Friendly"),
    HAPPY("Happy"),
    CARING("Caring"),
    EXCITED("Excited"),
    CALM("Calm"),
    FOCUSED("Focused");

    companion object {
        fun detectFrom(text: String): MaxMood {
            val l = text.lowercase()
            return when {
                SAD_WORDS.any { l.contains(it) } -> CARING
                HAPPY_WORDS.any { l.contains(it) } -> HAPPY
                EXCITED_WORDS.any { l.contains(it) } -> EXCITED
                TIRED_WORDS.any { l.contains(it) } -> CALM
                CMD_WORDS.any { l.contains(it) } -> FOCUSED
                else -> FRIENDLY
            }
        }

        private val SAD_WORDS = listOf(
            "sad", "dukhi", "tension", "stress", "pareshan", "mood off", "bura lag",
            "rona", "akela", "lonely", "heartbreak", "breakup", "upset", "cry", "depressed",
            "उदास", "दुखी", "टेंशन", "परेशान", "अकेला", "मूड ऑफ", "बुरा लग"
        )
        private val HAPPY_WORDS = listOf(
            "happy", "khush", "maza", "party", "awesome", "great", "pass ho", "जीत",
            "badiya", "badhiya", "shaandar", "love you", "thank", "shukriya", "best friend",
            "खुश", "मज़ा", "बढ़िया", "शानदार", "थैंक"
        )
        private val EXCITED_WORDS = listOf(
            "wow", "amazing", "play", "song", "gana", "dance", "let's go", "rock",
            "चलाओ", "गाना", "वाह"
        )
        private val TIRED_WORDS = listOf(
            "tired", "sleep", "neend", "thak", "so jao", "good night", "aram", "rest",
            "थक", "नींद", "गुड नाइट", "आराम"
        )
        private val CMD_WORDS = listOf(
            "call", "open", "scroll", "torch", "volume", "alarm", "battery", "wifi", "bluetooth",
            "कॉल", "खोलो", "अलार्म", "बैटरी"
        )
    }
}

data class MaxSettings(
    val voicePitch: Float = 0.90f,
    val voiceRate: Float = 1.05f,
    val selectedVoiceName: String = GeminiMaleVoice.ORUS.id,
    val languageMode: LanguageMode = LanguageMode.HINGLISH,
    val personality: MaxPersonality = MaxPersonality.DOST,
    val userNickname: String = "",
    val autoSpeakReplies: Boolean = true,
    val autoPlayFirstYouTubeResult: Boolean = true,
    val wakeWordEnabled: Boolean = false,
    val liveConversationEnabled: Boolean = true,
    val highWakeSensitivity: Boolean = true
)
