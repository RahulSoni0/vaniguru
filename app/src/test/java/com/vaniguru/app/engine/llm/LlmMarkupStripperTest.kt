package com.vaniguru.app.engine.llm

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * docs/KRD.md §10.1: thinking, channel markup and markdown emphasis must never reach the
 * subtitles or the TTS engine, however the model happens to split its output into fragments.
 */
class LlmMarkupStripperTest {

    /** Feeds [fragments] one by one and returns everything that came out, flush included. */
    private fun stream(vararg fragments: String): String {
        val stripper = LlmMarkupStripper()
        val out = StringBuilder()
        fragments.forEach { out.append(stripper.feed(it)) }
        out.append(stripper.flush())
        return out.toString()
    }

    /** The same text delivered one character at a time: every tag is split everywhere. */
    private fun charByChar(text: String): String =
        stream(*text.map { it.toString() }.toTypedArray())

    // ------------------------------------------------------------------ plain text

    @Test
    fun `passes plain text through unchanged`() {
        val text = "Ohm's Law kehta hai ki V = I × R hota hai. Samjhe?"

        assertEquals(text, LlmMarkupStripper.strip(text))
        assertEquals(text, charByChar(text))
    }

    @Test
    fun `releases plain fragments immediately and keeps their spacing`() {
        val stripper = LlmMarkupStripper()

        assertEquals("Paudhe ", stripper.feed("Paudhe "))
        assertEquals("dhoop se ", stripper.feed("dhoop se "))
        assertEquals("khana banate hain.", stripper.feed("khana banate hain."))
        assertEquals("", stripper.flush())
    }

    @Test
    fun `drops whitespace before the first word only`() {
        assertEquals("Namaste.  Kaise ho?\n", stream("\n\n ", " Namaste.", "  Kaise ho?\n"))
    }

    @Test
    fun `keeps Devanagari and the danda`() {
        val text = "प्रकाश संश्लेषण में पौधे भोजन बनाते हैं।"

        assertEquals(text, charByChar(text))
    }

    // ------------------------------------------------------------------ markdown emphasis

    @Test
    fun `removes markdown emphasis characters`() {
        assertEquals(
            "Ohm's Law: voltage barabar current guna resistance.",
            LlmMarkupStripper.strip("**Ohm's Law**: `voltage` barabar *current* guna resistance."),
        )
    }

    @Test
    fun `removes heading marks and bullet stars`() {
        assertEquals(
            "Photosynthesis\n Sunlight\n Water",
            LlmMarkupStripper.strip("## Photosynthesis\n* Sunlight\n* Water"),
        )
    }

    @Test
    fun `removes emphasis split across fragments`() {
        assertEquals("Shabash! Sahi jawab.", stream("*", "*Shabash!*", "* Sahi ", "`jawab`."))
    }

    @Test
    fun `leaves the domain's square bracket tags alone`() {
        assertEquals("[SAHI] Bilkul theek.", stream("[SA", "HI] ", "Bilkul theek."))
        assertEquals("Q: Bal kya hai? || A: Dhakka ya khinchav", LlmMarkupStripper.strip("Q: Bal kya hai? || A: Dhakka ya khinchav"))
    }

    // ------------------------------------------------------------------ thinking

    @Test
    fun `hides a Gemma thought channel and speaks only the answer`() {
        val raw = "<|channel>thought\nThe learner asks about force. Keep it short.<channel|>Bal ek dhakka ya khinchav hai."

        assertEquals("Bal ek dhakka ya khinchav hai.", LlmMarkupStripper.strip(raw))
        assertEquals("Bal ek dhakka ya khinchav hai.", charByChar(raw))
    }

    @Test
    fun `hides a thought channel whose tags are split across fragments`() {
        assertEquals(
            "Urja kaam karne ki kshamta hai.",
            stream("<|chan", "nel>thought\nplan the ans", "wer<chan", "nel|>", "Urja kaam ", "karne ki kshamta hai."),
        )
    }

    @Test
    fun `hides think and thinking elements`() {
        assertEquals("Jawab: 12.", LlmMarkupStripper.strip("<think>3 times 4 is 12</think>Jawab: 12."))
        assertEquals("Jawab: 12.", charByChar("<thinking>3 times 4\nis 12</thinking>\nJawab: 12."))
        assertEquals("Jawab: 12.", LlmMarkupStripper.strip("<THINK>hmm</think>Jawab: 12."))
    }

    @Test
    fun `text inside a hidden block that looks like markup stays hidden`() {
        assertEquals(
            "Theek hai.",
            charByChar("<think>is a < b? maybe <b>bold</b> or </thin no</think>Theek hai."),
        )
    }

    @Test
    fun `an unfinished thought hides the rest of the answer`() {
        assertEquals("", stream("<|channel>thought\n", "Let me think about this for a long", " time"))
        assertEquals("Pehle. ", stream("Pehle. ", "<think>", "and then it was cut off"))
    }

    @Test
    fun `speaks text on both sides of a hidden block`() {
        assertEquals(
            "Ek minute. Jawab 5 hai.",
            stream("Ek minute. ", "<think>2 + 3", " = 5</think>", "Jawab 5 hai."),
        )
    }

    // ------------------------------------------------------------------ control tokens

    @Test
    fun `removes turn and padding tokens`() {
        assertEquals(
            "Gati ka matlab hai sthiti badalna.",
            LlmMarkupStripper.strip("<start_of_turn>Gati ka matlab hai sthiti badalna.<end_of_turn><eos>"),
        )
        assertEquals("Namaste", charByChar("<bos>Namaste<pad><unused42>"))
    }

    @Test
    fun `removes every piped special token`() {
        assertEquals("Namaste dosto", LlmMarkupStripper.strip("<|turn>Namaste<turn|> dosto<|think|><|end|>"))
        assertEquals("Namaste dosto", charByChar("<|turn>Namaste<turn|> dosto<|think|>"))
    }

    @Test
    fun `removes echoed prompt protocol tags but keeps their content`() {
        assertEquals(
            "\nPaudhe khana banate hain.\n",
            LlmMarkupStripper.strip("<grounded>\nPaudhe khana banate hain.\n</grounded></context>")
                .let { "\n$it" },
        )
    }

    @Test
    fun `drops a control token that was cut off at the end of the answer`() {
        assertEquals("Bas itna hi.", stream("Bas itna hi.", "<end_of_tu"))
        assertEquals("Bas itna hi.", stream("Bas itna hi.", "<|chan"))
    }

    // ------------------------------------------------------------------ things that are not markup

    @Test
    fun `keeps a less-than sign in a comparison`() {
        assertEquals("3 < 5 aur 7 > 2", LlmMarkupStripper.strip("3 < 5 aur 7 > 2"))
        assertEquals("3 < 5 aur 7 > 2", charByChar("3 < 5 aur 7 > 2"))
        assertEquals("agar x<y ho toh", charByChar("agar x<y ho toh"))
    }

    @Test
    fun `keeps unknown angle bracket text`() {
        assertEquals("a<b>c", LlmMarkupStripper.strip("a<b>c"))
        assertEquals("<> aur <3 aur <|>", charByChar("<> aur <3 aur <|>"))
    }

    @Test
    fun `releases a lone less-than at the end of the answer`() {
        assertEquals("5 <", stream("5 ", "<"))
        assertEquals("x <y", stream("x ", "<y"))
    }

    @Test
    fun `holds back at most the unfinished tag`() {
        val stripper = LlmMarkupStripper()

        assertEquals("Dekho ", stripper.feed("Dekho <end_of"))
        assertEquals("", stripper.feed("_turn"))
        assertEquals(" phir", stripper.feed("> phir"))
        assertEquals("", stripper.flush())
    }

    @Test
    fun `can be reused after flush`() {
        val stripper = LlmMarkupStripper()
        stripper.feed("<think>never closed")
        stripper.flush()

        assertEquals("Naya jawab.", stripper.feed("  Naya jawab.") + stripper.flush())
    }

    @Test
    fun `an empty fragment emits nothing`() {
        val stripper = LlmMarkupStripper()

        assertEquals("", stripper.feed(""))
        assertEquals("", stripper.flush())
    }
}
