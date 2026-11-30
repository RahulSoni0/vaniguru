package com.vaniguru.app.ui.main

import com.vaniguru.app.domain.AppMode
import com.vaniguru.app.domain.FallbackKind
import com.vaniguru.app.domain.LearningEvent
import com.vaniguru.app.domain.OrchestratorState
import com.vaniguru.app.domain.SourceKind
import com.vaniguru.app.domain.Verdict
import com.vaniguru.app.domain.VivaPair
import com.vaniguru.app.domain.VivaProgress
import com.vaniguru.app.domain.VoiceState
import com.vaniguru.app.ui.answer.AnswerParser
import com.vaniguru.app.ui.answer.AnswerSections
import com.vaniguru.app.ui.answer.LayoutDecision
import com.vaniguru.app.ui.answer.PlainReason
import com.vaniguru.app.ui.answer.TeacherSections

/** Which card a turn renders as (docs/REVAMP_SPEC.md §5.2, §5.5). */
enum class CardKind {
    /** A fixed line with no question: the greeting, a prompt. Shown as plain text, no card. */
    SYSTEM,

    /** A student answer, a `[KHUD]` answer, or a verdict on a check question. */
    ANSWER,
    TEACHER,
    VIVA,

    /** A fallback: live information, out of syllabus, noise, no speech, low confidence. */
    CANNOT,
}

data class VivaScore(val score: Int, val total: Int)

/**
 * One exchange in the session history (§5.1, §0.6.5). Kept in RAM only, never written to disk;
 * cleared when the session starts, restarts ("Naya session") or ends, and lost with the process.
 */
data class Turn(
    val id: Long,
    val question: String = "",
    val response: String = "",
    val mode: AppMode = AppMode.STUDENT,
    val sources: List<String> = emptyList(),
    val sourceKind: SourceKind = SourceKind.NONE,
    /** The check question published while this turn's answer was on screen; kept once cleared. */
    val checkQuestion: String? = null,
    val verdict: Verdict? = null,
    val viva: VivaProgress? = null,
    val vivaScore: VivaScore? = null,
    val fallback: FallbackKind? = null,
    /** The response finished speaking (SPEAKING ended, or `answerDone`). */
    val ended: Boolean = false,
    /** Barge-in before the response finished: the card freezes with "Beech mein roka" (§5.4). */
    val interrupted: Boolean = false,
    /** Decided once (§5.3 rule 6). Null until then, and for cards that never have a key fact. */
    val layout: LayoutDecision? = null,
    /** The topic this answer continues: the card shows "<topic> se juda" (§0.6.5). */
    val chainLabel: String? = null,
    /** A finished viva's (or a teacher's) questions with their answers (docs/REVAMP_SPEC.md §00.4.5). */
    val review: List<VivaPair>? = null,
) {
    val hasContent: Boolean get() = question.isNotBlank() || response.isNotBlank() || fallback != null

    val kind: CardKind
        get() = when {
            fallback != null -> CardKind.CANNOT
            viva != null || vivaScore != null || review != null -> CardKind.VIVA
            question.isBlank() && verdict == null -> CardKind.SYSTEM
            mode == AppMode.TEACHER && verdict == null -> CardKind.TEACHER
            else -> CardKind.ANSWER
        }

    /** A student answer that gets key-fact styling decisions (not a verdict on a reply). */
    val isAnswerCard: Boolean get() = kind == CardKind.ANSWER && verdict == null
}

/** A turn with its parsed sections, as the card draws it. */
data class TurnView(
    val turn: Turn,
    /** Student answers and verdicts; null for other cards. */
    val sections: AnswerSections? = null,
    val teacher: TeacherSections? = null,
) {
    /**
     * The sentences in display order, for the highlight (R11): key fact, explanation, then the
     * check question. Teacher: analogy, then questions. Empty for cards that are not highlighted.
     */
    val displayed: List<String>
        get() = when {
            teacher != null -> teacher.analogy + teacher.questions
            sections != null -> sections.sentences + listOfNotNull(turn.checkQuestion?.takeIf { checkShown })
            else -> emptyList()
        }

    /** The check block shows only for student answers with a published check question (O-1, O-7). */
    val checkShown: Boolean
        get() = turn.isAnswerCard && turn.checkQuestion != null && turn.sourceKind != SourceKind.KHUD

    companion object {
        fun of(turn: Turn): TurnView = when (turn.kind) {
            CardKind.ANSWER -> TurnView(
                turn,
                sections = if (turn.verdict != null) {
                    AnswerSections(keyFact = null, explanation = AnswerParser.sentences(turn.response))
                } else {
                    AnswerParser.split(turn.response, turn.checkQuestion, AppMode.STUDENT, turn.question, turn.layout)
                },
            )
            CardKind.TEACHER -> TurnView(turn, teacher = AnswerParser.teacher(turn.response))
            else -> TurnView(turn)
        }
    }
}

/** What the tracker noticed that the ViewModel logs as a `SMOKE` marker (§7.3). */
sealed interface TurnNote {
    data class Plain(val reason: PlainReason) : TurnNote
    data class Built(val keyFact: Boolean, val check: Boolean, val source: SourceKind) : TurnNote
}

/**
 * Builds the session history from the orchestrator's state, which only ever holds the latest
 * exchange (docs/REVAMP_SPEC.md §5.1, §6.4). Pure Kotlin, no Android, so it is unit-tested.
 *
 * A new turn starts when listening begins, when a new transcript arrives (spoken or injected),
 * or when a new response starts that is not a replay of the last one (Dobara keeps its turn).
 * Fields are taken from the state only when they *change*, so a value left over from the
 * previous exchange is never stamped onto the next one.
 */
class TurnTracker(private val maxTurns: Int = MAX_TURNS) {

    private var nextId = 1L
    private var prev = OrchestratorState()
    private var responseReset = false
    private var pendingFallback: FallbackKind? = null
    private var pendingChain: String? = null
    private val list = ArrayList<Turn>()

    /** Every turn with something to show, oldest first. */
    val turns: List<Turn> get() = list.filter { it.hasContent }

    /**
     * A new session (start, "Naya session" or end): the history goes, and the state as it is now
     * (perhaps a greeting already streaming) becomes the first turn.
     */
    fun reset(state: OrchestratorState): List<TurnNote> {
        list.clear()
        prev = OrchestratorState(mode = state.mode, voiceState = state.voiceState)
        responseReset = false
        pendingFallback = null
        pendingChain = null
        return onState(state)
    }

    fun onState(s: OrchestratorState): List<TurnNote> {
        val p = prev
        prev = s
        val notes = ArrayList<TurnNote>(2)

        // 1. Listening begins: the learner starts a new exchange (and barges in, if busy).
        if (s.voiceState == VoiceState.LISTENING && p.voiceState != VoiceState.LISTENING) {
            closeCurrent(p)
            val current = list.lastOrNull()
            if (current == null || current.hasContent) start(Turn(id = nextId++, mode = s.mode))
        }

        // 2. A transcript: partials while listening, or a final / injected one.
        if (s.heardText != p.heardText && s.heardText.isNotBlank()) {
            val current = list.lastOrNull()
            if (current != null && current.response.isEmpty() && current.fallback == null && current.viva == null) {
                replace(current.copy(question = s.heardText, mode = s.mode, chainLabel = current.chainLabel ?: takeChain()))
            } else {
                closeCurrent(p)
                start(Turn(id = nextId++, question = s.heardText, mode = s.mode, chainLabel = takeChain()))
            }
            // A final transcript reaches the screen together with what respondTo did to the state
            // in the same main-thread run: the old answer's fields are already reset, so whatever
            // is set now belongs to this turn, even if it equals the last value (conflation).
            if (s.voiceState != VoiceState.LISTENING) adopt(s)
        }

        // 3. The response text.
        if (s.spokenText != p.spokenText) {
            val text = s.spokenText
            val current = list.lastOrNull()
            when {
                text.isEmpty() -> responseReset = true
                current == null -> start(Turn(id = nextId++, response = text, mode = s.mode, viva = s.viva))
                current.response.isEmpty() -> replace(current.copy(response = text))
                !responseReset && text.startsWith(current.response.trimEnd()) -> replace(current.copy(response = text))
                text.trim() == current.response.trim() ->
                    // Dobara: the same response again, in the same turn.
                    replace(current.copy(response = text, ended = false, interrupted = false))
                else -> {
                    closeCurrent(p)
                    // A viva answer heard twice in a row ("pata nahi") brings no new transcript:
                    // the response still belongs to the viva (docs/REVAMP_SPEC.md §00.4.5).
                    start(Turn(id = nextId++, response = text, mode = s.mode, viva = s.viva))
                }
            }
            if (text.isNotEmpty()) responseReset = false
        }

        // 4. Fields of the current exchange, taken only when they change.
        list.lastOrNull()?.let { t ->
            var turn = t
            if (s.sources != p.sources && s.sources.isNotEmpty()) turn = turn.copy(sources = s.sources)
            if (s.sourceKind != p.sourceKind && s.sourceKind != SourceKind.NONE) turn = turn.copy(sourceKind = s.sourceKind)
            if (s.checkQuestion != p.checkQuestion && s.checkQuestion != null) turn = turn.copy(checkQuestion = s.checkQuestion)
            if (s.lastVerdict != p.lastVerdict && s.lastVerdict != null) turn = turn.copy(verdict = s.lastVerdict)
            if (s.viva != p.viva && s.viva != null) turn = turn.copy(viva = s.viva)
            if (s.mode != p.mode && turn.response.isEmpty()) turn = turn.copy(mode = s.mode)
            val streamEnded = p.voiceState == VoiceState.SPEAKING &&
                (s.voiceState == VoiceState.IDLE || s.voiceState == VoiceState.FOLLOW_UP)
            if ((streamEnded || (s.answerDone && !p.answerDone)) && turn.response.isNotEmpty()) {
                turn = turn.copy(ended = true)
            }
            if (turn != t) replace(turn)
        }

        decideLayout(notes)
        return notes
    }

    fun onEvent(event: LearningEvent): List<TurnNote> {
        when (event) {
            is LearningEvent.Fallback -> {
                val current = list.lastOrNull()
                if (current != null && current.hasContent && current.response.isNotEmpty() && current.ended) {
                    // The fallback line has not reached the screen yet: it opens the next turn.
                    pendingFallback = event.kind
                } else if (current != null) {
                    replace(current.copy(fallback = event.kind))
                } else {
                    pendingFallback = event.kind
                }
            }
            is LearningEvent.VivaFinished -> {
                val index = list.indexOfLast { it.viva != null }
                if (index >= 0) list[index] = list[index].copy(vivaScore = VivaScore(event.score, event.total))
            }
            is LearningEvent.VivaReview -> {
                // The score turn of a viva, or the teacher's list (the latest turn).
                val index = list.indexOfLast { it.viva != null }.takeIf { it >= 0 } ?: list.lastIndex
                if (index >= 0) list[index] = list[index].copy(review = event.pairs)
            }
            is LearningEvent.ChainLinked -> {
                // The event is emitted as the turn starts, normally after its transcript is on
                // screen; if it arrives first, it waits for the next question.
                val current = list.lastOrNull()
                if (current != null && current.question.isNotBlank() && current.response.isEmpty() && current.fallback == null) {
                    replace(current.copy(chainLabel = event.threadLabel))
                } else {
                    pendingChain = event.threadLabel
                }
            }
        }
        return emptyList()
    }

    private fun takeChain(): String? = pendingChain.also { pendingChain = null }

    private fun start(turn: Turn) {
        val withFallback = pendingFallback?.let { turn.copy(fallback = it) } ?: turn
        pendingFallback = null
        // An empty turn left by a listen that heard nothing is replaced, not kept.
        if (list.isNotEmpty() && !list.last().hasContent) list.removeAt(list.lastIndex)
        list += withFallback
        while (list.size > maxTurns) list.removeAt(0)
    }

    private fun adopt(s: OrchestratorState) {
        var turn = list.lastOrNull() ?: return
        if (s.sources.isNotEmpty()) turn = turn.copy(sources = s.sources)
        if (s.sourceKind != SourceKind.NONE) turn = turn.copy(sourceKind = s.sourceKind)
        if (s.lastVerdict != null) turn = turn.copy(verdict = s.lastVerdict)
        if (s.viva != null) turn = turn.copy(viva = s.viva)
        replace(turn)
    }

    private fun replace(turn: Turn) {
        list[list.lastIndex] = turn
    }

    /** The current turn is over. Unfinished speech means the learner barged in. */
    private fun closeCurrent(p: OrchestratorState) {
        val current = list.lastOrNull() ?: return
        val busy = p.voiceState == VoiceState.SPEAKING || p.voiceState == VoiceState.THINKING
        if (busy && !current.ended && current.hasContent) replace(current.copy(interrupted = true))
    }

    /** Rule 6: once, at the first sentence boundary or at the end of the stream. */
    private fun decideLayout(notes: MutableList<TurnNote>) {
        val turn = list.lastOrNull() ?: return
        if (!turn.isAnswerCard || turn.response.isBlank()) return
        if (turn.layout == null) {
            val decision = AnswerParser.decideLayout(turn.response, turn.question, streamDone = turn.ended || turn.interrupted)
                ?: return
            replace(turn.copy(layout = decision))
            if (decision is LayoutDecision.Plain) notes += TurnNote.Plain(decision.reason)
        }
        val now = list.last()
        if (now.ended && !now.interrupted && !built.contains(now.id)) {
            built += now.id
            val view = TurnView.of(now)
            notes += TurnNote.Built(
                keyFact = view.sections?.keyFact != null,
                check = view.checkShown,
                source = now.sourceKind,
            )
        }
    }

    private val built = HashSet<Long>()

    companion object {
        /** The history is short on purpose: older turns invite follow-ups the context no longer has. */
        const val MAX_TURNS = 20
    }
}
