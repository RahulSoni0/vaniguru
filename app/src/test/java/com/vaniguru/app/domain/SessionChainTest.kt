package com.vaniguru.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The session chain (docs/REVAMP_SPEC.md §0.6): fixed rules, caps and compression. */
class SessionChainTest {

    private val ohmAnswer = "V = I × R: voltage, current aur resistance ka rishta. Resistance badhe toh current ghatta hai."

    private fun ohmChain() = SessionChain().apply {
        val relation = relate("Ohm's law mein resistance kya hota hai?")
        assertEquals(ChainRelation.NONE, relation)
        record("Ohm's law mein resistance kya hota hai?", ohmAnswer, SourceKind.CURATED, relation, "Ohm's Law", "ohms_law")
    }

    @Test
    fun `an empty chain relates nothing, and the first answer starts a thread`() {
        val chain = SessionChain()
        assertEquals(ChainRelation.NONE, chain.relate("Iski unit kya hai?"))
        assertNull(chain.contextFor(ChainRelation.FOLLOW_UP))
        val ohm = ohmChain()
        assertEquals("Ohm's Law", ohm.thread?.label)
        assertEquals("ohms_law", ohm.thread?.chapterKey)
        assertEquals(1, ohm.turns.size)
    }

    @Test
    fun `a pronoun after Ohm's law is a follow-up, with the last two exchanges of the thread`() {
        val chain = ohmChain()
        assertEquals(ChainRelation.FOLLOW_UP, chain.relate("Iski unit kya hai?"))
        chain.record("Iski unit kya hai?", "Resistance ki unit ohm hai.", SourceKind.NCERT, ChainRelation.FOLLOW_UP)
        assertEquals(ChainRelation.FOLLOW_UP, chain.relate("Aur iska symbol?"))
        val context = chain.contextFor(ChainRelation.FOLLOW_UP)!!
        assertEquals("Ohm's Law", context.threadLabel)
        assertEquals(listOf("Ohm's law mein resistance kya hota hai?", "Iski unit kya hai?"), context.exchanges.map { it.question })
        assertEquals(1, chain.contextFor(ChainRelation.SAME_THREAD)!!.exchanges.size)
        assertEquals("Iski unit kya hai?", chain.contextFor(ChainRelation.SAME_THREAD)!!.exchanges.single().question)
    }

    @Test
    fun `Tamil pointers are follow-ups`() {
        val chain = ohmChain()
        assertEquals(ChainRelation.FOLLOW_UP, chain.relate("இதன் அலகு என்ன?"))
        assertEquals(ChainRelation.FOLLOW_UP, chain.relate("idhu enna"))
    }

    @Test
    fun `a shared content term is the same thread`() {
        val chain = ohmChain()
        assertEquals(ChainRelation.SAME_THREAD, chain.relate("Resistance ko kaise napte hain?"))
    }

    @Test
    fun `landing on the thread's chapter makes it the same thread`() {
        val chain = SessionChain()
        chain.record("Sound kaise chalti hai?", "Sound medium mein chalti hai.", SourceKind.NCERT, ChainRelation.NONE, "Sound", "Science:11")
        val before = chain.relate("Echo kya hota hai?")
        assertEquals(ChainRelation.NEW_TOPIC, before)
        assertEquals(ChainRelation.SAME_THREAD, chain.refine(before, "Science:11"))
        assertEquals(ChainRelation.NEW_TOPIC, chain.refine(before, "Science:12"))
        assertEquals(ChainRelation.NEW_TOPIC, chain.refine(before, null))
    }

    @Test
    fun `an unrelated question is a new topic, with no context at all`() {
        val chain = ohmChain()
        val relation = chain.relate("Bharat ki rajdhani kya hai?")
        assertEquals(ChainRelation.NEW_TOPIC, relation)
        assertNull(chain.contextFor(relation))
        chain.record("Bharat ki rajdhani kya hai?", "Bharat ki rajdhani Nayi Dilli hai.", SourceKind.KHUD, relation)
        assertNull("a general answer's thread has no label", chain.thread?.label)
        assertEquals(2, chain.thread?.id)
        // A follow-up now continues the capital thread, not Ohm's law.
        val ctx = chain.contextFor(ChainRelation.FOLLOW_UP)!!
        assertEquals(listOf("Bharat ki rajdhani kya hai?"), ctx.exchanges.map { it.question })
    }

    @Test
    fun `small talk, live information, viva and check replies are never chain turns`() {
        val chain = ohmChain()
        for (text in listOf("Tum kaise ho?", "Aaj ka cricket score kya hai?", "Volt", "Kam hoga")) {
            assertEquals(text, ChainRelation.NONE, chain.relate(text, chainTurn = false))
        }
    }

    @Test
    fun `a two-hop follow-up still searches the thread's topic`() {
        val chain = SessionChain()
        chain.record("Photosynthesis kya hai?", "Paudhe dhoop se khana banate hain.", SourceKind.CURATED, ChainRelation.NONE, "Photosynthesis", "photosynthesis")
        chain.record("Isme kaun si gas nikalti hai?", "Oxygen nikalti hai.", SourceKind.NCERT, ChainRelation.FOLLOW_UP)
        assertEquals(ChainRelation.FOLLOW_UP, chain.relate("Aur yeh kahan hota hai?"))
        val text = chain.searchTextFor("Aur yeh kahan hota hai?")
        assertTrue(text, text.contains("Photosynthesis"))
        assertTrue(text, text.endsWith("Aur yeh kahan hota hai?"))
        assertTrue(text.length <= SessionChain.MAX_SEARCH_CHARS)
        assertEquals("Aur?", SessionChain().searchTextFor("Aur?"))
    }

    @Test
    fun `the search text is clipped to 200 characters and keeps the question whole`() {
        val chain = SessionChain()
        chain.record("x ".repeat(100) + "photosynthesis", "y.", SourceKind.NCERT, ChainRelation.NONE, "L".repeat(60))
        val text = chain.searchTextFor("Aur yeh kahan hota hai?")
        assertTrue(text.length <= 200)
        assertTrue(text.endsWith("Aur yeh kahan hota hai?"))
    }

    @Test
    fun `the calculator is kept but never starts or changes a thread`() {
        val chain = ohmChain()
        val thread = chain.thread
        chain.record("12 guna 12 kitna hota hai?", "12 guna 12 barabar 144.", SourceKind.NONE, ChainRelation.NONE, joinsThread = false)
        assertEquals(thread, chain.thread)
        assertEquals(2, chain.turns.size)
        assertEquals(listOf("Ohm's law mein resistance kya hota hai?"), chain.contextFor(ChainRelation.FOLLOW_UP)!!.exchanges.map { it.question })
    }

    @Test
    fun `at most 20 turns and 12 keys`() {
        val chain = SessionChain()
        chain.record("Photosynthesis kya hai?", "A.", SourceKind.NCERT, ChainRelation.NONE)
        val words = listOf(
            "chlorophyll", "stomata", "glucose", "oxygen", "carbon", "dioxide", "sunlight", "leaves", "roots",
            "xylem", "phloem", "starch", "energy", "water", "nitrogen",
        )
        repeat(25) { i ->
            chain.record("Aur ${words[i % words.size]} ${words[(i + 3) % words.size]}?", "Answer $i.", SourceKind.NCERT, ChainRelation.FOLLOW_UP)
        }
        assertEquals(SessionChain.MAX_TURNS, chain.turns.size)
        assertEquals(SessionChain.MAX_KEYS, chain.thread!!.keys.size)
        assertEquals("Answer 24.", chain.turns.last().answer)
    }

    @Test
    fun `compression keeps the key-fact sentence and skips a filler or link-back opener`() {
        assertEquals("Resistance ki unit ohm hai.", SessionChain.keyFact("Resistance ki unit ohm hai. Iska symbol omega hai."))
        assertEquals("Resistance ki unit ohm hai.", SessionChain.keyFact("Achha sawal. Resistance ki unit ohm hai. Aur kuch."))
        assertEquals("Unit ohm hai.", SessionChain.keyFact("Jaise humne abhi Ohm's law mein dekha. Unit ohm hai."))
        assertEquals("", SessionChain.keyFact(""))
        val chain = SessionChain()
        chain.record("Q?", "Bilkul! Pitch frequency par depend karti hai. Aur bhi.", SourceKind.NCERT, ChainRelation.NONE)
        assertEquals("Pitch frequency par depend karti hai.", chain.contextFor(ChainRelation.SAME_THREAD)!!.exchanges.single().answer)
    }

    @Test
    fun `the chain block stays within 600 characters with long Devanagari and Tamil answers, dropping the older exchange first`() {
        val hindi = "प्रकाश संश्लेषण वह प्रक्रिया है जिसमें हरे पौधे सूर्य के प्रकाश से भोजन बनाते हैं और ऑक्सीजन छोड़ते हैं "
        val tamil = "ஒளிச்சேர்க்கை என்பது பச்சை தாவரங்கள் சூரிய ஒளியைப் பயன்படுத்தி உணவு தயாரிக்கும் செயல்முறை ஆகும் "
        for (long in listOf(hindi, tamil)) {
            val chain = SessionChain()
            chain.record(long.repeat(3) + "?", long.repeat(6) + "।", SourceKind.NCERT, ChainRelation.NONE, long)
            chain.record(long.repeat(2) + "?", long.repeat(6) + "।", SourceKind.NCERT, ChainRelation.FOLLOW_UP)
            val block = PromptBuilder.chainBlock(chain.contextFor(ChainRelation.FOLLOW_UP))!!
            assertTrue("${block.chars}", block.chars <= PromptBuilder.CHAIN_MAX_CHARS)
            assertTrue(block.turns in 1..2)
        }
        // Two exchanges that do not fit together: the older goes first.
        val big = ChainContext(
            "T".repeat(40),
            listOf(Exchange("old " + "q".repeat(76), "a".repeat(140)), Exchange("new " + "q".repeat(76), "b".repeat(140))),
        )
        val fits = PromptBuilder.chainBlock(big)!!
        assertTrue(fits.chars <= 600)
        val tooBig = ChainContext("T".repeat(40), List(3) { Exchange("q$it " + "q".repeat(76), "a".repeat(140)) })
        val dropped = PromptBuilder.chainBlock(tooBig)!!
        assertTrue(dropped.chars <= 600)
        assertEquals(2, dropped.turns)
        assertFalse("the oldest went", dropped.text.contains("q0 "))
        assertTrue(dropped.text.contains("q2 "))
    }

    @Test
    fun `clear empties everything`() {
        val chain = ohmChain()
        chain.clear()
        assertTrue(chain.isEmpty)
        assertNull(chain.thread)
        assertEquals(ChainRelation.NONE, chain.relate("Iski unit kya hai?"))
    }
}
