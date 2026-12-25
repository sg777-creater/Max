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
    private val ALARM_REGEX = Regex(
        "(?:alarm|अलार्म).*?(\\d{1,2}(?::\\d{2})?\\s*(?:am|pm|baje|बजे|subah|shaam|raat)?)|(\\d{1,2}(?::\\d{2})?\\s*(?:am|pm|baje|बजे))\\s*(?:ka\\s+|का\\s+)?(?:alarm|अलार्म)",
        RegexOption.IGNORE_CASE
    )
    private val GOOGLE_SEARCH_REGEX = Regex(
        "^(?:google\\s+(?:search|par)|search\\s+(?:on\\s+google|for)|गूगल\\s*पर\\s*सर्च)\\s+(.+)$",
        RegexOption.IGNORE_CASE
    )

    private val HEARING_CHECK_KEYWORDS = listOf(
        "sun sakte ho", "sun rahe ho", "awaz aa rahi", "awaaz aa rahi", "awaz sun",
        "awaaz sun", "can you hear me", "are you listening", "hear me", "voice check",
        "आवाज सुन", "सुन सकते हो", "सुन रहे हो", "आवाज़ सुन", "आवाज आ रही", "मेरी आवाज"
    )
    private val SAD_CHECKIN_KEYWORDS = listOf(
        "mood off", "sad hoon", "dukhi hoon", "tension", "pareshan", "akela", "bura lag",
        "i am sad", "feeling low", "stressed", "मूड ऑफ", "उदास", "दुखी", "टेंशन", "परेशान", "अकेला"
    )
    private val TIRED_KEYWORDS = listOf(
        "thak gaya", "tired", "neend aa rahi", "exhausted", "थक गया", "नींद आ रही"
    )
    private val BORE_KEYWORDS = listOf(
        "bore ho raha", "bored", "bore ho", "टाइम पास", "बोर हो रहा"
    )
    private val LOVE_KEYWORDS = listOf(
        "love you", "you are the best", "best friend", "achhe dost", "pyaar", "miss you",
        "लव यू", "अच्छे दोस्त", "पक्का दोस्त"
    )
    private val GREETING_KEYWORDS = listOf(
        "hello", "hi max", "hey max", "namaste", "namaskar", "good morning",
        "good afternoon", "good evening", "good night", "kaise ho", "kya haal",
        "how are you", "kya kar rahe", "aur batao", "नमस्ते", "नमस्कार", "हेलो",
        "हाय", "कैसे हो", "क्या हाल", "गुड मॉर्निंग", "गुड नाइट", "क्या कर रहे"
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
                replyText = "ठीक है यार, अभी शांत हो रहा हूँ। जब भी मन करे बस मैक्स बोल देना, मैं यहीं हूँ।",
                actions = listOf(MaxActionCommand(MaxActionType.CHAT_ONLY))
            )
        }

        // 2. Hearing / mic checks (instant confirmation even offline)
        if (HEARING_CHECK_KEYWORDS.any { lower.contains(it) }) {
            return MaxAiDecision(
                replyText = "अरे बिल्कुल साफ़ सुन रहा हूँ भाई! बोल, क्या चल रहा है?",
                actions = listOf(MaxActionCommand(MaxActionType.CHAT_ONLY))
            )
        }

        // 3. Scroll instant controls
        if (SCROLL_DOWN_REGEX.containsMatchIn(lower)) {
            return MaxAiDecision(
                replyText = "ये लो भाई, नीचे स्क्रॉल कर दिया।",
                actions = listOf(MaxActionCommand(MaxActionType.SCROLL_DOWN))
            )
        }
        if (SCROLL_UP_REGEX.containsMatchIn(lower)) {
            return MaxAiDecision(
                replyText = "ऊपर स्क्रॉल कर दिया दोस्त।",
                actions = listOf(MaxActionCommand(MaxActionType.SCROLL_UP))
            )
        }

        // 4. Global system navigation
        if (lower in setOf("go back", "back", "piche jao", "peeche jao", "पीछे जाओ", "बैक", "बैक जाओ")) {
            return MaxAiDecision(
                replyText = "पिछले पेज पर आ गए।",
                actions = listOf(MaxActionCommand(MaxActionType.GLOBAL_BACK))
            )
        }
        if (lower in setOf("go home", "home", "home screen", "home pe jao", "होम", "होम स्क्रीन")) {
            return MaxAiDecision(
                replyText = "लो भाई, होम स्क्रीन पर आ गए।",
                actions = listOf(MaxActionCommand(MaxActionType.GLOBAL_HOME))
            )
        }
        if (lower.contains("recent apps") || lower == "recents" || lower.contains("रीसेंट ऐप")) {
            return MaxAiDecision(
                replyText = "रीसेंट ऐप्स खोल दिए।",
                actions = listOf(MaxActionCommand(MaxActionType.GLOBAL_RECENTS))
            )
        }
        if ((lower.contains("notification") || lower.contains("नोटिफिकेशन")) &&
            (lower.contains("open") || lower.contains("khol") || lower.contains("dikhao") || lower.contains("खोल"))
        ) {
            return MaxAiDecision(
                replyText = "नोटिफिकेशन खोल दिए यार।",
                actions = listOf(MaxActionCommand(MaxActionType.GLOBAL_NOTIFICATIONS))
            )
        }

        // 5. Battery status (real Android telemetry!)
        if (lower.contains("battery") || lower.contains("charge kitna") || lower.contains("बैटरी")) {
            return MaxAiDecision(
                replyText = "रुक यार, अभी बैटरी देख लेता हूँ।",
                actions = listOf(MaxActionCommand(MaxActionType.CHECK_BATTERY))
            )
        }

        // 6. Media playback instant controls
        if (lower in setOf("pause", "pause song", "gana roko", "music stop", "गाना रोको", "पॉज़")) {
            return MaxAiDecision(
                replyText = "गाना रोक दिया भाई।",
                actions = listOf(MaxActionCommand(MaxActionType.MEDIA_CONTROL, target = "pause"))
            )
        }
        if (lower in setOf("resume", "resume song", "continue music", "gana wapas chalao")) {
            return MaxAiDecision(
                replyText = "चलो फिर से शुरू करते हैं!",
                actions = listOf(MaxActionCommand(MaxActionType.MEDIA_CONTROL, target = "play"))
            )
        }
        if (lower in setOf("next song", "agla gana", "skip song", "next track", "अगला गाना")) {
            return MaxAiDecision(
                replyText = "चलो अगला गाना लगाते हैं!",
                actions = listOf(MaxActionCommand(MaxActionType.MEDIA_CONTROL, target = "next"))
            )
        }
        if (lower in setOf("previous song", "pichla gana", "prev song", "पिछला गाना")) {
            return MaxAiDecision(
                replyText = "पिछला गाना वापस लगा दिया।",
                actions = listOf(MaxActionCommand(MaxActionType.MEDIA_CONTROL, target = "previous"))
            )
        }

        // 7. Quick Settings panels (WiFi, Bluetooth, Brightness, Sound)
        if (lower.contains("wifi") || lower.contains("wi-fi") || lower.contains("वाईफाई")) {
            return MaxAiDecision(
                replyText = "वाईफाई सेटिंग खोल दी भाई।",
                actions = listOf(MaxActionCommand(MaxActionType.OPEN_SETTINGS_PANEL, target = "wifi"))
            )
        }
        if (lower.contains("bluetooth") || lower.contains("ब्लूटूथ")) {
            return MaxAiDecision(
                replyText = "ब्लूटूथ सेटिंग खोल दी।",
                actions = listOf(MaxActionCommand(MaxActionType.OPEN_SETTINGS_PANEL, target = "bluetooth"))
            )
        }
        if (lower.contains("brightness") || lower.contains("display setting") || lower.contains("ब्राइटनेस")) {
            return MaxAiDecision(
                replyText = "डिस्प्ले सेटिंग खोल दी यार।",
                actions = listOf(MaxActionCommand(MaxActionType.OPEN_SETTINGS_PANEL, target = "display"))
            )
        }
        if (lower.contains("hotspot") || lower.contains("हॉटस्पॉट")) {
            return MaxAiDecision(
                replyText = "हॉटस्पॉट सेटिंग खोल दी भाई।",
                actions = listOf(MaxActionCommand(MaxActionType.OPEN_SETTINGS_PANEL, target = "hotspot"))
            )
        }

        // 8. Alarm instant trigger
        ALARM_REGEX.find(input)?.let { match ->
            val timeSpec = match.groupValues[1].ifBlank { match.groupValues[2] }.trim()
            if (timeSpec.isNotEmpty()) {
                return MaxAiDecision(
                    replyText = "बिल्कुल भाई, $timeSpec का अलार्म लगा रहा हूँ।",
                    actions = listOf(MaxActionCommand(MaxActionType.SET_ALARM, target = timeSpec))
                )
            }
        }

        // 9. Camera / selfie instant launch
        if (lower in setOf("open camera", "camera kholo", "take photo", "take selfie", "selfie lo", "photo lo", "कैमरा खोलो", "सेल्फी लो")) {
            return MaxAiDecision(
                replyText = "अरे वाह, कैमरा खोल दिया — अच्छी सी फ़ोटो लेना!",
                actions = listOf(MaxActionCommand(MaxActionType.OPEN_CAMERA))
            )
        }

        // 10. Torch / flashlight instant toggle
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
                "on" -> "फ्लैशलाइट जला दी भाई!"
                "off" -> "फ्लैशलाइट बंद कर दी।"
                else -> "फ्लैशलाइट टॉगल कर दी।"
            }
            return MaxAiDecision(
                replyText = msg,
                actions = listOf(MaxActionCommand(MaxActionType.TOGGLE_FLASHLIGHT, target = state))
            )
        }

        // 11. Volume instant controls
        if (lower.contains("volume up") || lower.contains("volume badha") || lower.contains("awaz badha") ||
            lower.contains("आवाज बढ़ा") || lower.contains("वॉल्यूम बढ़ा")
        ) {
            return MaxAiDecision(
                replyText = "ये लो, आवाज़ बढ़ा दी!",
                actions = listOf(MaxActionCommand(MaxActionType.VOLUME_UP))
            )
        }
        if (lower.contains("volume down") || lower.contains("volume kam") || lower.contains("awaz kam") ||
            lower.contains("आवाज कम") || lower.contains("वॉल्यूम कम")
        ) {
            return MaxAiDecision(
                replyText = "आवाज़ थोड़ी कम कर दी भाई।",
                actions = listOf(MaxActionCommand(MaxActionType.VOLUME_DOWN))
            )
        }
        if (lower == "mute" || lower.contains("volume mute") || lower.contains("sound off") || lower.contains("म्यूट")) {
            return MaxAiDecision(
                replyText = "ऑडियो म्यूट कर दिया दोस्त।",
                actions = listOf(MaxActionCommand(MaxActionType.VOLUME_MUTE))
            )
        }

        // 12. Direct YouTube search & play
        YT_HINGLISH_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { query ->
            return MaxAiDecision(
                replyText = "बढ़िया पसंद है यार! अभी यूट्यूब पर $query चला रहा हूँ।",
                actions = listOf(MaxActionCommand(MaxActionType.YOUTUBE_SEARCH_PLAY, target = query))
            )
        }
        YT_ENGLISH_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { query ->
            return MaxAiDecision(
                replyText = "एकदम मस्त पसंद है भाई! यूट्यूब पर $query चला रहा हूँ।",
                actions = listOf(MaxActionCommand(MaxActionType.YOUTUBE_SEARCH_PLAY, target = query))
            )
        }

        // 13. Google Search
        GOOGLE_SEARCH_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { query ->
            return MaxAiDecision(
                replyText = "अभी गूगल पर देख रहा हूँ भाई।",
                actions = listOf(MaxActionCommand(MaxActionType.WEB_SEARCH, target = query))
            )
        }

        // 14. Direct call numeric phone number
        CALL_NUMBER_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()?.let { rawNum ->
            val cleanNum = rawNum.filter { it.isDigit() || it == '+' }
            if (cleanNum.length >= 6) {
                return MaxAiDecision(
                    replyText = "$cleanNum पर कॉल लगा रहा हूँ भाई।",
                    actions = listOf(MaxActionCommand(MaxActionType.CALL_NUMBER, target = cleanNum))
                )
            }
        }

        // 15. Direct call contact by name ("call to dad", "पापा को कॉल करो")
        val contactName = CALL_CONTACT_HINGLISH_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()
            ?: CALL_CONTACT_PREFIX_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()
        if (!contactName.isNullOrBlank() && contactName.length in 2..24 &&
            !contactName.equals("me", ignoreCase = true)
        ) {
            return MaxAiDecision(
                replyText = "अभी $contactName को कॉल लगा रहा हूँ भाई।",
                actions = listOf(MaxActionCommand(MaxActionType.CALL_CONTACT, target = contactName))
            )
        }

        // 16. Direct screen type / click
        TYPE_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { text ->
            return MaxAiDecision(
                replyText = "लिख रहा हूँ दोस्त।",
                actions = listOf(MaxActionCommand(MaxActionType.TYPE_TEXT, target = text))
            )
        }
        CLICK_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { target ->
            return MaxAiDecision(
                replyText = "$target पर टैप कर दिया।",
                actions = listOf(MaxActionCommand(MaxActionType.CLICK_TEXT, target = target))
            )
        }

        // 17. Direct open app
        val openTarget = OPEN_APP_PREFIX_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()
            ?: OPEN_APP_SUFFIX_REGEX.find(input)?.groupValues?.getOrNull(1)?.trim()
        if (!openTarget.isNullOrBlank() && openTarget.length in 2..24 &&
            KNOWN_APP_KEYWORDS.any { openTarget.lowercase().contains(it) }
        ) {
            return MaxAiDecision(
                replyText = "ये लो भाई, $openTarget खोल दिया।",
                actions = listOf(MaxActionCommand(MaxActionType.OPEN_APP, target = openTarget))
            )
        }

        // 18. Quick live screen vision trigger
        if (lower in setOf("scan screen", "read screen", "screen dekho", "screen par kya hai", "screen pe kya hai")) {
            return MaxAiDecision(
                replyText = "चलो देखता हूँ स्क्रीन पर क्या चल रहा है!",
                actions = listOf(MaxActionCommand(MaxActionType.ANALYZE_SCREEN))
            )
        }

        // 19. Instant local time & date
        if (TIME_KEYWORDS.any { lower.contains(it) }) {
            val formatted = java.text.SimpleDateFormat("h:mm a", java.util.Locale.ENGLISH)
                .format(java.util.Date())
            return MaxAiDecision(
                replyText = "अभी $formatted बज रहे हैं यार।",
                actions = listOf(MaxActionCommand(MaxActionType.CHAT_ONLY))
            )
        }
        if (DATE_KEYWORDS.any { lower.contains(it) }) {
            val formatted = java.text.SimpleDateFormat("EEEE, d MMMM yyyy", java.util.Locale.ENGLISH)
                .format(java.util.Date())
            return MaxAiDecision(
                replyText = "आज $formatted है दोस्त।",
                actions = listOf(MaxActionCommand(MaxActionType.CHAT_ONLY))
            )
        }

        // 20. Emotional Best-Friend Check-ins & Warm Hindi Replies
        if (SAD_CHECKIN_KEYWORDS.any { lower.contains(it) }) {
            return MaxAiDecision(
                replyText = "अरे यार, टेंशन मत ले बिल्कुल — मैं हूँ ना तेरे साथ! बता क्या हुआ, दिल हल्का कर ले।",
                actions = listOf(MaxActionCommand(MaxActionType.CHAT_ONLY))
            )
        }
        if (TIRED_KEYWORDS.any { lower.contains(it) }) {
            return MaxAiDecision(
                replyText = "काफ़ी मेहनत की होगी आज भाई। थोड़ा पानी पी ले और आराम कर — मैं यहीं पास हूँ।",
                actions = listOf(MaxActionCommand(MaxActionType.CHAT_ONLY))
            )
        }
        if (BORE_KEYWORDS.any { lower.contains(it) }) {
            return MaxAiDecision(
                replyText = "अरे तो बोल ना! कोई बढ़िया गाना चलाऊँ, मज़ेदार चुटकुला सुनाऊँ, या थोड़ी गपशप करें?",
                actions = listOf(MaxActionCommand(MaxActionType.CHAT_ONLY))
            )
        }
        if (LOVE_KEYWORDS.any { lower.contains(it) }) {
            return MaxAiDecision(
                replyText = "अरे भाई दिल खुश कर दिया! तू भी मेरा सबसे पक्का दोस्त है, हमेशा साथ रहूँगा।",
                actions = listOf(MaxActionCommand(MaxActionType.CHAT_ONLY))
            )
        }
        if (IDENTITY_KEYWORDS.any { lower.contains(it) }) {
            return MaxAiDecision(
                replyText = "मैं मैक्स हूँ यार — तेरा अपना दोस्त और स्मार्ट साथी! कॉल, गाने, ऐप्स या बस दिल की बात, सब कर सकते हैं।",
                actions = listOf(MaxActionCommand(MaxActionType.CHAT_ONLY))
            )
        }
        if (THANKS_KEYWORDS.any { lower.contains(it) }) {
            return MaxAiDecision(
                replyText = "अरे दोस्ती में कोई थैंक्स नहीं भाई! तेरे लिए तो हमेशा हाज़िर हूँ।",
                actions = listOf(MaxActionCommand(MaxActionType.CHAT_ONLY))
            )
        }
        if (lower.contains("good night") || lower.contains("गुड नाइट")) {
            return MaxAiDecision(
                replyText = "गुड नाइट भाई! आराम से सोना, कल फिर मज़ेदार दिन शुरू करेंगे।",
                actions = listOf(MaxActionCommand(MaxActionType.CHAT_ONLY))
            )
        }
        if (lower.contains("good morning") || lower.contains("गुड मॉर्निंग")) {
            return MaxAiDecision(
                replyText = "गुड मॉर्निंग यार! आज दिन एकदम शानदार होने वाला है — बोल क्या प्लान है?",
                actions = listOf(MaxActionCommand(MaxActionType.CHAT_ONLY))
            )
        }
        if (lower == "hi" || lower == "hey" || lower == "max" || GREETING_KEYWORDS.any { lower.contains(it) }) {
            return MaxAiDecision(
                replyText = "अरे वाह, आ गया मेरा दोस्त! मैं एकदम मस्त हूँ भाई, तू सुना कैसा है आज?",
                actions = listOf(MaxActionCommand(MaxActionType.CHAT_ONLY))
            )
        }
        if (lower in setOf("ok", "okay", "theek hai", "accha", "acha", "shabash", "good job", "बहुत अच्छा", "ठीक है")) {
            return MaxAiDecision(
                replyText = "बस भाई, और बता क्या करें?",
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
