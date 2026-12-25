package com.example.data

import android.content.Context
import com.example.model.LanguageMode
import com.example.model.MaxPersonality
import com.example.model.MaxSettings

class MaxPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    fun load(): MaxSettings {
        val langTag = prefs.getString(KEY_LANG_MODE, LanguageMode.HINGLISH.name)
        val lang = LanguageMode.entries.firstOrNull { it.name == langTag }
            ?: LanguageMode.HINGLISH
        val rawVoice = prefs.getString(KEY_VOICE_NAME, "").orEmpty()
        val geminiVoice = com.example.model.GeminiMaleVoice.fromId(rawVoice).id
        val rawPersonality = prefs.getString(KEY_PERSONALITY, MaxPersonality.DOST.name)
        val personality = MaxPersonality.entries.firstOrNull { it.name == rawPersonality }
            ?: MaxPersonality.DOST
        return MaxSettings(
            voicePitch = prefs.getFloat(KEY_VOICE_PITCH, 0.90f).coerceIn(0.55f, 1.35f),
            voiceRate = prefs.getFloat(KEY_VOICE_RATE, 1.05f).coerceIn(0.65f, 1.5f),
            selectedVoiceName = geminiVoice,
            languageMode = lang,
            personality = personality,
            userNickname = prefs.getString(KEY_USER_NICKNAME, "").orEmpty().trim(),
            autoSpeakReplies = prefs.getBoolean(KEY_AUTO_SPEAK, true),
            autoPlayFirstYouTubeResult = prefs.getBoolean(KEY_AUTO_PLAY_YT, true),
            wakeWordEnabled = prefs.getBoolean(KEY_WAKE_WORD, false),
            liveConversationEnabled = prefs.getBoolean(KEY_LIVE_CONV, true),
            highWakeSensitivity = prefs.getBoolean(KEY_WAKE_HIGH_SENS, true)
        )
    }

    fun save(settings: MaxSettings) {
        prefs.edit()
            .putFloat(KEY_VOICE_PITCH, settings.voicePitch)
            .putFloat(KEY_VOICE_RATE, settings.voiceRate)
            .putString(KEY_VOICE_NAME, settings.selectedVoiceName)
            .putString(KEY_LANG_MODE, settings.languageMode.name)
            .putString(KEY_PERSONALITY, settings.personality.name)
            .putString(KEY_USER_NICKNAME, settings.userNickname.trim())
            .putBoolean(KEY_AUTO_SPEAK, settings.autoSpeakReplies)
            .putBoolean(KEY_AUTO_PLAY_YT, settings.autoPlayFirstYouTubeResult)
            .putBoolean(KEY_WAKE_WORD, settings.wakeWordEnabled)
            .putBoolean(KEY_LIVE_CONV, settings.liveConversationEnabled)
            .putBoolean(KEY_WAKE_HIGH_SENS, settings.highWakeSensitivity)
            .apply()
    }

    fun loadGeminiApiKey(): String =
        prefs.getString(KEY_GEMINI_API_KEY, "").orEmpty().trim()

    fun saveGeminiApiKey(apiKey: String) {
        prefs.edit()
            .putString(KEY_GEMINI_API_KEY, apiKey.trim())
            .apply()
    }

    fun clearGeminiApiKey() {
        prefs.edit()
            .remove(KEY_GEMINI_API_KEY)
            .apply()
    }

    private companion object {
        const val PREFS_NAME = "max_ai_prefs"
        const val KEY_VOICE_PITCH = "voice_pitch"
        const val KEY_VOICE_RATE = "voice_rate"
        const val KEY_VOICE_NAME = "voice_name"
        const val KEY_LANG_MODE = "language_mode"
        const val KEY_AUTO_SPEAK = "auto_speak"
        const val KEY_AUTO_PLAY_YT = "auto_play_yt"
        const val KEY_WAKE_WORD = "wake_word_enabled"
        const val KEY_LIVE_CONV = "live_conversation_enabled"
        const val KEY_WAKE_HIGH_SENS = "wake_high_sensitivity"
        const val KEY_GEMINI_API_KEY = "user_gemini_api_key"
        const val KEY_PERSONALITY = "personality_mode"
        const val KEY_USER_NICKNAME = "user_nickname"
    }
}
