package com.vaniguru.app.ui.answer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vaniguru.app.ui.main.MainCopy
import com.vaniguru.app.ui.main.TurnView
import com.vaniguru.app.ui.theme.VgColors

/**
 * The teacher card (docs/REVAMP_SPEC.md §5.5, O-8): "Kaksha ke liye", the analogy, then
 * "Bachchon se poochhiye" with the questions numbered by the UI. With no question from the model
 * there is no list and no header (R13). No check block. Controls: Dobara, Dheere, Viva.
 */
@Composable
fun TeacherCard(view: TurnView, ctx: CardContext, actions: CardActions, onExpand: () -> Unit = {}) {
    val turn = view.turn
    val parts = view.teacher ?: return
    val l = ctx.language
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        QuestionBubble(turn.question, ctx, actions, chainLabel = turn.chainLabel)
        CardSurface(AnswerTags.TEACHER, onExpand = onExpand.takeIf { !ctx.expanded }) {
            Text(MainCopy.forYourClass(l), style = MaterialTheme.typography.titleMedium, color = VgColors.Primary)
            sourceChipOf(turn.sourceKind, turn.sources, l)?.let { SourceChip(it, actions.onSpeak) }
            if (turn.response.isBlank()) {
                Skeleton()
            } else if (!ctx.expanded) {
                Text(turn.response, style = MaterialTheme.typography.bodyLarge, color = VgColors.OnBackground, maxLines = 2, overflow = TextOverflow.Ellipsis)
            } else {
                var index = 0
                parts.analogy.forEach { Sentence(it, index++, ctx, keyFact = false) }
                if (parts.questions.isNotEmpty()) {
                    Text(MainCopy.askTheClass(l), style = MaterialTheme.typography.titleMedium, color = VgColors.Primary)
                    parts.questions.forEachIndexed { n, q ->
                        val lit = ctx.latest && ctx.highlight == index
                        index++
                        Row {
                            Text("${n + 1}.", style = MaterialTheme.typography.titleLarge, color = VgColors.Primary)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                q,
                                style = MaterialTheme.typography.titleLarge,
                                color = if (lit) VgColors.Primary else VgColors.OnBackground,
                            )
                        }
                    }
                }
            }
            CardFooter(view, ctx, actions, vivaAllowed = true)
        }
    }
}
