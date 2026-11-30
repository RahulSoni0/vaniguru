package com.vaniguru.app.ui.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.ui.common.StartIcons
import com.vaniguru.app.ui.common.StartType
import com.vaniguru.app.ui.theme.VgColors

/** Test tags of the start flow (S-1). */
object OnboardingTags {
    const val LANGUAGE = "onb_language"
    const val ROLE = "onb_role"
    const val MIC = "onb_mic"
    fun languageTile(language: AppLanguage) = "onb_lang_${language.name}"
}

/**
 * The start flow on every launch, L → R (→ P) (docs/REVAMP_SPEC.md §0.3). Stateless apart from
 * collecting [viewModel]; the session start and the exit are handed back to the caller.
 */
@Composable
fun OnboardingScreen(
    viewModel: OnboardingViewModel,
    onCompleted: (OnboardingResult) -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    /** The system mic dialog is about to be shown (remembered, to tell later whether it still can). */
    onMicAsked: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val completed by viewModel.completed.collectAsStateWithLifecycle()
    val exit by viewModel.exit.collectAsStateWithLifecycle()

    LaunchedEffect(completed) { completed?.let(onCompleted) }
    LaunchedEffect(exit) { if (exit) onExit() }
    BackHandler { viewModel.onBack() }

    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        AnimatedContent(
            targetState = state.step,
            transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(160)) },
            label = "onboarding-step",
        ) { step ->
            when (step) {
                OnbStep.LANGUAGE -> StepFrame(state, viewModel, OnboardingTags.LANGUAGE) { LanguageStep(state, viewModel) }
                OnbStep.ROLE -> StepFrame(state, viewModel, OnboardingTags.ROLE) { RoleStep(state, viewModel) }
                OnbStep.MIC -> StepFrame(state, viewModel, OnboardingTags.MIC) { MicStep(state, viewModel, onMicAsked) }
            }
        }
    }
}

/**
 * The common frame of L, R and P (§3.2): a 48 dp top row with back, step progress and replay;
 * below it a column that scrolls only when it must (font scale 1.3, long Tamil strings; R6).
 */
@Composable
private fun StepFrame(
    state: OnboardingUiState,
    viewModel: OnboardingViewModel,
    tag: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    val l = state.labelLanguage
    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 16.dp)
            .testTag(tag),
    ) {
        Row(modifier = Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            if (state.showBack) {
                IconButton(onClick = viewModel::onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = StartCopy.back(l), tint = VgColors.OnBackground)
                }
            } else {
                Spacer(Modifier.width(48.dp))
            }
            LinearProgressIndicator(
                progress = { state.step.number / state.totalSteps.toFloat() },
                modifier = Modifier.weight(1f).height(4.dp).padding(horizontal = 8.dp),
                color = VgColors.Primary,
                trackColor = VgColors.SurfaceHigh,
                drawStopIndicator = {},
            )
            IconButton(onClick = viewModel::onReplay) {
                Icon(StartIcons.Replay, contentDescription = StartCopy.replay(l), tint = VgColors.OnBackground)
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp),
            content = content,
        )
    }
}

/** Title in the chosen language with the muted English gloss under it. */
@Composable
internal fun StepTitle(title: String, gloss: String) {
    Text(title, style = StartType.display, color = VgColors.OnBackground)
    if (gloss != title) Text(gloss, style = StartType.body, color = VgColors.OnSurfaceMuted)
    Spacer(Modifier.height(12.dp))
}

/**
 * The R mic row: only when the mic is already allowed (§3.2, R5).
 */
@Composable
internal fun VoiceRow(state: OnboardingUiState, viewModel: OnboardingViewModel) {
    if (!state.micRowVisible) return
    val l = state.labelLanguage
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FilledTonalIconButton(
            onClick = viewModel::onVoiceTapped,
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = if (state.listening) VgColors.Primary else VgColors.SurfaceHigh,
                contentColor = if (state.listening) VgColors.OnPrimary else VgColors.Primary,
            ),
            modifier = Modifier.size(64.dp).semantics { contentDescription = StartCopy.sayIt(l) },
        ) {
            Icon(StartIcons.Mic, contentDescription = null, modifier = Modifier.size(32.dp))
        }
        Column {
            Text(
                if (state.listening) StartCopy.listening(l) else StartCopy.sayIt(l),
                style = StartType.title,
                color = VgColors.OnBackground,
            )
            if (l != AppLanguage.ENGLISH) Text(StartCopy.SAY_IT_GLOSS, style = StartType.label, color = VgColors.OnSurfaceMuted)
        }
    }
}

@Composable
internal fun Centered(text: String, style: androidx.compose.ui.text.TextStyle, color: androidx.compose.ui.graphics.Color) {
    Text(text, style = style, color = color, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
}
