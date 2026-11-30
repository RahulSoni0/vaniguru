package com.vaniguru.app.data.db

import com.vaniguru.app.domain.VivaQuestion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TopicJsonCodecTest {

    private val awkward = listOf(
        "plain",
        "",
        "with \"double\" quotes",
        "Ohm's apostrophe",
        "back\\slash and /slash",
        "line\nbreak\r\nand\ttab",
        "control \u0001 \u001f chars",
        "form\u000Cfeed and back\bspace",
        "braces {a:[1,2]} and , commas",
        "देवनागरी कम आधा",
        "தமிழ்",
        "emoji 🙂 pair",
        "V = I × R",
    )

    @Test
    fun `string lists round-trip including awkward characters`() {
        val json = TopicJsonCodec.encodeStrings(awkward)
        assertEquals(awkward, TopicJsonCodec.decodeStrings(json))
    }

    @Test
    fun `empty lists round-trip`() {
        assertEquals("[]", TopicJsonCodec.encodeStrings(emptyList()))
        assertEquals(emptyList<String>(), TopicJsonCodec.decodeStrings("[]"))
        assertEquals("[]", TopicJsonCodec.encodeVivaQuestions(emptyList()))
        assertEquals(emptyList<VivaQuestion>(), TopicJsonCodec.decodeVivaQuestions("[]"))
    }

    @Test
    fun `viva questions round-trip including awkward characters`() {
        val questions = awkward.map { text ->
            VivaQuestion(question = "Q: $text?", expectedKeywords = awkward, answer = "A: $text.")
        } + VivaQuestion(question = "No keywords?", expectedKeywords = emptyList(), answer = "None.")
        val json = TopicJsonCodec.encodeVivaQuestions(questions)
        assertEquals(questions, TopicJsonCodec.decodeVivaQuestions(json))
    }

    @Test
    fun `encoder writes the documented JSON shape`() {
        val json = TopicJsonCodec.encodeVivaQuestions(
            listOf(VivaQuestion(question = "Kya?", expectedKeywords = listOf("a", "b"), answer = "Yeh.")),
        )
        assertEquals("""[{"question":"Kya?","expectedKeywords":["a","b"],"answer":"Yeh."}]""", json)
    }

    @Test
    fun `encoder never emits raw control characters`() {
        val json = TopicJsonCodec.encodeStrings(awkward)
        assertTrue(json.none { it < ' ' })
    }

    @Test
    fun `decoder tolerates whitespace key order and standard escapes`() {
        val json = """
            [
              { "answer" : "Sahi a\/b" ,
                "expectedKeywords" : [ "x" , "y" ] ,
                "question" : "Kaunsa\n?" }
            ]
        """.trimIndent()
        assertEquals(
            listOf(VivaQuestion(question = "Kaunsa\n?", expectedKeywords = listOf("x", "y"), answer = "Sahi a/b")),
            TopicJsonCodec.decodeVivaQuestions(json),
        )
    }

    @Test
    fun `malformed string lists are rejected with IllegalArgumentException`() {
        val malformed = listOf(
            "",
            "   ",
            "[",
            "]",
            "[\"a\"",
            "[\"a\",]",
            "[\"a\" \"b\"]",
            "[\"unterminated]",
            "[\"bad \\x escape\"]",
            "[\"bad \\u12 escape\"]",
            "[\"a\"] trailing",
            "[1, 2]",
            "[null]",
            "[true]",
            "\"not an array\"",
            "{\"a\":\"b\"}",
            "[[\"nested\"]]",
        )
        for (json in malformed) {
            assertThrows("should reject: $json", IllegalArgumentException::class.java) {
                TopicJsonCodec.decodeStrings(json)
            }
        }
    }

    @Test
    fun `malformed viva questions are rejected with IllegalArgumentException`() {
        val malformed = listOf(
            "",
            "{}",
            "[\"just a string\"]",
            "[{}]",
            "[{\"question\":\"q\",\"answer\":\"a\"}]",
            "[{\"question\":\"q\",\"expectedKeywords\":\"k\",\"answer\":\"a\"}]",
            "[{\"question\":\"q\",\"expectedKeywords\":[\"k\"]}]",
            "[{\"question\":\"q\" \"answer\":\"a\"}]",
            "[{\"question\"}]",
            "[{question:\"q\"}]",
            "[{\"question\":\"q\",\"expectedKeywords\":[\"k\"],\"answer\":\"a\"}",
        )
        for (json in malformed) {
            assertThrows("should reject: $json", IllegalArgumentException::class.java) {
                TopicJsonCodec.decodeVivaQuestions(json)
            }
        }
    }
}
