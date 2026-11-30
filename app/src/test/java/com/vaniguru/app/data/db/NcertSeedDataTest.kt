package com.vaniguru.app.data.db

import com.vaniguru.app.domain.Topic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NcertSeedDataTest {

    private val topics = NcertSeedData.topics

    private fun wordCount(text: String): Int = text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }

    private fun analogyPart(topic: Topic): String =
        topic.teacherAnalogy.substringBefore(NcertSeedData.DISCUSSION_MARKER).trim()

    private fun questionPart(topic: Topic): String =
        topic.teacherAnalogy.substringAfter(NcertSeedData.DISCUSSION_MARKER).trim()

    /** Every string of a topic that the TTS engine may speak. */
    private fun spokenTexts(topic: Topic): List<String> = buildList {
        add(topic.title)
        add(topic.hinglishExplanation)
        add(topic.socraticQuestion)
        add(topic.socraticPraise)
        add(topic.socraticCorrection)
        add(topic.teacherAnalogy)
        for (viva in topic.vivaQuestions) {
            add(viva.question)
            add(viva.answer)
        }
    }

    // ---- ids ----

    @Test
    fun `the pack holds exactly the 12 KRD topic ids in order`() {
        val expected = listOf(
            "ohms_law",
            "photosynthesis",
            "pythagoras_theorem",
            "fractions_decimals",
            "acids_bases_salts",
            "newtons_laws",
            "linear_equations",
            "trigonometry",
            "light_reflection_refraction",
            "digestive_system",
            "quadratic_equations",
            "cell_structure",
        )
        assertEquals(expected, topics.map { it.id })
        assertEquals(expected, NcertSeedData.topicIds)
    }

    @Test
    fun `ids and titles are unique and byId finds each topic`() {
        assertEquals(12, topics.map { it.id }.toSet().size)
        assertEquals(12, topics.map { it.title }.toSet().size)
        for (topic in topics) {
            assertEquals(topic, NcertSeedData.byId(topic.id))
        }
        assertNull(NcertSeedData.byId("organic_chemistry"))
    }

    @Test
    fun `grade and subject are filled in`() {
        for (topic in topics) {
            assertTrue(topic.id, topic.grade.matches(Regex("\\d{1,2}(-\\d{1,2})?")))
            assertTrue(topic.id, topic.subject == "Science" || topic.subject == "Math")
        }
    }

    // ---- explanations ----

    @Test
    fun `explanations are 35 to 50 words`() {
        for (topic in topics) {
            val words = wordCount(topic.hinglishExplanation)
            assertTrue("${topic.id} explanation has $words words", words in 35..50)
        }
    }

    @Test
    fun `explanations carry an everyday analogy cue`() {
        val cues = listOf("socho", "samjho", "jaise")
        for (topic in topics) {
            val text = topic.hinglishExplanation.lowercase()
            assertTrue("${topic.id} explanation has no analogy cue", cues.any { text.contains(it) })
        }
    }

    // ---- required wording ----

    @Test
    fun `Ohm's Law uses the wording the KRD requires`() {
        val ohm = assertNotNullTopic("ohms_law")
        assertTrue(
            ohm.hinglishExplanation.startsWith(
                "Ohm's Law kehta hai ki voltage, current aur resistance ka rishta V = I × R hota hai. " +
                    "Paani ke pipe ko socho—voltage pressure hai, current bahav, aur resistance rukawat.",
            ),
        )
        assertEquals(
            "Ab batao, agar resistance double ho jaye toh current badhega ya kam hoga?",
            ohm.socraticQuestion,
        )
        for (keyword in listOf("kam", "decrease", "aadha", "half", "ghat")) {
            assertTrue("missing keyword $keyword", keyword in ohm.socraticExpectedKeywords)
        }
        assertTrue(ohm.socraticPraise.contains("numerical example"))
        assertTrue(ohm.socraticCorrection.contains("ulte"))
        assertTrue(ohm.socraticCorrection.contains("aadha"))
    }

    @Test
    fun `Photosynthesis teacher analogy is the kitchen one`() {
        val analogy = analogyPart(assertNotNullTopic("photosynthesis")).lowercase()
        assertTrue(analogy.contains("rasoi"))
        assertTrue(analogy.contains("chulha"))
        assertTrue(analogy.contains("gas ki lau"))
        assertTrue(analogy.contains("dhoop"))
        assertTrue(analogy.contains("jadein"))
        assertTrue(analogy.contains("paani"))
        assertTrue(analogy.contains("patti"))
    }

    // ---- Socratic check-in ----

    @Test
    fun `Socratic questions are questions with usable keywords`() {
        for (topic in topics) {
            assertTrue(topic.id, topic.socraticQuestion.startsWith("Ab batao,"))
            assertTrue(topic.id, topic.socraticQuestion.endsWith("?"))
            assertKeywordsUsable(topic.id, topic.socraticExpectedKeywords)
            assertTrue(topic.id, topic.socraticPraise.isNotBlank())
            assertTrue(topic.id, topic.socraticCorrection.isNotBlank())
        }
    }

    @Test
    fun `Socratic correction states an answer that would itself be accepted`() {
        for (topic in topics) {
            val correction = topic.socraticCorrection.lowercase()
            assertTrue(
                "${topic.id} correction never says the expected answer",
                topic.socraticExpectedKeywords.any { correction.contains(it) },
            )
        }
    }

    // ---- viva ----

    @Test
    fun `every topic has exactly 3 viva questions`() {
        for (topic in topics) {
            assertEquals(topic.id, 3, topic.vivaQuestions.size)
            assertEquals(topic.id, 3, topic.vivaQuestions.map { it.question }.toSet().size)
        }
    }

    @Test
    fun `viva questions have lower-case keywords and a short model answer`() {
        for (topic in topics) {
            for (viva in topic.vivaQuestions) {
                val label = "${topic.id}: ${viva.question}"
                assertTrue(label, viva.question.endsWith("?"))
                assertKeywordsUsable(label, viva.expectedKeywords)
                assertTrue(label, viva.answer.endsWith("."))
                val answerWords = wordCount(viva.answer)
                assertTrue("$label answer has $answerWords words", answerWords in 4..20)
            }
        }
    }

    @Test
    fun `each viva model answer contains one of its own expected keywords`() {
        for (topic in topics) {
            for (viva in topic.vivaQuestions) {
                val answer = viva.answer.lowercase()
                assertTrue(
                    "${topic.id}: \"${viva.answer}\" would be marked wrong",
                    viva.expectedKeywords.any { answer.contains(it) },
                )
            }
        }
    }

    // ---- teacher analogy ----

    @Test
    fun `teacher analogies are 110 to 150 words before the discussion questions`() {
        for (topic in topics) {
            val words = wordCount(analogyPart(topic))
            assertTrue("${topic.id} analogy has $words words", words in 110..150)
        }
    }

    @Test
    fun `the whole teacher script stays within 150 words, about a minute of speech`() {
        for (topic in topics) {
            val words = wordCount(topic.teacherAnalogy)
            assertTrue("${topic.id} teacher script has $words words", words in 110..150)
        }
    }

    @Test
    fun `teacher analogies end with exactly 2 classroom discussion questions`() {
        for (topic in topics) {
            val script = topic.teacherAnalogy
            assertEquals(topic.id, 1, Regex(Regex.escape(NcertSeedData.DISCUSSION_MARKER)).findAll(script).count())
            assertEquals("${topic.id} total question marks", 2, script.count { it == '?' })
            assertFalse("${topic.id} analogy must not ask questions", analogyPart(topic).contains('?'))

            val questions = questionPart(topic)
            assertTrue(topic.id, questions.startsWith("Pehla sawal:"))
            assertTrue(topic.id, questions.contains("? Doosra sawal:"))
            assertTrue(topic.id, questions.endsWith("?"))
        }
    }

    @Test
    fun `teacher analogies speak to the teacher with a village or kitchen picture`() {
        val settings = listOf(
            "gaon", "rasoi", "khet", "talaab", "tanki", "mistri", "dukaan", "kisan", "roti", "maidan",
        )
        for (topic in topics) {
            val analogy = analogyPart(topic).lowercase()
            assertTrue("${topic.id} has no village or kitchen setting", settings.any { analogy.contains(it) })
        }
    }

    // ---- TTS safety ----

    @Test
    fun `spoken text has no markdown and no symbols a TTS engine reads badly`() {
        val forbidden = "*#_[]{}<>|\\`~^/&%@+()\"=×;\n\t"
        for (topic in topics) {
            for (text in spokenTexts(topic)) {
                // The KRD dictates "V = I × R" for the Ohm's Law explanation, word for word.
                val checked = if (text == topic.hinglishExplanation && topic.id == "ohms_law") {
                    text.replace("V = I × R", "V I R")
                } else {
                    text
                }
                val bad = checked.filter { it in forbidden }
                assertTrue("${topic.id}: \"$bad\" in \"$text\"", bad.isEmpty())
                assertEquals("${topic.id}: stray whitespace in \"$text\"", text.trim(), text)
                assertFalse("${topic.id}: double space in \"$text\"", text.contains("  "))
            }
        }
    }

    @Test
    fun `spoken text is Roman script`() {
        for (topic in topics) {
            for (text in spokenTexts(topic)) {
                val nonLatin = text.filter { it.isLetter() && it !in 'a'..'z' && it !in 'A'..'Z' }
                assertTrue("${topic.id}: non-Roman letters \"$nonLatin\"", nonLatin.isEmpty())
            }
        }
    }

    // ---- search keywords ----

    @Test
    fun `search keywords are lower-case words that survive the FTS sanitiser`() {
        for (topic in topics) {
            assertTrue(topic.id, topic.keywords.isNotBlank())
            assertEquals(topic.id, topic.keywords.lowercase(), topic.keywords)
            val words = topic.keywords.split(' ')
            assertEquals("${topic.id} has duplicate keywords", words.size, words.toSet().size)
            for (word in words) {
                assertTrue("${topic.id}: bad keyword \"$word\"", word.matches(Regex("[a-z]{3,}")))
                assertEquals(
                    "${topic.id}: keyword \"$word\" is a stop word and can never match",
                    1,
                    FtsQuerySanitizer.terms(word).size,
                )
            }
        }
    }

    // ---- storage mapping ----

    @Test
    fun `entity mapping round-trips every topic`() {
        topics.forEachIndexed { index, topic ->
            val entity = TopicEntity.fromDomain(topic, rowId = index + 1)
            assertEquals(index + 1, entity.rowId)
            assertEquals(topic, entity.toDomain())
        }
    }

    @Test
    fun `viva questions JSON round-trips for every topic`() {
        for (topic in topics) {
            val json = TopicJsonCodec.encodeVivaQuestions(topic.vivaQuestions)
            assertEquals(topic.id, topic.vivaQuestions, TopicJsonCodec.decodeVivaQuestions(json))
            assertEquals(
                topic.id,
                topic.socraticExpectedKeywords,
                TopicJsonCodec.decodeStrings(TopicJsonCodec.encodeStrings(topic.socraticExpectedKeywords)),
            )
        }
    }

    private fun assertNotNullTopic(id: String): Topic {
        val topic = NcertSeedData.byId(id)
        assertNotNull("missing topic $id", topic)
        return topic!!
    }

    private fun assertKeywordsUsable(label: String, keywords: List<String>) {
        assertTrue("$label has no expected keywords", keywords.isNotEmpty())
        assertEquals("$label has duplicate keywords", keywords.size, keywords.toSet().size)
        for (keyword in keywords) {
            assertTrue("$label has a blank keyword", keyword.isNotBlank())
            assertEquals("$label keyword \"$keyword\" has stray spaces", keyword.trim(), keyword)
            assertEquals("$label keyword \"$keyword\" is not lower-case", keyword.lowercase(), keyword)
        }
    }
}
