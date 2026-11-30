package com.vaniguru.app.ui.onboarding

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.ui.common.StartIcons
import com.vaniguru.app.ui.common.StartType
import com.vaniguru.app.ui.theme.VgColors

/**
 * L. Language (step 1, docs/REVAMP_SPEC.md §00.6.1): a 2-column grid of the offered languages,
 * the phone's own language first unless it is English. Each tile shows the name in its own
 * script (large), the English name (small), and "No voice yet" when the phone has no installed
 * offline voice for it. One tap selects, confirms aloud and advances after 1.0 s (a ring counts
 * down on the tile); tapping another tile in that window switches to it. The column scrolls at
 * 360×640 and font scale 1.3. Tap only: voice is not accepted here (S-4).
 */
@Composable
internal fun ColumnScope.LanguageStep(state: OnboardingUiState, viewModel: OnboardingViewModel) {
    val (title, gloss) = StartCopy.languageTitle(state.systemLanguage)
    StepTitle(title, gloss)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        state.languageOrder.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                row.forEach { language ->
                    Box(Modifier.weight(1f)) {
                        LanguageTile(
                            language = language,
                            highlighted = state.tourHighlight == language || state.countdown == language ||
                                (state.countdown == null && state.tourHighlight == null && state.language == language),
                            countingDown = state.countdown == language,
                            countdownMs = state.advanceMs,
                            voiceless = language in state.voiceless,
                            onClick = { viewModel.onLanguageTapped(language) },
                            onLongClick = { viewModel.onSpeakLabel(StartCopy.languageTour(language)) },
                        )
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun LanguageTile(
    language: AppLanguage,
    highlighted: Boolean,
    countingDown: Boolean,
    countdownMs: Long,
    voiceless: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val name = StartCopy.languageName(language)
    val fill by animateColorAsState(if (highlighted) VgColors.SurfaceHigh else VgColors.Surface, tween(150), label = "tile-fill")
    val borderWidth by animateDpAsState(if (highlighted) 2.dp else 1.dp, tween(150), label = "tile-border")
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = fill,
        border = BorderStroke(borderWidth, if (highlighted) VgColors.Primary else VgColors.Outline),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .testTag(OnboardingTags.languageTile(language))
            .semantics(mergeDescendants = true) { contentDescription = name }
            .clip(RoundedCornerShape(14.dp))
            .combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onLongClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(name, style = StartType.title, color = VgColors.OnBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (voiceless) StartCopy.noVoice(language) else StartCopy.languageEnglishName(language),
                    style = StartType.label,
                    color = if (voiceless) VgColors.NoiseAmber else VgColors.OnSurfaceMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (countingDown) CountdownRing(countdownMs)
        }
    }
}

/** The thin ring that fills over the 1.0 s before auto-advance. */
@Composable
private fun CountdownRing(durationMs: Long) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) { progress.animateTo(1f, tween(durationMillis = durationMs.toInt(), easing = LinearEasing)) }
    CircularProgressIndicator(
        progress = { progress.value },
        modifier = Modifier.size(24.dp),
        color = VgColors.Primary,
        trackColor = VgColors.Outline,
        strokeWidth = 3.dp,
    )
}
