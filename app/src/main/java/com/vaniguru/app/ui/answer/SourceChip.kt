package com.vaniguru.app.ui.answer

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.SourceKind
import com.vaniguru.app.ui.common.MainIcons
import com.vaniguru.app.ui.common.spokenLabel
import com.vaniguru.app.ui.components.SourceLine
import com.vaniguru.app.ui.main.MainCopy
import com.vaniguru.app.ui.theme.VgColors

object AnswerTags {
    const val CARD = "answer_card"
    const val QUESTION = "answer_question"
    const val TURN_LINK = "turn_link"
    const val SOURCE = "answer_source"
    const val KEY_FACT = "answer_key_fact"
    const val EXPLANATION = "answer_explanation"
    const val CHECK = "answer_check"
    const val VERDICT = "answer_verdict"
    const val STOPPED = "answer_stopped"
    const val SKELETON = "answer_skeleton"
    const val TEACHER = "teacher_card"
    const val VIVA = "viva_card"
    const val CANNOT = "cannot_card"
}

/** What the chip says (§5.2 region 2), or null for no chip (fixed lines, fallbacks). */
data class SourceChipModel(val icon: ImageVector, val label: String, val all: List<String>)

fun sourceChipOf(kind: SourceKind, sources: List<String>, language: AppLanguage): SourceChipModel? {
    val line = SourceLine.of(sources)
    return when {
        kind == SourceKind.KHUD -> SourceChipModel(MainIcons.Lightbulb, MainCopy.generalSource(language), emptyList())
        // Spec 5.2: a curated topic is VaniGuru's own lesson; the chapters it drew on are in the list.
        kind == SourceKind.CURATED -> SourceChipModel(
            MainIcons.Book,
            MainCopy.curatedSource(language),
            sources.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
        )
        line != null -> SourceChipModel(
            MainIcons.Book,
            line.citation + (line.moreLabel?.let { " $it" } ?: ""),
            sources.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
        )
        else -> null
    }
}

/**
 * The source chip (§5.2): `menu_book` + citation, `lightbulb` + "Apni jaankari se" for `[KHUD]`.
 * A tap speaks the citation and expands the full list in place (it is never spoken unasked).
 */
@Composable
fun SourceChip(model: SourceChipModel, onSpeak: (String) -> Unit, modifier: Modifier = Modifier) {
    var expanded by rememberSaveable(model.label) { mutableStateOf(false) }
    Column(
        modifier = modifier
            .animateContentSize()
            .background(VgColors.SurfaceHigh, RoundedCornerShape(8.dp))
            .spokenLabel(model.label, onSpeak) {
                expanded = !expanded
                onSpeak(model.all.firstOrNull() ?: model.label)
            }
            .heightIn(min = 32.dp)
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .testTag(AnswerTags.SOURCE),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(model.icon, contentDescription = null, tint = VgColors.Primary, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                model.label,
                style = MaterialTheme.typography.labelMedium,
                color = VgColors.OnSurfaceMuted,
                maxLines = if (expanded) 3 else 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (expanded && model.all.size > 1) {
            model.all.drop(1).forEach {
                Text(it, style = MaterialTheme.typography.labelMedium, color = VgColors.OnSurfaceMuted, modifier = Modifier.padding(start = 22.dp))
            }
        }
    }
}
