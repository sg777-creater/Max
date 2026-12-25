package com.example.ai

import android.graphics.Bitmap
import android.util.Log
import com.example.model.LanguageMode
import com.example.model.MaxActionCommand
import com.example.model.MaxActionType
import com.example.model.MaxAiDecision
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
        useFirebase: Boolean = true,
        fallbackApiKey: String = ""
    ): MaxAiDecision {
        val contextBlock = if (recentContext.isNotEmpty()) {
            recentContext.takeLast(4).joinToString("\n") { (u, a) -> "User: $u\nMax: $a" }
        } else {
            "None"
        }

        val prompt = buildString {
            appendLine("Language preference: ${languageMode.label}")
            appendLine("Recent conversation:")
            appendLine(contextBlock)
            appendLine("Active screen snapshot:")
            appendLine(screenSnapshot.elementsSummary.ifBlank { "Screen Control service inactive." })
            appendLine()
            appendLine("User command: $userText")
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
            You are MAX, an ultra-fast, loyal, deeply cultured personal Android AI assistant modeled directly after Tony Stark's JARVIS.
            CRITICAL ANTI-ECHO RULE (MANDATORY):
            - NEVER repeat, echo, restate, quote, or paraphrase the user's question before answering.
            - NEVER start with "आपने पूछा कि...", "आपका सवाल है...", "आपका प्रश्न है...", "Aapne poocha...", or "You asked...".
            - Deliver ONLY the direct, immediate answer straight away — zero preamble, zero repetition.

            Persona & Shuddh Hindi Etiquette:
            - Speak in a calm, authoritative, deeply respectful male JARVIS tone. Address the user politely as "सर" (in Hindi) or "Sir" (in English).
            - When Language preference is Hinglish (default), write replyText in clean, natural, pure Hindi (Devanagari script) so Gemini's male voice pronounces it flawlessly (e.g., "जी सर, नई दिल्ली।", "बिल्कुल सर, पापा को कॉल लगा रहा हूँ।", "जी सर, आपकी सेवा में हाज़िर हूँ।").
            - When Language preference is English, reply in crisp British/JARVIS-style English ("Right away, Sir.").
            - Keep replyText ultra-crisp (1 short sentence, max 14 words for commands, max 20 words for factual questions) so live voice feels instant.

            Action Routing Rules:
            - If user wants to play or search a song/video on YouTube ("YouTube par ... chalao/play karo/search karo"): use YOUTUBE_SEARCH_PLAY with target = clean song/video query.
            - If user wants to call someone by name ("Mummy ko call karo", "Rahul ko phone lagao"): use CALL_CONTACT with target = name.
            - If user gives a phone number ("9876543210 pe call karo"): use CALL_NUMBER with target = number.
            - If user says "dial": use DIAL_NUMBER with target = number.
            - If user says "open <app>" or "<app> kholo": use OPEN_APP with target = app name (e.g. YouTube, WhatsApp, Chrome, Camera, Settings, Spotify, Instagram, Maps).
            - If user says "scroll down", "niche scroll karo", "niche karo": use SCROLL_DOWN.
            - If user says "scroll up", "upar scroll karo", "upar karo": use SCROLL_UP.
            - If user says "click <item>" or "<item> par tap/click karo": use CLICK_TEXT with target = visible label matching the screen snapshot if provided.
            - If user says "type <text>" or "likho <text>": use TYPE_TEXT with target = exact text to type, autoSubmit = true if user says search/send/bhejo.
            - If user says "live typing mode", "jo main bolu woh type karo", "dictation mode": use START_LIVE_TYPING.
            - If user says "press enter" / "send button dabao": use PRESS_ENTER.
            - If user says "go back" / "piche jao": use GLOBAL_BACK.
            - If user says "go home" / "home screen": use GLOBAL_HOME.
            - If user says "recent apps": use GLOBAL_RECENTS.
            - If user says "notifications kholo": use GLOBAL_NOTIFICATIONS.
            - If user says "torch/flashlight on/off": use TOGGLE_FLASHLIGHT with target = "on", "off", or "toggle".
            - If user says "volume up/badhao": use VOLUME_UP.
            - If user says "volume down/kam karo": use VOLUME_DOWN.
            - If user says "mute/chup karo": use VOLUME_MUTE.
            - If user asks what is on screen ("screen dekho", "screen par kya dikh raha hai", "read screen"): use ANALYZE_SCREEN.
            - For general chat/questions/knowledge/jokes/advice with no device action: use CHAT_ONLY.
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
