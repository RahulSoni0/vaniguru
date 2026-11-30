package com.vaniguru.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** docs/VOICE_PLAN.md A7: the passage's best sentences for the question, in book order. */
class PassageFocusTest {

    private val chunk = "In 1827, a German physicist Georg Simon Ohm found out the relationship between the current I, " +
        "flowing in a metallic wire and the potential difference across its terminals. " +
        "The potential difference, V, across the ends of a given metallic wire in an electric circuit is directly " +
        "proportional to the current flowing through it, provided its temperature remains the same. This is called Ohm's law. " +
        "In other words V is proportional to I. The constant of proportionality R is called resistance. " +
        "The SI unit of resistance is ohm, represented by the Greek letter omega."

    @Test
    fun `the sentence that answers comes first even when it is not the head`() {
        val out = PassageFocus.best(chunk, "resistance ki SI unit kya hai", 200)
        assertTrue(out, out.contains("SI unit of resistance is ohm"))
        assertTrue(out.length <= 200)
    }

    @Test
    fun `book order is kept`() {
        val out = PassageFocus.best(chunk, "Ohm's law potential difference current", 300)
        val positions = TextShaping.sentences(out).map { chunk.indexOf(it.trim()) }
        assertTrue(out, positions.all { it >= 0 } && positions == positions.sorted())
    }

    @Test
    fun `short text and unrelated questions fall back to the head`() {
        assertEquals("short text", PassageFocus.best("short text", "anything", 300))
        assertEquals(TextShaping.clip(chunk, 150), PassageFocus.best(chunk, "cricket team players", 150))
    }
}
