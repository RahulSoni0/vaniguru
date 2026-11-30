package com.vaniguru.app.data.ncert

import kotlin.math.ln

/**
 * One decoded `matchinfo(chunks_fts, 'pcnalx')` blob (docs/KRD.md §10.2). Pure Kotlin.
 *
 * SQLite returns matchinfo as an array of unsigned 32-bit integers in the byte order of the
 * machine, which is little-endian on every Android ABI (arm, arm64, x86, x86_64). For the format
 * string `pcnalx`, with `P` phrases in the MATCH expression and `C` user columns in the FTS
 * table, the integers are, in this order:
 *
 * | index                     | letter | meaning                                                    |
 * | :------------------------ | :----- | :--------------------------------------------------------- |
 * | `0`                       | `p`    | `P`, number of matchable phrases in the query              |
 * | `1`                       | `c`    | `C`, number of columns (3: text, chapter_title, subject)   |
 * | `2`                       | `n`    | number of rows in the FTS table                            |
 * | `3 … 3+C-1`               | `a`    | per column: average number of tokens in that column        |
 * | `3+C … 3+2C-1`            | `l`    | per column: number of tokens in that column of this row    |
 * | `3+2C + 3·(c + p·C) + 0`  | `x`    | hits of phrase `p` in column `c` of this row               |
 * | `3+2C + 3·(c + p·C) + 1`  | `x`    | hits of phrase `p` in column `c` over all rows             |
 * | `3+2C + 3·(c + p·C) + 2`  | `x`    | number of rows where phrase `p` occurs in column `c`       |
 *
 * So a blob is exactly `4 · (3 + 2C + 3·C·P)` bytes. Phrases are numbered left to right as they
 * appear in the MATCH expression; a quoted string is one phrase however many words it holds.
 */
class MatchInfo private constructor(
    val phraseCount: Int,
    val columnCount: Int,
    val rowCount: Long,
    /** Everything after `n`: `a`, then `l`, then `x`. */
    private val values: IntArray,
) {
    /** `a`: average number of tokens in [column] over the whole table. */
    fun averageLength(column: Int): Int = values[column]

    /** `l`: number of tokens in [column] of this row. */
    fun length(column: Int): Int = values[columnCount + column]

    /** `x[0]`: how often [phrase] occurs in [column] of this row. */
    fun hitsInRow(phrase: Int, column: Int): Int = values[hitOffset(phrase, column)]

    /** `x[1]`: how often [phrase] occurs in [column] over all rows. */
    fun hitsInAllRows(phrase: Int, column: Int): Int = values[hitOffset(phrase, column) + 1]

    /** `x[2]`: number of rows whose [column] holds [phrase] at least once. */
    fun rowsWithHits(phrase: Int, column: Int): Int = values[hitOffset(phrase, column) + 2]

    private fun hitOffset(phrase: Int, column: Int): Int {
        require(phrase in 0 until phraseCount && column in 0 until columnCount) {
            "phrase $phrase / column $column outside $phraseCount x $columnCount"
        }
        return 2 * columnCount + 3 * (column + phrase * columnCount)
    }

    companion object {
        /** The matchinfo format string this class decodes. */
        const val FORMAT = "pcnalx"

        private const val INT_BYTES = 4
        private const val HEADER_INTS = 3
        private const val MAX_PHRASES = 4096
        private const val MAX_COLUMNS = 64

        /** @return null when [blob] is not a well-formed `pcnalx` blob. Never throws. */
        fun parse(blob: ByteArray?): MatchInfo? {
            if (blob == null || blob.size < HEADER_INTS * INT_BYTES || blob.size % INT_BYTES != 0) return null
            val phrases = intAt(blob, 0)
            val columns = intAt(blob, 1)
            if (phrases !in 0..MAX_PHRASES || columns !in 1..MAX_COLUMNS) return null
            val valueCount = 2 * columns + 3 * columns * phrases
            if (blob.size != (HEADER_INTS + valueCount) * INT_BYTES) return null
            val rows = unsignedAt(blob, 2)
            val values = IntArray(valueCount) { intAt(blob, HEADER_INTS + it) }
            return MatchInfo(phrases, columns, rows, values)
        }

        private fun unsignedAt(blob: ByteArray, index: Int): Long {
            val at = index * INT_BYTES
            return (blob[at].toLong() and 0xFF) or
                ((blob[at + 1].toLong() and 0xFF) shl 8) or
                ((blob[at + 2].toLong() and 0xFF) shl 16) or
                ((blob[at + 3].toLong() and 0xFF) shl 24)
        }

        /** Counts are unsigned in SQLite; anything past Int.MAX_VALUE is clamped, not negative. */
        private fun intAt(blob: ByteArray, index: Int): Int =
            unsignedAt(blob, index).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
}

/**
 * Which matchinfo phrase belongs to which term of the question.
 *
 * @param terms for each term, the phrase numbers of its spellings ("cell", "cells") and
 *   alternatives ("money", "currency"). Their hits are added up: they are one concept.
 * @param bigrams phrases that only exist to detect two neighbouring terms occurring together.
 */
class PhraseLayout(val terms: List<IntArray>, val bigrams: List<Bigram> = emptyList()) {

    /** [phrase] is the quoted two-term phrase; [first] and [second] index into [terms]. */
    class Bigram(val phrase: Int, val first: Int, val second: Int)

    /** Number of phrases the MATCH expression must report in `p`. */
    val phraseCount: Int get() = terms.sumOf { it.size } + bigrams.size
}

/** What the whole table says about each term: the same for every row of one search. */
class CorpusStats(val rowCount: Long, val documentFrequency: LongArray, val idf: DoubleArray)

/**
 * @param rank ordering score, higher is better: BM25 plus phrase bonus, times the boosts.
 * @param coverage how much of the question this chunk covers, 0..1 (see [Bm25.score]).
 * @param strength how firmly the covered terms are expressed, 0..1 (see [Bm25.score]).
 * @param matchedTerms number of terms of the question found in this chunk.
 */
data class DocScore(
    val rank: Double,
    val bm25: Double,
    val coverage: Double,
    val strength: Double,
    val matchedTerms: Int,
)

/**
 * BM25 over the three columns of `chunks_fts`, computed from [MatchInfo] alone. Pure Kotlin.
 *
 * For one term `t` (all its spellings together) and one chunk:
 *
 * ```
 * tf'(t)  = Σ over columns c of  W[c] · hits(t, c) / (1 − B[c] + B[c] · length[c] / average[c])
 * sat(t)  = tf'(t) / (tf'(t) + K1)                         0 ≤ sat < 1
 * df(t)   = min(N, Σ over spellings and columns of rowsWithHits)
 * idf(t)  = ln(1 + (N − df + 0.5) / (df + 0.5))            always positive
 * bm25    = Σ over terms of  idf(t) · sat(t) · (K1 + 1)
 * ```
 *
 * `W` weights the chapter title above the body ([COLUMN_WEIGHT]); `B` is the usual length
 * normalisation, gentler for the body because chunks are cut to a similar size ([COLUMN_B]).
 *
 * On top of that:
 * - **Phrase bonus**: `PHRASE_BONUS · min(idf(a), idf(b))` for every pair of neighbouring terms
 *   of the question that occurs as a phrase in the chunk ("speed of sound", "chemical reaction").
 * - **Grade boost**: ×[GRADE_BOOST] for the hinted class, ×[NEAR_GRADE_BOOST] one class away.
 * - **Subject boost**: ×[SUBJECT_BOOST] when the chunk's subject is the one the learner named.
 */
object Bm25 {
    const val K1 = 1.2

    const val TEXT_COLUMN = 0
    const val TITLE_COLUMN = 1
    const val SUBJECT_COLUMN = 2

    /** Per column of `chunks_fts(text, chapter_title, subject)`. Further columns count nothing. */
    private val COLUMN_WEIGHT = doubleArrayOf(1.0, 3.0, 0.5)
    private val COLUMN_B = doubleArrayOf(0.5, 0.75, 0.0)

    const val PHRASE_BONUS = 0.3
    const val GRADE_BOOST = 1.25
    const val NEAR_GRADE_BOOST = 1.1
    const val SUBJECT_BOOST = 1.15

    /** A term the pack does not contain at all weighs this much in the coverage denominator. */
    const val ABSENT_TERM_WEIGHT = 0.5

    fun columnWeight(column: Int): Double = COLUMN_WEIGHT.getOrElse(column) { 0.0 }

    fun columnB(column: Int): Double = COLUMN_B.getOrElse(column) { 0.0 }

    fun idf(rowCount: Long, documentFrequency: Long): Double {
        val df = documentFrequency.coerceAtLeast(0L)
        val n = rowCount.coerceAtLeast(df)
        return ln(1.0 + (n - df + 0.5) / (df + 0.5))
    }

    /**
     * Table-wide numbers for each term. They sit in every row's blob, so any one [info] of the
     * search will do.
     *
     * @return null when [info] does not belong to a query with this [layout].
     */
    fun corpus(info: MatchInfo, layout: PhraseLayout): CorpusStats? {
        if (info.phraseCount != layout.phraseCount) return null
        val df = LongArray(layout.terms.size)
        val idf = DoubleArray(layout.terms.size)
        for ((t, phrases) in layout.terms.withIndex()) {
            var rows = 0L
            for (phrase in phrases) {
                for (column in 0 until info.columnCount) rows += info.rowsWithHits(phrase, column)
            }
            df[t] = rows.coerceAtMost(info.rowCount.coerceAtLeast(0L))
            idf[t] = idf(info.rowCount, df[t])
        }
        return CorpusStats(info.rowCount, df, idf)
    }

    /**
     * Scores the chunk [info] was computed for.
     *
     * Besides the ranking score this reports the two numbers [Relevance] decides on:
     * - `coverage` = matched terms / terms of the question, where a term the pack does not
     *   contain anywhere counts [ABSENT_TERM_WEIGHT] instead of 1 in the denominator: a leftover
     *   Hinglish word ("bhaiya") should cost less than a real word the chunk lacks.
     * - `strength` = the idf-weighted mean of `sat(t)` over the matched terms. One mention in
     *   an average chunk gives 0.45, two 0.63, three 0.71; a chapter-title hit alone 0.59–0.85.
     *
     * @param grade class of the chunk; [gradeHint] the class the learner mentioned, if any.
     * @param subjectMatches true when the chunk's subject is one the learner named.
     */
    fun score(
        info: MatchInfo,
        layout: PhraseLayout,
        corpus: CorpusStats,
        grade: Int = 0,
        gradeHint: Int? = null,
        subjectMatches: Boolean = false,
    ): DocScore {
        if (info.phraseCount != layout.phraseCount || corpus.idf.size != layout.terms.size) return NO_MATCH

        var bm25 = 0.0
        var matched = 0
        var matchedIdf = 0.0
        var weightedSaturation = 0.0
        var coverageDenominator = 0.0
        for ((t, phrases) in layout.terms.withIndex()) {
            coverageDenominator += if (corpus.documentFrequency[t] > 0L) 1.0 else ABSENT_TERM_WEIGHT
            val tf = weightedTermFrequency(info, phrases)
            if (tf <= 0.0) continue
            val saturation = tf / (tf + K1)
            val idf = corpus.idf[t]
            bm25 += idf * saturation * (K1 + 1.0)
            matched++
            matchedIdf += idf
            weightedSaturation += idf * saturation
        }
        if (matched == 0) return NO_MATCH

        var bonus = 0.0
        for (bigram in layout.bigrams) {
            if (occursInRow(info, bigram.phrase)) {
                bonus += PHRASE_BONUS * minOf(corpus.idf[bigram.first], corpus.idf[bigram.second])
            }
        }

        val boost = gradeBoost(grade, gradeHint) * (if (subjectMatches) SUBJECT_BOOST else 1.0)
        return DocScore(
            rank = (bm25 + bonus) * boost,
            bm25 = bm25,
            coverage = if (coverageDenominator > 0.0) matched / coverageDenominator else 0.0,
            strength = if (matchedIdf > 0.0) weightedSaturation / matchedIdf else 0.0,
            matchedTerms = matched,
        )
    }

    fun gradeBoost(grade: Int, gradeHint: Int?): Double = when {
        gradeHint == null -> 1.0
        grade == gradeHint -> GRADE_BOOST
        grade == gradeHint - 1 || grade == gradeHint + 1 -> NEAR_GRADE_BOOST
        else -> 1.0
    }

    private fun weightedTermFrequency(info: MatchInfo, phrases: IntArray): Double {
        var tf = 0.0
        for (column in 0 until info.columnCount) {
            val weight = columnWeight(column)
            if (weight == 0.0) continue
            var hits = 0L
            for (phrase in phrases) hits += info.hitsInRow(phrase, column)
            if (hits == 0L) continue
            val average = info.averageLength(column)
            val b = columnB(column)
            val norm = if (average > 0) 1.0 - b + b * info.length(column) / average else 1.0
            tf += weight * hits / norm
        }
        return tf
    }

    private fun occursInRow(info: MatchInfo, phrase: Int): Boolean =
        (0 until info.columnCount).any { info.hitsInRow(phrase, it) > 0 }

    private val NO_MATCH = DocScore(rank = 0.0, bm25 = 0.0, coverage = 0.0, strength = 0.0, matchedTerms = 0)
}

/**
 * The relevance threshold: which scored chunks are worth showing to the model at all.
 *
 * Among 100,000 chunks almost any word matches somewhere, so "something matched" proves nothing.
 * A chunk is kept only when it covers enough of the question **and** says enough about what it
 * covers ([DocScore.coverage] and [DocScore.strength], defined at [Bm25.score]):
 *
 * ```
 * coverage ≥ 0.5
 * strength ≥ (0.40 if three or more terms matched, else 0.50) + 0.30 · (1 − coverage)
 * ```
 *
 * Read as:
 * - A lone matching term must be mentioned twice or stand in the chapter title; one stray
 *   mention (strength 0.45) is not a passage about it. So "tumhara naam kya hai", whatever
 *   survives its stop-words, finds nothing.
 * - Three terms of the question meeting in one chunk are convincing even at one mention each.
 * - The less of the question a chunk covers, the firmer it has to be about the rest: at half
 *   coverage it needs three mentions or a title hit (0.65), below half it is rejected outright.
 *
 * Finally the list is cut where rank falls under [RELATIVE_FLOOR] of the best chunk, so a
 * strong passage is not diluted by two weak ones.
 *
 * Questions that need today's world ("aaj ka cricket score kya hai") never get this far:
 * [ScopeGuard] turns them away from their words alone, because a statistics chapter can
 * honestly contain both "cricket" and "score".
 */
object Relevance {
    const val MIN_COVERAGE = 0.6
    const val MIN_STRENGTH = 0.5
    const val MIN_STRENGTH_MANY_TERMS = 0.4
    const val MANY_TERMS = 3
    const val PARTIAL_COVERAGE_PENALTY = 0.3
    const val RELATIVE_FLOOR = 0.4

    private const val EPSILON = 1e-9

    /** The strength a chunk needs, given how many terms it matched and its coverage. */
    fun requiredStrength(matchedTerms: Int, coverage: Double): Double {
        val base = if (matchedTerms >= MANY_TERMS) MIN_STRENGTH_MANY_TERMS else MIN_STRENGTH
        return base + PARTIAL_COVERAGE_PENALTY * (1.0 - coverage.coerceIn(0.0, 1.0))
    }

    fun isRelevant(score: DocScore): Boolean =
        score.matchedTerms > 0 &&
            score.coverage + EPSILON >= MIN_COVERAGE &&
            score.strength + EPSILON >= requiredStrength(score.matchedTerms, score.coverage)

    /**
     * The relevant items of [candidates], best first, at most [limit]; empty when none passes.
     * Ties keep the order of [candidates], so the result is deterministic.
     */
    fun <T> select(candidates: List<T>, limit: Int, score: (T) -> DocScore): List<T> {
        if (limit <= 0) return emptyList()
        val relevant = candidates.map { it to score(it) }
            .filter { isRelevant(it.second) }
            .sortedByDescending { it.second.rank }
        val best = relevant.firstOrNull()?.second?.rank ?: return emptyList()
        return relevant.asSequence()
            .filter { it.second.rank + EPSILON >= best * RELATIVE_FLOOR }
            .take(limit)
            .map { it.first }
            .toList()
    }
}
