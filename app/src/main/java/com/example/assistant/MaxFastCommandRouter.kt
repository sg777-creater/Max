package com.example.assistant

import com.example.model.MaxActionCommand
import com.example.model.MaxActionType
import com.example.model.MaxAiDecision

/**
 * Ultra-fast deterministic command router (<5ms) for common Hindi, Hinglish, and English commands.
 * Executes immediately without waiting on a cloud round-trip.
 */
object MaxFastCommandRouter {

    private val END_CONVERSATION_PHRASES = listOf(
        "stop listening", "bye max", "goodbye max", "chup ho ja", "chup raho",
        "band karo", "bas karo", "sleep max", "so jao", "ruhe", "अलविदा", "बंद करो"
    )

    private val SCROLL_DOWN_REGEX = Regex(
        "(scroll\\s*down|niche\\s*scroll|neeche\\s*scroll|niche\\s*karo|neeche\\s*karo|page\\s*down|नीचे\\s*स्क्रॉल|नीचे\\s*करो)",
        RegexOption.IGNORE_CASE
    )
    private val SCROLL_UP_REGEX = Regex(
        "(scroll\\s*up|upar\\s*scroll|upar\\s*karo|page\\s*up|ऊपर\\s*स्क्रॉल|ऊपर\\s*करो)",
        RegexOption.IGNORE_CASE
    )

    private val YT_HINGLISH_REGEX = Regex(
        "(?:youtube|यूट्यूब)\\s*(?:par|pe|mein|me|पर|पे|में)\\s+(.+?)(?:\\s*(?:gana|song|video|gaana|music|chala\\s*do|chalao|play\\s*karo|lagao|search\\s*karo|dikhao|बजाओ|चलाओ|चला\\s*दो))+$",
        RegexOption.IGNORE_CASE
    )
    private val YT_ENGLISH_REGEX = Regex(
        "^(?:play|search)\\s+(.+?)\\s+on\\s+youtube$",
        RegexOption.IGNORE_CASE
    )

    private val OPEN_APP_PREFIX_REGEX = Regex(
        "^(?:open|launch|start)\\s+(.+)$",
        RegexOption.IGNORE_CASE
    )
    private val OPEN_APP_SUFFIX_REGEX = Regex(
        "^(.+?)\\s+(?:kholo|khol\\s*do|open\\s*karo|chalu\\s*karo|खोलो|खोल\\s*दो)$",
        RegexOption.IGNORE_CASE
    )

    private val CALL_NUMBER_REGEX = Regex(
        "(?:call|dial|phone\\s*lagao)\\s+([+0-9][0-9\\s\\-]{5,})",
        RegexOption.IGNORE_CASE
    )
    private val TYPE_REGEX = Regex(
        "^(?:type|likho|write|टाइप\\s*करो|लिखो)\\s+(.+)$",
        RegexOption.IGNORE_CASE
    )
    private val CLICK_REGEX = Regex(
        "^(?:click|tap|press)\\s+(?:on\\s+)?(.+)$",
        RegexOption.IGNORE_CASE
    )

    fun isExitPhrase(input: String): Boolean {
        val clean = input.trim().lowercase()
        return END_CONVERSATION_PHRASES.any { clean == it || clean.contains(it) }
    }

    fun tryRoute(rawInput: String): MaxAiDecision? {
        val input = rawInput.trim()
        if (input.isEmpty()) return null
        val lower = input.lowercase()

        // 1. Live conversation end phrases
        if (isExitPhrase(lower)) {
            return MaxAiDecision(
                replyText = "Ji Sir, standby par ja raha hoon. Jab zaroorat ho, bas Max kehiyega.",
                actions = listOf(MaxActionCommand(MaxActionType.CHAT_ONLY))
            )
        }

        // 2. Scroll instant controls
        if (SCROLL_DOWN_REGEX.containsMatchIn(lower)) {
            return MaxAiDecision(
                replyText = "Ji Sir, niche scroll kar raha hoon.",
                actions = listOf(MaxActionCommand(MaxActionType.SCROLL_DOWN))
            )
        }
        if (SCROLL_UP_REGEX.containsMatchIn(lower)) {
            return MaxAiDecision(
                replyText = "Ji Sir, upar scroll kar raha hoon.",
                actions = listOf(MaxActionCommand(MaxActionType.SCROLL_UP))
            )
        }

        // 3. Global system navigation
        if (lower in setOf("go back", "back", "piche jao", "peeche jao", "पीछे जाओ")) {
            return MaxAiDecision(
                replyText = "Ji Sir, back ja raha hoon.",
                actions = listOf(MaxActionCommand(MaxActionType.GLOBAL_BACK))
            )
        }
        if (lower in setOf("go home", "home", "home screen", "home pe jao", "होम")) {
            return MaxAiDecision(
                replyText = "Ji Sir, home screen par aa raha hoon.",
                actions = listOf(MaxActionCommand(MaxActionType.GLOBAL_HOME))
            )
        }
        if (lower.contains("recent apps") || lower == "recents") {
            return MaxAiDecision(
                replyText = "Ji Sir, recent apps khol raha hoon.",
                actions = listOf(MaxActionCommand(MaxActionType.GLOBAL_RECENTS))
            )
        }
        if (lower.contains("notification") && (lower.contains("open") || lower.contains("khol") || lower.contains("dikhao"))) {
            return MaxAiDecision(
                replyText = "Ji Sir, notifications khol raha hoon.",
                actions = listOf(MaxActionCommand(MaxActionType.GLOBAL_NOTIFICATIONS))
            )
        }

        // 4. Torch / flashlight instant toggle
        if (lower.contains("torch") || lower.contains("flashlight") || lower.contains("टॉर्च") || lower.contains("लाइट")) {
            val state = when {
                lower.contains("off") || lower.contains("band") || lower.contains("बंद") -> "off"
                lower.contains("on") || lower.contains("chalu") || lower.contains("jalao") || lower.contains("चालू") || lower.contains("जलाओ") -> "on"
                else -> "toggle"
            }
            val msg = when (state) {
                "on" -> "Ji Sir, flashlight on kar di hai."
                "off" -> "Ji Sir, flashlight off kar di hai."
                else -> "Ji Sir, flashlight toggle kar raha hoon."
            }
            return MaxAiDecision(
                replyText = msg,
                actions = listOf(MaxActionCommand(MaxActionType.TOGGLE_FLASHLIGHT, target = state))
            )
        }

        // 5. Volume instant controls
        if (lower.contains("volume up") || lower.contains("volume badha") || lower.contains("awaz badha") || lower.contains("आवाज बढ़ा")) {
            return MaxAiDecision(
                replyText = "Ji Sir, volume badha raha hoon.",
                actions = listOf(MaxActionCommand(MaxActionType.VOLUME_UP))
            )
        }
        if (lower.contains("volume down") || lower.contains("volume kam") || lower.contains("awaz kam") || lower.contains("आवाज कम")) {
            return MaxAiDecision(
                replyText = "Ji Sir, volume kam kar raha hoon.",
                actions = listOf(MaxActionCommand(MaxActionType.VOLUME_DOWN))
            )
        }
        if (lower == "mute" || lower.contains("volume mute") || lower.contains("sound off")) {
            return MaxAiDecision(
                replyText = "Ji Sir, audio mute toggle kar diya.",
                actions = listOf(MaxActionCommand(MaxActionType.VOLUME_MUTE))
            )
        }

        // 6. Direct YouTube search & play
        YT_HINGLISH_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { query ->
            return MaxAiDecision(
                replyText = "Ji Sir, YouTube par $query play kar raha hoon.",
                actions = listOf(MaxActionCommand(MaxActionType.YOUTUBE_SEARCH_PLAY, target = query))
            )
        }
        YT_ENGLISH_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { query ->
            return MaxAiDecision(
                replyText = "Right away Sir, playing $query on YouTube.",
                actions = listOf(MaxActionCommand(MaxActionType.YOUTUBE_SEARCH_PLAY, target = query))
            )
        }

        // 7. Direct call numeric phone number
        CALL_NUMBER_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()?.let { rawNum ->
            val cleanNum = rawNum.filter { it.isDigit() || it == '+' }
            if (cleanNum.length >= 6) {
                return MaxAiDecision(
                    replyText = "Ji Sir, $cleanNum par call laga raha hoon.",
                    actions = listOf(MaxActionCommand(MaxActionType.CALL_NUMBER, target = cleanNum))
                )
            }
        }

        // 8. Direct screen type / click
        TYPE_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { text ->
            return MaxAiDecision(
                replyText = "Ji Sir, type kar raha hoon.",
                actions = listOf(MaxActionCommand(MaxActionType.TYPE_TEXT, target = text))
            )
        }
        CLICK_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { target ->
            return MaxAiDecision(
                replyText = "Ji Sir, $target par tap kar raha hoon.",
                actions = listOf(MaxActionCommand(MaxActionType.CLICK_TEXT, target = target))
            )
        }

        // 9. Direct open app
        val openTarget = OPEN_APP_PREFIX_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()
            ?: OPEN_APP_SUFFIX_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()
        if (!openTarget.isNullOrBlank() && openTarget.length in 2..24 && KNOWN_APP_KEYWORDS.any { openTarget.lowercase().contains(it) }) {
            return MaxAiDecision(
                replyText = "Ji Sir, $openTarget khol raha hoon.",
                actions = listOf(MaxActionCommand(MaxActionType.OPEN_APP, target = openTarget))
            )
        }

        // 10. Quick live screen vision trigger
        if (lower in setOf("scan screen", "read screen", "screen dekho", "screen par kya hai", "screen pe kya hai")) {
            return MaxAiDecision(
                replyText = "Ji Sir, screen dekh raha hoon.",
                actions = listOf(MaxActionCommand(MaxActionType.ANALYZE_SCREEN))
            )
        }

        return null
    }

    private val KNOWN_APP_KEYWORDS = setOf(
        "youtube", "whatsapp", "chrome", "camera", "spotify", "instagram",
        "maps", "settings", "phone", "dialer", "gallery", "photos",
        "clock", "calculator", "gmail", "telegram", "snapchat", "play store",
        "यूट्यूब", "व्हाट्सएप", "क्रोम", "कैमरा", "सेटिंग्स"
    )
}
