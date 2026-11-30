package com.vaniguru.app.engine.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** How the model is brought up and how a prompt is kept inside its window (docs/KRD.md §10.1). */
class LiteRtLoadPlanAndBudgetTest {

    // ----------------------------------------------------------------------------- load plan

    @Test
    fun `the context window is at least the 2048 tokens the KRD asks for`() {
        assertTrue(LiteRtLoadPlan.CONTEXT_TOKENS >= 2048)
        assertEquals(LiteRtLoadPlan.CONTEXT_TOKENS, LiteRtLoadPlan.contextTokens(null))
        assertEquals(LiteRtLoadPlan.CONTEXT_TOKENS, LiteRtLoadPlan.contextTokens(32_768))
        assertEquals(LiteRtLoadPlan.CONTEXT_TOKENS, LiteRtLoadPlan.contextTokens(0))
        assertEquals(LiteRtLoadPlan.CONTEXT_TOKENS, LiteRtLoadPlan.contextTokens(8))
        // A model that really supports less is not asked for more.
        assertEquals(1280, LiteRtLoadPlan.contextTokens(1280))
    }

    @Test
    fun `on the emulator audio is tried first, then text only, then the version 1 window`() {
        val ladder = LiteRtLoadPlan.ladder(preferGpu = false, tryAudio = true, contextTokens = 2048)

        assertEquals(
            listOf(
                LiteRtLoadAttempt("CPU", audio = true, contextTokens = 2048),
                LiteRtLoadAttempt("CPU", audio = false, contextTokens = 2048),
                LiteRtLoadAttempt("CPU", audio = false, contextTokens = 1024),
            ),
            ladder,
        )
    }

    @Test
    fun `on a device the GPU comes first and the last resort is still CPU text`() {
        val ladder = LiteRtLoadPlan.ladder(preferGpu = true, tryAudio = true, contextTokens = 2048)

        assertEquals(listOf("GPU", "GPU", "CPU", "CPU", "CPU"), ladder.map { it.backend })
        assertEquals(listOf(true, false, true, false, false), ladder.map { it.audio })
        assertEquals(LiteRtLoadAttempt("CPU", audio = false, contextTokens = 1024), ladder.last())
    }

    @Test
    fun `a model known to have no audio encoder is never loaded with one`() {
        val ladder = LiteRtLoadPlan.ladder(preferGpu = true, tryAudio = false, contextTokens = 2048)
        assertTrue(ladder.none { it.audio })
        assertEquals(3, ladder.size)

        val small = LiteRtLoadPlan.ladder(preferGpu = false, tryAudio = false, contextTokens = 1024)
        assertEquals(listOf(LiteRtLoadAttempt("CPU", audio = false, contextTokens = 1024)), small)
    }

    // --------------------------------------------------------------------------- prompt budget

    private val instruction = "You are VaniGuru. Answer from the context block in simple Hinglish."
    private val learner = "Learner said: sound ki speed kya hoti hai?"

    private fun prompt(passages: String) =
        "$instruction\n${LlmPromptProtocol.wrapContext(passages)}\n" +
            "${LlmPromptProtocol.wrapGrounded("Sound hawa mein lagbhag 340 metre prati second chalti hai.")}\n$learner"

    @Test
    fun `a prompt that fits is passed through untouched`() {
        val text = prompt("Passage 1: Sound travels through a medium.")
        assertSame(text, LlmPromptBudget.fit(text, LlmPromptBudget.promptTokens(2048, 128)))
    }

    @Test
    fun `the budget leaves room for the answer and the chat template`() {
        val budget = LlmPromptBudget.promptTokens(contextTokens = 2048, outputTokens = 256)
        assertTrue(budget < 2048 - 256)
        assertTrue(budget > 1500)
        assertEquals(1, LlmPromptBudget.promptTokens(contextTokens = 100, outputTokens = 500))
    }

    @Test
    fun `an over-long prompt loses the end of its passages and nothing else`() {
        val sentence = "The speed of sound depends on the medium through which it travels. "
        val text = prompt("Passage 1: " + sentence.repeat(120))
        val budget = 600
        assertTrue(LlmPromptBudget.estimateTokens(text) > budget)

        val fitted = LlmPromptBudget.fit(text, budget)

        assertTrue(LlmPromptBudget.estimateTokens(fitted) <= budget)
        assertTrue(fitted.startsWith(instruction))
        assertTrue(fitted.endsWith(learner))
        assertEquals(
            "Sound hawa mein lagbhag 340 metre prati second chalti hai.",
            LlmPromptProtocol.extractGrounded(fitted),
        )
        val context = LlmPromptProtocol.extractContext(fitted)
        assertNotNull(context)
        assertTrue(context!!.startsWith("Passage 1: The speed of sound"))
        assertTrue(context.endsWith("travels.")) // cut at a sentence, not mid-word
        assertTrue(context.length > 1_000)
    }

    @Test
    fun `when even the passages gone is not enough the instruction and the learner's words survive`() {
        val text = prompt("Passage 1: " + "word ".repeat(400))
        val fitted = LlmPromptBudget.fit(text, 40)

        assertTrue(LlmPromptBudget.estimateTokens(fitted) <= 40)
        assertNull(LlmPromptProtocol.extractContext(fitted))
        assertTrue(fitted.startsWith("You are VaniGuru."))
        assertTrue(fitted.endsWith("kya hoti hai?"))
        assertTrue(fitted.contains("..."))
    }

    @Test
    fun `a long prompt with no context block is cut in the middle`() {
        val text = "$instruction " + "filler ".repeat(600) + learner
        val fitted = LlmPromptBudget.fit(text, 200)

        assertTrue(LlmPromptBudget.estimateTokens(fitted) <= 200)
        assertTrue(fitted.startsWith(instruction))
        assertTrue(fitted.endsWith(learner))
    }

    @Test
    fun `Devanagari is costed higher than Roman text`() {
        val roman = LlmPromptBudget.estimateTokens("dhvani kya hai ".repeat(10))
        val devanagari = LlmPromptBudget.estimateTokens("ध्वनि क्या है ".repeat(10))
        assertEquals(50, roman) // 150 ASCII characters at three per token
        assertEquals(65, devanagari) // 110 Devanagari code points at two per token, 30 spaces at three
        assertEquals(0, LlmPromptBudget.estimateTokens(""))
        assertEquals(1, LlmPromptBudget.estimateTokens("क"))
    }
}
