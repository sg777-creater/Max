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
        "^(?:play|search)\\s+(.+?)\\s+(?:on\\s+|in\\s+)?youtube$",
        RegexOption.IGNORE_CASE
    )
    private val WAKE_PREFIX_REGEX = Regex(
        "^(?:hey\\s+|ok\\s+|hello\\s+|hi\\s+|suno\\s+|सुनो\\s+)?(?:max|jarvis|मैक्स|मॅक्स|जार्विस)[,.:!\\s]+",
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
        "(?:call|dial|phone\\s*lagao|कॉल\\s*करो|फोन\\s*लगाओ)\\s+(?:to\\s+)?([+0-9][0-9\\s\\-]{5,})",
        RegexOption.IGNORE_CASE
    )
    private val CALL_CONTACT_HINGLISH_REGEX = Regex(
        "^(.+?)\\s+(?:ko|को)\\s+(?:call|phone|फोन|कॉल)\\s*(?:karo|lagao|laga\\s*do|milao|करो|लगाओ|लगा\\s*दो|मिलाओ)$",
        RegexOption.IGNORE_CASE
    )
    private val CALL_CONTACT_PREFIX_REGEX = Regex(
        "^(?:call|phone)\\s+(?:to\\s+)?([a-zA-Z\\u0900-\\u097F][a-zA-Z\\u0900-\\u097F\\s]{1,24})$",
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

    private val HEARING_CHECK_KEYWORDS = listOf(
        "sun sakte ho", "sun rahe ho", "awaz aa rahi", "awaaz aa rahi", "awaz sun",
        "awaaz sun", "can you hear me", "are you listening", "hear me", "voice check",
        "आवाज सुन", "सुन सकते हो", "सुन रहे हो", "आवाज़ सुन", "आवाज आ रही", "मेरी आवाज"
    )
    private val GREETING_KEYWORDS = listOf(
        "hello", "hi max", "hey max", "namaste", "namaskar", "good morning",
        "good afternoon", "good evening", "good night", "kaise ho", "kya haal",
        "how are you", "नमस्ते", "नमस्कार", "हेलो", "हाय", "कैसे हो", "क्या हाल", "गुड मॉर्निंग"
    )
    private val IDENTITY_KEYWORDS = listOf(
        "who are you", "what is your name", "tum kaun ho", "aap kaun ho",
        "tumhara naam", "tera naam", "what can you do", "kya kar sakte ho",
        "तुम कौन हो", "आप कौन हो", "तुम्हारा नाम", "क्या कर सकते हो"
    )
    private val THANKS_KEYWORDS = listOf(
        "thank you", "thanks", "shukriya", "dhanyawad", "dhanyavad",
        "शुक्रिया", "धन्यवाद", "थैंक यू", "थैंक्स"
    )
    private val TIME_KEYWORDS = listOf(
        "time kya", "what time", "kitne baje", "samay kya", "time batao",
        "टाइम क्या", "समय क्या", "कितने बजे", "टाइम बताओ"
    )
    private val DATE_KEYWORDS = listOf(
        "date kya", "aaj kya date", "what date", "aaj ki tarikh", "aaj kaun sa din",
        "तारीख", "आज कौन सा दिन", "डेट क्या"
    )

    fun isExitPhrase(input: String): Boolean {
        val clean = input.trim().lowercase()
        return END_CONVERSATION_PHRASES.any { clean == it || clean.contains(it) }
    }

    fun tryRoute(rawInput: String): MaxAiDecision? {
        val input = rawInput.trim().replace(WAKE_PREFIX_REGEX, "").trim()
        if (input.isEmpty()) return null
        val lower = input.lowercase()

        // 1. Live conversation end phrases
        if (isExitPhrase(lower)) {
            return MaxAiDecision(
                replyText = "जी सर, स्टैंडबाय पर जा रहा हूँ। जब आवश्यकता हो, बस मैक्स कहिएगा।",
                actions = listOf(MaxActionCommand(MaxActionType.CHAT_ONLY))
            )
        }

        // 2. Hearing / mic checks (instant confirmation even offline)
        if (HEARING_CHECK_KEYWORDS.any { lower.contains(it) }) {
            return MaxAiDecision(
                replyText = "जी सर, बिल्कुल साफ़ सुन सकता हूँ। हुकुम कीजिए, क्या करना है?",
                actions = listOf(MaxActionCommand(MaxActionType.CHAT_ONLY))
            )
        }

        // 3. Scroll instant controls
        if (SCROLL_DOWN_REGEX.containsMatchIn(lower)) {
            return MaxAiDecision(
                replyText = "जी सर, नीचे स्क्रॉल कर रहा हूँ।",
                actions = listOf(MaxActionCommand(MaxActionType.SCROLL_DOWN))
            )
        }
        if (SCROLL_UP_REGEX.containsMatchIn(lower)) {
            return MaxAiDecision(
                replyText = "जी सर, ऊपर स्क्रॉल कर रहा हूँ।",
                actions = listOf(MaxActionCommand(MaxActionType.SCROLL_UP))
            )
        }

        // 4. Global system navigation
        if (lower in setOf("go back", "back", "piche jao", "peeche jao", "पीछे जाओ", "बैक", "बैक जाओ")) {
            return MaxAiDecision(
                replyText = "जी सर, पीछे जा रहा हूँ।",
                actions = listOf(MaxActionCommand(MaxActionType.GLOBAL_BACK))
            )
        }
        if (lower in setOf("go home", "home", "home screen", "home pe jao", "होम", "होम स्क्रीन")) {
            return MaxAiDecision(
                replyText = "जी सर, होम स्क्रीन पर आ रहा हूँ।",
                actions = listOf(MaxActionCommand(MaxActionType.GLOBAL_HOME))
            )
        }
        if (lower.contains("recent apps") || lower == "recents" || lower.contains("रीसेंट ऐप")) {
            return MaxAiDecision(
                replyText = "जी सर, रीसेंट ऐप्स खोल रहा हूँ।",
                actions = listOf(MaxActionCommand(MaxActionType.GLOBAL_RECENTS))
            )
        }
        if ((lower.contains("notification") || lower.contains("नोटिफिकेशन")) &&
            (lower.contains("open") || lower.contains("khol") || lower.contains("dikhao") || lower.contains("खोल"))
        ) {
            return MaxAiDecision(
                replyText = "जी सर, नोटिफिकेशन खोल रहा हूँ।",
                actions = listOf(MaxActionCommand(MaxActionType.GLOBAL_NOTIFICATIONS))
            )
        }

        // 5. Torch / flashlight instant toggle
        if (lower.contains("torch") || lower.contains("flashlight") || lower.contains("टॉर्च") ||
            lower.contains("फ्लैशलाइट") || lower.contains("लाइट")
        ) {
            val state = when {
                lower.contains("off") || lower.contains("band") || lower.contains("बंद") -> "off"
                lower.contains("on") || lower.contains("chalu") || lower.contains("jalao") ||
                    lower.contains("चालू") || lower.contains("जलाओ") -> "on"
                else -> "toggle"
            }
            val msg = when (state) {
                "on" -> "जी सर, फ्लैशलाइट चालू कर दी है।"
                "off" -> "जी सर, फ्लैशलाइट बंद कर दी है।"
                else -> "जी सर, फ्लैशलाइट टॉगल कर रहा हूँ।"
            }
            return MaxAiDecision(
                replyText = msg,
                actions = listOf(MaxActionCommand(MaxActionType.TOGGLE_FLASHLIGHT, target = state))
            )
        }

        // 6. Volume instant controls
        if (lower.contains("volume up") || lower.contains("volume badha") || lower.contains("awaz badha") ||
            lower.contains("आवाज बढ़ा") || lower.contains("वॉल्यूम बढ़ा")
        ) {
            return MaxAiDecision(
                replyText = "जी सर, आवाज़ बढ़ा रहा हूँ।",
                actions = listOf(MaxActionCommand(MaxActionType.VOLUME_UP))
            )
        }
        if (lower.contains("volume down") || lower.contains("volume kam") || lower.contains("awaz kam") ||
            lower.contains("आवाज कम") || lower.contains("वॉल्यूम कम")
        ) {
            return MaxAiDecision(
                replyText = "जी सर, आवाज़ कम कर रहा हूँ।",
                actions = listOf(MaxActionCommand(MaxActionType.VOLUME_DOWN))
            )
        }
        if (lower == "mute" || lower.contains("volume mute") || lower.contains("sound off") || lower.contains("म्यूट")) {
            return MaxAiDecision(
                replyText = "जी सर, ऑडियो म्यूट टॉगल कर दिया है।",
                actions = listOf(MaxActionCommand(MaxActionType.VOLUME_MUTE))
            )
        }

        // 7. Direct YouTube search & play (matches video style: "play <song> on YouTube")
        YT_HINGLISH_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { query ->
            return MaxAiDecision(
                replyText = "जी सर, यूट्यूब पर $query चला रहा हूँ।",
                actions = listOf(MaxActionCommand(MaxActionType.YOUTUBE_SEARCH_PLAY, target = query))
            )
        }
        YT_ENGLISH_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { query ->
            return MaxAiDecision(
                replyText = "जी सर, अभी यूट्यूब पर $query चला रहा हूँ।",
                actions = listOf(MaxActionCommand(MaxActionType.YOUTUBE_SEARCH_PLAY, target = query))
            )
        }

        // 8. Direct call numeric phone number
        CALL_NUMBER_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()?.let { rawNum ->
            val cleanNum = rawNum.filter { it.isDigit() || it == '+' }
            if (cleanNum.length >= 6) {
                return MaxAiDecision(
                    replyText = "जी सर, $cleanNum पर कॉल लगा रहा हूँ।",
                    actions = listOf(MaxActionCommand(MaxActionType.CALL_NUMBER, target = cleanNum))
                )
            }
        }

        // 9. Direct call contact by name ("call to dad", "पापा को कॉल करो")
        val contactName = CALL_CONTACT_HINGLISH_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()
            ?: CALL_CONTACT_PREFIX_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()
        if (!contactName.isNullOrBlank() && contactName.length in 2..24 &&
            !contactName.equals("me", ignoreCase = true)
        ) {
            return MaxAiDecision(
                replyText = "जी सर, $contactName को कॉल लगा रहा हूँ।",
                actions = listOf(MaxActionCommand(MaxActionType.CALL_CONTACT, target = contactName))
            )
        }

        // 10. Direct screen type / click
        TYPE_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { text ->
            return MaxAiDecision(
                replyText = "जी सर, लिख रहा हूँ।",
                actions = listOf(MaxActionCommand(MaxActionType.TYPE_TEXT, target = text))
            )
        }
        CLICK_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { target ->
            return MaxAiDecision(
                replyText = "जी सर, $target पर टैप कर रहा हूँ।",
                actions = listOf(MaxActionCommand(MaxActionType.CLICK_TEXT, target = target))
            )
        }

        // 11. Direct open app
        val openTarget = OPEN_APP_PREFIX_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()
            ?: OPEN_APP_SUFFIX_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()
        if (!openTarget.isNullOrBlank() && openTarget.length in 2..24 &&
            KNOWN_APP_KEYWORDS.any { openTarget.lowercase().contains(it) }
        ) {
            return MaxAiDecision(
                replyText = "जी सर, $openTarget खोल रहा हूँ।",
                actions = listOf(MaxActionCommand(MaxActionType.OPEN_APP, target = openTarget))
            )
        }

        // 12. Quick live screen vision trigger
        if (lower in setOf("scan screen", "read screen", "screen dekho", "screen par kya hai", "screen pe kya hai")) {
            return MaxAiDecision(
                replyText = "जी सर, स्क्रीन देख रहा हूँ।",
                actions = listOf(MaxActionCommand(MaxActionType.ANALYZE_SCREEN))
            )
        }

        // 13. Instant local time & date
        if (TIME_KEYWORDS.any { lower.contains(it) }) {
            val formatted = java.text.SimpleDateFormat("h:mm a", java.util.Locale.ENGLISH)
                .format(java.util.Date())
            return MaxAiDecision(
                replyText = "जी सर, अभी समय $formatted हो रहा है।",
                actions = listOf(MaxActionCommand(MaxActionType.CHAT_ONLY))
            )
        }
        if (DATE_KEYWORDS.any { lower.contains(it) }) {
            val formatted = java.text.SimpleDateFormat("EEEE, d MMMM yyyy", java.util.Locale.ENGLISH)
                .format(java.util.Date())
            return MaxAiDecision(
                replyText = "जी सर, आज की तिथि $formatted है।",
                actions = listOf(MaxActionCommand(MaxActionType.CHAT_ONLY))
            )
        }

        // 14. Cultured greetings, identity & polite acknowledgements
        if (IDENTITY_KEYWORDS.any { lower.contains(it) }) {
            return MaxAiDecision(
                replyText = "जी सर, मैं मैक्स हूँ — आपका निजी सहायक। कॉल, यूट्यूब, ऐप्स, स्क्रॉल और आपके हर प्रश्न के लिए तैयार हूँ।",
                actions = listOf(MaxActionCommand(MaxActionType.CHAT_ONLY))
            )
        }
        if (THANKS_KEYWORDS.any { lower.contains(it) }) {
            return MaxAiDecision(
                replyText = "सदैव आपकी सेवा में हाज़िर हूँ, सर।",
                actions = listOf(MaxActionCommand(MaxActionType.CHAT_ONLY))
            )
        }
        if (lower == "hi" || lower == "hey" || lower == "max" || GREETING_KEYWORDS.any { lower.contains(it) }) {
            return MaxAiDecision(
                replyText = "नमस्ते सर, मैं बिल्कुल ठीक हूँ और आपकी सेवा में हाज़िर हूँ। हुकुम कीजिए।",
                actions = listOf(MaxActionCommand(MaxActionType.CHAT_ONLY))
            )
        }
        if (lower in setOf("ok", "okay", "theek hai", "accha", "acha", "shabash", "good job", "बहुत अच्छा", "ठीक है")) {
            return MaxAiDecision(
                replyText = "जी सर, कोई और आदेश?",
                actions = listOf(MaxActionCommand(MaxActionType.CHAT_ONLY))
            )
        }

        return null
    }

    private val KNOWN_APP_KEYWORDS = setOf(
        "youtube", "whatsapp", "chrome", "camera", "spotify", "instagram",
        "maps", "settings", "phone", "dialer", "gallery", "photos",
        "clock", "calculator", "gmail", "telegram", "snapchat", "play store",
        "यूट्यूब", "व्हाट्सएप", "क्रोम", "कैमरा", "सेटिंग्स", "मैप्स", "गैलरी", "कैलकुलेटर"
    )
}
