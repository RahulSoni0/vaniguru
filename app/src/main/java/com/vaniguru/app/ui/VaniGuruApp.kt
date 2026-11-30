package com.vaniguru.app.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.activity.compose.BackHandler
import com.vaniguru.app.AppRoute
import com.vaniguru.app.OnboardingEntry
import com.vaniguru.app.RootViewModel
import com.vaniguru.app.di.AppContainer
import com.vaniguru.app.ui.common.canAskForMic
import com.vaniguru.app.ui.common.findActivity
import com.vaniguru.app.ui.common.hasMicPermission
import com.vaniguru.app.ui.common.openAppSettings
import com.vaniguru.app.BuildConfig
import com.vaniguru.app.ui.main.MainActions
import com.vaniguru.app.ui.main.MainScreen
import com.vaniguru.app.ui.main.MainUiState
import com.vaniguru.app.ui.main.MainViewModel
import com.vaniguru.app.ui.settings.SettingsActions
import com.vaniguru.app.ui.settings.SettingsSheet
import com.vaniguru.app.ui.settings.SettingsState
import com.vaniguru.app.ui.onboarding.MicExplainer
import com.vaniguru.app.ui.onboarding.OnboardingScreen
import com.vaniguru.app.ui.onboarding.OnboardingViewModel
import com.vaniguru.app.ui.theme.VgColors
import java.util.Locale

/**
 * The app's navigation (docs/REVAMP_SPEC.md §0.8.2): two routes, the start flow and Main, plus
 * `AnimatedContent`, with a `BackHandler` per route. Moving forward is a fade-through (out 160 ms,
 * in 250 ms from scale 0.98).
 */
@Composable
fun VaniGuruApp(root: RootViewModel, main: MainViewModel, container: AppContainer) {
    val route by root.route.collectAsStateWithLifecycle()
    AnimatedContent(
        targetState = route,
        contentKey = { it::class },
        transitionSpec = {
            (fadeIn(tween(250, delayMillis = 90)) + scaleIn(tween(250, delayMillis = 90), initialScale = 0.98f)) togetherWith
                fadeOut(tween(160))
        },
        label = "route",
    ) { target ->
        when (target) {
            AppRoute.Onboarding -> {
                val entry by root.onboarding.collectAsStateWithLifecycle()
                OnboardingRoute(entry, root, container)
            }
            AppRoute.Main -> MainRoute(root, main, container)
        }
    }
}

@Composable
private fun OnboardingRoute(entry: OnboardingEntry, root: RootViewModel, container: AppContainer) {
    val activity = LocalContext.current.findActivity()
    // One view model per run, so the start flow after a session end starts clean.
    val viewModel: OnboardingViewModel = viewModel(
        key = "onboarding-${entry.runId}",
        factory = viewModelFactory {
            initializer {
                OnboardingViewModel(
                    tts = container.ttsEngine,
                    progress = container.ttsProgress,
                    controller = container.voiceController,
                    logger = container.logger,
                    micGranted = container::micGranted,
                    canAskMic = { activity?.canAskForMic(container.devicePrefs.micAsked) != false },
                    localeLanguage = OnboardingViewModel.languageOfLocale(Locale.getDefault()),
                    stt = { container.sttEngine },
                    offered = com.vaniguru.app.domain.Languages.offered(BuildConfig.DEBUG),
                )
            }
        },
    )
    DisposableEffect(viewModel) { onDispose { viewModel.onHidden() } }
    OnboardingScreen(
        viewModel = viewModel,
        onCompleted = root::onOnboardingCommitted,
        // Back on L: the app closes, and nothing stays in Recents (§0.3).
        onExit = {
            root.onLeave()
            activity?.finishAndRemoveTask()
        },
        onMicAsked = { container.devicePrefs.setMicAsked() },
    )
}

/**
 * Main (docs/REVAMP_SPEC.md §0.7, §4): the top bar, the conversation and the mic dock, plus the
 * Settings sheet. A mic tap with no permission asks for it: the system dialog while it can still
 * appear, otherwise the P sheet with "Settings kholiye" (S-10, R4). Back follows §0.4: a turn in
 * progress stops first; with an answer on screen the first back shows the hint and the second
 * ends the session and closes the app.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainRoute(root: RootViewModel, main: MainViewModel, container: AppContainer) {
    val context = LocalContext.current
    val activity = context.findActivity()
    val state by main.uiState.collectAsStateWithLifecycle()
    val current by root.current.collectAsStateWithLifecycle()
    var showMicSheet by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val language = current?.language ?: state.voice.language

    BackHandler {
        if (main.onBack() == MainViewModel.BackResult.LEAVE) {
            root.onLeave()
            activity?.finishAndRemoveTask()
        }
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            main.onMicPermissionGranted()
        } else {
            main.onMicPermissionDenied()
            if (activity?.canAskForMic(askedBefore = true) == false) showMicSheet = true
        }
    }
    val onMic = remember(main, activity) {
        {
            when {
                context.hasMicPermission() -> main.onMicPressed()
                activity?.canAskForMic(container.devicePrefs.micAsked) != false -> {
                    container.devicePrefs.setMicAsked()
                    launcher.launch(Manifest.permission.RECORD_AUDIO)
                }
                else -> showMicSheet = true
            }
        }
    }

    val openSettings = { showSettings = true }
    MainScreen(
        state = state,
        session = current,
        actions = MainActions(
            onMicPressed = onMic,
            onMicReleased = { if (context.hasMicPermission()) main.onMicReleased() },
            onDobara = main::onDobaraBolo,
            onDheere = root::onSlowSpeechToggled,
            onSlowReplay = {
                root.onSlowSpeechToggled()
                main.onDobaraBolo()
            },
            onViva = main::onVivaQuiz,
            onStarter = main::onStarter,
            onSayAgain = { if (context.hasMicPermission()) main.onSayAgain() else onMic() },
            onSpeak = main::onSpeak,
            onStatus = openSettings,
            onSettings = openSettings,
            onVivaOption = main::onVivaOption,
            onCancelViva = main::onCancelViva,
            onStopSpeech = main::onStopSpeech,
            onNewSession = root::onNewSession,
        ),
    )

    if (showSettings) {
        val voice = state.voice
        val settings = SettingsState(
            language = language,
            role = current?.role ?: voice.mode,
            slowSpeech = voice.slowSpeech,
            textOnly = state.output.textOnly,
            noVoice = state.output.noVoice != null,
            aiReady = voice.engineLabel == MainUiState.LITERT_ENGINE_LABEL,
            packReady = voice.knowledgeReady,
            speechModelReady = remember(language) { container.speechModelReady(language) },
            demoAvailable = state.demoAvailable,
            version = BuildConfig.VERSION_NAME,
            newSessionEnabled = state.newSessionEnabled,
            languages = com.vaniguru.app.domain.Languages.offered(BuildConfig.DEBUG),
            voiceless = remember(language, showSettings) {
                com.vaniguru.app.domain.Languages.ORDER.filterNot { container.ttsProgress.hasVoice(it) }.toSet()
            },
        )
        SettingsSheet(
            state = settings,
            actions = SettingsActions(
                onLanguage = root::onSettingsLanguage,
                onRole = root::onSettingsRole,
                onSlowSpeech = root::onSettingsSlowSpeech,
                onOutputMode = root::onSettingsOutputMode,
                onNewSession = {
                    showSettings = false
                    root.onNewSession()
                },
                onDemoChip = main::onDemoChip,
                onSpeak = main::onSpeak,
                onDismiss = { showSettings = false },
                onInstallVoice = { context.openTtsInstall() },
            ),
        )
    }

    if (showMicSheet) {
        ModalBottomSheet(
            onDismissRequest = { showMicSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = VgColors.Surface,
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                MicExplainer(
                    language = language,
                    denied = true,
                    permanentlyDenied = true,
                    onAllow = {
                        showMicSheet = false
                        context.openAppSettings()
                    },
                    onNotNow = { showMicSheet = false },
                )
            }
        }
    }
}

/**
 * "Install voice" (docs/REVAMP_SPEC.md §00.6.2): the system intent that lets the TTS engine's own
 * app download a voice. VaniGuru itself never touches the network. Falls back to the TTS settings.
 */
private fun android.content.Context.openTtsInstall() {
    val install = android.content.Intent(android.speech.tts.TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)
        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    val settings = android.content.Intent("com.android.settings.TTS_SETTINGS")
        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { startActivity(install) }.recoverCatching { startActivity(settings) }
}
