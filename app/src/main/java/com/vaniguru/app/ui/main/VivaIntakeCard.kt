package com.vaniguru.app.ui.main

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.IntakeOption
import com.vaniguru.app.domain.IntakeStep
import com.vaniguru.app.domain.VivaIntakeUi
import com.vaniguru.app.ui.common.spokenLabel
import com.vaniguru.app.ui.theme.VgColors

/**
 * The viva intake card (docs/REVAMP_SPEC.md §00.4.2): the step's prompt as its title, "n/4"
 * progress, an X to leave, and the step's one-tap choices: a Skip chip for the name, a grid of
 * classes 6–12, subject chips, the chapter list (grouped by book when there is more than one), or
 * the offer's two buttons. A tap answers the step at once; speaking works at the same time.
 */
@Composable
fun VivaIntakeCard(
    intake: VivaIntakeUi,
    language: AppLanguage,
    onOption: (String) -> Unit,
    onCancel: () -> Unit,
    onSpeak: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = VgColors.Surface,
        border = BorderStroke(1.5.dp, VgColors.Primary),
        modifier = modifier.fillMaxWidth().testTag(MainTags.INTAKE),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Viva · ${intake.progress}/${intake.total}",
                    style = MaterialTheme.typography.labelLarge,
                    color = VgColors.Primary,
                    modifier = Modifier.weight(1f),
                )
                val cancel = MainCopy.cancel(language)
                Box(
                    Modifier.size(48.dp).spokenLabel(cancel, onSpeak, onCancel).testTag(MainTags.INTAKE_CANCEL),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.Close, contentDescription = null, tint = VgColors.OnSurfaceMuted)
                }
            }
            Text(intake.prompt, style = MaterialTheme.typography.titleLarge, color = VgColors.OnBackground)
            intake.message?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = VgColors.NoiseAmber)
            }
            when {
                intake.step == IntakeStep.CLASS -> ChoiceGrid(intake.options, columns = 4, intake.selected, onOption, onSpeak)
                intake.step == IntakeStep.CHAPTER && !intake.offer -> ChapterList(intake.options, onOption, onSpeak)
                else -> ChoiceGrid(intake.options, columns = 2, intake.selected, onOption, onSpeak)
            }
        }
    }
}

@Composable
private fun ChoiceGrid(
    options: List<IntakeOption>,
    columns: Int,
    selected: String?,
    onOption: (String) -> Unit,
    onSpeak: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.chunked(columns).forEachIndexed { rowIndex, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEachIndexed { i, option ->
                    val primary = selected == option.id || (selected == null && rowIndex == 0 && i == 0 && option.id == "offer:yes")
                    Box(
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .background(if (primary) VgColors.Primary else Color.Transparent, RoundedCornerShape(12.dp))
                            .border(BorderStroke(1.dp, if (primary) VgColors.Primary else VgColors.Outline), RoundedCornerShape(12.dp))
                            .spokenLabel(option.label, onSpeak) { onOption(option.id) }
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                            .testTag(MainTags.intakeOption(option.id)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            option.label,
                            style = MaterialTheme.typography.titleMedium,
                            color = if (primary) VgColors.OnPrimary else VgColors.OnBackground,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                repeat(columns - row.size) { Box(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun ChapterList(options: List<IntakeOption>, onOption: (String) -> Unit, onSpeak: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        var group: String? = null
        for (option in options) {
            if (option.group != null && option.group != group) {
                group = option.group
                Text(option.group, style = MaterialTheme.typography.labelLarge, color = VgColors.OnSurfaceMuted)
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .border(BorderStroke(1.dp, VgColors.Outline), RoundedCornerShape(12.dp))
                    .spokenLabel(option.label, onSpeak) { onOption(option.id) }
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag(MainTags.intakeOption(option.id)),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(option.label, style = MaterialTheme.typography.titleMedium, color = VgColors.OnBackground, maxLines = 2)
            }
        }
    }
}
