package com.vaniguru.app.engine.llm

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OfflineRagFallbackEngineTest {

    private val grounded =
        "Ohm's Law kehta hai ki voltage, current aur resistance ka rishta V = I × R hota hai. " +
            "Paani ke pipe ko socho, voltage pressure hai, current bahav, aur resistance rukawat."

    private val groundedWords = grounded.split(" ")

    private fun promptWith(curated: String): String =
        "Hinglish mein 35 se 50 shabdon mein samjhao.\n" +
            "${LlmPromptProtocol.wrapGrounded(curated)}\n" +
            "Learner: Class 9 Science, Ohm's law samjhao."

    @Test
    fun `reports the offline label and initialises without a model`() = runTest {
        val engine = OfflineRagFallbackEngine()

        assertTrue(engine.initialize().isSuccess)
        assertEquals("Offline RAG", engine.engineLabel)
    }

    @Test
    fun `streams the grounded block one word at a time`() = runTest {
        val engine = OfflineRagFallbackEngine()

        val pieces = engine.generateStream(promptWith(grounded)).toList()

        assertEquals(groundedWords.map { "$it " }, pieces)
        assertEquals(grounded, pieces.joinToString(separator = "").trimEnd())
    }

    @Test
    fun `waits the injected delay between words`() = runTest {
        val engine = OfflineRagFallbackEngine(wordDelayMs = 40L)

        engine.generateStream(promptWith(grounded)).toList()

        assertEquals((groundedWords.size - 1) * 40L, currentTime)
    }

    @Test
    fun `uses the 25 ms pace of the spec by default`() = runTest {
        val engine = OfflineRagFallbackEngine()

        engine.generateStream(promptWith("ek do teen")).toList()

        assertEquals(50L, currentTime)
    }

    @Test
    fun `collapses line breaks and repeated spaces in the grounded block`() = runTest {
        val engine = OfflineRagFallbackEngine()

        val curated = "Pehli line.\n\nDoosri   line.\tTeesri."

        val pieces = engine.generateStream(promptWith(curated)).toList()

        assertEquals(listOf("Pehli ", "line. ", "Doosri ", "line. ", "Teesri. "), pieces)
    }

    @Test
    fun `speaks the whole grounded block even when it is longer than maxTokens`() = runTest {
        val engine = OfflineRagFallbackEngine()

        val pieces = engine.generateStream(promptWith(grounded), maxTokens = 3).toList()

        assertEquals(groundedWords.size, pieces.size)
    }

    @Test
    fun `cancelling the collector stops emission`() = runTest {
        val engine = OfflineRagFallbackEngine(wordDelayMs = 100L)
        val received = mutableListOf<String>()
        val job = launch { engine.generateStream(promptWith(grounded)).collect { received += it } }

        advanceTimeBy(250L) // words at 0, 100 and 200 ms
        assertEquals(groundedWords.take(3).map { "$it " }, received)

        job.cancel()
        advanceUntilIdle()

        assertEquals(3, received.size)
        assertTrue(job.isCancelled)
    }

    @Test
    fun `cancelCurrentGeneration ends the stream normally and spares the next one`() = runTest {
        val engine = OfflineRagFallbackEngine(wordDelayMs = 100L)
        val received = mutableListOf<String>()
        val job = launch { engine.generateStream(promptWith(grounded)).collect { received += it } }

        advanceTimeBy(250L)
        engine.cancelCurrentGeneration()
        advanceUntilIdle()

        assertEquals(3, received.size)
        assertTrue(job.isCompleted)
        assertFalse(job.isCancelled)

        val next = engine.generateStream(promptWith(grounded)).toList()
        assertEquals(grounded, next.joinToString(separator = "").trimEnd())
    }

    @Test
    fun `speaks the out of syllabus line when the prompt has no grounded block`() = runTest {
        val engine = OfflineRagFallbackEngine()

        val spoken = engine.generateStream("Learner: black hole ke baare mein batao").toList()

        assertEquals(
            "Yeh topic abhi offline pack mein nahi hai. " +
                "Class 6 se 10 ka Math ya Science sawal poochiye.",
            spoken.joinToString(separator = "").trimEnd(),
        )
        assertTrue(spoken.all { it.endsWith(" ") })
    }

    @Test
    fun `treats an empty or unterminated grounded block as missing`() = runTest {
        val engine = OfflineRagFallbackEngine()
        val empty = "${LlmPromptProtocol.GROUNDED_OPEN}\n  \n${LlmPromptProtocol.GROUNDED_CLOSE}"
        val unterminated = "${LlmPromptProtocol.GROUNDED_OPEN} Ohm's Law kehta hai"

        for (prompt in listOf(empty, unterminated)) {
            val spoken = engine.generateStream(prompt).toList().joinToString(separator = "")
            assertEquals(OfflineRagFallbackEngine.OUT_OF_SYLLABUS_LINE, spoken.trimEnd())
        }
    }

    @Test
    fun `emits nothing once closed`() = runTest {
        val engine = OfflineRagFallbackEngine()

        engine.close()
        engine.close()

        assertEquals(emptyList<String>(), engine.generateStream(promptWith(grounded)).toList())
    }
}
