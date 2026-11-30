package com.vaniguru.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.vaniguru.app.ui.theme.VgColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

object SubtitleCardTags {
    const val CARD = "subtitle_card"
    const val HEARD = "subtitle_heard"
    const val SPOKEN = "subtitle_spoken"
    const val HINT = "subtitle_hint"

    /** The compact citation under the answer (KRD §10.5). */
    const val SOURCE_LINE = "source_line"
}

const val HEARD_PREFIX = "Aapne kaha: "
const val SPOKEN_PREFIX = "VaniGuru: "
const val SUBTITLE_HINT = "Mic dabakar apna Math ya Science ka sawal poochiye."
const val SOURCE_PREFIX = "Source: "

private val CardShape = RoundedCornerShape(20.dp)

/**
 * The one-line citation under the answer, e.g. `Source: NCERT Class 9 Science · Ch 11 Sound +2`.
 *
 * Kept in two parts so the card can ellipsise a long [citation] without losing the count.
 *
 * @param citation the best source, as [com.vaniguru.app.domain.Passage.citation] words it.
 * @param moreCount how many other, different sources stand behind the same answer.
 */
data class SourceLine(
    val citation: String,
    val moreCount: Int,
) {
    /** `+2`, or null when [citation] is the only source. */
    val moreLabel: String?
        get() = if (moreCount > 0) "+$moreCount" else null

    /** The whole line as it reads when nothing is cut off. */
    val text: String
        get() = buildString {
            append(SOURCE_PREFIX).append(citation)
            moreLabel?.let { append(' ').append(it) }
        }

    companion object {
        private val Whitespace = Regex("\\s+")

        /**
         * Builds the source line from `OrchestratorState.sources` (best first), or null when
         * there is nothing to cite.
         *
         * Blank entries are ignored and repeated citations count once, so three passages from
         * one chapter read as a single source and not as "+2". Line breaks inside a chapter
         * title are flattened because the line is never wrapped.
         */
        fun of(sources: List<String>): SourceLine? {
            val distinct = sources
                .map { it.replace(Whitespace, " ").trim() }
                .filter { it.isNotEmpty() }
                .distinct()
            val best = distinct.firstOrNull() ?: return null
            return SourceLine(citation = best, moreCount = distinct.size - 1)
        }
    }
}

/**
 * "Aapne kaha: …" (18 sp) and "VaniGuru: …" (20 sp). Long replies scroll inside the card and the
 * card follows the newest text as it streams in.
 *
 * [sourceLine], when present, is pinned to the bottom edge of the card, outside the scrolling
 * text: it can neither scroll away nor be the thing the answer is scrolled past. It costs the
 * text about 29 dp; when it appears the scroll range grows, so the card re-follows by itself.
 */
@Composable
fun SubtitleCard(
    heardText: String,
    spokenText: String,
    modifier: Modifier = Modifier,
    scrollState: ScrollState = rememberScrollState(),
    sourceLine: SourceLine? = null,
) {
    AutoFollowNewestText(scrollState)

    Surface(
        modifier = modifier.testTag(SubtitleCardTags.CARD),
        shape = CardShape,
        color = VgColors.Surface,
        contentColor = VgColors.OnBackground,
        border = BorderStroke(1.dp, VgColors.Outline),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val hasHeard = heardText.isNotBlank()
                val hasSpoken = spokenText.isNotBlank()
                if (!hasHeard && !hasSpoken) {
                    Text(
                        text = SUBTITLE_HINT,
                        modifier = Modifier.testTag(SubtitleCardTags.HINT),
                        color = VgColors.OnSurfaceMuted,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
                if (hasHeard) {
                    Text(
                        text = labelled(HEARD_PREFIX, heardText, VgColors.OnSurfaceMuted),
                        modifier = Modifier.testTag(SubtitleCardTags.HEARD),
                        color = VgColors.OnBackground,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
                if (hasSpoken) {
                    Text(
                        text = labelled(SPOKEN_PREFIX, spokenText, VgColors.Primary),
                        modifier = Modifier.testTag(SubtitleCardTags.SPOKEN),
                        color = VgColors.OnBackground,
                        style = MaterialTheme.typography.headlineSmall,
                    )
                }
            }
            if (sourceLine != null) {
                SourceFooter(sourceLine)
            }
        }
    }
}

/**
 * A hairline and one muted 12 sp line. The citation gives way with an ellipsis; the "+N" count
 * keeps its width. Tests and TalkBack see a single node holding the whole, uncut line.
 */
@Composable
private fun SourceFooter(
    sourceLine: SourceLine,
    modifier: Modifier = Modifier,
) {
    val wholeLine = sourceLine.text
    Column(modifier = modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(VgColors.Outline),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(SubtitleCardTags.SOURCE_LINE)
                .clearAndSetSemantics { text = AnnotatedString(wholeLine) }
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = SOURCE_PREFIX + sourceLine.citation,
                modifier = Modifier.weight(1f, fill = false),
                color = VgColors.OnSurfaceMuted,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            sourceLine.moreLabel?.let { more ->
                Text(
                    text = more,
                    modifier = Modifier.padding(start = 6.dp),
                    color = VgColors.OnSurfaceMuted,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/**
 * Scrolls to the bottom whenever the content grows. Skipped while the learner is dragging or
 * flinging the card, so reading back is not fought by the stream.
 */
@Composable
private fun AutoFollowNewestText(scrollState: ScrollState) {
    LaunchedEffect(scrollState) {
        snapshotFlow { scrollState.maxValue }.collect { bottom ->
            if (!scrollState.isScrollInProgress) {
                try {
                    scrollState.scrollTo(bottom)
                } catch (e: CancellationException) {
                    // A user scroll with higher priority interrupted this one. Keep following
                    // unless this effect itself was cancelled.
                    currentCoroutineContext().ensureActive()
                }
            }
        }
    }
}

private fun labelled(prefix: String, body: String, prefixColor: Color): AnnotatedString =
    buildAnnotatedString {
        withStyle(SpanStyle(color = prefixColor, fontWeight = FontWeight.Bold)) {
            append(prefix)
        }
        append(body)
    }
