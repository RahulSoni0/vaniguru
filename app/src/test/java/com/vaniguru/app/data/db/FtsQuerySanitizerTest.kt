package com.vaniguru.app.data.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FtsQuerySanitizerTest {

    /** A term SQLite FTS4 can never misread: word characters, optionally one trailing `*`. */
    private val safeTerm = Regex("[\\p{L}\\p{M}\\p{N}]+\\*?")

    @Test
    fun `filler words and class framing are dropped`() {
        assertEquals(listOf("voltage*"), FtsQuerySanitizer.terms("Class 9 Science, voltage kya hota hai?"))
        assertEquals(emptyList<String>(), FtsQuerySanitizer.terms("Yeh formula samjhao"))
        assertEquals(emptyList<String>(), FtsQuerySanitizer.terms("Kam hoga"))
        assertEquals(emptyList<String>(), FtsQuerySanitizer.terms("Mera jawab number 2"))
        assertEquals(emptyList<String>(), FtsQuerySanitizer.terms("Chapter 4 ka viva lo"))
    }

    @Test
    fun `long words become prefix terms and short words stay exact`() {
        assertEquals(listOf("equation*"), FtsQuerySanitizer.terms("equation"))
        assertEquals(listOf("acids*"), FtsQuerySanitizer.terms("ACIDS"))
        assertEquals(listOf("acid"), FtsQuerySanitizer.terms("acid"))
        assertEquals(listOf("cos"), FtsQuerySanitizer.terms("cos"))
    }

    @Test
    fun `short words pure numbers and duplicates are dropped`() {
        assertEquals(emptyList<String>(), FtsQuerySanitizer.terms("v i r 10 2024 ka ke"))
        assertEquals(listOf("newton*"), FtsQuerySanitizer.terms("newton Newton NEWTON"))
    }

    @Test
    fun `apostrophes quotes and hyphens never reach the term`() {
        assertEquals(listOf("ohms", "law"), FtsQuerySanitizer.terms("Ohm's \"law\""))
        assertEquals(listOf("photo*", "synthesis*"), FtsQuerySanitizer.terms("photo-synthesis"))
        assertEquals(listOf("newtons*", "laws"), FtsQuerySanitizer.terms("'Newton's' laws"))
    }

    @Test
    fun `at most MAX_TERMS terms are produced`() {
        val long = (1..40).joinToString(" ") { "shabd${'a' + (it % 26)}$it" }
        assertEquals(FtsQuerySanitizer.MAX_TERMS, FtsQuerySanitizer.terms(long).size)
    }

    @Test
    fun `hostile input only ever yields safe terms`() {
        val hostile = listOf(
            "",
            "   ",
            "\"",
            "'",
            "\"\"",
            "''",
            "-",
            "--",
            "*",
            "***",
            "ohm*",
            "*ohm",
            "oh*m resistance*",
            "\"ohm's law",
            "ohm's \"law\" -current",
            "voltage -current",
            "voltage OR current",
            "voltage AND current NOT resistance",
            "AND OR NOT NEAR",
            "voltage NEAR/2 current",
            "title:ohm keywords:current",
            "(voltage OR current) AND resistance",
            "((((",
            "))))",
            "^voltage",
            "voltage; DROP TABLE topics;--",
            "' OR '1'='1",
            "%_%",
            "\\",
            "voltage\u0000current",
            "🙂🙂🙂",
            "ओम का नियम",
            "MATCH 'x'",
            "a\"b'c-d*e:f(g)h",
        )
        for (input in hostile) {
            for (term in FtsQuerySanitizer.terms(input)) {
                assertTrue("\"$input\" produced unsafe term \"$term\"", safeTerm.matches(term))
                assertEquals("\"$input\": term \"$term\" is not lower-case", term.lowercase(), term)
                assertTrue(term.removeSuffix("*").length >= FtsQuerySanitizer.MIN_TERM_LENGTH)
            }
        }
    }

    @Test
    fun `operators in speech are neutralised`() {
        // Upper-case FTS operators are lower-cased and then dropped as stop words.
        assertEquals(listOf("voltage*", "current*"), FtsQuerySanitizer.terms("voltage OR current"))
        assertEquals(
            listOf("voltage*", "current*", "resistance*"),
            FtsQuerySanitizer.terms("voltage AND current NOT resistance"),
        )
        assertEquals(emptyList<String>(), FtsQuerySanitizer.terms("AND NOT NEAR"))
    }

    @Test
    fun `stop words are stored normalised`() {
        for (word in FtsQuerySanitizer.STOP_WORDS) {
            assertTrue("stop word \"$word\"", word.matches(Regex("[a-z]{3,}")))
        }
    }

    // ---- in-memory search and ranking ----

    @Test
    fun `in-memory search matches whole words and prefixes like FTS4`() {
        val topics = NcertSeedData.topics
        assertEquals(listOf("ohms_law"), InMemoryTopicSearch.matchIds(topics, "ohm"))
        assertEquals(listOf("ohms_law"), InMemoryTopicSearch.matchIds(topics, "voltage*"))
        assertEquals(
            listOf("linear_equations", "quadratic_equations"),
            InMemoryTopicSearch.matchIds(topics, "equation*"),
        )
        // Exact terms do not match longer words; "bas" must not find "base" or "bases".
        assertEquals(emptyList<String>(), InMemoryTopicSearch.matchIds(topics, "bas"))
        assertEquals(emptyList<String>(), InMemoryTopicSearch.matchIds(topics, "volt"))
        assertEquals(emptyList<String>(), InMemoryTopicSearch.matchIds(topics, "*"))
        assertEquals(emptyList<String>(), InMemoryTopicSearch.matchIds(topics, ""))
    }

    @Test
    fun `ranker prefers the topic matched by more terms and breaks ties by pack order`() {
        val order = listOf("a", "b", "c")
        assertNull(TopicSearchRanker.best(emptyList(), order))
        assertNull(TopicSearchRanker.best(listOf(emptyList(), emptyList()), order))
        assertEquals("b", TopicSearchRanker.best(listOf(listOf("a", "b"), listOf("b")), order))
        assertEquals("a", TopicSearchRanker.best(listOf(listOf("c", "a")), order))
        assertEquals("c", TopicSearchRanker.best(listOf(listOf("zzz", "c")), order))
        // A term listing the same id twice counts once.
        assertEquals("a", TopicSearchRanker.best(listOf(listOf("b", "b"), listOf("a"), listOf("a")), order))
    }
}
