package com.vaniguru.app.data.ncert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FtsQueryBuilderTest {

    private fun term(vararg words: String, link: TermLink = TermLink.NONE) = QueryTerm(words.toList(), link)

    private fun build(vararg terms: QueryTerm): FtsQuery = FtsQueryBuilder.build(terms.toList())!!

    /**
     * What SQLite must never see outside our own quoting: a MATCH expression is a flat OR of
     * double-quoted phrases, each made of words of letters, marks and digits, a word optionally
     * ending in one `*`.
     */
    private val word = "[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N}]*\\*?"
    private val safeMatch = Regex("\"$word(?: $word)*\"(?: OR \"$word(?: $word)*\")*")
    private val safeTitleMatch = Regex("chapter_title:[a-z0-9]+\\*?(?: OR chapter_title:[a-z0-9]+\\*?)*")

    // ---- spellings ------------------------------------------------------------------------

    @Test
    fun `long words are searched as a prefix of their singular`() {
        assertEquals(listOf("sound*"), FtsQueryBuilder.spellings("sound"))
        assertEquals(listOf("equation*"), FtsQueryBuilder.spellings("equations"))
        assertEquals(listOf("plant*"), FtsQueryBuilder.spellings("plants"))
        assertEquals(listOf("force*"), FtsQueryBuilder.spellings("forces"))
        assertEquals(listOf("photosynthesis*"), FtsQueryBuilder.spellings("photosynthesis"))
        assertEquals(listOf("class*"), FtsQueryBuilder.spellings("classes"))
    }

    @Test
    fun `words ending in y share a prefix with their plural`() {
        assertEquals(listOf("energ*"), FtsQueryBuilder.spellings("energy"))
        assertEquals(listOf("energ*"), FtsQueryBuilder.spellings("energies"))
        assertEquals(listOf("gravit*"), FtsQueryBuilder.spellings("gravity"))
        assertEquals(listOf("city", "cities"), FtsQueryBuilder.spellings("cities"))
        assertEquals(listOf("money*"), FtsQueryBuilder.spellings("money"))
    }

    @Test
    fun `short words are searched exactly together with their plural`() {
        assertEquals(listOf("cell", "cells"), FtsQueryBuilder.spellings("cell"))
        assertEquals(listOf("cell", "cells"), FtsQueryBuilder.spellings("cells"))
        assertEquals(listOf("atom", "atoms"), FtsQueryBuilder.spellings("atoms"))
        assertEquals(listOf("gas", "gases"), FtsQueryBuilder.spellings("gas"))
        assertEquals(listOf("gas", "gases"), FtsQueryBuilder.spellings("gases"))
        assertEquals(listOf("mass", "masses"), FtsQueryBuilder.spellings("mass"))
        assertEquals(listOf("tax", "taxes"), FtsQueryBuilder.spellings("taxes"))
        assertEquals(listOf("law", "laws"), FtsQueryBuilder.spellings("law"))
        assertEquals(listOf("base", "bases"), FtsQueryBuilder.spellings("bases"))
    }

    @Test
    fun `words whose prefix would find other words stay exact`() {
        // "ratio*" would find "rational", "organ*" would find "organisation".
        assertEquals(listOf("ratio", "ratios"), FtsQueryBuilder.spellings("ratio"))
        assertEquals(listOf("organ", "organs"), FtsQueryBuilder.spellings("organs"))
        assertEquals(listOf("state", "states"), FtsQueryBuilder.spellings("states"))
    }

    @Test
    fun `irregular plurals are spelled out`() {
        assertEquals(listOf("leaf", "leaves"), FtsQueryBuilder.spellings("leaves"))
        assertEquals(listOf("nucleus", "nuclei"), FtsQueryBuilder.spellings("nucleus"))
        assertEquals(listOf("tooth", "teeth"), FtsQueryBuilder.spellings("teeth"))
    }

    @Test
    fun `numbers and symbols are exact and other scripts are prefixes`() {
        assertEquals(listOf("1857"), FtsQueryBuilder.spellings("1857"))
        assertEquals(listOf("h2o"), FtsQueryBuilder.spellings("h2o"))
        assertEquals(listOf("ऊर्जा*"), FtsQueryBuilder.spellings("ऊर्जा"))
        assertEquals(listOf("बल"), FtsQueryBuilder.spellings("बल"))
        assertEquals(emptyList<String>(), FtsQueryBuilder.spellings(""))
    }

    // ---- sanitising -----------------------------------------------------------------------

    @Test
    fun `sanitize keeps letters marks and digits only`() {
        assertEquals("ohms", FtsQueryBuilder.sanitize("Ohm's"))
        assertEquals("sound", FtsQueryBuilder.sanitize("\"sound\"*"))
        assertEquals("abc", FtsQueryBuilder.sanitize("a-b:c"))
        assertEquals("near3", FtsQueryBuilder.sanitize("NEAR/3"))
        assertEquals("h2o", FtsQueryBuilder.sanitize("H2O"))
        assertEquals("ऊर्जा", FtsQueryBuilder.sanitize("ऊर्जा।"))
        assertEquals("", FtsQueryBuilder.sanitize("\"*-:()^"))
        // A combining mark with no letter to sit on would make an empty FTS phrase.
        assertEquals("", FtsQueryBuilder.sanitize("ां"))
        assertEquals("क", FtsQueryBuilder.sanitize("ाक"))
    }

    @Test
    fun `overlong words are cut`() {
        val cleaned = FtsQueryBuilder.sanitize("a".repeat(500))
        assertEquals(FtsQueryBuilder.MAX_WORD_LENGTH, cleaned.length)
    }

    // ---- MATCH expressions ----------------------------------------------------------------

    @Test
    fun `terms become an OR of quoted spellings`() {
        val query = build(term("sound"), term("speed"))
        assertEquals("\"sound*\" OR \"speed*\"", query.match)
        assertEquals(listOf("\"sound*\"", "\"speed*\""), query.termMatch)
        assertEquals(listOf("chapter_title:sound*", "chapter_title:speed*"), query.titleMatch)
        assertEquals(2, query.layout.phraseCount)
        assertEquals(listOf(listOf(0), listOf(1)), query.layout.terms.map { it.toList() })
        assertTrue(query.layout.bigrams.isEmpty())
    }

    @Test
    fun `phrase numbers follow the order of the expression`() {
        val query = build(term("cell"), term("money", "currency"), term("wall", link = TermLink.ADJACENT))
        assertEquals(
            "\"cell\" OR \"cells\" OR \"money*\" OR \"currenc*\" OR \"wall\" OR \"walls\" OR \"money* wall*\"",
            query.match,
        )
        assertEquals(listOf(listOf(0, 1), listOf(2, 3), listOf(4, 5)), query.layout.terms.map { it.toList() })
        val bigram = query.layout.bigrams.single()
        assertEquals(6, bigram.phrase)
        assertEquals(1, bigram.first)
        assertEquals(2, bigram.second)
        assertEquals(7, query.layout.phraseCount)
        assertEquals("\"cell\" OR \"cells\"", query.termMatch[0])
        assertEquals("chapter_title:cell OR chapter_title:cells", query.titleMatch[0])
    }

    @Test
    fun `neighbouring terms add a phrase in textbook word order`() {
        assertEquals(
            "\"chemical*\" OR \"reaction*\" OR \"chemical* reaction*\"",
            build(term("chemical"), term("reaction", link = TermLink.ADJACENT)).match,
        )
        assertEquals(
            "\"law\" OR \"laws\" OR \"motion*\" OR \"law of motion*\"",
            build(term("law"), term("motion", link = TermLink.OF)).match,
        )
        // "sound ki speed" is "speed of sound" in the book.
        assertEquals(
            "\"sound*\" OR \"speed*\" OR \"speed* of sound*\"",
            build(term("sound"), term("speed", link = TermLink.GENITIVE)).match,
        )
        assertEquals(
            "\"force*\" OR \"pressure*\"",
            build(term("force"), term("pressure", link = TermLink.NONE)).match,
        )
    }

    @Test
    fun `the first term never links backwards`() {
        val query = build(term("sound", link = TermLink.ADJACENT))
        assertEquals("\"sound*\"", query.match)
        assertTrue(query.layout.bigrams.isEmpty())
    }

    @Test
    fun `a spelling covered by a prefix is not searched twice`() {
        // "electricity*" is inside "electric*"; "gravitation*" is inside "gravit*".
        assertEquals("\"electric*\"", build(term("electric", "electricity")).match)
        assertEquals("\"gravit*\"", build(term("gravitation", "gravity")).match)
        assertEquals("\"acid\" OR \"acids\" OR \"acidic*\"", build(term("acid", "acidic")).match)
    }

    @Test
    fun `devanagari terms are quoted and get no title filter`() {
        val query = build(term("प्रकाश"), term("संश्लेषण", link = TermLink.ADJACENT))
        assertEquals("\"प्रकाश*\" OR \"संश्लेषण*\" OR \"प्रकाश* संश्लेषण*\"", query.match)
        assertEquals(listOf<String?>(null, null), query.titleMatch)
        assertTrue(safeMatch.matches(query.match))
    }

    @Test
    fun `a term that sanitises to nothing is dropped and breaks the link across it`() {
        val query = build(term("sound"), term("\"*\"", link = TermLink.ADJACENT), term("speed", link = TermLink.ADJACENT))
        assertEquals("\"sound*\" OR \"speed*\"", query.match)
        assertEquals(2, query.layout.terms.size)
        assertTrue(query.layout.bigrams.isEmpty())
    }

    @Test
    fun `nothing searchable gives no query at all`() {
        assertNull(FtsQueryBuilder.build(emptyList()))
        assertNull(FtsQueryBuilder.build(listOf(term("\""), term("*"), term("-"), term(""))))
    }

    @Test
    fun `at most MAX_TERMS terms and a bounded number of spellings reach SQLite`() {
        val many = (1..30).map { term("word$it" + "abc") }
        val query = FtsQueryBuilder.build(many)!!
        assertEquals(QueryNormalizer.MAX_TERMS, query.layout.terms.size)

        val alternatives = build(term("alpha", "bravo", "charlie", "delta", "echo", "foxtrot", "golf"))
        assertEquals(FtsQueryBuilder.MAX_SPELLINGS_PER_TERM, alternatives.layout.terms.single().size)
    }

    @Test
    fun `operators and quotes in the words can never reach the expression`() {
        val hostile = listOf(
            "\"", "'", "\"\"", "''", "-", "--", "*", "**", "a*", "*a", "\"a", "a\"",
            "AND", "OR", "NOT", "NEAR", "NEAR/3", "a AND b", "a OR b", "NOT a", "a NEAR b",
            "(a", "a)", "((()))", "title:a", "chapter_title:sound", "text:\"a b\"", "subject:", ":",
            "^a", "a -b", "-a", "+a", "ohm's law", "ohm\"s law", "it's \"quoted\" text*",
            "DROP TABLE chunks; --", "'; DELETE FROM meta; --", "sound) OR (1=1", "%", "_", "\\",
            "\\\"", "?", "a\tb", "a\u0000b", "‍‌", "़", "ाी", "ं",
            "प्रकाश \"संश्लेषण\"", "ज़मीन*", "ஒளிச்சேர்க்கை", "😀 sound 😀", "😀", "café naïve",
            "१८५७", "h2o co2", "3.14 2,000 1/2", "a".repeat(500), "sound*speed", "\"sound speed\"*",
        )
        for (raw in hostile) {
            val asOneWord = listOf(QueryTerm(listOf(raw)))
            val asWords = raw.split(' ').map { QueryTerm(listOf(it), TermLink.ADJACENT) }
            val asGenitive = raw.split(' ').map { QueryTerm(listOf(it, raw), TermLink.GENITIVE) }
            val normalised = QueryNormalizer.normalize(raw).terms
            for (terms in listOf(asOneWord, asWords, asGenitive, normalised)) {
                val query = FtsQueryBuilder.build(terms) ?: continue
                assertTrue("unsafe MATCH for <$raw>: ${query.match}", safeMatch.matches(query.match))
                assertEquals(query.layout.phraseCount, query.match.split(" OR ").size)
                for (termMatch in query.termMatch) {
                    assertTrue("unsafe term MATCH for <$raw>: $termMatch", safeMatch.matches(termMatch))
                }
                for (titleMatch in query.titleMatch.filterNotNull()) {
                    assertTrue("unsafe title MATCH for <$raw>: $titleMatch", safeTitleMatch.matches(titleMatch))
                }
            }
        }
    }

    @Test
    fun `upper case never survives so FTS keywords cannot appear`() {
        for (keyword in listOf("AND", "OR", "NOT", "NEAR")) {
            val query = FtsQueryBuilder.build(listOf(QueryTerm(listOf(keyword)), QueryTerm(listOf("SOUND"))))
            assertNotNull(query)
            // The only upper-case text is the " OR " the builder itself puts between phrases.
            assertEquals(query!!.match.replace(" OR ", " "), query.match.replace(" OR ", " ").lowercase())
        }
    }

    // ---- SQL and candidate planning -------------------------------------------------------

    private fun probe(vararg rowsPerTerm: Pair<Int, Int>, rows: Int = 100_000): MatchInfo = MatchInfo.parse(
        MatchInfoBlob.of(
            rows, listOf(150, 5, 2), listOf(150, 5, 2),
            *rowsPerTerm.map { (text, title) ->
                MatchInfoBlob.phrase(
                    text = MatchInfoBlob.Hits(0, text * 2, text),
                    title = MatchInfoBlob.Hits(0, title, title),
                )
            }.toTypedArray(),
        ),
    )!!

    @Test
    fun `every statement reads matchinfo in the pcnalx format and joins chunks on docid`() {
        assertTrue(NcertSql.PROBE.contains("matchinfo(chunks_fts, 'pcnalx')"))
        val sql = NcertSql.candidates(400)
        assertTrue(sql.contains("matchinfo(chunks_fts, 'pcnalx')"))
        assertTrue(sql.contains("c.id = chunks_fts.docid"))
        assertTrue(sql.endsWith("WHERE chunks_fts MATCH ? LIMIT 400"))
        assertEquals(
            "SELECT id, grade, subject, book, chapter, chapter_title, language, text FROM chunks WHERE id IN (7,3,11)",
            NcertSql.chunks(listOf(7L, 3L, 11L)),
        )
    }

    @Test
    fun `when every matching row fits under the cap all of them are scored`() {
        val query = build(term("photosynthesis"))
        val info = probe(300 to 60)
        val plan = CandidatePlanner.plan(query, info, Bm25.corpus(info, query.layout)!!)
        assertEquals(NcertSql.candidates(CandidatePlanner.MAX_CANDIDATES), plan.sql)
        assertEquals(listOf("\"photosynthesis*\""), plan.args)
    }

    @Test
    fun `a common term is preselected by idf with its chapter title counted again`() {
        val query = build(term("sound"), term("speed"), term("ऊर्जा"), term("zzzzz"))
        // sound: 1500 rows, 120 of them by title; speed: 1200 rows, none by title;
        // ऊर्जा: 40 rows, 10 by title but no column filter possible; zzzzz: nowhere.
        val info = probe(1500 to 120, 1200 to 0, 40 to 10, 0 to 0)
        val corpus = Bm25.corpus(info, query.layout)!!
        val plan = CandidatePlanner.plan(query, info, corpus)

        assertEquals(
            listOf(query.match, "\"sound*\"", "chapter_title:sound*", "\"speed*\"", "\"ऊर्जा*\""),
            plan.args,
        )
        // One "?" per argument: the full expression, then one per weighted arm.
        assertEquals(plan.args.size, plan.sql.count { it == '?' })
        assertEquals(4, Regex("UNION ALL").findAll(plan.sql).count() + 1)
        assertTrue(plan.sql.contains("GROUP BY docid ORDER BY SUM(w) DESC, docid LIMIT ${CandidatePlanner.MAX_CANDIDATES})"))
        assertTrue(plan.sql.startsWith("SELECT c.id, c.grade, c.subject, matchinfo(chunks_fts, 'pcnalx')"))
        // The weights are the idf of each term, written as plain SQL numbers.
        val weights = Regex("SELECT docid, ([0-9.]+) AS w").findAll(plan.sql).map { it.groupValues[1].toDouble() }.toList()
        assertEquals(4, weights.size)
        assertEquals(corpus.idf[0], weights[0], 1e-4)
        assertEquals(corpus.idf[0], weights[1], 1e-4)
        assertEquals(corpus.idf[1], weights[2], 1e-4)
        assertEquals(corpus.idf[2], weights[3], 1e-4)
    }

    @Test
    fun `the cap is the boundary between the two plans`() {
        val query = build(term("sound"))
        val atCap = probe(CandidatePlanner.MAX_CANDIDATES to 0)
        val overCap = probe(CandidatePlanner.MAX_CANDIDATES + 1 to 0)
        assertEquals(1, CandidatePlanner.plan(query, atCap, Bm25.corpus(atCap, query.layout)!!).args.size)
        assertEquals(2, CandidatePlanner.plan(query, overCap, Bm25.corpus(overCap, query.layout)!!).args.size)
    }
}
