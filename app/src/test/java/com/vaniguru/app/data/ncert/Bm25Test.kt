package com.vaniguru.app.data.ncert

import com.vaniguru.app.data.ncert.MatchInfoBlob.Hits
import com.vaniguru.app.data.ncert.MatchInfoBlob.phrase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every expected number in this file was worked out by hand (formulas in the comments), not by
 * running the code under test.
 */
class Bm25Test {

    private val delta = 1e-9

    // ---- MatchInfo: the blob layout -------------------------------------------------------

    @Test
    fun `a pcnalx blob is read as little-endian 32-bit integers in the documented order`() {
        // p=2 c=3 n=1000 | a = 100 4 2 | l = 90 5 1 | x = 3 ints per (phrase, column)
        val blob = byteArrayOf(
            2, 0, 0, 0, 3, 0, 0, 0, 0xE8.toByte(), 3, 0, 0,
            100, 0, 0, 0, 4, 0, 0, 0, 2, 0, 0, 0,
            90, 0, 0, 0, 5, 0, 0, 0, 1, 0, 0, 0,
            // phrase 0: text (2, 300, 99), title (1, 10, 1), subject (0, 0, 0)
            2, 0, 0, 0, 0x2C, 1, 0, 0, 99, 0, 0, 0,
            1, 0, 0, 0, 10, 0, 0, 0, 1, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
            // phrase 1: text (0, 12, 9), title (0, 0, 0), subject (7, 70000, 65536)
            0, 0, 0, 0, 12, 0, 0, 0, 9, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
            7, 0, 0, 0, 0x70, 0x11, 1, 0, 0, 0, 1, 0,
        )
        val info = MatchInfo.parse(blob)!!

        assertEquals(2, info.phraseCount)
        assertEquals(3, info.columnCount)
        assertEquals(1000L, info.rowCount)
        assertEquals(listOf(100, 4, 2), (0..2).map(info::averageLength))
        assertEquals(listOf(90, 5, 1), (0..2).map(info::length))
        assertEquals(2, info.hitsInRow(0, Bm25.TEXT_COLUMN))
        assertEquals(300, info.hitsInAllRows(0, Bm25.TEXT_COLUMN))
        assertEquals(99, info.rowsWithHits(0, Bm25.TEXT_COLUMN))
        assertEquals(1, info.hitsInRow(0, Bm25.TITLE_COLUMN))
        assertEquals(10, info.hitsInAllRows(0, Bm25.TITLE_COLUMN))
        assertEquals(1, info.rowsWithHits(0, Bm25.TITLE_COLUMN))
        assertEquals(0, info.hitsInRow(1, Bm25.TEXT_COLUMN))
        assertEquals(12, info.hitsInAllRows(1, Bm25.TEXT_COLUMN))
        assertEquals(9, info.rowsWithHits(1, Bm25.TEXT_COLUMN))
        assertEquals(7, info.hitsInRow(1, Bm25.SUBJECT_COLUMN))
        assertEquals(70000, info.hitsInAllRows(1, Bm25.SUBJECT_COLUMN))
        assertEquals(65536, info.rowsWithHits(1, Bm25.SUBJECT_COLUMN))
    }

    @Test
    fun `the blob builder used by these tests writes the same bytes`() {
        val built = MatchInfoBlob.of(
            1000, listOf(100, 4, 2), listOf(90, 5, 1),
            phrase(text = Hits(2, 300, 99), title = Hits(1, 10, 1)),
            phrase(text = Hits(0, 12, 9), subject = Hits(7, 70000, 65536)),
        )
        assertEquals(4 * (3 + 2 * 3 + 3 * 3 * 2), built.size)
        val info = MatchInfo.parse(built)!!
        assertEquals(99, info.rowsWithHits(0, Bm25.TEXT_COLUMN))
        assertEquals(65536, info.rowsWithHits(1, Bm25.SUBJECT_COLUMN))
    }

    @Test
    fun `counts are unsigned`() {
        // n = 0xFFFFFFFE does not fit an Int; a hit count of 0x80000000 is clamped, not negative.
        val blob = MatchInfoBlob.ints(listOf(1, 1, -2, 5, 5, Int.MIN_VALUE, 1, 1))
        val info = MatchInfo.parse(blob)!!
        assertEquals(4294967294L, info.rowCount)
        assertEquals(Int.MAX_VALUE, info.hitsInRow(0, 0))
    }

    @Test
    fun `a blob of the wrong shape is rejected instead of misread`() {
        val good = MatchInfoBlob.of(10, listOf(1, 1, 1), listOf(1, 1, 1), phrase(text = Hits(1, 1, 1)))
        assertNotNull(MatchInfo.parse(good))
        assertNull(MatchInfo.parse(null))
        assertNull(MatchInfo.parse(ByteArray(0)))
        assertNull(MatchInfo.parse(good.copyOf(good.size - 1)))
        assertNull(MatchInfo.parse(good.copyOf(good.size - 4)))
        assertNull(MatchInfo.parse(good.copyOf(good.size + 4)))
        // Claims two phrases but carries the integers of one.
        assertNull(MatchInfo.parse(good.copyOf().also { it[0] = 2 }))
        // Zero columns, absurd phrase count.
        assertNull(MatchInfo.parse(MatchInfoBlob.ints(listOf(1, 0, 10))))
        assertNull(MatchInfo.parse(MatchInfoBlob.ints(listOf(-1, 3, 10))))
    }

    @Test
    fun `a query with no phrases still parses`() {
        val info = MatchInfo.parse(MatchInfoBlob.ints(listOf(0, 3, 10, 1, 1, 1, 1, 1, 1)))!!
        assertEquals(0, info.phraseCount)
        assertEquals(10L, info.rowCount)
    }

    // ---- Bm25: hand-computed scores -------------------------------------------------------

    /**
     * Two terms, one spelling each. N = 1000; every column exactly average length, so the
     * length normalisation is 1.
     *
     * Term 0: 2 hits in text, 1 in the title; rows with a hit 99 + 1 + 0 = 100.
     * Term 1: not in this row; rows with a hit 9.
     *
     * idf0 = ln(1 + (1000 − 100 + 0.5) / (100 + 0.5)) = ln(9.960199…) = 2.298597051816…
     * idf1 = ln(1 + (1000 − 9 + 0.5) / (9 + 0.5))     = ln(105.368421…) = 4.657462980708…
     * tf'0 = 1.0·2/1 + 3.0·1/1 = 5        sat0 = 5 / (5 + 1.2) = 0.806451612903…
     * bm25 = idf0 · sat0 · 2.2 = 4.078156059673…
     * coverage = 1 of 2 terms = 0.5        strength = sat0
     */
    @Test
    fun `one matching term scores idf times saturation with the title weighted three times`() {
        val layout = PhraseLayout(listOf(intArrayOf(0), intArrayOf(1)))
        val info = MatchInfo.parse(
            MatchInfoBlob.of(
                1000, listOf(100, 4, 2), listOf(100, 4, 2),
                phrase(text = Hits(2, 300, 99), title = Hits(1, 10, 1)),
                phrase(text = Hits(0, 12, 9)),
            ),
        )!!
        val corpus = Bm25.corpus(info, layout)!!

        assertEquals(1000L, corpus.rowCount)
        assertEquals(listOf(100L, 9L), corpus.documentFrequency.toList())
        assertEquals(2.29859705181609, corpus.idf[0], delta)
        assertEquals(4.6574629807087256, corpus.idf[1], delta)

        val score = Bm25.score(info, layout, corpus)
        assertEquals(4.0781560596737085, score.bm25, delta)
        assertEquals(4.0781560596737085, score.rank, delta)
        assertEquals(1, score.matchedTerms)
        assertEquals(0.5, score.coverage, delta)
        assertEquals(0.8064516129032258, score.strength, delta)
    }

    /**
     * Two terms and their two-term phrase. N = 50000; averages: text 150, title 5.
     * This row: text 225 tokens, title 2 tokens.
     *
     * text norm  = 1 − 0.5 + 0.5 · 225/150   = 1.25
     * title norm = 1 − 0.75 + 0.75 · 2/5     = 0.55
     *
     * Term 0: 3 text hits.               df = 1200 + 300 = 1500
     *   tf' = 3/1.25 = 2.4               sat = 2.4/3.6 = 0.666666…
     *   idf = ln(1 + 48500.5/1500.5) = 3.506244619329…
     * Term 1: 1 text hit, 1 title hit.   df = 900 + 100 = 1000
     *   tf' = 1/1.25 + 3/0.55 = 6.254545…   sat = 6.254545/7.454545 = 0.839024…
     *   idf = ln(1 + 49000.5/1000.5) = 3.911543130186…
     *
     * bm25  = 2.2 · (3.506244619 · 0.666666 + 3.911543130 · 0.839024) = 12.362628305728…
     * bonus = 0.3 · min(idf0, idf1) = 1.051873385798…   (the phrase occurs in this row)
     * rank  = 13.414501691527…; × 1.25 × 1.15 for the hinted class and subject = 19.283346181571…
     * strength = (idf0·sat0 + idf1·sat1) / (idf0 + idf1) = 0.757554232118…
     */
    @Test
    fun `length normalisation phrase bonus and boosts match the hand computation`() {
        val layout = PhraseLayout(
            terms = listOf(intArrayOf(0), intArrayOf(1)),
            bigrams = listOf(PhraseLayout.Bigram(phrase = 2, first = 0, second = 1)),
        )
        val info = MatchInfo.parse(
            MatchInfoBlob.of(
                50000, listOf(150, 5, 2), listOf(225, 2, 1),
                phrase(text = Hits(3, 4000, 1200), title = Hits(0, 300, 300)),
                phrase(text = Hits(1, 2500, 900), title = Hits(1, 100, 100)),
                phrase(text = Hits(1, 80, 60)),
            ),
        )!!
        val corpus = Bm25.corpus(info, layout)!!
        assertEquals(listOf(1500L, 1000L), corpus.documentFrequency.toList())
        assertEquals(3.506244619329864, corpus.idf[0], delta)
        assertEquals(3.9115431301864976, corpus.idf[1], delta)

        val plain = Bm25.score(info, layout, corpus, grade = 7, gradeHint = null)
        assertEquals(12.362628305728862, plain.bm25, delta)
        assertEquals(13.414501691527821, plain.rank, delta)
        assertEquals(2, plain.matchedTerms)
        assertEquals(1.0, plain.coverage, delta)
        assertEquals(0.7575542321186542, plain.strength, delta)

        val boosted = Bm25.score(info, layout, corpus, grade = 9, gradeHint = 9, subjectMatches = true)
        assertEquals(19.28334618157124, boosted.rank, delta)
        // The boosts change the order of results, never the evidence the threshold looks at.
        assertEquals(plain.bm25, boosted.bm25, delta)
        assertEquals(plain.strength, boosted.strength, delta)

        val neighbour = Bm25.score(info, layout, corpus, grade = 10, gradeHint = 9)
        assertEquals(14.755951860680604, neighbour.rank, delta)
        val farAway = Bm25.score(info, layout, corpus, grade = 12, gradeHint = 9)
        assertEquals(plain.rank, farAway.rank, delta)
    }

    @Test
    fun `the phrase bonus is only paid when the phrase occurs in the row`() {
        val layout = PhraseLayout(
            terms = listOf(intArrayOf(0), intArrayOf(1)),
            bigrams = listOf(PhraseLayout.Bigram(phrase = 2, first = 0, second = 1)),
        )
        fun row(phraseHits: Int) = MatchInfo.parse(
            MatchInfoBlob.of(
                50000, listOf(150, 5, 2), listOf(225, 2, 1),
                phrase(text = Hits(3, 4000, 1200), title = Hits(0, 300, 300)),
                phrase(text = Hits(1, 2500, 900), title = Hits(1, 100, 100)),
                phrase(text = Hits(phraseHits, 80, 60)),
            ),
        )!!
        val corpus = Bm25.corpus(row(0), layout)!!
        val without = Bm25.score(row(0), layout, corpus)
        val with = Bm25.score(row(1), layout, corpus)
        assertEquals(12.362628305728862, without.rank, delta)
        assertEquals(1.051873385798959, with.rank - without.rank, delta)
    }

    /**
     * One term searched as two spellings, "cell" (1 hit here, 400 rows) and "cells" (2 hits,
     * 600 rows). Their hits and rows add up: tf' = 3, df = 1000, N = 10000.
     *
     * idf = ln(1 + 9000.5/1000.5) = 2.302185212952…   sat = 3/4.2 = 0.714285…
     * bm25 = 2.302185 · 0.714285 · 2.2 = 3.617719620354…
     */
    @Test
    fun `spellings of one term are added up as one concept`() {
        val layout = PhraseLayout(listOf(intArrayOf(0, 1)))
        val info = MatchInfo.parse(
            MatchInfoBlob.of(
                10000, listOf(120, 4, 1), listOf(120, 4, 1),
                phrase(text = Hits(1, 900, 400)),
                phrase(text = Hits(2, 1500, 600)),
            ),
        )!!
        val corpus = Bm25.corpus(info, layout)!!
        assertEquals(1000L, corpus.documentFrequency[0])
        val score = Bm25.score(info, layout, corpus)
        assertEquals(3.6177196203542876, score.bm25, delta)
        assertEquals(1, score.matchedTerms)
        assertEquals(1.0, score.coverage, delta)
        assertEquals(0.7142857142857143, score.strength, delta)
    }

    /**
     * Strength of a lone term in an average-length chunk: 1 mention 1/2.2 = 0.4545…,
     * 2 mentions 2/3.2 = 0.625, 3 mentions 3/4.2 = 0.7142…
     */
    @Test
    fun `strength grows with the number of mentions`() {
        val layout = PhraseLayout(listOf(intArrayOf(0)))
        fun strength(mentions: Int): Double {
            val info = MatchInfo.parse(
                MatchInfoBlob.of(1000, listOf(100, 4, 2), listOf(100, 4, 2), phrase(text = Hits(mentions, 50, 20))),
            )!!
            return Bm25.score(info, layout, Bm25.corpus(info, layout)!!).strength
        }
        assertEquals(0.45454545454545453, strength(1), delta)
        assertEquals(0.625, strength(2), delta)
        assertEquals(0.7142857142857143, strength(3), delta)
    }

    /**
     * Three terms; the pack holds two of them, the chunk one. A term found nowhere weighs 0.5:
     * coverage = 1 / (1 + 1 + 0.5) = 0.4.
     */
    @Test
    fun `a term the pack does not contain counts half against coverage`() {
        val layout = PhraseLayout(listOf(intArrayOf(0), intArrayOf(1), intArrayOf(2)))
        val info = MatchInfo.parse(
            MatchInfoBlob.of(
                1000, listOf(100, 4, 2), listOf(100, 4, 2),
                phrase(text = Hits(2, 50, 20)),
                phrase(text = Hits(0, 30, 10)),
                phrase(),
            ),
        )!!
        val corpus = Bm25.corpus(info, layout)!!
        assertEquals(0L, corpus.documentFrequency[2])
        // idf of a term in no row: ln(1 + 1000.5/0.5) = 7.601901959875…
        assertEquals(7.601901959875166, corpus.idf[2], delta)
        val score = Bm25.score(info, layout, corpus)
        assertEquals(0.4, score.coverage, delta)
        assertEquals(1, score.matchedTerms)
    }

    @Test
    fun `a row that matches no term scores nothing`() {
        val layout = PhraseLayout(listOf(intArrayOf(0)))
        val info = MatchInfo.parse(
            MatchInfoBlob.of(1000, listOf(100, 4, 2), listOf(100, 4, 2), phrase(text = Hits(0, 50, 20))),
        )!!
        val score = Bm25.score(info, layout, Bm25.corpus(info, layout)!!, grade = 9, gradeHint = 9)
        assertEquals(0.0, score.rank, delta)
        assertEquals(0, score.matchedTerms)
        assertFalse(Relevance.isRelevant(score))
    }

    @Test
    fun `a blob from a different query is refused rather than misattributed`() {
        val twoTerms = PhraseLayout(listOf(intArrayOf(0), intArrayOf(1)))
        val oneTerm = PhraseLayout(listOf(intArrayOf(0)))
        val info = MatchInfo.parse(
            MatchInfoBlob.of(1000, listOf(100, 4, 2), listOf(100, 4, 2), phrase(text = Hits(3, 50, 20))),
        )!!
        assertNull(Bm25.corpus(info, twoTerms))
        val corpus = Bm25.corpus(info, oneTerm)!!
        assertEquals(0, Bm25.score(info, twoTerms, corpus).matchedTerms)
    }

    @Test
    fun `idf falls as a term gets more common and never goes negative`() {
        val rare = Bm25.idf(100_000, 10)
        val common = Bm25.idf(100_000, 20_000)
        val everywhere = Bm25.idf(100_000, 100_000)
        assertTrue(rare > common && common > everywhere)
        assertTrue(everywhere > 0.0)
        // More rows with hits than rows in the table (stale statistics) must not produce NaN.
        assertTrue(Bm25.idf(10, 50) > 0.0)
    }

    @Test
    fun `the chapter title weighs more than the body and the subject less`() {
        assertTrue(Bm25.columnWeight(Bm25.TITLE_COLUMN) > Bm25.columnWeight(Bm25.TEXT_COLUMN))
        assertTrue(Bm25.columnWeight(Bm25.SUBJECT_COLUMN) < Bm25.columnWeight(Bm25.TEXT_COLUMN))
        assertEquals(0.0, Bm25.columnWeight(7), delta)
    }

    @Test
    fun `grade boost favours the hinted class then its neighbours`() {
        assertEquals(1.0, Bm25.gradeBoost(9, null), delta)
        assertEquals(Bm25.GRADE_BOOST, Bm25.gradeBoost(9, 9), delta)
        assertEquals(Bm25.NEAR_GRADE_BOOST, Bm25.gradeBoost(8, 9), delta)
        assertEquals(Bm25.NEAR_GRADE_BOOST, Bm25.gradeBoost(10, 9), delta)
        assertEquals(1.0, Bm25.gradeBoost(11, 9), delta)
    }
}
