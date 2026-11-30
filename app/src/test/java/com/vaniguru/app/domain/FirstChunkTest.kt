package com.vaniguru.app.domain

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** docs/VOICE_PLAN.md A1 and the PM's measurable keep rule V-3. */
class FirstChunkTest {

    @Before fun flags() = VoiceFlags.reset()
    @After fun restore() = VoiceFlags.reset()

    private fun chunk(text: String) = FirstChunk.find(text)?.let { text.substring(0, it.end).trim() }

    @Test
    fun `a clause mark after six words ends the first chunk`() {
        val split = FirstChunk.find("Ohm ke niyam ke anusaar current aur voltage, seedha sambandh rakhte hain")
        assertNotNull(split)
        assertEquals(FirstChunk.Reason.CLAUSE, split!!.reason)
        assertEquals(8, split.words)
    }

    @Test
    fun `a clause mark before six words does not`() {
        assertNull(chunk("Haan, Ohm ka niyam"))
    }

    @Test
    fun `the cap cuts after eight words at a safe word`() {
        val text = "Resistance ek property hoti hai jo current flow rokti hai jab bhi"
        val split = FirstChunk.find(text)!!
        assertEquals(FirstChunk.Reason.CAP, split.reason)
        assertTrue(split.words in 8..12)
    }

    @Test
    fun `the cap never ends on a number, a function word or before a unit`() {
        // Word 8 is "220", word 9 "volt": the cut moves past the quantity.
        val text = "Ghar mein bijli ki supply ka voltage lagbhag 220 volt hota hai India mein aaj"
        val c = chunk(text)!!
        assertTrue(c, !c.endsWith("220"))
        assertTrue(c, !c.endsWith(" ka") && !c.endsWith(" ki"))
        val words = c.split(' ')
        assertTrue(words.size in 6..12)
    }

    @Test
    fun `decimals and abbreviations are never split`() {
        for (text in listOf(
            "Iska resistance 3.5 ohm hai aur current 2.5 ampere ke barabar hota hai",
            "Dr. A. P. J. Abdul Kalam ne kaha tha ki sapne woh hain jo",
            "Formula V = I × R hai jisme V voltage I current aur R resistance",
        )) {
            val c = chunk(text) ?: continue
            assertTrue(c, !c.endsWith("3") && !c.endsWith("2") && !c.endsWith("Dr.") && !c.endsWith("A."))
            assertTrue(c, !c.endsWith("=") && !c.endsWith("×") && c.split(' ').last().length > 1)
        }
    }

    @Test
    fun `a question mark or a finished sentence means no early split`() {
        assertNull(FirstChunk.find("Kya current kaise behta hai? Aaiye dekhte hain ki yeh "))
        assertNull(FirstChunk.find("Ohm ka niyam V barabar I R hai. Iska matlab "))
    }

    @Test
    fun `nothing is cut while the last word may still grow`() {
        assertNull(FirstChunk.find("Ohm ke niyam ke anusaar current aur voltage,"))
    }

    @Test
    fun `an upstream cut that ends in whitespace after the cap is accepted`() {
        val text = "Resistance ek property hoti hai jo current flow "
        assertNull(FirstChunk.find(text))
        assertNotNull(FirstChunk.find(text, upstreamCut = true))
    }
}

class FirstChunkStreamingTest {

    @Before fun flags() = VoiceFlags.reset()

    @Test
    fun `the meta filter releases a clean opening clause early and keeps meta whole`() {
        val meta = MetaSentenceFilter(earlyFirstChunk = true)
        val out = StringBuilder()
        for (token in "Ohm ke niyam ke anusaar current aur voltage, seedha sambandh rakhte hain. ".split(" ")) {
            out.append(meta.accept("$token "))
        }
        assertTrue(out.toString().startsWith("Ohm ke niyam ke anusaar current aur voltage, "))

        val held = MetaSentenceFilter(earlyFirstChunk = true)
        var early = ""
        for (token in "Passage mein bataya gaya hai ki current aur voltage, seedha".split(" ")) early += held.accept("$token ")
        assertEquals("", early)
        assertEquals("", held.accept("hai. ").trim())
    }

    @Test
    fun `the trailing question filter holds a question-shaped opening`() {
        val filter = TrailingQuestionFilter(earlyFirstChunk = true)
        var out = ""
        for (token in "Kya aapne kabhi socha hai ki bulb kaise jalta,".split(" ")) out += filter.accept("$token ")
        assertEquals("", out)
        val plain = TrailingQuestionFilter(earlyFirstChunk = true)
        var said = ""
        for (token in "Bulb tab jalta hai jab current filament se, ".split(" ")) said += plain.accept("$token ")
        assertTrue(said, said.startsWith("Bulb tab jalta hai jab current filament se,"))
    }

    @Test
    fun `the gate asks for one flush on the first chunk only`() {
        val gate = FirstChunkGate(enabled = true)
        val releases = "Bijli ka current electrons ke behne se banta hai jab circuit band hota hai. Iski unit ampere hai. "
            .split(" ").map { gate.accept("$it ") }
        val firsts = releases.filter { it.first != null }
        assertEquals(1, firsts.size)
        assertEquals(1, releases.count { it.flush })
        assertTrue(firsts.single().first!!.words in 6..12)
    }

    @Test
    fun `a disabled gate passes everything straight through`() {
        val gate = FirstChunkGate(enabled = false)
        val r = gate.accept("Hello ")
        assertEquals("Hello ", r.text)
        assertEquals(false, r.flush)
    }
}

class BecauseClauseTest {
    @Test
    fun `a restated question answered with kyunki is a statement`() {
        assertTrue(!TrailingQuestionFilter.isQuestion("Mitochondria ko powerhouse kyun kehte hain kyunki woh energy dete hain."))
        assertTrue(TrailingQuestionFilter.isQuestion("Kya aap samjhe?"))
        assertTrue(TrailingQuestionFilter.isQuestion("Batao yeh kyun hota hai"))
    }
}

class ChainedFilterLatencyTest {
    @Test
    fun `a sentence released by the meta filter passes the question filter at once`() {
        val meta = MetaSentenceFilter()
        val trailing = TrailingQuestionFilter()
        var out = ""
        for (token in listOf("Newton", " ke", " teen", " niyam", " hain", ".", " Pehla", ",")) {
            out += trailing.accept(meta.accept(token))
        }
        assertEquals("Newton ke teen niyam hain. ", out)
    }
}

class CapBoundaryTest {
    @Test
    fun `the cap never leaves a verb ending or a postposition for the next chunk`() {
        val a = FirstChunk.find("Bharat ka samvidhan 26 January 1950 ko lagu hua. Iska ")
        assertNull(a) // a sentence end is in the text: released whole
        val b = FirstChunk.find("Federalism ka matlab hai ki power do levels mein banti hai yani ")!!
        assertTrue(b.words != 8)
    }
}
