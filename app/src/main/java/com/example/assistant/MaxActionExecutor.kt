package com.example.assistant

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.example.model.ActionExecutionResult
import com.example.model.MaxActionCommand
import com.example.model.MaxActionType
import com.example.service.MaxAccessibilityService
import kotlinx.coroutines.delay

class MaxActionExecutor(private val context: Context) {

    private var torchEnabled = false

    suspend fun execute(
        command: MaxActionCommand,
        autoPlayYouTube: Boolean
    ): ActionExecutionResult {
        return try {
            when (command.type) {
                MaxActionType.CHAT_ONLY -> ActionExecutionResult("Response delivered", true)
                MaxActionType.YOUTUBE_SEARCH_PLAY -> playOnYouTube(command.target, autoPlayYouTube)
                MaxActionType.CALL_CONTACT -> callContactByName(command.target)
                MaxActionType.CALL_NUMBER -> placeCall(command.target, directCall = true)
                MaxActionType.DIAL_NUMBER -> placeCall(command.target, directCall = false)
                MaxActionType.OPEN_APP -> openAppByName(command.target)
                MaxActionType.OPEN_URL -> openUrl(command.target)
                MaxActionType.SCROLL_DOWN -> performScroll(down = true)
                MaxActionType.SCROLL_UP -> performScroll(down = false)
                MaxActionType.CLICK_TEXT -> performClick(command.target)
                MaxActionType.TYPE_TEXT -> performType(command.target, command.extra, command.autoSubmit)
                MaxActionType.PRESS_ENTER -> performEnter()
                MaxActionType.GLOBAL_BACK -> performGlobal(AccessibilityService.GLOBAL_ACTION_BACK, "Back")
                MaxActionType.GLOBAL_HOME -> performGlobal(AccessibilityService.GLOBAL_ACTION_HOME, "Home")
                MaxActionType.GLOBAL_RECENTS -> performGlobal(AccessibilityService.GLOBAL_ACTION_RECENTS, "Recents")
                MaxActionType.GLOBAL_NOTIFICATIONS -> performGlobal(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS, "Notifications")
                MaxActionType.TOGGLE_FLASHLIGHT -> setFlashlight(command.target)
                MaxActionType.VOLUME_UP -> adjustVolume(AudioManager.ADJUST_RAISE, "Volume increased")
                MaxActionType.VOLUME_DOWN -> adjustVolume(AudioManager.ADJUST_LOWER, "Volume decreased")
                MaxActionType.VOLUME_MUTE -> adjustVolume(AudioManager.ADJUST_TOGGLE_MUTE, "Volume mute toggled")
                MaxActionType.ANALYZE_SCREEN -> ActionExecutionResult("Screen scan requested", true)
                MaxActionType.START_LIVE_TYPING -> ActionExecutionResult("Live dictation mode armed", true)
                MaxActionType.CHECK_BATTERY -> checkBatteryStatus()
                MaxActionType.OPEN_SETTINGS_PANEL -> openSettingsPanel(command.target)
                MaxActionType.SET_ALARM -> setAlarm(command.target, command.extra)
                MaxActionType.WEB_SEARCH -> webSearch(command.target)
                MaxActionType.MEDIA_CONTROL -> controlMedia(command.target)
                MaxActionType.SEND_WHATSAPP -> sendWhatsAppMessage(command.target, command.extra)
                MaxActionType.OPEN_CAMERA -> openCamera()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Action failed: ${command.type}", e)
            ActionExecutionResult("Action failed: ${e.localizedMessage ?: "unknown"}", false)
        }
    }

    private suspend fun playOnYouTube(query: String, autoPlay: Boolean): ActionExecutionResult {
        val cleanQuery = query.trim()
            .replace(Regex("\\b(on\\s+youtube|in\\s+youtube|youtube|gana|gaana|song|video|music)\\b", RegexOption.IGNORE_CASE), "")
            .trim()
            .ifEmpty { query.trim().ifEmpty { "trending music" } }
        val encoded = Uri.encode(cleanQuery)
        val youtubeIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.youtube.com/results?search_query=$encoded")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            setPackage("com.google.android.youtube")
        }

        val launched = runCatching {
            context.startActivity(youtubeIntent)
            true
        }.getOrElse {
            val browserIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://www.youtube.com/results?search_query=$encoded")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching {
                context.startActivity(browserIntent)
                true
            }.getOrDefault(false)
        }

        if (!launched) {
            return ActionExecutionResult("Could not launch YouTube.", false)
        }

        val service = MaxAccessibilityService.instance
        if (autoPlay && service != null) {
            // Fast polling: play top YouTube result as soon as results render
            val waitSteps = listOf(950L, 650L, 650L, 750L)
            for (waitMs in waitSteps) {
                delay(waitMs)
                if (service.clickFirstYouTubeVideo()) {
                    return ActionExecutionResult("Playing \"$cleanQuery\" on YouTube", true)
                }
            }
            return ActionExecutionResult("Opened YouTube search for \"$cleanQuery\"", true)
        }

        return ActionExecutionResult(
            if (autoPlay) {
                "Opened YouTube search for \"$cleanQuery\" (enable Screen Control for auto-play tap)"
            } else {
                "Opened YouTube search for \"$cleanQuery\""
            },
            true
        )
    }

    private fun callContactByName(contactName: String): ActionExecutionResult {
        val query = contactName.trim()
        if (query.isEmpty()) {
            return ActionExecutionResult("No contact name specified.", false)
        }
        val digitsOnly = query.filter { it.isDigit() || it == '+' }
        if (digitsOnly.length >= 6 && query.none { it.isLetter() }) {
            return placeCall(digitsOnly, directCall = true)
        }

        val hasContacts = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasContacts) {
            return ActionExecutionResult(
                "Contacts permission missing. Grant it in Systems tab to call \"$query\".",
                false
            )
        }

        val phoneNumber = lookupContactPhone(query)
            ?: return ActionExecutionResult("Contact \"$query\" not found.", false)

        return placeCall(phoneNumber, directCall = true, displayLabel = query)
    }

    private fun lookupContactPhone(nameQuery: String): String? {
        val cleaned = nameQuery.trim()
            .replace(Regex("^(to|my|ji)\\s+", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+(ko|ji|please|bro)$", RegexOption.IGNORE_CASE), "")
            .trim()
        val aliases = buildContactAliases(cleaned)

        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        val selection = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?"

        for (candidate in aliases) {
            val match = context.contentResolver.query(
                uri,
                projection,
                selection,
                arrayOf("%$candidate%"),
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val numberIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    if (numberIdx >= 0) cursor.getString(numberIdx)?.trim() else null
                } else {
                    null
                }
            }
            if (!match.isNullOrBlank()) return match
        }
        return null
    }

    private fun buildContactAliases(raw: String): List<String> {
        val key = raw.lowercase()
        val extras = when {
            key in setOf("dad", "papa", "father", "daddy", "पापा", "डैड", "पिताजी", "अब्बू") ->
                listOf("dad", "papa", "father", "daddy", "पापा")
            key in setOf("mom", "mummy", "mother", "maa", "मम्मी", "माँ", "मां", "मदर") ->
                listOf("mom", "mummy", "maa", "mother", "मम्मी")
            key in setOf("brother", "bhai", "bhaiya", "भाई", "भैया") ->
                listOf("bhai", "bhaiya", "brother", "भाई")
            key in setOf("sister", "didi", "behna", "दीदी", "बहन") ->
                listOf("didi", "sister", "behna", "दीदी")
            else -> emptyList()
        }
        return (listOf(raw) + extras).distinct()
    }

    private fun countCallableSims(): Int {
        return runCatching {
            val telecom = context.getSystemService(Context.TELECOM_SERVICE) as? android.telecom.TelecomManager
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
                telecom?.callCapablePhoneAccounts?.size ?: 1
            } else {
                1
            }
        }.getOrDefault(1)
    }

    private fun placeCall(
        rawNumber: String,
        directCall: Boolean,
        displayLabel: String = ""
    ): ActionExecutionResult {
        val clean = rawNumber.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
        if (clean.isEmpty()) {
            return ActionExecutionResult("Valid phone number missing.", false)
        }

        val hasCallPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED

        val useDirectCall = directCall && hasCallPerm
        val action = if (useDirectCall) Intent.ACTION_CALL else Intent.ACTION_DIAL
        // Intentionally omit EXTRA_PHONE_ACCOUNT_HANDLE so Android shows the native Dual-SIM picker automatically
        val intent = Intent(action, Uri.parse("tel:$clean")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)

        val simCount = countCallableSims()
        val targetDesc = displayLabel.ifBlank { clean }
        return when {
            useDirectCall && simCount > 1 -> ActionExecutionResult("Calling $targetDesc — choose SIM 1 or SIM 2", true)
            useDirectCall -> ActionExecutionResult("Calling $targetDesc", true)
            else -> ActionExecutionResult("Opened dialer for $targetDesc", true)
        }
    }

    private fun openAppByName(name: String): ActionExecutionResult {
        val clean = name.trim().lowercase()
        if (clean.isEmpty()) {
            return ActionExecutionResult("App name missing.", false)
        }

        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(mainIntent, 0)
        }

        val matched = resolveInfos.firstOrNull { info ->
            val label = info.loadLabel(pm).toString().lowercase()
            val pkg = info.activityInfo.packageName.lowercase()
            label == clean || label.contains(clean) || pkg.contains(clean)
        }

        val packageToLaunch = matched?.activityInfo?.packageName ?: KNOWN_PACKAGES[clean]
        if (packageToLaunch != null) {
            val launchIntent = pm.getLaunchIntentForPackage(packageToLaunch)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (launchIntent != null) {
                context.startActivity(launchIntent)
                val label = matched?.loadLabel(pm)?.toString() ?: name
                return ActionExecutionResult("Opened $label", true)
            }
        }

        return ActionExecutionResult("App \"$name\" not found on device.", false)
    }

    private fun openUrl(rawUrl: String): ActionExecutionResult {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ActionExecutionResult("URL missing.", false)
        val normalized = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "https://$trimmed"
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(normalized)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return ActionExecutionResult("Opened $normalized", true)
    }

    private fun performScroll(down: Boolean): ActionExecutionResult {
        val service = MaxAccessibilityService.instance
            ?: return ActionExecutionResult(
                "Enable Screen Control in Systems tab to scroll.",
                false
            )
        val ok = if (down) service.performScrollDown() else service.performScrollUp()
        val label = if (down) "Scrolled down" else "Scrolled up"
        return ActionExecutionResult(if (ok) label else "Could not scroll current view", ok)
    }

    private fun performClick(targetText: String): ActionExecutionResult {
        val service = MaxAccessibilityService.instance
            ?: return ActionExecutionResult(
                "Enable Screen Control in Systems tab to tap items.",
                false
            )
        val ok = service.clickByText(targetText)
        return if (ok) {
            ActionExecutionResult("Tapped \"$targetText\"", true)
        } else {
            ActionExecutionResult("Could not find \"$targetText\" on screen", false)
        }
    }

    private fun performType(
        text: String,
        targetHint: String,
        submit: Boolean
    ): ActionExecutionResult {
        val service = MaxAccessibilityService.instance
            ?: return ActionExecutionResult(
                "Enable Screen Control in Systems tab to type on screen.",
                false
            )
        val ok = service.typeText(text, targetHint, submit)
        return if (ok) {
            ActionExecutionResult("Typed \"$text\"", true)
        } else {
            ActionExecutionResult("No editable text field found on screen", false)
        }
    }

    private fun performEnter(): ActionExecutionResult {
        val service = MaxAccessibilityService.instance
            ?: return ActionExecutionResult("Enable Screen Control to press Enter.", false)
        val ok = service.pressEnterKey()
        return ActionExecutionResult(if (ok) "Pressed Enter" else "Could not press Enter", ok)
    }

    private fun performGlobal(action: Int, label: String): ActionExecutionResult {
        val service = MaxAccessibilityService.instance
            ?: return ActionExecutionResult("Enable Screen Control to navigate ($label).", false)
        val ok = service.performGlobal(action)
        return ActionExecutionResult(if (ok) "Navigated: $label" else "$label failed", ok)
    }

    private fun setFlashlight(target: String): ActionExecutionResult {
        val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return ActionExecutionResult("Flashlight unavailable.", false)
        val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
            val chars = cameraManager.getCameraCharacteristics(id)
            chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return ActionExecutionResult("No flashlight hardware found.", false)

        val desired = when (target.trim().lowercase()) {
            "on", "enable", "true" -> true
            "off", "disable", "false" -> false
            else -> !torchEnabled
        }
        cameraManager.setTorchMode(cameraId, desired)
        torchEnabled = desired
        return ActionExecutionResult(if (desired) "Flashlight ON" else "Flashlight OFF", true)
    }

    private fun adjustVolume(direction: Int, successLabel: String): ActionExecutionResult {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return ActionExecutionResult("Audio manager unavailable.", false)
        audioManager.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            direction,
            AudioManager.FLAG_SHOW_UI
        )
        return ActionExecutionResult(successLabel, true)
    }

    private fun checkBatteryStatus(): ActionExecutionResult {
        val statusIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = statusIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = statusIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val status = statusIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        if (level < 0 || scale <= 0) {
            return ActionExecutionResult("Battery level read nahi ho paya.", false)
        }
        val pct = (level * 100) / scale
        val state = if (isCharging) "charging par hai" else "discharging"
        return ActionExecutionResult("Battery $pct% hai ($state)", true)
    }

    private fun openSettingsPanel(panel: String): ActionExecutionResult {
        val action = when (panel.trim().lowercase()) {
            "wifi", "internet", "network" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth", "bt" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "display", "brightness", "screen" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound", "audio", "ringtone" -> Settings.ACTION_SOUND_SETTINGS
            "battery", "power" -> Intent.ACTION_POWER_USAGE_SUMMARY
            "location", "gps" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "hotspot" -> "android.settings.TETHER_SETTINGS"
            else -> Settings.ACTION_SETTINGS
        }
        val launched = runCatching {
            context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrElse {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
        }
        return ActionExecutionResult(
            if (launched) "Opened ${panel.ifBlank { "Settings" }}" else "Could not open Settings",
            launched
        )
    }

    private fun setAlarm(timeSpec: String, label: String): ActionExecutionResult {
        val parsed = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm|subah|shaam|raat|baje)?", RegexOption.IGNORE_CASE)
            .find(timeSpec.trim())
        var hour = parsed?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 7
        val minute = parsed?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
        val meridiem = parsed?.groupValues?.getOrNull(3)?.lowercase().orEmpty()
        if ((meridiem == "pm" || meridiem == "shaam" || meridiem == "raat") && hour in 1..11) {
            hour += 12
        } else if ((meridiem == "am" || meridiem == "subah") && hour == 12) {
            hour = 0
        }
        hour = hour.coerceIn(0, 23)
        val safeMin = minute.coerceIn(0, 59)

        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, safeMin)
            putExtra(AlarmClock.EXTRA_MESSAGE, label.ifBlank { "Max Alarm" })
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val ok = runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
        val formatted = String.format("%02d:%02d", hour, safeMin)
        return ActionExecutionResult(
            if (ok) "Alarm set screen opened for $formatted" else "Clock app alarm support unavailable",
            ok
        )
    }

    private fun webSearch(query: String): ActionExecutionResult {
        val clean = query.trim()
        if (clean.isEmpty()) return ActionExecutionResult("Search query missing.", false)
        val url = "https://www.google.com/search?q=${Uri.encode(clean)}"
        val ok = runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
        return ActionExecutionResult(if (ok) "Searching \"$clean\"" else "Browser open nahi hua", ok)
    }

    private fun controlMedia(command: String): ActionExecutionResult {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return ActionExecutionResult("Audio manager unavailable.", false)
        val keyCode = when (command.trim().lowercase()) {
            "next", "agla", "skip" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous", "prev", "pichla" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "pause", "stop", "roko" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "play", "resume", "chalao" -> KeyEvent.KEYCODE_MEDIA_PLAY
            else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }
        val now = SystemClock.uptimeMillis()
        audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
        return ActionExecutionResult("Media: ${command.ifBlank { "play/pause" }}", true)
    }

    private fun sendWhatsAppMessage(contactOrNumber: String, message: String): ActionExecutionResult {
        val cleanTarget = contactOrNumber.trim()
        val digits = cleanTarget.filter { it.isDigit() }
        val text = message.trim()
        val launched = if (digits.length >= 10) {
            val formatted = if (digits.length == 10) "91$digits" else digits
            val uri = Uri.parse("https://wa.me/$formatted?text=${Uri.encode(text)}")
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
        } else {
            // Try looking up contact phone number first
            val resolved = if (cleanTarget.isNotEmpty() &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
            ) {
                lookupContactPhone(cleanTarget)
            } else {
                null
            }
            val phoneDigits = resolved?.filter { it.isDigit() }.orEmpty()
            if (phoneDigits.length >= 10) {
                val formatted = if (phoneDigits.length == 10) "91$phoneDigits" else phoneDigits
                val uri = Uri.parse("https://wa.me/$formatted?text=${Uri.encode(text)}")
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    true
                }.getOrDefault(false)
            } else {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    setPackage("com.whatsapp")
                    putExtra(Intent.EXTRA_TEXT, text.ifEmpty { "Hi!" })
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching {
                    context.startActivity(shareIntent)
                    true
                }.getOrDefault(false)
            }
        }
        return ActionExecutionResult(
            if (launched) "Opened WhatsApp message" else "WhatsApp open nahi hua",
            launched
        )
    }

    private fun openCamera(): ActionExecutionResult {
        val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val ok = runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
        return ActionExecutionResult(if (ok) "Camera opened" else "Camera open nahi hua", ok)
    }

    private companion object {
        const val TAG = "MaxActionExecutor"

        val KNOWN_PACKAGES = mapOf(
            "youtube" to "com.google.android.youtube",
            "whatsapp" to "com.whatsapp",
            "chrome" to "com.android.chrome",
            "spotify" to "com.spotify.music",
            "instagram" to "com.instagram.android",
            "maps" to "com.google.android.apps.maps",
            "camera" to "com.android.camera",
            "settings" to "com.android.settings"
        )
    }
}
