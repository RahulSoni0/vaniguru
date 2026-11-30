package com.vaniguru.app.domain

import com.vaniguru.app.data.ncert.QueryNormalizer
import java.util.Locale

/** How a new question relates to the session so far (docs/REVAMP_SPEC.md §0.6.2). */
enum class ChainRelation {
    /** The chain is empty, or the turn is not a chain turn (small talk, viva, a check reply…). */
    NONE,

    /** "Iski unit kya hai?": an opener or a pointer word ([IntentRouter.isFollowUp]). */
    FOLLOW_UP,

    /** Shares a content term with the thread, or lands on the thread's chapter or curated topic. */
    SAME_THREAD,

    /** Anything else: no chain context at all, so the prompt is exactly today's. */
    NEW_TOPIC;

    /** The value of `chain.relation kind=`. */
    val marker: String get() = name.lowercase(Locale.ROOT)

    /** True when the answer carries chain context and its card shows the link line. */
    val linked: Boolean get() = this == FOLLOW_UP || this == SAME_THREAD
}

/**
 * The earlier conversation a prompt carries (docs/REVAMP_SPEC.md §0.6.3): the thread's label and
 * its last one or two exchanges, oldest first. [PromptBuilder] clips and budgets it.
 */
data class ChainContext(val threadLabel: String?, val exchanges: List<Exchange>)

/**
 * One answered learner question of the session.
 *
 * @param answer the answer as spoken (after `MetaSentenceFilter`).
 * @param chapterKey `"<book>:<chapter>"` of the top passage when the answer used passages, or
 *   the curated topic id; null for a general-knowledge answer.
 * @param threadId the thread the turn belongs to; null for the calculator, which never joins one.
 */
data class ChainTurn(
    val question: String,
    val answer: String,
    val sourceKind: SourceKind,
    val chapterKey: String?,
    val threadId: Int?,
    val relation: ChainRelation,
    /** Class and subject of [chapterKey]'s chapter (docs/REVAMP_SPEC.md §00.4.2): "Science" exists in classes 7–10. */
    val grade: Int? = null,
    val subject: String? = null,
)

/**
 * The current topic of the session.
 *
 * @param label the curated topic title, else the top passage's chapter title, else null.
 * @param keys content terms of the thread's questions, at most [SessionChain.MAX_KEYS].
 * @param anchor the thread's first question, clipped to [SessionChain.MAX_ANCHOR_CHARS].
 */
data class TopicThread(
    val id: Int,
    val label: String?,
    val keys: List<String>,
    val chapterKey: String?,
    val anchor: String,
    val grade: Int? = null,
    val subject: String? = null,
)

/**
 * The chapter the session's thread is on (docs/REVAMP_SPEC.md §00.4.2), offered first by the viva
 * intake. [book] and [chapter] are set for a passage-backed thread; a curated thread has only its
 * topic id in [curatedTopicId] and is resolved to a chapter by the orchestrator.
 */
data class ChapterHint(
    val grade: Int?,
    val subject: String?,
    val book: String?,
    val chapter: Int?,
    val label: String?,
    val curatedTopicId: String? = null,
)

/**
 * The connected conversation of one session (docs/REVAMP_SPEC.md §0.6): every answered turn (up
 * to [MAX_TURNS]) and the topic thread they belong to. RAM only, owned by [VoiceOrchestrator],
 * cleared with the session. How a question relates to it is decided by fixed rules, never by a
 * model call, so an unrelated question can never pick up the earlier topic.
 *
 * Pure Kotlin; call it from the orchestrator's thread.
 */
class SessionChain(private val followUpExchanges: Int = CHAIN_FOLLOW_UP_EXCHANGES) {

    private val list = ArrayList<ChainTurn>()
    private var nextThreadId = 1

    /** Answered turns of the session, oldest first. */
    val turns: List<ChainTurn> get() = list.toList()

    var thread: TopicThread? = null
        private set

    val isEmpty: Boolean get() = list.isEmpty()

    /**
     * The relation of [transcript] to the chain, before retrieval (§0.6.2). [chainTurn] is false
     * for anything that is not answered as a question (small talk, live information, a vague
     * request, viva, a check reply): those are always [ChainRelation.NONE].
     */
    fun relate(transcript: String, chainTurn: Boolean = true): ChainRelation {
        val current = thread
        if (!chainTurn || list.isEmpty() || current == null) return ChainRelation.NONE
        if (IntentRouter.isFollowUp(transcript)) return ChainRelation.FOLLOW_UP
        if (sharesTerm(keysOf(transcript), current.keys)) return ChainRelation.SAME_THREAD
        return ChainRelation.NEW_TOPIC
    }

    /**
     * After retrieval, before the prompt (§0.6.2): a question that names nothing of the thread but
     * lands on its chapter (or its curated topic) is on the same thread after all.
     */
    fun refine(relation: ChainRelation, chapterKey: String?): ChainRelation {
        val key = thread?.chapterKey
        return if (relation == ChainRelation.NEW_TOPIC && chapterKey != null && key != null && chapterKey == key) {
            ChainRelation.SAME_THREAD
        } else {
            relation
        }
    }

    /**
     * The search text of a follow-up (§0.6.2): `"<label> <anchor> <transcript>"`, at most
     * [MAX_SEARCH_CHARS], so "Aur yeh kahan hota hai?" two hops after "Photosynthesis kya hai?"
     * still searches photosynthesis. [transcript] alone when there is no thread.
     */
    fun searchTextFor(transcript: String): String {
        val current = thread ?: return transcript
        val words = transcript.trim()
        val prefix = listOfNotNull(current.label?.trim()?.ifEmpty { null }, current.anchor.ifEmpty { null })
            .joinToString(" ")
        if (prefix.isEmpty()) return words
        val room = MAX_SEARCH_CHARS - words.length - 1
        if (room <= 0) return TextShaping.clip(words, MAX_SEARCH_CHARS)
        val fitted = TextShaping.clip(prefix, room)
        return if (fitted.isEmpty()) words else "$fitted $words"
    }

    /** The exchanges a prompt carries for [relation] (§0.6.2): 2 for a follow-up, 1 on the thread, else none. */
    fun contextFor(relation: ChainRelation): ChainContext? {
        val current = thread ?: return null
        val count = when (relation) {
            ChainRelation.FOLLOW_UP -> followUpExchanges
            ChainRelation.SAME_THREAD -> 1
            ChainRelation.NONE, ChainRelation.NEW_TOPIC -> return null
        }
        val exchanges = list.filter { it.threadId == current.id }
            .takeLast(count)
            .mapNotNull { turn ->
                val fact = keyFact(turn.answer)
                if (turn.question.isBlank() || fact.isBlank()) null else Exchange(turn.question.trim(), fact)
            }
        if (exchanges.isEmpty()) return null
        return ChainContext(current.label, exchanges)
    }

    /**
     * An answered turn. On [ChainRelation.NONE] and [ChainRelation.NEW_TOPIC] a new thread starts
     * from it; on a follow-up or the same thread the thread is kept and its keys grow. With
     * [joinsThread] false (the calculator) the turn is kept but the thread is untouched.
     *
     * @param label what this turn would call its thread (curated title or chapter title).
     */
    fun record(
        question: String,
        answer: String,
        sourceKind: SourceKind,
        relation: ChainRelation,
        label: String? = null,
        chapterKey: String? = null,
        joinsThread: Boolean = true,
        grade: Int? = null,
        subject: String? = null,
    ) {
        val q = question.trim()
        val a = answer.trim()
        if (q.isEmpty() || a.isEmpty()) return
        var threadId: Int? = null
        if (joinsThread) {
            val current = thread
            val cleanLabel = label?.trim()?.ifEmpty { null }
            thread = if (current == null || !relation.linked) {
                TopicThread(
                    id = nextThreadId++,
                    label = cleanLabel,
                    keys = keysOf(q).take(MAX_KEYS),
                    chapterKey = chapterKey,
                    anchor = TextShaping.clip(q, MAX_ANCHOR_CHARS),
                    grade = grade,
                    subject = subject,
                )
            } else {
                val adopt = current.chapterKey == null && chapterKey != null
                current.copy(
                    label = current.label ?: cleanLabel,
                    keys = (current.keys + keysOf(q)).distinct().take(MAX_KEYS),
                    chapterKey = current.chapterKey ?: chapterKey,
                    grade = if (adopt) grade else current.grade,
                    subject = if (adopt) subject else current.subject,
                )
            }
            threadId = thread?.id
        }
        list += ChainTurn(q, a, sourceKind, chapterKey, threadId, relation, grade, subject)
        while (list.size > MAX_TURNS) list.removeAt(0)
    }

    /**
     * The chapter of the current thread, for the viva intake's offer (§00.4.2): a passage-backed
     * thread (`"<book>:<chapter>"` with its class and subject) or a curated one (its topic id).
     * Null when the thread has no chapter.
     */
    fun knownChapter(): ChapterHint? {
        val current = thread ?: return null
        val key = current.chapterKey ?: return null
        val colon = key.lastIndexOf(':')
        val number = if (colon > 0) key.substring(colon + 1).toIntOrNull() else null
        return if (number != null) {
            ChapterHint(current.grade, current.subject, key.substring(0, colon), number, current.label)
        } else {
            ChapterHint(current.grade, current.subject, null, null, current.label, curatedTopicId = key)
        }
    }

    /** Everything goes: the turns and the thread. */
    fun clear() {
        list.clear()
        thread = null
    }

    companion object {
        /** The same as the visible history (`TurnTracker.MAX_TURNS`). */
        const val MAX_TURNS = 20
        const val MAX_KEYS = 12
        const val MAX_ANCHOR_CHARS = 80
        const val MAX_SEARCH_CHARS = 200

        /**
         * Exchanges a follow-up carries. One constant, so the phone speed gate (§0.6.3: median
         * first word ≤ 3.8 s on the Galaxy S9+) can drop it to 1 if it fails.
         */
        const val CHAIN_FOLLOW_UP_EXCHANGES = 2

        private const val MIN_TERM_LENGTH = 3

        /**
         * Words too general to tie two questions together ("law" would join Ohm's law and
         * Newton's laws; "unit" any two measurements).
         */
        private val GENERIC = setOf(
            "law", "laws", "unit", "units", "formula", "definition", "meaning", "example", "examples",
            "type", "types", "kind", "kinds", "difference", "use", "uses", "part", "parts", "class",
            "chapter", "lesson", "question", "answer", "first", "second", "third", "name", "names",
            "how", "what", "why", "which", "who", "when", "where", "explain",
        )

        /** Content terms of [text]: the pack's normaliser after stop-words and glossary expansion. */
        fun keysOf(text: String): List<String> =
            QueryNormalizer.normalize(text).terms
                .flatMap { it.words }
                .filter { it.length >= MIN_TERM_LENGTH && it !in GENERIC }
                .distinct()

        private fun sharesTerm(a: List<String>, b: List<String>): Boolean = a.any { it in b }

        /**
         * The key-fact sentence of an earlier answer (§0.6.3): its first sentence, or the second
         * when the first is a filler or link-back opener. Clipping is left to [PromptBuilder].
         */
        fun keyFact(answer: String): String {
            val sentences = TextShaping.sentences(answer)
            val first = sentences.firstOrNull() ?: return ""
            val lower = first.replace(Regex("\\s+"), " ").trim().lowercase(Locale.ROOT)
            val opener = Openers.isLinkBack(lower) || Openers.FILLER.any { Openers.startsWith(lower, it) }
            return if (opener && sentences.size > 1) sentences[1] else first
        }
    }
}
