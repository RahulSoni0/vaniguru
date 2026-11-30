package com.vaniguru.app.ui.answer

import com.vaniguru.app.domain.AppMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** docs/REVAMP_SPEC.md §5.3 and §7.4: parsing, fallbacks, teacher numbering, highlight matching. */
class AnswerSectionsTest {

    private val ohm = "V = I × R: voltage, current aur resistance ka rishta. " +
        "Paani ke pipe ko socho: voltage pressure hai, current bahav. " +
        "Resistance double ho toh current badhega ya ghatega?"
    private val ohmCheck = "Resistance double ho toh current badhega ya ghatega?"

    @Test
    fun `key fact is the first sentence and the check question leaves the explanation`() {
        val s = AnswerParser.split(ohm, ohmCheck, AppMode.STUDENT)

        assertEquals("V = I × R: voltage, current aur resistance ka rishta.", s.keyFact)
        assertEquals(listOf("Paani ke pipe ko socho: voltage pressure hai, current bahav."), s.explanation)
        assertNull(s.plainReason)
    }

    @Test
    fun `without a check question the final question stays in the explanation`() {
        val s = AnswerParser.split(ohm, null, AppMode.STUDENT)

        assertEquals(2, s.explanation.size)
        assertEquals(ohmCheck, s.explanation.last())
    }

    @Test
    fun `check question is matched after normalising whitespace`() {
        val s = AnswerParser.split(ohm, "  Resistance double ho toh   current badhega ya ghatega? ", AppMode.STUDENT)

        assertFalse(s.explanation.any { it.contains("badhega") })
    }

    @Test
    fun `a check question that is not the last sentence is not removed`() {
        val s = AnswerParser.split(ohm, "Kuch aur?", AppMode.STUDENT)

        assertEquals(ohmCheck, s.explanation.last())
    }

    @Test
    fun `single sentence falls back to plain`() {
        val s = AnswerParser.split("Photosynthesis mein paudhe dhoop se khana banate hain.", null, AppMode.STUDENT)

        assertNull(s.keyFact)
        assertEquals(1, s.explanation.size)
        assertEquals(PlainReason.SINGLE, s.plainReason)
    }

    @Test
    fun `a first sentence over 160 characters falls back to plain`() {
        val long = "Photosynthesis " + "ek aisi prakriya hai jisme paudhe suraj ki roshni ka upyog karte hain ".repeat(3) + "aur khana banate hain."
        val s = AnswerParser.split("$long Yeh patton mein hota hai.", null, AppMode.STUDENT)

        assertTrue(long.length > AnswerParser.KEY_FACT_MAX)
        assertNull(s.keyFact)
        assertEquals(PlainReason.LONG, s.plainReason)
        assertEquals(2, s.explanation.size)
    }

    @Test
    fun `an answer that opens with a question falls back to plain`() {
        val s = AnswerParser.split("Kya aapne kabhi socha hai? Paudhe khana khud banate hain.", null, AppMode.STUDENT)

        assertEquals(PlainReason.QUESTION, s.plainReason)
        assertNull(s.keyFact)
    }

    @Test
    fun `a filler opener falls back to plain`() {
        val question = "Ohm's law kya hai?"
        val s = AnswerParser.split("Achha sawal hai! Ohm ka niyam V = I × R hai.", null, AppMode.STUDENT, question, null)

        assertEquals(PlainReason.FILLER, s.plainReason)
        assertEquals(listOf("Achha sawal hai!", "Ohm ka niyam V = I × R hai."), s.explanation)
    }

    @Test
    fun `an opener that answers the question is not filler`() {
        val question = "Photosynthesis kya hai?"

        assertFalse(AnswerParser.isFiller("Bilkul, photosynthesis mein paudhe khana banate hain.", question))
        assertTrue(AnswerParser.isFiller("Bilkul, main samjhata hoon.", question))
        assertTrue(AnswerParser.isFiller("Great question!", "What is Ohm's law?"))
        assertFalse(AnswerParser.isFiller("Surely the current halves.", "What is Ohm's law?"))
        assertTrue(AnswerParser.isFiller("नमस्ते! चलिए देखते हैं।", "प्रकाश संश्लेषण क्या है?"))
    }

    @Test
    fun `every filler opener on the list is caught`() {
        for (phrase in AnswerParser.FILLER_OPENERS) {
            assertTrue(phrase, AnswerParser.isFiller("$phrase, xyz qwerty.", "Ohm's law kya hai?"))
        }
    }

    @Test
    fun `length cut chunks are merged so a long question stays whole`() {
        val longQuestion = "Agar " + "ek taar ki lambai aur uski motai dono badal di jaayen ".repeat(6) + "toh resistance par kya asar hoga?"
        val text = "Resistance lambai par nirbhar karta hai. $longQuestion"
        val sentences = AnswerParser.sentences(text)

        assertTrue(longQuestion.length > 300)
        assertEquals(2, sentences.size)
        assertEquals(longQuestion, sentences[1])
        val s = AnswerParser.split(text, longQuestion, AppMode.STUDENT)
        // The whole question went to the check block; one sentence is left, so the card is plain.
        assertEquals(listOf("Resistance lambai par nirbhar karta hai."), s.explanation)
        assertEquals(PlainReason.SINGLE, s.plainReason)
    }

    @Test
    fun `devanagari and tamil sentence ends split the answer`() {
        val hindi = AnswerParser.split("प्रकाश संश्लेषण में पौधे भोजन बनाते हैं। यह पत्तियों में होता है। क्या आप बता सकते हैं?", null, AppMode.STUDENT)
        assertEquals("प्रकाश संश्लेषण में पौधे भोजन बनाते हैं।", hindi.keyFact)
        assertEquals(2, hindi.explanation.size)

        val tamil = AnswerParser.split("ஒளிச்சேர்க்கை என்பது தாவரங்கள் உணவு தயாரிப்பது. இது இலைகளில் நடக்கிறது?", null, AppMode.STUDENT)
        assertEquals("ஒளிச்சேர்க்கை என்பது தாவரங்கள் உணவு தயாரிப்பது.", tamil.keyFact)
        assertEquals(listOf("இது இலைகளில் நடக்கிறது?"), tamil.explanation)
    }

    @Test
    fun `teacher answers split into analogy and numbered questions`() {
        val t = AnswerParser.teacher(
            "Paudha ek rasoi jaisa hai. Patte chulha hain aur dhoop aag. Paudhe ko kya chahiye? Khana kahan banta hai?",
        )

        assertEquals(listOf("Paudha ek rasoi jaisa hai.", "Patte chulha hain aur dhoop aag."), t.analogy)
        assertEquals(listOf("Paudhe ko kya chahiye?", "Khana kahan banta hai?"), t.questions)
    }

    @Test
    fun `teacher answer with no question has no list`() {
        val t = AnswerParser.teacher("Paudha ek rasoi jaisa hai. Patte chulha hain.")

        assertTrue(t.questions.isEmpty())
        assertEquals(2, t.analogy.size)
    }

    @Test
    fun `teacher mode never gets key fact styling`() {
        val s = AnswerParser.split(ohm, null, AppMode.TEACHER)

        assertNull(s.keyFact)
        assertEquals(3, s.explanation.size)
    }

    @Test
    fun `layout is undecided until the first sentence boundary`() {
        assertNull(AnswerParser.decideLayout("V = I × R: voltage aur current ka", "", streamDone = false))
        assertNull(AnswerParser.decideLayout("V = I × R: voltage aur current ka rishta.", "", streamDone = false))
        assertEquals(LayoutDecision.KeyFact, AnswerParser.decideLayout("V = I × R: voltage aur current ka rishta. Paani", "", streamDone = false))
        assertEquals(
            LayoutDecision.Plain(PlainReason.FILLER),
            AnswerParser.decideLayout("Achha sawal! Ohm", "Ohm's law kya hai?", streamDone = false),
        )
    }

    @Test
    fun `a one sentence stream is decided plain at the end`() {
        assertEquals(
            LayoutDecision.Plain(PlainReason.SINGLE),
            AnswerParser.decideLayout("Paudhe dhoop se khana banate hain.", "", streamDone = true),
        )
    }

    @Test
    fun `a decision taken while streaming wins over the final rule`() {
        // Decided KeyFact at the boundary; the check question later leaves one sentence.
        val s = AnswerParser.split(
            "V = I × R hota hai. $ohmCheck",
            ohmCheck,
            AppMode.STUDENT,
            question = "",
            decided = LayoutDecision.KeyFact,
        )

        assertEquals("V = I × R hota hai.", s.keyFact)
        assertTrue(s.explanation.isEmpty())
    }

    // --- highlight by text (R11) -----------------------------------------------------------

    @Test
    fun `highlight finds the sentence that contains the spoken chunk`() {
        val shown = listOf("V = I × R hota hai.", "Paani ke pipe ko socho: voltage pressure hai.", ohmCheck)

        assertEquals(0, AnswerParser.highlightIndex(shown, "V = I × R hota hai."))
        assertEquals(1, AnswerParser.highlightIndex(shown, "  paani ke pipe ko socho:   voltage pressure hai. "))
        assertEquals(2, AnswerParser.highlightIndex(shown, ohmCheck))
    }

    @Test
    fun `a length cut chunk highlights its whole merged sentence`() {
        val longQuestion = "Agar " + "ek taar ki lambai aur uski motai dono badal di jaayen ".repeat(6) + "toh resistance par kya asar hoga?"
        val shown = AnswerParser.sentences("Resistance lambai par nirbhar karta hai. $longQuestion")
        val firstCut = longQuestion.substring(0, 150)

        assertEquals(1, AnswerParser.highlightIndex(shown, firstCut))
    }

    @Test
    fun `a chunk that matches nothing highlights nothing`() {
        val shown = listOf("V = I × R hota hai.", "Paani ke pipe ko socho.")

        // e.g. a sentence MetaSentenceFilter dropped from the subtitle but the engine spoke.
        assertNull(AnswerParser.highlightIndex(shown, "Main ek AI tutor hoon."))
        assertNull(AnswerParser.highlightIndex(shown, "   "))
        assertNull(AnswerParser.highlightIndex(emptyList(), "V = I × R hota hai."))
    }

    @Test
    fun `sentence end detection ignores closing quotes`() {
        assertTrue(AnswerParser.endsSentence("Usne kaha \"ruko.\""))
        assertTrue(AnswerParser.endsSentence("Kya yeh sahi hai?)"))
        assertTrue(AnswerParser.endsSentence("यह सही है।"))
        assertFalse(AnswerParser.endsSentence("aur phir"))
    }
}
