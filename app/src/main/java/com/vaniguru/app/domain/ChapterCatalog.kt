package com.vaniguru.app.domain

/**
 * One chapter of the NCERT pack on the device (docs/REVAMP_SPEC.md §00.4.4), as the viva intake
 * lists it. Only chapters with text are in the pack, so every [ChapterRef] can be examined.
 *
 * @param firstId the lowest chunk id of the chapter; [lastId] the highest. The pack keeps a
 *   chapter's chunks contiguous, so its text is read by this id range.
 * @param chunks how many chunks the chapter has.
 */
data class ChapterRef(
    val grade: Int,
    val subject: String,
    val book: String,
    val chapter: Int,
    val title: String,
    val language: String,
    val firstId: Long,
    val lastId: Long,
    val chunks: Int,
) {
    /** The option id of the intake's chapter list: `chapter:10|Science|Science|11` (§00.10.4). */
    val optionId: String get() = "chapter:$grade|$subject|$book|$chapter"

    /** The title as shown, or null when it is only the builder's fallback "Chapter <n>". */
    val realTitle: String?
        get() = title.trim().takeUnless { it.isEmpty() || FALLBACK_TITLE.matches(it) }

    /** "Class 10 Science, Electricity": what the offer and the viva intro call it. */
    val spokenName: String get() = "Class $grade $subject, ${realTitle ?: "Chapter $chapter"}"

    /** The citation of a passage from this chapter: "NCERT Class 10 Science · Ch 11 Electricity". */
    val citation: String
        get() = buildString {
            append("NCERT Class ").append(grade).append(' ').append(subject).append(" · Ch ").append(chapter)
            realTitle?.let { append(' ').append(it) }
        }

    private companion object {
        val FALLBACK_TITLE = Regex("(?i)chapter\\s*\\d+")
    }
}

/**
 * The chapters of the NCERT pack (docs/REVAMP_SPEC.md §00.4.4). Implemented by
 * `data/ncert/NcertPackStore`, which owns the open database; [EmptyChapterCatalog] when there is
 * no pack. Never throws: a failure is an empty list.
 */
interface ChapterCatalog {
    /** Every chapter with text, ordered by class, subject, book and chapter. Cached after the first call. */
    suspend fun chapters(): List<ChapterRef>

    /** The chunks of [ref] in book order, at most [max], each as a [Passage] of that chapter. */
    suspend fun chapterPassages(ref: ChapterRef, max: Int = MAX_CHAPTER_CHUNKS): List<Passage>

    /**
     * True when the pack carries precomputed viva items at all (`meta.viva_items` > 0). Then a
     * chapter without items gets the honest fallback instead of a model-written viva
     * (docs/VIVA_SPEC.md §5.4); an older pack keeps the generated viva.
     */
    suspend fun hasVivaItems(): Boolean = false

    /** docs/VIVA_SPEC.md §9.1: the chapter's precomputed viva items (pack `viva_items`). */
    suspend fun vivaItems(ref: ChapterRef): List<com.vaniguru.app.domain.viva.VivaItem> = emptyList()

    /** docs/LESSON_SPEC.md §10.1: the chapter's lesson plan (pack `lesson_segments`), or null. */
    suspend fun lessonPlan(ref: ChapterRef): com.vaniguru.app.domain.lesson.LessonPlan? = null

    /** docs/VOICE_PLAN.md A5: precomputed answers whose question key is near [questionKey]. */
    suspend fun cachedAnswers(questionKey: Set<String>): List<CachedAnswer> = emptyList()

    companion object {
        const val MAX_CHAPTER_CHUNKS = 400
    }
}

/**
 * One precomputed answer (pack table `answer_cache`, PM ruling V-4): an NCERT question and its
 * grounded spoken answer, with the sentence that supports it.
 */
data class CachedAnswer(
    val id: Long,
    val grade: Int,
    val subject: String,
    val book: String,
    val chapter: Int,
    val chapterTitle: String,
    val language: String,
    val kind: String,
    val question: String,
    val questionKey: String,
    val answer: String,
    val support: String,
    val supportChunk: Long?,
    val itemId: Long?,
) {
    /** The source chip (from `support_chunk`'s chapter). */
    val citation: String
        get() = buildString {
            append("NCERT Class ").append(grade).append(' ').append(subject).append(" · Ch ").append(chapter)
            if (chapterTitle.isNotBlank()) append(' ').append(chapterTitle)
        }
}

/** No pack installed: no chapters. */
object EmptyChapterCatalog : ChapterCatalog {
    override suspend fun chapters(): List<ChapterRef> = emptyList()
    override suspend fun chapterPassages(ref: ChapterRef, max: Int): List<Passage> = emptyList()
}

/**
 * The single passage a generated viva is written from (§00.4.5): the opening sentences of up to
 * five chunks spread evenly across the chapter, at most [MAX_CHARS], so the questions cover the
 * whole chapter while the prompt still carries one passage (`MAX_PROMPT_PASSAGES = 1`).
 */
object ChapterDigest {
    const val MAX_CHARS = 1_000
    const val PIECES = 5

    /**
     * @param attempt 0 for the first digest; 1 picks chunks between the first attempt's (the retry
     *   of §00.4.5 asks from different parts of the text).
     */
    fun build(ref: ChapterRef, chunks: List<Passage>, attempt: Int = 0): Passage? {
        val usable = chunks.filter { isProse(it.text) }.ifEmpty { chunks }
        if (usable.isEmpty()) return null
        val picked = pick(usable.size, PIECES, attempt).map { usable[it] }
        val perPiece = MAX_CHARS / picked.size.coerceAtLeast(1)
        val text = buildString {
            for (chunk in picked) {
                val piece = TextShaping.extract(chunk.text, maxSentences = 2, softChars = perPiece - 20, hardChars = perPiece - 10)
                if (piece.isEmpty()) continue
                if (length + piece.length + 1 > MAX_CHARS) break
                if (isNotEmpty()) append(' ')
                append(piece)
            }
        }
        if (text.isBlank()) return null
        val first = chunks.first()
        return Passage(
            text = text,
            grade = ref.grade,
            subject = ref.subject,
            book = ref.book,
            chapter = ref.chapter,
            chapterTitle = ref.realTitle.orEmpty(),
            language = first.language,
            score = 0.0,
        )
    }

    /** [count] indices spread evenly over 0 until [size]; [attempt] 1 shifts them half a step. */
    internal fun pick(size: Int, count: Int, attempt: Int): List<Int> {
        if (size <= count) return (0 until size).toList()
        val step = size.toDouble() / count
        val offset = if (attempt % 2 == 0) 0.0 else step / 2
        return (0 until count).map { i -> ((i * step + offset).toInt()).coerceIn(0, size - 1) }.distinct()
    }

    /** Mostly words, not an exercise list or a table of numbers. */
    internal fun isProse(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.length < MIN_PROSE_CHARS) return false
        val letters = trimmed.count { it.isLetter() }
        val digits = trimmed.count { it.isDigit() }
        if (letters == 0 || digits * 4 > letters) return false
        val lower = trimmed.take(80).lowercase()
        return EXERCISE_STARTS.none { lower.startsWith(it) }
    }

    private const val MIN_PROSE_CHARS = 120
    private val EXERCISE_STARTS = listOf("exercise", "exercises", "questions", "what you have learnt", "activity")
}
