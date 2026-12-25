package com.example.ui.screens

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.LanguageMode
import com.example.model.MaxPersonality
import com.example.ui.components.AiBrainCard
import com.example.viewmodel.MaxUiState

@Composable
fun SystemsScreen(
    state: MaxUiState,
    onRequestMic: () -> Unit,
    onRequestCallAndContacts: () -> Unit,
    onRequestNotifications: () -> Unit,
    onOpenAccessibilityDisclosure: () -> Unit,
    onToggleOverlay: (Boolean) -> Unit,
    onToggleWakeWord: (Boolean) -> Unit,
    onWakeSensitivityChange: (Boolean) -> Unit,
    onLiveConversationChange: (Boolean) -> Unit,
    onLanguageSelected: (LanguageMode) -> Unit,
    onPersonalitySelected: (MaxPersonality) -> Unit,
    onNicknameChange: (String) -> Unit,
    onPitchChange: (Float) -> Unit,
    onRateChange: (Float) -> Unit,
    onVoiceSelected: (String) -> Unit,
    onAutoSpeakChange: (Boolean) -> Unit,
    onAutoPlayYouTubeChange: (Boolean) -> Unit,
    onSaveGeminiApiKey: (String) -> Unit,
    onClearGeminiApiKey: () -> Unit,
    onTestVoice: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme

    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        LazyColumn(
            modifier = Modifier
                .widthIn(max = 600.dp)
                .fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Column {
                    Text(
                        text = "SYSTEMS",
                        style = MaterialTheme.typography.headlineMedium,
                        color = colorScheme.onBackground
                    )
                    Text(
                        text = "Permissions · Screen Control · Male Voice Lab",
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant
                    )
                }
            }

            // Permissions & Integrations
            item {
                Text(
                    text = "CORE SUBSYSTEMS",
                    style = MaterialTheme.typography.labelLarge,
                    color = colorScheme.primary
                )
                Spacer(modifier = Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SystemStatusRow(
                        icon = Icons.Rounded.AutoAwesome,
                        title = "Gemini AI Core",
                        subtitle = when {
                            state.status.isFirebaseReady -> "Firebase AI Logic active (keyless)"
                            state.status.hasGeminiApiKey -> "Gemini API Key active (local device storage)"
                            else -> "Offline commands ready • add key below for AI Q&A"
                        },
                        granted = state.status.hasAnyAiEngine,
                        onClick = {},
                        testTag = "system_firebase_row"
                    )
                    SystemStatusRow(
                        icon = Icons.Rounded.Mic,
                        title = "Microphone Input",
                        subtitle = if (state.status.hasMicPermission) "Ready for voice commands" else "Tap to grant voice access",
                        granted = state.status.hasMicPermission,
                        onClick = onRequestMic,
                        testTag = "system_mic_row"
                    )
                    SystemStatusRow(
                        icon = Icons.Rounded.AccessibilityNew,
                        title = "Screen Control (Accessibility)",
                        subtitle = if (state.status.hasAccessibilityEnabled) {
                            "Active: Scroll, Tap, Type & See Screen"
                        } else {
                            "Tap to enable full JARVIS control"
                        },
                        granted = state.status.hasAccessibilityEnabled,
                        onClick = onOpenAccessibilityDisclosure,
                        testTag = "system_accessibility_row"
                    )
                    SystemStatusRow(
                        icon = Icons.Rounded.Call,
                        title = "Phone Calls",
                        subtitle = if (state.status.hasCallPermission) "Direct calling enabled" else "Tap to enable direct calls",
                        granted = state.status.hasCallPermission,
                        onClick = onRequestCallAndContacts,
                        testTag = "system_call_row"
                    )
                    SystemStatusRow(
                        icon = Icons.Rounded.Contacts,
                        title = "Contacts Lookup",
                        subtitle = if (state.status.hasContactsPermission) "Can call contacts by name" else "Tap to match contact names",
                        granted = state.status.hasContactsPermission,
                        onClick = onRequestCallAndContacts,
                        testTag = "system_contacts_row"
                    )
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        SystemStatusRow(
                            icon = Icons.Rounded.Notifications,
                            title = "Notifications",
                            subtitle = if (state.status.hasNotificationPermission) "Alerts enabled" else "Optional status alerts",
                            granted = state.status.hasNotificationPermission,
                            onClick = onRequestNotifications,
                            testTag = "system_notifications_row"
                        )
                    }
                }
            }

            // Companion Personality & Name Card
            item {
                Surface(
                    color = colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.4f)),
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "COMPANION PERSONALITY",
                            style = MaterialTheme.typography.labelLarge,
                            color = colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = state.settings.personality.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(MaxPersonality.entries) { mode ->
                                FilterChip(
                                    selected = state.settings.personality == mode,
                                    onClick = { onPersonalitySelected(mode) },
                                    label = { Text(mode.label) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = colorScheme.primaryContainer,
                                        selectedLabelColor = colorScheme.primary
                                    ),
                                    modifier = Modifier.testTag("personality_chip_${mode.name}")
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedTextField(
                            value = state.settings.userNickname,
                            onValueChange = onNicknameChange,
                            label = { Text("Aapka Naam (Max isi naam se bulayega)") },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("user_nickname_input")
                        )
                    }
                }
            }

            // AI Brain configuration (Firebase or optional local Gemini API key)
            item {
                AiBrainCard(
                    isFirebaseReady = state.status.isFirebaseReady,
                    hasSavedApiKey = state.status.hasGeminiApiKey,
                    onSaveApiKey = onSaveGeminiApiKey,
                    onClearApiKey = onClearGeminiApiKey
                )
            }

            // Always-On "Hey Max" Wake Word & Live Conversation Card
            item {
                Surface(
                    color = colorScheme.surfaceContainer,
                    border = BorderStroke(
                        1.dp,
                        if (state.status.isWakeWordRunning) colorScheme.tertiary.copy(alpha = 0.55f) else colorScheme.outline
                    ),
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Hearing,
                                contentDescription = null,
                                tint = if (state.status.isWakeWordRunning) colorScheme.tertiary else colorScheme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Always-On \"Hey Max\"",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colorScheme.onSurface
                                )
                                Text(
                                    text = if (state.status.isWakeWordRunning) {
                                        "Active — say \"Max\" from Home or any app"
                                    } else {
                                        "Background wake word listener (hands-free)"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (state.status.isWakeWordRunning) {
                                        colorScheme.tertiary
                                    } else {
                                        colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                            Switch(
                                checked = state.status.isWakeWordRunning,
                                onCheckedChange = onToggleWakeWord,
                                modifier = Modifier.testTag("wake_word_switch")
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Sensitivity:",
                                style = MaterialTheme.typography.bodySmall,
                                color = colorScheme.onSurfaceVariant
                            )
                            FilterChip(
                                selected = state.settings.highWakeSensitivity,
                                onClick = { onWakeSensitivityChange(true) },
                                label = { Text("High") },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = colorScheme.primaryContainer,
                                    selectedLabelColor = colorScheme.primary
                                ),
                                modifier = Modifier.testTag("wake_sens_high")
                            )
                            FilterChip(
                                selected = !state.settings.highWakeSensitivity,
                                onClick = { onWakeSensitivityChange(false) },
                                label = { Text("Normal") },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = colorScheme.primaryContainer,
                                    selectedLabelColor = colorScheme.primary
                                ),
                                modifier = Modifier.testTag("wake_sens_normal")
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Live Conversation Loop",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colorScheme.onSurface
                                )
                                Text(
                                    text = "Keep listening automatically after Max replies",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = state.settings.liveConversationEnabled,
                                onCheckedChange = onLiveConversationChange,
                                modifier = Modifier.testTag("live_conversation_switch")
                            )
                        }
                    }
                }
            }

            // Floating Max Orb Overlay Toggle
            item {
                Surface(
                    color = colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, colorScheme.outline),
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Layers,
                            contentDescription = null,
                            tint = colorScheme.primary,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Floating Max Orb",
                                style = MaterialTheme.typography.titleMedium,
                                color = colorScheme.onSurface
                            )
                            Text(
                                text = if (state.status.hasOverlayPermission) {
                                    "Quick button over YouTube & other apps"
                                } else {
                                    "Allow overlay permission to activate"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = state.status.isOverlayRunning,
                            onCheckedChange = onToggleOverlay,
                            modifier = Modifier.testTag("overlay_toggle_switch")
                        )
                    }
                }
            }

            // Male Voice Lab Card
            item {
                Surface(
                    color = colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, colorScheme.outline),
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.RecordVoiceOver,
                                contentDescription = null,
                                tint = colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "GEMINI MALE VOICES (16)",
                                style = MaterialTheme.typography.labelLarge,
                                color = colorScheme.primary
                            )
                        }

                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Active: ${state.status.activeVoiceName.ifBlank { "Orus · JARVIS Firm" }} · Pure Hindi",
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant
                        )

                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "Language Mode",
                            style = MaterialTheme.typography.titleSmall,
                            color = colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(LanguageMode.entries) { mode ->
                                FilterChip(
                                    selected = state.settings.languageMode == mode,
                                    onClick = { onLanguageSelected(mode) },
                                    label = { Text(mode.label) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = colorScheme.primaryContainer,
                                        selectedLabelColor = colorScheme.primary
                                    ),
                                    modifier = Modifier.testTag("lang_chip_${mode.name}")
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Voice Depth (Pitch)",
                                style = MaterialTheme.typography.titleSmall,
                                color = colorScheme.onSurface
                            )
                            Text(
                                text = String.format("%.2fx", state.settings.voicePitch),
                                style = MaterialTheme.typography.labelMedium,
                                color = colorScheme.primary
                            )
                        }
                        Slider(
                            value = state.settings.voicePitch,
                            onValueChange = onPitchChange,
                            valueRange = 0.60f..1.25f,
                            modifier = Modifier.testTag("voice_pitch_slider")
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Speech Speed",
                                style = MaterialTheme.typography.titleSmall,
                                color = colorScheme.onSurface
                            )
                            Text(
                                text = String.format("%.2fx", state.settings.voiceRate),
                                style = MaterialTheme.typography.labelMedium,
                                color = colorScheme.primary
                            )
                        }
                        Slider(
                            value = state.settings.voiceRate,
                            onValueChange = onRateChange,
                            valueRange = 0.75f..1.35f,
                            modifier = Modifier.testTag("voice_rate_slider")
                        )

                        if (state.availableVoices.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Select Gemini Male Voice (All 16)",
                                style = MaterialTheme.typography.titleSmall,
                                color = colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(state.availableVoices, key = { it.name }) { voice ->
                                    val isSelected = state.settings.selectedVoiceName.equals(voice.name, ignoreCase = true)
                                    FilterChip(
                                        selected = isSelected,
                                        onClick = { onVoiceSelected(voice.name) },
                                        label = {
                                            Text(
                                                text = voice.displayName,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = colorScheme.primaryContainer,
                                            selectedLabelColor = colorScheme.primary
                                        ),
                                        modifier = Modifier.testTag("gemini_voice_${voice.name}")
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Auto-Speak Replies",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colorScheme.onSurface
                                )
                                Text(
                                    text = "Speak Max responses out loud",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = state.settings.autoSpeakReplies,
                                onCheckedChange = onAutoSpeakChange,
                                modifier = Modifier.testTag("auto_speak_switch")
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "YouTube Auto-Play",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colorScheme.onSurface
                                )
                                Text(
                                    text = "Tap top result automatically after search",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = state.settings.autoPlayFirstYouTubeResult,
                                onCheckedChange = onAutoPlayYouTubeChange,
                                modifier = Modifier.testTag("youtube_autoplay_switch")
                            )
                        }

                        Spacer(modifier = Modifier.height(14.dp))
                        Button(
                            onClick = onTestVoice,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("test_voice_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Test Gemini Male Voice")
                        }
                    }
                }
            }

            // Security note explaining AI engine modes
            item {
                Surface(
                    color = colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, colorScheme.outline.copy(alpha = 0.6f)),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (state.status.isFirebaseReady) {
                            "AI Engine: Gemini via Firebase AI Logic with App Check attestation. No API keys are stored inside the app."
                        } else {
                            "AI Engine: Optional Gemini API Key is stored privately only on this device (never committed to GitHub). Fast offline commands always work."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SystemStatusRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        color = colorScheme.surfaceContainer,
        border = BorderStroke(
            1.dp,
            if (granted) colorScheme.tertiary.copy(alpha = 0.45f) else colorScheme.outline
        ),
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (granted) colorScheme.tertiary else colorScheme.primary,
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = colorScheme.onSurface
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant
                )
            }
            Icon(
                imageVector = if (granted) {
                    Icons.Rounded.CheckCircle
                } else {
                    Icons.Rounded.RadioButtonUnchecked
                },
                contentDescription = if (granted) "Enabled" else "Setup required",
                tint = if (granted) colorScheme.tertiary else colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}
