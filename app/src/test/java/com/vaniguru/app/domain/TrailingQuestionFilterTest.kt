package com.vaniguru.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** No answer ends with a question (docs/REVAMP_SPEC.md §00.3). */
class TrailingQuestionFilterTest {

    private fun run(vararg fragments: String): Pair<String, Boolean> {
        val filter = TrailingQuestionFilter()
        val out = StringBuilder()
        fragments.forEach { out.append(filter.accept(it)) }
        out.append(filter.finish())
        return out.toString() to filter.dropped
    }

    private fun words(text: String) = text.split(' ').filter { it.isNotEmpty() }.map { "$it " }.toTypedArray()

    @Test
    fun `a trailing question is dropped`() {
        val (text, dropped) = run(*words("Pitch frequency par depend karti hai. Zyada frequency matlab zyada pitch. Kya aap samjhe?"))
        assertEquals("Pitch frequency par depend karti hai. Zyada frequency matlab zyada pitch. ", text)
        assertTrue(dropped)
    }

    @Test
    fun `a question in the middle of an answer is kept`() {
        val (text, dropped) = run(*words("Kya aap jaante hain? Paudhe dhoop se khana banate hain."))
        assertEquals("Kya aap jaante hain? Paudhe dhoop se khana banate hain. ", text)
        assertFalse(dropped)
    }

    @Test
    fun `Hindi and Urdu question marks count`() {
        assertEquals("यह सही है। ", run(*words("यह सही है। क्या आप समझे?")).first)
        assertEquals("یہ صحیح ہے۔ ", run(*words("یہ صحیح ہے۔ کیا آپ سمجھے؟")).first)
    }

    @Test
    fun `a closing Hinglish question without a question mark is dropped too`() {
        val (text, dropped) = run(*words("Current kam ho jayega. Batao kitna kam hoga."))
        assertEquals("Current kam ho jayega. ", text)
        assertTrue(dropped)
    }

    @Test
    fun `an answer without question sentences is released sentence by sentence, holding nothing back`() {
        val filter = TrailingQuestionFilter()
        assertEquals("", filter.accept("Pitch frequency "))
        assertEquals("", filter.accept("par depend karti hai."))
        // The boundary is known once the next sentence starts.
        assertEquals("Pitch frequency par depend karti hai. ", filter.accept(" Zyada"))
        assertEquals("", filter.accept(" frequency."))
        assertEquals("Zyada frequency.", filter.finish())
        assertFalse(filter.dropped)
    }

    @Test
    fun `an answer that is only one question is kept rather than left empty`() {
        val (text, dropped) = run(*words("Kya aap jaante hain?"))
        assertEquals("Kya aap jaante hain? ", text)
        assertFalse(dropped)
    }
}
