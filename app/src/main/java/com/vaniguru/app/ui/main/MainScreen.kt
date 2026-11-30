package com.vaniguru.app.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.VoiceState
import com.vaniguru.app.domain.AppMode
import com.vaniguru.app.session.SessionInfo
import com.vaniguru.app.ui.answer.AnswerCard
import com.vaniguru.app.ui.answer.AnswerParser
import com.vaniguru.app.ui.answer.CannotCard
import com.vaniguru.app.ui.answer.CardActions
import com.vaniguru.app.ui.answer.CardContext
import com.vaniguru.app.ui.answer.TeacherCard
import com.vaniguru.app.ui.answer.VivaCard
import com.vaniguru.app.ui.common.MainIcons
import com.vaniguru.app.ui.common.spokenLabel
import com.vaniguru.app.ui.theme.VgColors
import kotlinx.coroutines.launch

/**
 * D2 (docs/REVAMP_SPEC.md §5.1, §8.4): session history in the conversation area, latest turn
 * expanded and older turns collapsed to two lines. If the owner refuses D2, set this to false and
 * only the latest turn is drawn.
 */
object MainFlags {
    const val SHOW_HISTORY = true
}

/** Everything the Main screen can ask for. */
class MainActions(
    val onMicPressed: () -> Unit = {},
    val onMicReleased: () -> Unit = {},
    val onDobara: () -> Unit = {},
    val onDheere: () -> Unit = {},
    val onSlowReplay: () -> Unit = {},
    val onViva: () -> Unit = {},
    val onStarter: (String) -> Unit = {},
    val onSayAgain: () -> Unit = {},
    val onSpeak: (String) -> Unit = {},
    val onStatus: () -> Unit = {},
    val onSettings: () -> Unit = {},
    /** "Naya session" in the top bar (§0.7). */
    val onNewSession: () -> Unit = {},
    /** A tap on a viva intake option (docs/REVAMP_SPEC.md §00.4.2). */
    val onVivaOption: (String) -> Unit = {},
    /** The intake card's X. */
    val onCancelViva: () -> Unit = {},
    /** A tap on the greeting card stops the intro at once (§00.7). */
    val onStopSpeech: () -> Unit = {},
)

/**
 * The Main screen (docs/REVAMP_SPEC.md §0.7, §4.1): a 56 dp top bar, the conversation (the empty
 * state with the greeting and starters, or the answer cards), and the 160 dp mic dock. The
 * screen itself never scrolls; only the conversation does (D2).
 *
 * Auto-scroll (§5.4): the list follows new content only while the learner is at the bottom; after
 * they drag up to re-read, a "Naya jawab ↓" button appears instead. While a sentence is spoken it
 * is brought into view; when the turn settles the bottom is pinned, so the check block and the
 * controls are visible at Follow-up (O-4).
 */
@Composable
fun MainScreen(
    state: MainUiState,
    session: SessionInfo?,
    actions: MainActions,
    modifier: Modifier = Modifier,
    showHistory: Boolean = MainFlags.SHOW_HISTORY,
    listState: LazyListState = rememberLazyListState(),
) {
    val language = session?.language ?: state.language
    val role: AppMode = session?.role ?: state.voice.mode
    val voice = state.voice
    var showStarters by remember { mutableStateOf(false) }
    val expanded = remember { mutableStateListOf<Long>() }
    val visible = if (showHistory) state.turns else listOfNotNull(state.turns.lastOrNull())
    val cards = visible.filter { it.turn.kind != CardKind.SYSTEM || !state.emptyState }
    val latestId = state.turns.lastOrNull()?.turn?.id
    LaunchedEffect(latestId) { showStarters = false }

    // No class any more (§0.3): students get the "no class" table, teachers the teacher table.
    val starters = Starters.chips(role, null, language)
    val chips = starters
    val starterHighlight = state.speakingChunk?.let { chunk ->
        val spoken = AnswerParser.normalise(chunk)
        chips.indexOfFirst { spoken.contains(AnswerParser.normalise(it.text)) }.takeIf { it >= 0 }
    }
    val startersAfter = !state.emptyState && (voice.micPermissionDenied || showStarters)

    val cardActions = CardActions(
        onSpeak = actions.onSpeak,
        onSayAgain = actions.onSayAgain,
        onAgain = actions.onDobara,
        onSlow = actions.onSlowReplay,
        onViva = actions.onViva,
        onShowStarters = { showStarters = true },
    )

    // --- auto-scroll -----------------------------------------------------------------------
    var follow by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) follow = false }
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.canScrollForward }.collect { canScroll -> if (!canScroll) follow = true }
    }
    val latest = state.turns.lastOrNull()
    val speakingLit = voice.voiceState == VoiceState.SPEAKING && state.highlight != null
    LaunchedEffect(latest?.turn?.id, latest?.turn?.response?.length, voice.vivaIntake, voice.voiceState, startersAfter, cards.size) {
        // The welcome screen (greeting, starters) reads from the top; answers follow the end.
        if (state.emptyState) listState.scrollToItem(0) else if (follow && !speakingLit) listState.scrollToEnd()
    }
    // Content that grows after the change (the controls fading in, a card expanding) is followed too.
    val holdBottom by rememberUpdatedState(follow && !speakingLit && !state.emptyState)
    LaunchedEffect(listState) {
        snapshotFlow { listState.canScrollForward }.collect { canScroll -> if (canScroll && holdBottom) listState.scrollToEnd() }
    }

    Surface(modifier.fillMaxSize(), color = VgColors.Background, contentColor = VgColors.OnBackground) {
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 16.dp),
        ) {
            MainTopBar(
                role = role,
                language = language,
                fullyReady = state.fullyReady && language != AppLanguage.ENGLISH,
                newSessionEnabled = state.newSessionEnabled,
                onTitle = actions.onSettings,
                onStatus = actions.onStatus,
                onNewSession = actions.onNewSession,
                onSettings = actions.onSettings,
                onSpeak = actions.onSpeak,
            )
            Box(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().testTag(MainTags.CONVERSATION),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(vertical = 8.dp),
                ) {
                    if (state.emptyState) {
                        state.greeting?.let { greeting ->
                            item(key = "greeting") {
                                Text(
                                    greeting,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = VgColors.OnBackground,
                                    modifier = Modifier
                                        .testTag(MainTags.GREETING)
                                        // Any tap on the intro stops it (§00.7); the text stays.
                                        .clickable(enabled = voice.voiceState == VoiceState.SPEAKING, onClick = actions.onStopSpeech),
                                )
                            }
                        }
                        item(key = "starters") { StarterChips(chips, starterHighlight, actions) }
                    } else {
                        itemsIndexed(cards, key = { _, v -> v.turn.id }) { _, view ->
                            val isLatest = view.turn.id == latestId
                            val ctx = CardContext(
                                language = language,
                                voiceState = voice.voiceState,
                                latest = isLatest,
                                expanded = isLatest || view.turn.id in expanded,
                                highlight = state.highlight?.takeIf { it.turnId == view.turn.id }?.index,
                                slowSpeech = voice.slowSpeech,
                            )
                            val expand = { if (view.turn.id !in expanded) expanded.add(view.turn.id) }
                            when (view.turn.kind) {
                                CardKind.ANSWER -> AnswerCard(view, ctx, cardActions, onExpand = expand)
                                CardKind.TEACHER -> TeacherCard(view, ctx, cardActions, onExpand = expand)
                                CardKind.VIVA -> VivaCard(view, ctx, cardActions, onExpand = expand)
                                CardKind.CANNOT -> CannotCard(view, ctx, cardActions)
                                CardKind.SYSTEM -> Text(
                                    view.turn.response,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = VgColors.OnSurfaceMuted,
                                    maxLines = if (ctx.expanded) Int.MAX_VALUE else 2,
                                )
                            }
                        }
                        if (startersAfter && voice.vivaIntake == null) {
                            item(key = "starters-after") { StarterChips(starters, null, actions) }
                        }
                    }
                    voice.vivaIntake?.let { intake ->
                        item(key = "viva-intake") {
                            VivaIntakeCard(intake, language, actions.onVivaOption, actions.onCancelViva, actions.onSpeak)
                        }
                    }
                }
                if (!follow && !state.emptyState) {
                    NewAnswerButton(language, actions.onSpeak) {
                        follow = true
                        scope.launch { listState.scrollToEnd() }
                    }
                }
            }
            if (voice.noiseWarning) {
                NoisePill(language, Modifier.align(Alignment.CenterHorizontally).padding(bottom = 4.dp))
            }
            // §5.7: the one-time "no voice" notice wins over the volume row (there is no speech).
            val noVoice = state.output.noVoiceNotice
            when {
                state.backHint ->
                    OutputNotice(MainCopy.backAgainToEnd(language), MainTags.BACK_HINT, actions.onSpeak, Modifier.padding(bottom = 4.dp))
                noVoice != null ->
                    OutputNotice(MainCopy.noVoice(language, noVoice), MainTags.NO_VOICE, actions.onSpeak, Modifier.padding(bottom = 4.dp))
                state.volumeZero ->
                    OutputNotice(MainCopy.volumeZero(language), MainTags.VOLUME_ZERO, actions.onSpeak, Modifier.padding(bottom = 4.dp))
            }
            MicDock(
                mic = state.mic,
                language = language,
                inputLevelDb = voice.inputLevelDb,
                slowSpeech = voice.slowSpeech,
                onMicPressed = actions.onMicPressed,
                onMicReleased = actions.onMicReleased,
                onDobara = actions.onDobara,
                onDheere = actions.onDheere,
                onSpeak = actions.onSpeak,
                micPulseKey = null,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
    }
}

private suspend fun LazyListState.scrollToEnd() {
    val count = layoutInfo.totalItemsCount
    if (count == 0) return
    scrollToItem(count - 1)
    scrollBy(Float.MAX_VALUE / 4)
}

/** Starter chips (§4.4, R9): 48 dp pills, max 2 lines, a subject icon, long-press speaks them. */
@Composable
fun StarterChips(chips: List<StarterChip>, highlighted: Int?, actions: MainActions) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        chips.forEachIndexed { index, chip ->
            val lit = highlighted == index
            Row(
                Modifier
                    .heightIn(min = 48.dp)
                    .background(if (lit) VgColors.SurfaceHigh else VgColors.Surface, RoundedCornerShape(24.dp))
                    .then(
                        if (lit) Modifier.background(VgColors.Primary.copy(alpha = 0.12f), RoundedCornerShape(24.dp)) else Modifier,
                    )
                    .spokenLabel(chip.text, actions.onSpeak) { actions.onStarter(chip.text) }
                    .padding(horizontal = 14.dp, vertical = 8.dp)
                    .testTag(MainTags.STARTER),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(iconOf(chip.icon), contentDescription = null, tint = VgColors.Primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text(chip.text, style = MaterialTheme.typography.titleMedium, color = VgColors.OnBackground, maxLines = 2)
            }
        }
    }
}

private fun iconOf(icon: StarterIcon): ImageVector = when (icon) {
    StarterIcon.SCIENCE -> MainIcons.Science
    StarterIcon.MATH -> MainIcons.Calculate
    StarterIcon.VIVA -> MainIcons.Quiz
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.NewAnswerButton(language: AppLanguage, onSpeak: (String) -> Unit, onClick: () -> Unit) {
    val label = MainCopy.newAnswer(language)
    Row(
        Modifier
            .align(Alignment.BottomCenter)
            .padding(bottom = 8.dp)
            .heightIn(min = 48.dp)
            .background(VgColors.Primary, RoundedCornerShape(24.dp))
            .spokenLabel(label, onSpeak, onClick)
            .padding(horizontal = 16.dp)
            .testTag(MainTags.NEW_ANSWER),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.titleMedium, color = VgColors.OnPrimary)
        Spacer(Modifier.width(6.dp))
        Icon(MainIcons.ArrowDown, contentDescription = null, tint = VgColors.OnPrimary, modifier = Modifier.size(18.dp))
    }
}
