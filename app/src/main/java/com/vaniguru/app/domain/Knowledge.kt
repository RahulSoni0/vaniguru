package com.vaniguru.app.domain

/**
 * CONTRACT FILE — owned by the foundation. Do not change signatures.
 * Pure Kotlin: no Android imports allowed in this file.
 *
 * The NCERT class 6-12 content pack (docs/KRD.md §10.2): a prebuilt SQLite FTS4 file pushed to
 * files/ncert/ncert_pack.db. Implemented by data/ncert/NcertPackStore; faked in unit tests.
 */

/** One retrieved chunk of textbook text. */
data class Passage(
    val text: String,
    val grade: Int,
    val subject: String,
    val book: String,
    val chapter: Int,
    val chapterTitle: String,
    /** "en" or "hi". */
    val language: String,
    /** Relevance, higher is better. Only comparable within one search. */
    val score: Double,
) {
    /** Short human-readable source line, e.g. "NCERT Class 9 Science · Ch 11 Sound". */
    val citation: String
        get() = buildString {
            append("NCERT Class ").append(grade).append(' ').append(subject)
            append(" · Ch ").append(chapter)
            if (chapterTitle.isNotBlank()) append(' ').append(chapterTitle)
        }
}

data class KnowledgeStats(
    /** False when no pack file is on the device or it could not be opened. */
    val available: Boolean,
    val books: Int = 0,
    val chapters: Int = 0,
    val chunks: Int = 0,
)

interface KnowledgeRepository {
    /** Opens the pack on first use, off the main thread. Never throws. */
    suspend fun stats(): KnowledgeStats

    /**
     * Best passages for free-form speech in any supported language, best first.
     * Returns an empty list when the pack is absent, the query has no usable terms, or nothing
     * is relevant enough to be worth showing to the model. Never throws.
     *
     * @param gradeHint class number the learner mentioned ("Class 9 ..."), used as a boost.
     */
    suspend fun search(query: String, gradeHint: Int? = null, limit: Int = 3): List<Passage>
}

/** Used when no pack is installed and as the default in tests. */
object EmptyKnowledgeRepository : KnowledgeRepository {
    override suspend fun stats(): KnowledgeStats = KnowledgeStats(available = false)
    override suspend fun search(query: String, gradeHint: Int?, limit: Int): List<Passage> = emptyList()
}
