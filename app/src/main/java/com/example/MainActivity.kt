package com.example

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RadioButtonChecked
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ai.configureAppCheck
import com.example.model.AssistantPhase
import com.example.service.MaxOverlayService
import com.example.service.MaxWakeWordService
import com.example.ui.components.AccessibilityDisclosureDialog
import com.example.ui.components.OverlayDisclosureDialog
import com.example.ui.screens.ConsoleScreen
import com.example.ui.screens.CoreScreen
import com.example.ui.screens.SystemsScreen
import com.example.ui.theme.MaxAiTheme
import com.example.viewmodel.MaxViewModel

private enum class MaxTab(
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
) {
    CORE(
        labelRes = R.string.nav_core,
        selectedIcon = Icons.Rounded.RadioButtonChecked,
        unselectedIcon = Icons.Outlined.RadioButtonChecked,
        testTag = "nav_tab_core"
    ),
    CONSOLE(
        labelRes = R.string.nav_console,
        selectedIcon = Icons.Rounded.Terminal,
        unselectedIcon = Icons.Outlined.Terminal,
        testTag = "nav_tab_console"
    ),
    SYSTEMS(
        labelRes = R.string.nav_systems,
        selectedIcon = Icons.Rounded.Settings,
        unselectedIcon = Icons.Outlined.Settings,
        testTag = "nav_tab_systems"
    )
}

class MainActivity : ComponentActivity() {

    private val viewModel: MaxViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Configure Firebase App Check with launch intent BEFORE Compose UI, ViewModels, or Firebase calls
        configureAppCheck(this, intent)

        enableEdgeToEdge()

        setContent {
            MaxAiTheme {
                MaxAppRoot(
                    viewModel = viewModel,
                    onOpenAccessibilitySettings = ::openAccessibilitySettings,
                    onOpenOverlaySettings = ::openOverlaySettings
                )
            }
        }

        handleIncomingIntent(intent, isLaunch = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent, isLaunch = false)
    }

    private fun handleIncomingIntent(intent: Intent?, isLaunch: Boolean) {
        if (intent == null) return
        val fromWake = intent.getBooleanExtra(MaxWakeWordService.EXTRA_WAKE_TRIGGERED, false)
        val inlineCmd = intent.getStringExtra(MaxWakeWordService.EXTRA_INLINE_COMMAND)
        val fromOverlay = intent.getBooleanExtra(MaxOverlayService.EXTRA_AUTO_LISTEN, false)

        val runBlock = {
            when {
                fromWake -> viewModel.handleWakeWordTrigger(inlineCmd)
                fromOverlay -> {
                    viewModel.refreshSystemStatus()
                    viewModel.toggleListening(liveTyping = false, keepLiveChat = true)
                }
            }
        }

        if (isLaunch) {
            window.decorView.post { runBlock() }
        } else {
            runBlock()
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshSystemStatus()
        viewModel.refreshSnapshotNow()
    }

    override fun onStop() {
        super.onStop()
        // Hand microphone right back to background Hey Max wake-word listener when leaving app
        if (viewModel.uiState.value.status.isWakeWordRunning) {
            MaxWakeWordService.setPaused(false)
        }
    }

    private fun openAccessibilitySettings() {
        startActivity(
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
    }

    private fun openOverlaySettings() {
        startActivity(
            Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
    }
}

@Composable
private fun MaxAppRoot(
    viewModel: MaxViewModel,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenOverlaySettings: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val audioLevel by viewModel.audioLevel.collectAsStateWithLifecycle()
    val logs by viewModel.commandLogs.collectAsStateWithLifecycle()
    val macros by viewModel.quickMacros.collectAsStateWithLifecycle()

    var currentTab by rememberSaveable { mutableStateOf(MaxTab.CORE) }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshSystemStatus()
        if (granted) {
            viewModel.toggleListening()
        }
    }

    val callContactsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshSystemStatus()
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshSystemStatus()
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.analyzePickedImage(uri)
        }
    }

    if (currentTab != MaxTab.CORE) {
        BackHandler {
            currentTab = MaxTab.CORE
        }
    }

    val colorScheme = MaterialTheme.colorScheme

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = {
            NavigationBar(
                containerColor = colorScheme.surface,
                contentColor = colorScheme.onSurface,
                windowInsets = WindowInsets.navigationBars
            ) {
                MaxTab.entries.forEach { tab ->
                    val selected = currentTab == tab
                    NavigationBarItem(
                        selected = selected,
                        onClick = { currentTab = tab },
                        icon = {
                            Icon(
                                imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                contentDescription = stringResource(tab.labelRes)
                            )
                        },
                        label = {
                            Text(
                                text = stringResource(tab.labelRes),
                                style = MaterialTheme.typography.labelSmall
                            )
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = colorScheme.primary,
                            selectedTextColor = colorScheme.primary,
                            unselectedIconColor = colorScheme.onSurfaceVariant,
                            unselectedTextColor = colorScheme.onSurfaceVariant,
                            indicatorColor = colorScheme.primaryContainer
                        ),
                        modifier = Modifier.testTag(tab.testTag)
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (currentTab) {
                MaxTab.CORE -> CoreScreen(
                    state = state,
                    audioLevel = audioLevel,
                    onOrbClick = {
                        when {
                            state.phase == AssistantPhase.SPEAKING -> viewModel.stopSpeaking()
                            !state.status.hasMicPermission ->
                                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            else -> viewModel.toggleListening()
                        }
                    },
                    onLiveTypeToggle = {
                        if (!state.status.hasMicPermission) {
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        } else {
                            viewModel.toggleLiveTypingMode()
                        }
                    },
                    onLiveChatToggle = {
                        if (!state.status.hasMicPermission) {
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        } else {
                            viewModel.toggleLiveChat()
                        }
                    },
                    onWakeWordToggle = {
                        if (!state.status.hasMicPermission) {
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        } else {
                            viewModel.toggleWakeWord(!state.status.isWakeWordRunning)
                        }
                    },
                    onCommandDraftChange = viewModel::updateCommandDraft,
                    onSubmitCommand = viewModel::submitCommand,
                    onQuickAction = viewModel::executeDirectAction,
                    onScanScreen = {
                        viewModel.analyzeActiveScreen()
                    },
                    onStopSpeaking = viewModel::stopSpeaking,
                    onDismissError = viewModel::dismissError,
                    onOpenSystems = { currentTab = MaxTab.SYSTEMS }
                )

                MaxTab.CONSOLE -> ConsoleScreen(
                    state = state,
                    logs = logs,
                    macros = macros,
                    onScanScreen = { viewModel.analyzeActiveScreen() },
                    onPickImage = {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    onRefreshSnapshot = viewModel::refreshSnapshotNow,
                    onRunMacro = { cmd ->
                        currentTab = MaxTab.CORE
                        viewModel.submitCommand(cmd)
                    },
                    onAddMacro = viewModel::addMacro,
                    onDeleteMacro = viewModel::deleteMacro,
                    onClearLogs = viewModel::clearLogs
                )

                MaxTab.SYSTEMS -> SystemsScreen(
                    state = state,
                    onRequestMic = {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    onRequestCallAndContacts = {
                        callContactsLauncher.launch(
                            arrayOf(
                                Manifest.permission.CALL_PHONE,
                                Manifest.permission.READ_CONTACTS
                            )
                        )
                    },
                    onRequestNotifications = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    onOpenAccessibilityDisclosure = {
                        viewModel.setAccessibilityDisclosureVisible(true)
                    },
                    onToggleOverlay = viewModel::toggleFloatingOverlay,
                    onToggleWakeWord = { enabled ->
                        if (enabled && !state.status.hasMicPermission) {
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        } else {
                            viewModel.toggleWakeWord(enabled)
                        }
                    },
                    onWakeSensitivityChange = { high ->
                        viewModel.updateSettings { it.copy(highWakeSensitivity = high) }
                    },
                    onLiveConversationChange = { enabled ->
                        viewModel.updateSettings { it.copy(liveConversationEnabled = enabled) }
                    },
                    onLanguageSelected = { mode ->
                        viewModel.updateSettings { it.copy(languageMode = mode) }
                    },
                    onPersonalitySelected = { personality ->
                        viewModel.updateSettings { it.copy(personality = personality) }
                    },
                    onNicknameChange = { name ->
                        viewModel.updateSettings { it.copy(userNickname = name) }
                    },
                    onPitchChange = { pitch ->
                        viewModel.updateSettings { it.copy(voicePitch = pitch) }
                    },
                    onRateChange = { rate ->
                        viewModel.updateSettings { it.copy(voiceRate = rate) }
                    },
                    onVoiceSelected = { voiceName ->
                        viewModel.updateSettings { it.copy(selectedVoiceName = voiceName) }
                    },
                    onAutoSpeakChange = { enabled ->
                        viewModel.updateSettings { it.copy(autoSpeakReplies = enabled) }
                    },
                    onAutoPlayYouTubeChange = { enabled ->
                        viewModel.updateSettings { it.copy(autoPlayFirstYouTubeResult = enabled) }
                    },
                    onSaveGeminiApiKey = viewModel::saveGeminiApiKey,
                    onClearGeminiApiKey = viewModel::clearGeminiApiKey,
                    onTestVoice = viewModel::testMaxVoice
                )
            }
        }
    }

    if (state.showAccessibilityDisclosure) {
        AccessibilityDisclosureDialog(
            onConfirm = {
                viewModel.setAccessibilityDisclosureVisible(false)
                onOpenAccessibilitySettings()
            },
            onDismiss = {
                viewModel.setAccessibilityDisclosureVisible(false)
            }
        )
    }

    if (state.showOverlayDisclosure) {
        OverlayDisclosureDialog(
            onConfirm = {
                viewModel.setOverlayDisclosureVisible(false)
                onOpenOverlaySettings()
            },
            onDismiss = {
                viewModel.setOverlayDisclosureVisible(false)
            }
        )
    }
}
