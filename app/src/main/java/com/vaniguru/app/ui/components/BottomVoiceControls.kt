package com.vaniguru.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vaniguru.app.ui.theme.VgColors

object BottomVoiceControlsTags {
    const val DHEERE_BOLO = "btn_dheere_bolo"
    const val DOBARA_BOLO = "btn_dobara_bolo"
    const val VIVA_QUIZ = "btn_viva_quiz"
}

private val ControlShape = RoundedCornerShape(14.dp)
private val ControlPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)

/** Three equal-width learner controls: Slow, Repeat, Viva (plain labels, docs/REVAMP_SPEC.md §00.5). */
@Composable
fun BottomVoiceControls(
    slowSpeech: Boolean,
    onDheereBolo: () -> Unit,
    onDobaraBolo: () -> Unit,
    onVivaQuiz: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val slowState = if (slowSpeech) "Dheemi gati chalu, 0.85x" else "Normal gati"
        ControlButton(
            label = com.vaniguru.app.ui.main.MainCopy.slow(com.vaniguru.app.domain.AppLanguage.HINGLISH),
            highlighted = slowSpeech,
            onClick = onDheereBolo,
            modifier = Modifier
                .weight(1f)
                .testTag(BottomVoiceControlsTags.DHEERE_BOLO)
                .semantics {
                    selected = slowSpeech
                    stateDescription = slowState
                },
        )
        ControlButton(
            label = com.vaniguru.app.ui.main.MainCopy.again(com.vaniguru.app.domain.AppLanguage.HINGLISH),
            highlighted = false,
            onClick = onDobaraBolo,
            modifier = Modifier
                .weight(1f)
                .testTag(BottomVoiceControlsTags.DOBARA_BOLO),
        )
        ControlButton(
            label = com.vaniguru.app.ui.main.MainCopy.viva(com.vaniguru.app.domain.AppLanguage.HINGLISH),
            highlighted = false,
            onClick = onVivaQuiz,
            modifier = Modifier
                .weight(1f)
                .testTag(BottomVoiceControlsTags.VIVA_QUIZ),
        )
    }
}

@Composable
private fun ControlButton(
    label: String,
    highlighted: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        shape = ControlShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (highlighted) VgColors.Primary else VgColors.SurfaceHigh,
            contentColor = if (highlighted) VgColors.OnPrimary else VgColors.OnBackground,
        ),
        border = BorderStroke(1.dp, if (highlighted) VgColors.Primary else VgColors.Outline),
        contentPadding = ControlPadding,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
