package com.vaniguru.app.ui.answer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vaniguru.app.ui.answer.AnswerParser.sentences
import com.vaniguru.app.ui.common.MainIcons
import com.vaniguru.app.ui.common.StartIcons
import com.vaniguru.app.ui.main.MainCopy
import com.vaniguru.app.ui.main.TurnView
import com.vaniguru.app.ui.theme.VgColors

/**
 * The viva card (docs/REVAMP_SPEC.md §5.5, §00.4.5): "Viva · <chapter>" with progress dots and
 * "Question 2/5", the question in `headlineSmall`, the verdict row after judging, and at the end
 * "4 of 5", the score line with the student's name, every question with its right answer, and
 * [Another viva] [Ask a question]. A teacher's viva shows the questions and answers as a list.
 * No confetti.
 */
@Composable
fun VivaCard(view: TurnView, ctx: CardContext, actions: CardActions, onExpand: () -> Unit = {}) {
    val turn = view.turn
    val viva = turn.viva
    val l = ctx.language
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        QuestionBubble(turn.question, ctx, actions)
        CardSurface(AnswerTags.VIVA, onExpand = onExpand.takeIf { !ctx.expanded }) {
            if (viva != null) {
                val total = viva.total.coerceAtLeast(1)
                val current = viva.questionNumber.coerceIn(1, total)
                val done = turn.vivaScore != null
                Row(
                    Modifier.clearAndSetSemantics {
                        contentDescription = "Viva, ${viva.topicTitle}. ${MainCopy.vivaQuestion(l, current, total)}"
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Viva · ${viva.topicTitle}",
                        style = MaterialTheme.typography.titleMedium,
                        color = VgColors.Primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    for (n in 1..total) {
                        Spacer(Modifier.width(6.dp))
                        VivaDot(filled = done || n < current, current = !done && n == current)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(MainCopy.vivaQuestion(l, current, total), style = MaterialTheme.typography.labelMedium, color = VgColors.OnSurfaceMuted)
                }
            }
            turn.verdict?.let { VerdictRow(it, l) }
            val score = turn.vivaScore
            if (score != null) {
                Text(MainCopy.vivaScore(l, score.score, score.total), style = MaterialTheme.typography.displaySmall, color = VgColors.OnBackground)
            }
            val all = sentences(turn.response)
            val review = turn.review
            if (review != null && ctx.expanded) {
                // The end card (§00.4.5): the score line, then every question with its right answer;
                // for a teacher, the list of questions to ask the class.
                if (score == null) {
                    Text(MainCopy.askTheClass(l), style = MaterialTheme.typography.titleMedium, color = VgColors.Primary)
                } else {
                    all.lastOrNull()?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = VgColors.OnBackground) }
                }
                review.forEachIndexed { n, pair ->
                    Column {
                        Text("${n + 1}. ${pair.question}", style = MaterialTheme.typography.titleMedium, color = VgColors.OnBackground)
                        Text(pair.answer, style = MaterialTheme.typography.bodyLarge, color = VgColors.OfflineGreen)
                    }
                }
            } else if (!ctx.expanded) {
                Text(turn.response, style = MaterialTheme.typography.bodyLarge, color = VgColors.OnBackground, maxLines = 2, overflow = TextOverflow.Ellipsis)
            } else if (score == null && all.isNotEmpty()) {
                // Feedback and lead-in in body text; the question itself is the headline.
                all.dropLast(1).forEach { Text(it, style = MaterialTheme.typography.bodyLarge, color = VgColors.OnBackground) }
                Text(all.last(), style = MaterialTheme.typography.headlineSmall, color = VgColors.OnBackground)
            } else {
                all.forEach { Text(it, style = MaterialTheme.typography.bodyLarge, color = VgColors.OnBackground) }
            }
            if (turn.interrupted) {
                Text(MainCopy.stopped(l), style = MaterialTheme.typography.labelMedium, color = VgColors.OnSurfaceMuted)
            } else if ((score != null || review != null) && ctx.latest) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    CardControl(StartIcons.Replay, MainCopy.vivaAgain(l), actions.onSpeak, actions.onViva)
                    CardControl(MainIcons.Help, MainCopy.newQuestion(l), actions.onSpeak, actions.onShowStarters)
                }
            }
        }
    }
}

@Composable
private fun VivaDot(filled: Boolean, current: Boolean) {
    Box(
        Modifier
            .size(12.dp)
            .background(if (filled) VgColors.Primary else Color.Transparent, CircleShape)
            .border(if (current) 3.dp else 1.5.dp, if (filled || current) VgColors.Primary else VgColors.Outline, CircleShape),
    )
}
