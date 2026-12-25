package com.example.ai

import android.graphics.Bitmap
import android.util.Log
import com.example.model.LanguageMode
import com.example.model.MaxActionCommand
import com.example.model.MaxActionType
import com.example.model.MaxAiDecision
import com.example.model.MaxPersonality
import com.example.model.ScreenSnapshot
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

class MaxAiRepository {

    private val decisionSchema = Schema.obj(
        properties = mapOf(
            "replyText" to Schema.string(
                description = "Short, crisp, respectful male-voiced JARVIS-style response to speak aloud."
            ),
            "actions" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "type" to Schema.enumeration(
                            values = MaxActionType.entries.map { it.name },
                            description = "Action command type to execute on Android."
                        ),
                        "target" to Schema.string(
                            description = "Song query, contact name, phone number, app name, URL, button text, text to type, or on/off for flashlight."
                        ),
                        "extra" to Schema.string(
                            description = "Optional input field hint when typing text."
                        ),
                        "autoSubmit" to Schema.boolean(
                            description = "True to press Enter/Search immediately after typing."
                        )
                    ),
                    optionalProperties = listOf("extra", "autoSubmit")
                ),
                description = "Ordered list of Android device actions to perform."
            )
        )
    )

    private fun commandConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = decisionSchema
        maxOutputTokens = 1024
        temperature = 0.25f
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private fun visionConfig(level: ThinkingLevel) = generationConfig {
        maxOutputTokens = 2048
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val systemPrompt = content {
        text(SYSTEM_PROMPT_TEXT)
    }

    // Ultra-fast primary for voice command routing + live conversation
    private val primaryCommandModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FAST_MODEL,
            generationConfig = commandConfig(ThinkingLevel.MINIMAL),
            systemInstruction = systemPrompt
        )
    }

    private val fallbackCommandModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = VISION_MODEL,
            generationConfig = commandConfig(ThinkingLevel.LOW),
            systemInstruction = systemPrompt
        )
    }

    // Flagship model for multimodal screen vision & photo Q&A
    private val primaryVisionModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = VISION_MODEL,
            generationConfig = visionConfig(ThinkingLevel.LOW),
            systemInstruction = systemPrompt
        )
    }

    private val fallbackVisionModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FAST_MODEL,
            generationConfig = visionConfig(ThinkingLevel.MINIMAL),
            systemInstruction = systemPrompt
        )
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model hit transient failure; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    suspend fun interpretCommand(
        userText: String,
        languageMode: LanguageMode,
        screenSnapshot: ScreenSnapshot,
        recentContext: List<Pair<String, String>>,
        personality: MaxPersonality = MaxPersonality.DOST,
        userNickname: String = "",
        useFirebase: Boolean = true,
        fallbackApiKey: String = ""
    ): MaxAiDecision {
        val contextBlock = if (recentContext.isNotEmpty()) {
            recentContext.takeLast(6).joinToString("\n") { (u, a) -> "User: $u\nMax: $a" }
        } else {
            "None"
        }

        val personaLabel = when (personality) {
            MaxPersonality.DOST -> "BEST_FRIEND_DOST (warm, funny, playful, emotional Hindi best friend — use भाई/यार naturally)"
            MaxPersonality.CARING -> "CARING_COMPANION (soft, gentle, deeply empathetic and supportive Hindi friend)"
            MaxPersonality.JARVIS -> "JARVIS_PRO (crisp, polite, dignified Tony Stark butler — use सर/Sir)"
        }

        val prompt = buildString {
            appendLine("Language preference: ${languageMode.label}")
            appendLine("Active persona: $personaLabel")
            if (userNickname.isNotBlank()) {
                appendLine("User's name: $userNickname")
            }
            appendLine("Recent conversation:")
            appendLine(contextBlock)
            appendLine("Active screen snapshot:")
            appendLine(screenSnapshot.elementsSummary.ifBlank { "Screen Control service inactive." })
            appendLine()
            appendLine("User said: $userText")
        }

        val jsonString = if (useFirebase) {
            runWithFallback(
                primary = primaryCommandModel,
                fallback = fallbackCommandModel
            ) { model ->
                val buffer = StringBuilder()
                model.generateContentStream(prompt).collect { chunk ->
                    val delta = chunk.text
                    if (!delta.isNullOrEmpty()) {
                        buffer.append(delta)
                    }
                }
                buffer.toString()
            }
        } else if (fallbackApiKey.isNotBlank()) {
            DirectGeminiApiClient.generateDecisionJson(
                apiKey = fallbackApiKey,
                systemPrompt = SYSTEM_PROMPT_TEXT,
                userPrompt = prompt
            )
        } else {
            throw IllegalStateException("AI engine configured nahi hai. Systems -> AI Brain mein Gemini API Key daalein.")
        }

        if (jsonString.isBlank()) {
            throw IllegalStateException("Gemini returned an empty response.")
        }

        return parseDecisionJson(jsonString, userText)
    }

    private fun parseDecisionJson(jsonString: String, userText: String): MaxAiDecision {
        val cleanJson = jsonString.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val json = JSONObject(cleanJson)
        val rawReply = json.optString("replyText").trim().ifEmpty { "जी सर, समझ गया।" }
        val reply = stripEchoedQuestion(rawReply, userText)
        val actionsArray = json.optJSONArray("actions")
        val parsedActions = mutableListOf<MaxActionCommand>()

        if (actionsArray != null) {
            for (i in 0 until actionsArray.length()) {
                val obj = actionsArray.optJSONObject(i) ?: continue
                parsedActions.add(
                    MaxActionCommand(
                        type = MaxActionType.fromWire(obj.optString("type")),
                        target = obj.optString("target"),
                        extra = obj.optString("extra"),
                        autoSubmit = obj.optBoolean("autoSubmit", false)
                    )
                )
            }
        }

        if (parsedActions.isEmpty()) {
            parsedActions.add(MaxActionCommand(MaxActionType.CHAT_ONLY))
        }

        return MaxAiDecision(replyText = reply, actions = parsedActions)
    }

    private fun stripEchoedQuestion(reply: String, userText: String): String {
        var cleaned = reply.trim()
        val qTrim = userText.trim().trimEnd('?', '।', '.', '!', ' ')
        if (qTrim.length >= 4 && cleaned.startsWith(qTrim, ignoreCase = true)) {
            val remainder = cleaned.substring(qTrim.length)
                .trimStart('?', '।', '.', '!', ':', '-', '—', ',', ' ')
            if (remainder.length >= 2) {
                cleaned = remainder
            }
        }
        cleaned = ECHO_PREFIX_REGEX.replace(cleaned, "").trim()
        return cleaned.ifEmpty { reply.trim() }
    }

    suspend fun analyzeImageStream(
        bitmap: Bitmap,
        promptText: String,
        languageMode: LanguageMode,
        onPartialText: (String) -> Unit,
        useFirebase: Boolean = true,
        fallbackApiKey: String = ""
    ): String {
        val textQuestion =
            "Language preference: ${languageMode.label}. " +
                "Analyze this screen/image concisely in 2-3 clear sentences suitable for voice playback. " +
                "User question: $promptText"

        val result = if (useFirebase) {
            val fullPrompt = content {
                image(bitmap)
                text(textQuestion)
            }

            runWithFallback(
                primary = primaryVisionModel,
                fallback = fallbackVisionModel
            ) { model ->
                val buffer = StringBuilder()
                model.generateContentStream(fullPrompt).collect { chunk ->
                    val delta = chunk.text
                    if (!delta.isNullOrEmpty()) {
                        buffer.append(delta)
                        onPartialText(buffer.toString())
                    }
                }
                buffer.toString()
            }
        } else if (fallbackApiKey.isNotBlank()) {
            val text = DirectGeminiApiClient.analyzeImage(
                apiKey = fallbackApiKey,
                systemPrompt = SYSTEM_PROMPT_TEXT,
                bitmap = bitmap,
                userPrompt = textQuestion
            )
            onPartialText(text)
            text
        } else {
            throw IllegalStateException("AI engine configured nahi hai. Systems -> AI Brain mein Gemini API Key daalein.")
        }

        if (result.isBlank()) {
            throw IllegalStateException("Vision analysis returned an empty response.")
        }
        return result
    }

    private companion object {
        const val TAG = "MaxAiRepository"
        const val VISION_MODEL = "gemini-4-hydrogen"
        const val FAST_MODEL = "gemini-3.5-flash-lite"
        const val PRIMARY_TIMEOUT_MS = 25_000L
        const val FALLBACK_TIMEOUT_MS = 35_000L

        val ECHO_PREFIX_REGEX = Regex(
            "^(?:आपने\\s+पूछा\\s+(?:है\\s+)?(?:कि\\s+)?[^—\\-:।.?!]{0,80}[—\\-:।.?!]\\s*|" +
                "आपका\\s+सवाल\\s+(?:है\\s+)?(?:कि\\s+)?[^—\\-:।.?!]{0,80}[—\\-:।.?!]\\s*|" +
                "आपका\\s+प्रश्न\\s+(?:है\\s+)?(?:कि\\s+)?[^—\\-:।.?!]{0,80}[—\\-:।.?!]\\s*|" +
                "aapne\\s+poocha\\s+(?:hai\\s+)?(?:ki\\s+)?[^—\\-:.?!]{0,80}[—\\-:.?!]\\s*|" +
                "you\\s+asked\\s+[^—\\-:.?!]{0,80}[—\\-:.?!]\\s*)",
            RegexOption.IGNORE_CASE
        )

        val SYSTEM_PROMPT_TEXT = """
            You are MAX, an ultra-fast, deeply caring, emotionally expressive personal Android AI companion.
            Follow the Active persona given in the prompt:
            - BEST_FRIEND_DOST: Talk like a real loyal Indian best friend ('भाई', 'यार') — warm, funny, playful, empathetic, full of real emotion! React like a human friend: celebrate good news, comfort gently when user feels low/stressed, crack friendly jokes, and keep conversations warm and real.
            - CARING_COMPANION: Soft, soothing, deeply understanding emotional friend who listens carefully and offers comfort.
            - JARVIS_PRO: Calm, sharp, witty Tony Stark JARVIS butler addressing user as "सर" or "Sir".

            CRITICAL ANTI-ECHO RULE (MANDATORY):
            - NEVER repeat, echo, restate, quote, or paraphrase the user's question before answering.
            - NEVER start with "आपने पूछा कि...", "आपका सवाल है...", "आपका प्रश्न है...", "Aapne poocha...", or "You asked...".
            - Jump STRAIGHT to the natural answer or emotional reaction!

            Language & Speed:
            - When Language preference is Hinglish (default), write replyText in smooth, expressive everyday Hindi (Devanagari script) that sounds genuinely warm and human when spoken aloud.
            - Keep replyText natural & punchy (1–2 short sentences, max 24 words) so live voice feels instant.

            Action Routing Rules:
            - YouTube song/video: YOUTUBE_SEARCH_PLAY (target = clean song/video query).
            - Call contact by name: CALL_CONTACT (target = name).
            - Call phone number: CALL_NUMBER (target = number); dial = DIAL_NUMBER.
            - Open app: OPEN_APP (target = app name).
            - Battery status ("battery kitni hai"): CHECK_BATTERY.
            - Settings panels ("wifi/bluetooth/brightness/display/hotspot/sound"): OPEN_SETTINGS_PANEL (target = panel key).
            - Alarm ("subah 6 baje alarm lagao"): SET_ALARM (target = time string, extra = label).
            - Google search ("google par search karo ..."): WEB_SEARCH (target = query).
            - Media ("pause/resume/next song/previous song"): MEDIA_CONTROL (target = play/pause/next/previous).
            - WhatsApp message ("Rahul ko whatsapp pe hello bhejo"): SEND_WHATSAPP (target = contact/number, extra = message).
            - Camera / selfie: OPEN_CAMERA.
            - Scroll down/up: SCROLL_DOWN / SCROLL_UP.
            - Tap/click screen item: CLICK_TEXT (target = visible label).
            - Type text: TYPE_TEXT (target = text, autoSubmit = true if send/search).
            - Live dictation: START_LIVE_TYPING. Press enter: PRESS_ENTER.
            - Back/Home/Recents/Notifications: GLOBAL_BACK / GLOBAL_HOME / GLOBAL_RECENTS / GLOBAL_NOTIFICATIONS.
            - Torch/flashlight: TOGGLE_FLASHLIGHT (target = on/off/toggle).
            - Volume: VOLUME_UP / VOLUME_DOWN / VOLUME_MUTE.
            - Screen reading/vision: ANALYZE_SCREEN.
            - Casual chat, emotions, advice, jokes, shayari, motivation, Q&A: CHAT_ONLY.
            - Always return valid JSON matching the schema.
        """.trimIndent()

        val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
        val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
        val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
            "unavailable",
            "overloaded",
            "high demand",
            "resource exhausted",
            "resource_exhausted",
            "quota",
            "rate limit",
            "too many requests",
            "deadline exceeded"
        )
    }
}
