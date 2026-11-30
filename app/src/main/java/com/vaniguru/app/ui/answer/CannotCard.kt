package com.vaniguru.app.ui.answer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.vaniguru.app.domain.FallbackKind
import com.vaniguru.app.ui.common.MainIcons
import com.vaniguru.app.ui.common.StartIcons
import com.vaniguru.app.ui.common.spokenLabel
import com.vaniguru.app.ui.main.MainCopy
import com.vaniguru.app.ui.main.TurnView
import com.vaniguru.app.ui.theme.VgColors

/**
 * The "I can't" card (docs/REVAMP_SPEC.md §5.4, §5.5, O-12): an icon, the spoken line, and one
 * large suggested action. Out of syllabus and live information point at the starters; noise and
 * low confidence ask to say it again. No answer card, no source chip.
 */
@Composable
fun CannotCard(view: TurnView, ctx: CardContext, actions: CardActions) {
    val turn = view.turn
    val kind = turn.fallback ?: return
    val l = ctx.language
    val showStarters = kind == FallbackKind.OUT_OF_SYLLABUS || kind == FallbackKind.LIVE || kind == FallbackKind.MIC_DENIED
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        QuestionBubble(turn.question, ctx, actions)
        CardSurface(AnswerTags.CANNOT, onExpand = null) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    if (showStarters) MainIcons.Book else MainIcons.GraphicEq,
                    contentDescription = null,
                    tint = VgColors.OnSurfaceMuted,
                    modifier = Modifier.size(24.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(turn.response, style = MaterialTheme.typography.bodyLarge, color = VgColors.OnSurfaceMuted)
            }
            if (ctx.latest && !turn.interrupted) {
                val label = if (showStarters) MainCopy.seeQuestions(l) else MainCopy.sayItAgain(l)
                val action = if (showStarters) actions.onShowStarters else actions.onSayAgain
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .background(VgColors.SurfaceHigh, RoundedCornerShape(28.dp))
                        .spokenLabel(label, actions.onSpeak, action)
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(if (showStarters) MainIcons.Help else StartIcons.Mic, contentDescription = null, tint = VgColors.Primary)
                    Spacer(Modifier.width(8.dp))
                    Text(label, style = MaterialTheme.typography.titleMedium, color = VgColors.Primary)
                }
            }
        }
    }
}
