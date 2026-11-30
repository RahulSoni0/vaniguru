package com.vaniguru.app.ui.answer

import com.vaniguru.app.domain.AppMode
import com.vaniguru.app.engine.tts.SentenceChunker
import java.util.Locale

/** Why the card fell back to the plain layout (docs/REVAMP_SPEC.md §5.3 rule 5). */
enum class PlainReason { SINGLE, LONG, QUESTION, FILLER }

/**
 * The parts of a student answer the card draws (docs/REVAMP_SPEC.md §5.3).
 *
 * @param keyFact the first sentence in `headlineSmall`, or null for the plain layout.
 * @param explanation the remaining sentences in display order, without the check question.
 * @param plainReason why [keyFact] is null; null when there is a key fact, or for a teacher answer.
 */
data class AnswerSections(
    val keyFact: String?,
    val explanation: List<String>,
    val plainReason: PlainReason? = null,
) {
    /** Every sentence in display order: the key fact first, then the explanation. */
    val sentences: List<String> get() = listOfNotNull(keyFact) + explanation
}

/** A teacher answer (§5.3 rule 7): the analogy, then the numbered questions for the class. */
data class TeacherSections(val analogy: List<String>, val questions: List<String>)

/**
 * The card's layout, decided once (§5.3 rule 6, R12): at the first sentence boundary while the
 * answer streams, or at the end of the stream if it never has a second sentence.
 */
sealed interface LayoutDecision {
    data object KeyFact : LayoutDecision
    data class Plain(val reason: PlainReason) : LayoutDecision
}

/**
 * Deterministic parsing of the answer text into card sections, with fallbacks so nothing depends
 * on the model following the shape (docs/REVAMP_SPEC.md §5.3). Pure Kotlin; no prompt changes.
 */
object AnswerParser {

    const val KEY_FACT_MIN = 8
    const val KEY_FACT_MAX = 160

    private val terminators = charArrayOf('.', '?', '!', '।', '॥')
    private const val CLOSERS = "\"')]}”’»"
    private val whitespace = Regex("\\s+")
    private val wordSplit = Regex("[^\\p{L}\\p{N}']+")

    /**
     * Openers a 2B model uses even when told not to (R12). A first sentence that starts with one
     * of these and shares no content word with the question is filler, not the key fact.
     * [U] The Hindi and Tamil entries need a native list (spec 8.5 item 15).
     */
    val FILLER_OPENERS: List<String> = com.vaniguru.app.domain.Openers.FILLER

    /**
     * Link-back openers of a chained answer (docs/REVAMP_SPEC.md §0.6.4): always filler, so the
     * card falls back to the plain layout instead of showing "Jaise humne abhi…" as the key fact.
     */
    val LINK_BACK_OPENERS: List<String> = com.vaniguru.app.domain.Openers.LINK_BACK

    /** Words too common to count as the question's content (any language, lower case). */
    private val stopWords = setOf(
        "kya", "hai", "hain", "kaise", "kyun", "kyon", "kaun", "kab", "kahan", "mein", "me", "ka", "ki", "ke",
        "ko", "se", "aur", "ya", "batao", "bataiye", "samjhao", "samjhaiye", "class", "what", "is", "are",
        "the", "how", "why", "does", "do", "of", "in", "and", "explain", "tell", "about", "please",
        "क्या", "है", "हैं", "कैसे", "क्यों", "में", "का", "की", "के", "को", "से", "और", "बताओ", "समझाओ",
    )

    /**
     * Display sentences, split with the same [SentenceChunker] TTS uses, with length cuts merged
     * back (§5.3 rule 2): a chunk that does not end in `. ? ! । ॥` was cut for length and is joined
     * to the next one, so a long question never shows half in the explanation.
     */
    fun sentences(text: String): List<String> = merge(chunks(text))

    /** The chunker's pieces, in order, including an unfinished last sentence. */
    private fun chunks(text: String): List<String> {
        val chunker = SentenceChunker()
        return chunker.append(text) + chunker.flush()
    }

    private fun merge(chunks: List<String>): List<String> {
        val out = ArrayList<String>(chunks.size)
        val pending = StringBuilder()
        for (chunk in chunks) {
            if (pending.isNotEmpty()) pending.append(' ')
            pending.append(chunk)
            if (endsSentence(chunk)) {
                out += pending.toString()
                pending.setLength(0)
            }
        }
        if (pending.isNotEmpty()) out += pending.toString()
        return out
    }

    /** True when [s] ends in sentence punctuation, ignoring closing quotes and brackets. */
    fun endsSentence(s: String): Boolean {
        val bare = s.trimEnd().trimEnd { it in CLOSERS }
        return bare.isNotEmpty() && bare.last() in terminators
    }

    private fun isQuestion(s: String): Boolean = s.trimEnd().trimEnd { it in CLOSERS }.endsWith("?")

    /** Whitespace-normalised, lower-case, for text matching (R11). */
    fun normalise(s: String): String = s.replace(whitespace, " ").trim().lowercase(Locale.ROOT)

    /**
     * Rule 4: why [first] cannot be the key fact, or null when it can. 8–160 characters, does not
     * end in "?", and is not a filler opener (R12).
     */
    fun keyFactReason(first: String, question: String): PlainReason? = when {
        first.length > KEY_FACT_MAX -> PlainReason.LONG
        // "Haan." or "Achha.": too short to state anything, so it is treated as an opener.
        first.length < KEY_FACT_MIN -> PlainReason.FILLER
        isQuestion(first) -> PlainReason.QUESTION
        isFiller(first, question) -> PlainReason.FILLER
        else -> null
    }

    /** A pleasantry opener that says nothing about the question (R12). */
    fun isFiller(sentence: String, question: String): Boolean {
        val lower = normalise(sentence)
        if (com.vaniguru.app.domain.Openers.isLinkBack(lower)) return true
        val opener = FILLER_OPENERS.any { phrase -> com.vaniguru.app.domain.Openers.startsWith(lower, phrase) }
        if (!opener) return false
        val content = contentWords(question)
        if (content.isEmpty()) return true
        val words = lower.split(wordSplit).toSet()
        return content.none { it in words }
    }

    private fun contentWords(question: String): Set<String> =
        normalise(question).split(wordSplit)
            .filter { it.length >= 3 && it !in stopWords && it.any(Char::isLetter) }
            .toSet()

    /**
     * The layout for [text] if it can be decided yet, else null (rule 6). It is decided at the
     * first sentence boundary, meaning a complete first sentence followed by more text; or, when
     * [streamDone], on whatever there is. Teacher answers never get key-fact styling.
     */
    fun decideLayout(text: String, question: String, streamDone: Boolean): LayoutDecision? {
        val all = sentences(text)
        val boundary = all.size >= 2 && endsSentence(all[0])
        if (!boundary && !streamDone) return null
        if (all.isEmpty()) return null
        if (all.size < 2) return LayoutDecision.Plain(keyFactReason(all[0], question) ?: PlainReason.SINGLE)
        val reason = keyFactReason(all[0], question)
        return if (reason == null) LayoutDecision.KeyFact else LayoutDecision.Plain(reason)
    }

    /** The spec's signature (§5.3): every rule applied to a finished answer. */
    fun split(text: String, checkQuestion: String?, mode: AppMode): AnswerSections =
        split(text, checkQuestion, mode, question = "", decided = null)

    /**
     * Splits [text] into a key fact and the explanation.
     *
     * Rule 3: when [checkQuestion] is set and the last sentence equals it, it is dropped (the check
     * block shows it). Rule 4/5: the first sentence becomes the key fact unless it fails the rule,
     * then everything is explanation. A [decided] layout (taken while streaming) wins over the
     * rule, so the card never jumps back from key-fact style (rule 6).
     */
    fun split(
        text: String,
        checkQuestion: String?,
        mode: AppMode,
        question: String,
        decided: LayoutDecision?,
    ): AnswerSections {
        val all = withoutCheck(sentences(text), checkQuestion)
        if (mode == AppMode.TEACHER) return AnswerSections(keyFact = null, explanation = all)
        if (all.isEmpty()) return AnswerSections(keyFact = null, explanation = emptyList(), plainReason = PlainReason.SINGLE)
        val decision = decided ?: if (all.size < 2) {
            LayoutDecision.Plain(PlainReason.SINGLE)
        } else {
            keyFactReason(all[0], question)?.let { LayoutDecision.Plain(it) } ?: LayoutDecision.KeyFact
        }
        return when (decision) {
            LayoutDecision.KeyFact -> AnswerSections(keyFact = all[0], explanation = all.drop(1))
            is LayoutDecision.Plain -> AnswerSections(keyFact = null, explanation = all, plainReason = decision.reason)
        }
    }

    /** Rule 3, comparing whitespace-normalised text. */
    fun withoutCheck(sentences: List<String>, checkQuestion: String?): List<String> {
        if (checkQuestion.isNullOrBlank() || sentences.isEmpty()) return sentences
        val check = normalise(checkQuestion)
        return if (normalise(sentences.last()) == check) sentences.dropLast(1) else sentences
    }

    /**
     * Rule 7: sentences ending in "?" are the questions for the class, the rest is the analogy.
     * With no question there is no list (R13). Numbering comes from the UI, never the model.
     */
    fun teacher(text: String): TeacherSections {
        val all = sentences(text)
        val (questions, analogy) = all.partition(::isQuestion)
        // The prompt introduces the class questions with "Class se poochiye:" (§00.3); the card
        // has its own "Ask the class" header, so the lead-in is not repeated on each question.
        return TeacherSections(analogy = analogy, questions = questions.map(::withoutLead))
    }

    private val TEACHER_LEADS: List<String> by lazy {
        com.vaniguru.app.domain.AppLanguage.entries.map { com.vaniguru.app.domain.SpokenStrings.of(it).askTheClassLead }
    }

    private fun withoutLead(question: String): String {
        val trimmed = question.trim()
        val lead = TEACHER_LEADS.firstOrNull { trimmed.startsWith(it, ignoreCase = true) } ?: return trimmed
        return trimmed.substring(lead.length).trim()
    }

    /**
     * The index of the displayed sentence that contains the chunk being spoken (R11), or null when
     * none does: then nothing is highlighted rather than a wrong line. Both sides are
     * whitespace-normalised; a sentence that is itself part of a longer chunk also matches.
     */
    fun highlightIndex(displayed: List<String>, chunk: String): Int? {
        val spoken = normalise(chunk)
        if (spoken.isEmpty()) return null
        val index = displayed.indexOfFirst { normalise(it).contains(spoken) }
        if (index >= 0) return index
        val partial = displayed.indexOfFirst { val s = normalise(it); s.length >= KEY_FACT_MIN && spoken.contains(s) }
        return partial.takeIf { it >= 0 }
    }
}
