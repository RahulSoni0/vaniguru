package com.vaniguru.app.data.ncert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cut-off between "a passage about the question" and "a word that happened to match". */
class RelevanceTest {

    private fun doc(coverage: Double, strength: Double, matched: Int, rank: Double = 1.0) =
        DocScore(rank = rank, bm25 = rank, coverage = coverage, strength = strength, matchedTerms = matched)

    /** Strength of 1, 2 and 3 mentions of a lone term in an average chunk (see Bm25Test). */
    private val once = 1.0 / 2.2
    private val twice = 2.0 / 3.2
    private val thrice = 3.0 / 4.2

    @Test
    fun `required strength follows the documented rule`() {
        assertEquals(0.50, Relevance.requiredStrength(matchedTerms = 1, coverage = 1.0), 1e-12)
        assertEquals(0.50, Relevance.requiredStrength(matchedTerms = 2, coverage = 1.0), 1e-12)
        assertEquals(0.40, Relevance.requiredStrength(matchedTerms = 3, coverage = 1.0), 1e-12)
        assertEquals(0.65, Relevance.requiredStrength(matchedTerms = 1, coverage = 0.5), 1e-12)
        assertEquals(0.60, Relevance.requiredStrength(matchedTerms = 2, coverage = 2.0 / 3.0), 1e-12)
        assertEquals(0.475, Relevance.requiredStrength(matchedTerms = 3, coverage = 0.75), 1e-12)
    }

    @Test
    fun `one stray mention of the only term is not a passage about it`() {
        assertFalse(Relevance.isRelevant(doc(coverage = 1.0, strength = once, matched = 1)))
        assertTrue(Relevance.isRelevant(doc(coverage = 1.0, strength = twice, matched = 1)))
    }

    @Test
    fun `two terms mentioned once each are not enough but three are`() {
        assertFalse(Relevance.isRelevant(doc(coverage = 1.0, strength = once, matched = 2)))
        assertTrue(Relevance.isRelevant(doc(coverage = 1.0, strength = once, matched = 3)))
    }

    @Test
    fun `half coverage is rejected however strong (docs KRD 11_3)`() {
        assertFalse(Relevance.isRelevant(doc(coverage = 0.5, strength = thrice, matched = 1)))
        assertFalse(Relevance.isRelevant(doc(coverage = 0.5, strength = 0.99, matched = 1)))
    }

    @Test
    fun `less than the coverage floor is rejected however strong`() {
        assertFalse(Relevance.isRelevant(doc(coverage = 0.4, strength = 0.99, matched = 1)))
        assertFalse(Relevance.isRelevant(doc(coverage = 1.0 / 3.0, strength = 0.99, matched = 1)))
        assertTrue(Relevance.isRelevant(doc(coverage = 0.6, strength = 0.99, matched = 1)))
    }

    @Test
    fun `two of three terms pass when firmly expressed`() {
        assertTrue(Relevance.isRelevant(doc(coverage = 2.0 / 3.0, strength = twice, matched = 2)))
        assertFalse(Relevance.isRelevant(doc(coverage = 2.0 / 3.0, strength = once, matched = 2)))
    }

    @Test
    fun `nothing matched is never relevant`() {
        assertFalse(Relevance.isRelevant(doc(coverage = 0.0, strength = 0.0, matched = 0, rank = 0.0)))
        assertFalse(Relevance.isRelevant(doc(coverage = 1.0, strength = 1.0, matched = 0)))
    }

    @Test
    fun `select returns the relevant candidates best first up to the limit`() {
        val candidates = listOf(
            "weak" to doc(coverage = 1.0, strength = once, matched = 1, rank = 9.0),
            "third" to doc(coverage = 1.0, strength = 0.7, matched = 2, rank = 5.0),
            "best" to doc(coverage = 1.0, strength = 0.9, matched = 2, rank = 8.0),
            "second" to doc(coverage = 1.0, strength = 0.8, matched = 2, rank = 6.0),
            "fourth" to doc(coverage = 1.0, strength = 0.7, matched = 2, rank = 4.0),
        )
        assertEquals(listOf("best", "second", "third"), Relevance.select(candidates, 3) { it.second }.map { it.first })
        assertEquals(listOf("best"), Relevance.select(candidates, 1) { it.second }.map { it.first })
        assertEquals(emptyList<String>(), Relevance.select(candidates, 0) { it.second }.map { it.first })
    }

    @Test
    fun `select returns nothing when no candidate passes`() {
        val candidates = listOf(
            doc(coverage = 1.0, strength = once, matched = 1, rank = 9.0),
            doc(coverage = 0.4, strength = 0.9, matched = 1, rank = 7.0),
        )
        assertTrue(Relevance.select(candidates, 3) { it }.isEmpty())
        assertTrue(Relevance.select(emptyList<DocScore>(), 3) { it }.isEmpty())
    }

    @Test
    fun `passages far below the best one are left out`() {
        val candidates = listOf(
            "best" to doc(coverage = 1.0, strength = 0.9, matched = 2, rank = 10.0),
            "close" to doc(coverage = 1.0, strength = 0.8, matched = 2, rank = 4.0),
            "far" to doc(coverage = 1.0, strength = 0.8, matched = 2, rank = 3.9),
        )
        assertEquals(listOf("best", "close"), Relevance.select(candidates, 3) { it.second }.map { it.first })
    }

    @Test
    fun `equal ranks keep their input order`() {
        val candidates = listOf(
            "a" to doc(coverage = 1.0, strength = 0.9, matched = 1, rank = 5.0),
            "b" to doc(coverage = 1.0, strength = 0.9, matched = 1, rank = 5.0),
            "c" to doc(coverage = 1.0, strength = 0.9, matched = 1, rank = 5.0),
        )
        assertEquals(listOf("a", "b", "c"), Relevance.select(candidates, 3) { it.second }.map { it.first })
    }
}
