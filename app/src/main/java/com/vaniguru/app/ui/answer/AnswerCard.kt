package com.vaniguru.app.ui.answer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.SourceKind
import com.vaniguru.app.domain.Verdict
import com.vaniguru.app.domain.VoiceState
import com.vaniguru.app.ui.common.MainIcons
import com.vaniguru.app.ui.common.StartIcons
import com.vaniguru.app.ui.common.spokenLabel
import com.vaniguru.app.ui.main.MainCopy
import com.vaniguru.app.ui.main.TurnView
import com.vaniguru.app.ui.theme.VgColors
import kotlinx.coroutines.delay

/** What a card can ask for. Every control speaks its label on long-press. */
class CardActions(
    val onSpeak: (String) -> Unit = {},
    val onSayAgain: () -> Unit = {},
    val onAgain: () -> Unit = {},
    val onSlow: () -> Unit = {},
    val onViva: () -> Unit = {},
    val onShowStarters: () -> Unit = {},
)

/**
 * How a card is shown right now.
 *
 * @param latest only the latest card has controls, the live check block and the highlight.
 * @param expanded older cards collapse to two lines until tapped (§5.1).
 * @param highlight index into [TurnView.displayed] of the sentence being spoken, or null.
 */
data class CardContext(
    val language: AppLanguage,
    val voiceState: VoiceState,
    val latest: Boolean,
    val expanded: Boolean,
    val highlight: Int?,
    val slowSpeech: Boolean = false,
)

private val CardShape = RoundedCornerShape(16.dp)

/**
 * The student answer card (docs/REVAMP_SPEC.md §5.2): question bubble, source chip, key fact,
 * explanation (one `Text` per sentence), controls. No check block: answers end without a
 * question (docs/REVAMP_SPEC.md §00.3). Also the verdict on a viva answer (§5.5) and the
 * `[KHUD]` card (no Viva).
 */
@Composable
fun AnswerCard(view: TurnView, ctx: CardContext, actions: CardActions, modifier: Modifier = Modifier, onExpand: () -> Unit = {}) {
    val turn = view.turn
    val sections = view.sections ?: return
    val l = ctx.language
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        QuestionBubble(turn.question, ctx, actions, chainLabel = turn.chainLabel)
        CardSurface(AnswerTags.CARD, onExpand = onExpand.takeIf { !ctx.expanded }) {
            turn.verdict?.let { VerdictRow(it, l) }
            sourceChipOf(turn.sourceKind, turn.sources, l)?.let { SourceChip(it, actions.onSpeak) }
            if (turn.response.isBlank()) {
                if (ctx.latest && (ctx.voiceState == VoiceState.THINKING || ctx.voiceState == VoiceState.TRANSCRIBING)) Skeleton()
            } else if (!ctx.expanded) {
                Text(
                    sections.sentences.joinToString(" "),
                    style = MaterialTheme.typography.bodyLarge,
                    color = VgColors.OnBackground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                var index = 0
                sections.keyFact?.let { fact ->
                    Sentence(fact, index++, ctx, keyFact = true, modifier = Modifier.testTag(AnswerTags.KEY_FACT))
                }
                if (sections.explanation.isNotEmpty()) {
                    Column(Modifier.testTag(AnswerTags.EXPLANATION), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        sections.explanation.forEach { Sentence(it, index++, ctx, keyFact = false) }
                    }
                }
            }
            CardFooter(view, ctx, actions, vivaAllowed = turn.sourceKind != SourceKind.KHUD)
        }
    }
}

/** A card body: 16 dp radius, 1 dp outline. Tapping a collapsed older card expands it. */
@Composable
fun CardSurface(tag: String, onExpand: (() -> Unit)?, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = CardShape,
        color = VgColors.Surface,
        border = BorderStroke(1.dp, VgColors.Outline),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag)
            .then(if (onExpand != null) Modifier.clickable(onClick = onExpand) else Modifier),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

/**
 * The learner's words, right-aligned (§5.2 region 1). For about 3 s after the transcript it reads
 * "Maine suna: …", so a misheard question is spotted and retried cheaply (Patel et al. 2009).
 */
@Composable
fun QuestionBubble(question: String, ctx: CardContext, actions: CardActions, chainLabel: String? = null) {
    if (question.isBlank()) return
    val l = ctx.language
    chainLabel?.takeIf { it.isNotBlank() }?.let { ChainLinkLine(it, l, actions.onSpeak) }
    var justHeard by remember(question) { mutableStateOf(ctx.latest) }
    LaunchedEffect(question) {
        delay(HEARD_LABEL_MS)
        justHeard = false
    }
    Column(Modifier.fillMaxWidth().testTag(AnswerTags.QUESTION), horizontalAlignment = Alignment.End) {
        Text(
            if (justHeard && ctx.latest) MainCopy.iHeard(l) else MainCopy.youAsked(l),
            style = MaterialTheme.typography.labelMedium,
            color = VgColors.OnSurfaceMuted,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
            Text(
                question,
                style = MaterialTheme.typography.bodyLarge,
                color = VgColors.OnBackground,
                textAlign = TextAlign.End,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .background(VgColors.SurfaceHigh, RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
            if (ctx.latest) {
                val label = MainCopy.sayAgain(l)
                TextButton(
                    onClick = actions.onSayAgain,
                    modifier = Modifier.heightIn(min = 48.dp).spokenLabel(label, actions.onSpeak, actions.onSayAgain),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) { Text(label, style = MaterialTheme.typography.titleMedium, color = VgColors.Primary) }
            }
        }
    }
}

/**
 * The muted "<topic> se juda" line above a question that continues the session's topic
 * (docs/REVAMP_SPEC.md §0.6.5). Spoken on long-press.
 */
@Composable
fun ChainLinkLine(topic: String, language: AppLanguage, onSpeak: (String) -> Unit) {
    val text = MainCopy.continues(language, topic)
    Row(
        Modifier
            .fillMaxWidth()
            .spokenLabel(text, onSpeak) {}
            .testTag(AnswerTags.TURN_LINK),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(MainIcons.Link, contentDescription = null, tint = VgColors.OnSurfaceMuted, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = VgColors.OnSurfaceMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * One sentence (§5.4): while it is being spoken it has the 3 dp accent bar and a `SurfaceHigh`
 * background, and is brought into view; spoken sentences stay at full contrast, unspoken ones are
 * at 70%. With no highlight (text-only, a miss, or not speaking) everything is at full contrast.
 */
@Composable
fun Sentence(text: String, index: Int, ctx: CardContext, keyFact: Boolean, modifier: Modifier = Modifier) {
    val lit = ctx.latest && ctx.highlight == index
    val dim = ctx.latest && ctx.highlight != null && index > ctx.highlight
    val background by animateColorAsState(if (lit) VgColors.SurfaceHigh else Color.Transparent, tween(150), label = "sentenceBg")
    val bar by animateColorAsState(if (lit) VgColors.Primary else Color.Transparent, tween(150), label = "sentenceBar")
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(lit) { if (lit) requester.bringIntoView() }
    Row(
        modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .bringIntoViewRequester(requester)
            .background(background, RoundedCornerShape(6.dp)),
    ) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(bar))
        Spacer(Modifier.width(if (keyFact || lit) 8.dp else 0.dp))
        Text(
            text,
            style = if (keyFact) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.bodyLarge,
            color = VgColors.OnBackground,
            modifier = Modifier.alpha(if (dim) 0.7f else 1f),
        )
    }
}

/**
 * The verdict on a check or viva answer (§5.5): correct is a green `check_circle` and "Sahi!";
 * wrong is an amber `lightbulb` and "Chaliye saath mein dekhte hain". No red mark, no sound here.
 */
@Composable
fun VerdictRow(verdict: Verdict, language: AppLanguage) {
    val right = verdict == Verdict.SAHI
    Row(
        Modifier.testTag(AnswerTags.VERDICT).semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (right) {
            Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = VgColors.OfflineGreen, modifier = Modifier.size(24.dp))
        } else {
            Icon(MainIcons.Lightbulb, contentDescription = null, tint = VgColors.NoiseAmber, modifier = Modifier.size(24.dp))
        }
        Spacer(Modifier.width(8.dp))
        Text(
            if (right) MainCopy.correct(language) else MainCopy.letsLook(language),
            style = MaterialTheme.typography.titleMedium,
            color = if (right) VgColors.OfflineGreen else VgColors.NoiseAmber,
        )
    }
}

/**
 * Below the text: "Beech mein roka" after a barge-in (and no controls), or the controls on the
 * latest finished card. Dobara and Dheere live in the mic dock right below, so the card only adds
 * Viva: repeating them here cost a row of height and pushed the controls behind notices.
 */
@Composable
fun CardFooter(view: TurnView, ctx: CardContext, actions: CardActions, vivaAllowed: Boolean) {
    val turn = view.turn
    if (turn.interrupted) {
        Text(
            MainCopy.stopped(ctx.language),
            style = MaterialTheme.typography.labelMedium,
            color = VgColors.OnSurfaceMuted,
            modifier = Modifier.testTag(AnswerTags.STOPPED),
        )
        return
    }
    if (!ctx.latest || turn.response.isBlank()) return
    val busy = ctx.voiceState == VoiceState.THINKING || ctx.voiceState == VoiceState.TRANSCRIBING
    AnimatedVisibility(visible = turn.ended && !busy, enter = fadeIn() + expandVertically()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (vivaAllowed) CardControl(MainIcons.Quiz, MainCopy.viva(ctx.language), actions.onSpeak, actions.onViva)
        }
    }
}

@Composable
fun CardControl(icon: ImageVector, label: String, onSpeak: (String) -> Unit, onClick: () -> Unit, selected: Boolean = false) {
    Row(
        Modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .background(if (selected) VgColors.SurfaceHigh else Color.Transparent, RoundedCornerShape(24.dp))
            .spokenLabel(label, onSpeak, onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = VgColors.Primary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.titleMedium, color = VgColors.Primary, maxLines = 2)
    }
}

/** THINKING with no text yet (§5.4): the final card's shape, alpha pulsing 0.5–0.8. */
@Composable
fun Skeleton() {
    val transition = rememberInfiniteTransition(label = "skeleton")
    val alpha by transition.animateFloat(0.5f, 0.8f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "skeletonAlpha")
    Column(Modifier.testTag(AnswerTags.SKELETON).graphicsLayer { this.alpha = alpha }, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.fillMaxWidth(0.7f).height(24.dp).background(VgColors.SurfaceHigh, RoundedCornerShape(6.dp)))
        Box(Modifier.fillMaxWidth().height(18.dp).background(VgColors.SurfaceHigh, RoundedCornerShape(6.dp)))
        Box(Modifier.fillMaxWidth(0.85f).height(18.dp).background(VgColors.SurfaceHigh, RoundedCornerShape(6.dp)))
    }
}

/** How long the question bubble reads "Maine suna: …" after a transcript (§5.2). */
const val HEARD_LABEL_MS = 3_000L
