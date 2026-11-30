package com.vaniguru.app.domain

import com.vaniguru.app.domain.FakeKnowledgeRepository.Companion.SOUND_PITCH
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The chain block in prompts (docs/REVAMP_SPEC.md §0.6.3). The byte-identity of every no-chain
 * prompt is pinned by [PromptGoldenTest]; this pins the block's shape and budgets.
 */
class PromptBuilderChainTest {

    private val h = AppLanguage.HINGLISH
    private val ohm1 = Exchange("Ohm's law kya hai?", "V = I × R: voltage, current aur resistance ka rishta.")
    private val ohm2 = Exchange("Isme resistance kya hota hai?", "Resistance current ke bahav ka virodh hai.")

    @Test
    fun `no chain, or a chain with nothing usable, gives exactly the old prompt`() {
        val plain = PromptBuilder.groundedAnswer("q", h, "g", listOf(SOUND_PITCH))
        assertEquals(plain, PromptBuilder.groundedAnswer("q", h, "g", listOf(SOUND_PITCH), chain = null))
        assertEquals(plain, PromptBuilder.groundedAnswer("q", h, "g", listOf(SOUND_PITCH), chain = ChainContext("Ohm", emptyList())))
        assertEquals(plain, PromptBuilder.groundedAnswer("q", h, "g", listOf(SOUND_PITCH), chain = ChainContext("Ohm", listOf(Exchange(" ", " ")))))
        assertNull(PromptBuilder.chainBlock(null))
        assertFalse(plain.contains("Earlier"))
        assertFalse(plain.contains("link back"))
    }

    @Test
    fun `a follow-up block has the header, two exchanges, then the link-back instruction, before the reply language`() {
        val prompt = PromptBuilder.groundedAnswer(
            "Iski unit kya hai?", AppLanguage.HINDI, "g", listOf(SOUND_PITCH),
            chain = ChainContext("Ohm's law", listOf(ohm1, ohm2)),
        )
        val lines = prompt.lines()
        val at = lines.indexOf("Earlier in this session, for reference only (topic: Ohm's law).")
        assertTrue(prompt, at >= 0)
        assertEquals("Learner asked: Ohm's law kya hai? You answered: V = I × R: voltage, current aur resistance ka rishta.", lines[at + 1])
        assertEquals("Learner asked: Isme resistance kya hota hai? You answered: Resistance current ke bahav ka virodh hai.", lines[at + 2])
        assertTrue(lines[at + 3].contains("\"Jaise humne abhi Ohm's law mein dekha\""))
        assertTrue(lines[at + 3].endsWith("If it is about something new, ignore the earlier conversation."))
        assertTrue("the reply language stays last before the question", lines.indexOf("Reply language: Hindi, in Devanagari letters only.") > at + 3)
        assertTrue(lines.last().startsWith("Learner said: "))
    }

    @Test
    fun `a same-thread block carries one exchange, and a label-less thread has a plain header`() {
        val block = PromptBuilder.chainBlock(ChainContext(null, listOf(ohm2)))!!
        assertEquals(1, block.turns)
        assertTrue(block.text.startsWith("Earlier in this session, for reference only.\n"))
        val prompt = PromptBuilder.generalAnswer("Aur?", h, ChainContext(null, listOf(ohm2)))
        assertTrue(prompt.contains("\"Jaise humne abhi dekha\""))
    }

    @Test
    fun `the teacher analogy continues too, the judge and viva prompts never carry a chain`() {
        val chain = ChainContext("Photosynthesis", listOf(ohm1))
        assertTrue(PromptBuilder.teacherAnalogy("aur ek example do", h, "g", listOf(SOUND_PITCH), chain = chain).contains("Earlier in this session"))
        assertFalse(PromptBuilder.judgeVivaAnswer("t?", "a", "r", h).contains("Earlier in this session"))
        assertFalse(PromptBuilder.vivaQuestions(listOf(SOUND_PITCH), h).contains("Earlier in this session"))
    }

    @Test
    fun `fields are clipped and the block is at most 600 characters`() {
        val block = PromptBuilder.chainBlock(
            ChainContext("L".repeat(90), listOf(Exchange("q ".repeat(200), "a ".repeat(400)), Exchange("w ".repeat(200), "b ".repeat(400)))),
        )!!
        assertTrue(block.chars <= PromptBuilder.CHAIN_MAX_CHARS)
        assertTrue(block.label!!.length <= PromptBuilder.CHAIN_LABEL_CHARS)
        for (line in block.text.lines().drop(1)) {
            val q = line.substringAfter("Learner asked: ").substringBefore(" You answered: ")
            val a = line.substringAfter(" You answered: ")
            assertTrue(q.length <= PromptBuilder.CHAIN_QUESTION_CHARS)
            assertTrue(a.length <= PromptBuilder.CHAIN_ANSWER_CHARS)
        }
    }

    @Test
    fun `the whole prompt stays within 4,200 characters with the longest passage, question and chain`() {
        val huge = SOUND_PITCH.copy(text = "The pitch of a sound depends on its frequency. ".repeat(200))
        val chain = ChainContext("T".repeat(80), listOf(Exchange("q".repeat(500), "a".repeat(900)), Exchange("w".repeat(500), "b".repeat(900))))
        for (language in AppLanguage.entries) {
            for (prompt in listOf(
                PromptBuilder.groundedAnswer("q ".repeat(500), language, "g ".repeat(2_000), listOf(huge, huge, huge), chain = chain),
                PromptBuilder.teacherAnalogy("r ".repeat(500), language, "g ".repeat(2_000), listOf(huge, huge, huge), chain = chain),
                PromptBuilder.generalAnswer("q ".repeat(500), language, chain),
            )) {
                assertTrue("${prompt.length}", prompt.length <= PromptBuilder.MAX_PROMPT_CHARS)
            }
        }
        assertEquals("one passage per answer, for phone speed", 1, PromptBuilder.MAX_PROMPT_PASSAGES)
    }
}
