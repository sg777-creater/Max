package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.KeyboardVoice
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RemoveRedEye
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.AssistantPhase
import com.example.model.MaxActionType
import com.example.ui.components.ArcReactorCore
import com.example.viewmodel.MaxUiState

@Composable
fun CoreScreen(
    state: MaxUiState,
    audioLevel: Float,
    onOrbClick: () -> Unit,
    onLiveTypeToggle: () -> Unit,
    onLiveChatToggle: () -> Unit,
    onWakeWordToggle: () -> Unit,
    onCommandDraftChange: (String) -> Unit,
    onSubmitCommand: (String) -> Unit,
    onQuickAction: (MaxActionType, String) -> Unit,
    onScanScreen: () -> Unit,
    onStopSpeaking: () -> Unit,
    onDismissError: () -> Unit,
    onOpenSystems: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val scrollState = rememberScrollState()

    val statusText = when (state.phase) {
        AssistantPhase.STANDBY -> stringResource(R.string.status_standby)
        AssistantPhase.LISTENING -> stringResource(R.string.status_listening)
        AssistantPhase.DICTATING -> stringResource(R.string.status_dictating)
        AssistantPhase.THINKING -> stringResource(R.string.status_thinking)
        AssistantPhase.SPEAKING -> stringResource(R.string.status_speaking)
        AssistantPhase.EXECUTING -> stringResource(R.string.status_executing)
        AssistantPhase.ERROR -> "ALERT"
    }

    val statusColor = when (state.phase) {
        AssistantPhase.LISTENING, AssistantPhase.DICTATING -> colorScheme.secondary
        AssistantPhase.EXECUTING -> colorScheme.tertiary
        AssistantPhase.ERROR -> colorScheme.error
        else -> colorScheme.primary
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        colorScheme.background,
                        colorScheme.surface.copy(alpha = 0.92f),
                        colorScheme.background
                    )
                )
            ),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .widthIn(max = 600.dp)
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.height(14.dp))

            // Top HUD header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "MAX",
                            style = MaterialTheme.typography.displaySmall,
                            color = colorScheme.onBackground,
                            maxLines = 1,
                            softWrap = false
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            color = colorScheme.primaryContainer,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = "${state.settings.personality.name} · ${state.currentMood.label.uppercase()}",
                                style = MaterialTheme.typography.labelSmall,
                                color = colorScheme.primary,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                            )
                        }
                    }
                    Text(
                        text = if (state.status.hasAccessibilityEnabled) {
                            "Screen Control Online · ${state.settings.selectedVoiceName} Voice"
                        } else {
                            "Voice Ready · Tap to enable Screen Control"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.status.hasAccessibilityEnabled) {
                            colorScheme.tertiary
                        } else {
                            colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onOpenSystems)
                            .padding(vertical = 2.dp)
                    )
                }

                // Live Type Mode pill
                Surface(
                    onClick = onLiveTypeToggle,
                    color = if (state.isLiveTypingMode) {
                        colorScheme.secondaryContainer
                    } else {
                        colorScheme.surfaceContainer
                    },
                    border = BorderStroke(
                        1.dp,
                        if (state.isLiveTypingMode) colorScheme.secondary else colorScheme.outline
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.testTag("live_type_toggle_chip")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardVoice,
                            contentDescription = "Live Type Mode",
                            tint = if (state.isLiveTypingMode) {
                                colorScheme.secondary
                            } else {
                                colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (state.isLiveTypingMode) "TYPING" else "TYPE",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false,
                            color = if (state.isLiveTypingMode) {
                                colorScheme.secondary
                            } else {
                                colorScheme.onSurface
                            }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Animated Arc Reactor Voice Core
            ArcReactorCore(
                phase = state.phase,
                audioLevel = audioLevel,
                onClick = onOrbClick
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Phase telemetry pill
            Surface(
                color = statusColor.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, statusColor.copy(alpha = 0.45f)),
                shape = CircleShape
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelMedium,
                        color = statusColor
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    onClick = onLiveChatToggle,
                    color = if (state.isLiveChatActive) {
                        colorScheme.primaryContainer
                    } else {
                        colorScheme.surfaceContainer
                    },
                    border = BorderStroke(
                        1.dp,
                        if (state.isLiveChatActive) colorScheme.primary else colorScheme.outline
                    ),
                    shape = CircleShape,
                    modifier = Modifier.testTag("live_chat_toggle_chip")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = "Live conversation",
                            tint = if (state.isLiveChatActive) colorScheme.primary else colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = when {
                                state.isGeminiLiveActive -> "LIVE HD: ON"
                                state.isLiveChatActive -> "LIVE: ON"
                                else -> "LIVE CHAT"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false,
                            color = if (state.isLiveChatActive) colorScheme.primary else colorScheme.onSurface
                        )
                    }
                }

                Surface(
                    onClick = onWakeWordToggle,
                    color = if (state.status.isWakeWordRunning) {
                        colorScheme.tertiaryContainer
                    } else {
                        colorScheme.surfaceContainer
                    },
                    border = BorderStroke(
                        1.dp,
                        if (state.status.isWakeWordRunning) colorScheme.tertiary else colorScheme.outline
                    ),
                    shape = CircleShape,
                    modifier = Modifier.testTag("wake_word_toggle_chip")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Hearing,
                            contentDescription = "Hey Max Wake Word",
                            tint = if (state.status.isWakeWordRunning) colorScheme.tertiary else colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (state.status.isWakeWordRunning) "HEY MAX: ON" else "HEY MAX",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false,
                            color = if (state.status.isWakeWordRunning) colorScheme.tertiary else colorScheme.onSurface
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = when {
                    state.isGeminiLiveActive && state.phase == AssistantPhase.SPEAKING ->
                        "Live HD (${state.settings.selectedVoiceName}) · Beech mein bolkar rok sakte hain"
                    state.isGeminiLiveActive && state.phase == AssistantPhase.LISTENING ->
                        state.liveTranscript.ifBlank { "Live HD Connected — seedha Hindi mein bolein, Sir…" }
                    state.phase == AssistantPhase.LISTENING ->
                        state.liveTranscript.ifBlank { "Sun raha hoon, Sir…" }
                    state.phase == AssistantPhase.DICTATING ->
                        state.liveTranscript.ifBlank { "Boliye — screen par type ho raha hai…" }
                    state.phase == AssistantPhase.THINKING ->
                        if (state.isGeminiLiveActive) "Live HD connect ho raha hai…" else "Gemini AI jawab la raha hai…"
                    state.phase == AssistantPhase.SPEAKING ->
                        "Tap core to mute voice"
                    else -> stringResource(R.string.tap_to_speak)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (state.isGeminiLiveActive) colorScheme.primary else colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 12.dp)
            )

            Spacer(modifier = Modifier.height(18.dp))

            // Error Banner (transparent real error surfacing)
            AnimatedVisibility(visible = !state.errorMessage.isNullOrBlank()) {
                Surface(
                    color = colorScheme.errorContainer,
                    border = BorderStroke(1.dp, colorScheme.error.copy(alpha = 0.5f)),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = state.errorMessage.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = onDismissError) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Dismiss error",
                                tint = colorScheme.onErrorContainer,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            // Max Reply HUD Card
            Surface(
                color = colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, colorScheme.outline),
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.VolumeUp,
                                contentDescription = null,
                                tint = colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "MAX RESPONSE",
                                style = MaterialTheme.typography.labelMedium,
                                color = colorScheme.primary
                            )
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (state.lastActionBadge.isNotBlank()) {
                                Surface(
                                    color = if (state.lastActionSucceeded) {
                                        colorScheme.tertiaryContainer
                                    } else {
                                        colorScheme.errorContainer
                                    },
                                    shape = RoundedCornerShape(6.dp)
                                ) {
                                    Text(
                                        text = state.lastActionBadge.replace("_", " "),
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        softWrap = false,
                                        color = if (state.lastActionSucceeded) {
                                            colorScheme.tertiary
                                        } else {
                                            colorScheme.error
                                        },
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                    )
                                }
                            }
                            if (state.phase == AssistantPhase.SPEAKING) {
                                IconButton(
                                    onClick = onStopSpeaking,
                                    modifier = Modifier.testTag("stop_speaking_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.StopCircle,
                                        contentDescription = "Stop speaking",
                                        tint = colorScheme.secondary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Text(
                        text = state.assistantReply,
                        style = MaterialTheme.typography.bodyLarge,
                        color = colorScheme.onSurface
                    )

                    if (state.lastUserCommand.isNotBlank()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "YOU: \"${state.lastUserCommand}\"",
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Quick Tactical Action Grid
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                QuickTacticalButton(
                    icon = Icons.Rounded.ArrowUpward,
                    label = "Scroll Up",
                    onClick = { onQuickAction(MaxActionType.SCROLL_UP, "Scroll Up") },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("quick_scroll_up")
                )
                QuickTacticalButton(
                    icon = Icons.Rounded.ArrowDownward,
                    label = "Scroll Down",
                    onClick = { onQuickAction(MaxActionType.SCROLL_DOWN, "Scroll Down") },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("quick_scroll_down")
                )
                QuickTacticalButton(
                    icon = Icons.Rounded.RemoveRedEye,
                    label = "See Screen",
                    onClick = onScanScreen,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("quick_see_screen")
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                QuickTacticalButton(
                    icon = Icons.Rounded.PlayArrow,
                    label = "YouTube",
                    onClick = { onSubmitCommand("YouTube kholo aur trending songs dikhao") },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("quick_youtube")
                )
                QuickTacticalButton(
                    icon = Icons.Rounded.FlashlightOn,
                    label = "Torch",
                    onClick = { onQuickAction(MaxActionType.TOGGLE_FLASHLIGHT, "Toggle Flashlight") },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("quick_torch")
                )
                QuickTacticalButton(
                    icon = Icons.Rounded.KeyboardVoice,
                    label = "Live Type",
                    onClick = onLiveTypeToggle,
                    active = state.isLiveTypingMode,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("quick_live_type")
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
        }

        // Bottom Command Input Bar
        Surface(
            color = colorScheme.surface.copy(alpha = 0.96f),
            border = BorderStroke(1.dp, colorScheme.outline.copy(alpha = 0.7f)),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = state.commandDraft,
                    onValueChange = onCommandDraftChange,
                    placeholder = {
                        Text(
                            text = stringResource(R.string.command_input_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colorScheme.onSurfaceVariant
                        )
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (state.commandDraft.isNotBlank()) {
                                onSubmitCommand(state.commandDraft)
                            }
                        }
                    ),
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colorScheme.primary,
                        unfocusedBorderColor = colorScheme.outline,
                        focusedContainerColor = colorScheme.surfaceContainer,
                        unfocusedContainerColor = colorScheme.surfaceContainer
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("command_input_field")
                )
                Spacer(modifier = Modifier.width(8.dp))
                FilledIconButton(
                    onClick = { onSubmitCommand(state.commandDraft) },
                    enabled = state.commandDraft.isNotBlank() && state.phase != AssistantPhase.THINKING,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = colorScheme.primary,
                        contentColor = colorScheme.onPrimary,
                        disabledContainerColor = colorScheme.surfaceContainerHigh,
                        disabledContentColor = colorScheme.onSurfaceVariant
                    ),
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("send_command_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Send,
                        contentDescription = stringResource(R.string.send_command),
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickTacticalButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false
) {
    val colorScheme = MaterialTheme.colorScheme
    val accent = if (active) colorScheme.secondary else colorScheme.primary

    Surface(
        onClick = onClick,
        color = if (active) colorScheme.secondaryContainer else colorScheme.surfaceContainer,
        border = BorderStroke(
            1.dp,
            if (active) colorScheme.secondary else colorScheme.outline
        ),
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = 8.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = accent,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.height(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (active) colorScheme.onSecondaryContainer else colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
