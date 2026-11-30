package com.vaniguru.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IntentRouterTest {

    private val ohm = FakeCurriculumRepository.OHMS_LAW
    private val photo = FakeCurriculumRepository.PHOTOSYNTHESIS

    private fun route(
        text: String,
        mode: AppMode = AppMode.STUDENT,
        topic: Topic? = null,
        vivaPending: Boolean = false,
    ) = IntentRouter.route(text, mode, topic, vivaPending)

    // --- the six intents -------------------------------------------------------------------

    @Test
    fun `a recognised topic in student mode is a doubt`() {
        assertEquals(VoiceIntent.DOUBT, route("Class 9 Science, Ohm's law samjhao.", topic = ohm))
        assertEquals(VoiceIntent.DOUBT, route("Ohm's law", topic = ohm))
        assertEquals(VoiceIntent.DOUBT, route("photosynthesis kya hota hai", topic = photo))
    }

    @Test
    fun `a recognised topic in teacher mode is teacher prep`() {
        assertEquals(
            VoiceIntent.TEACHER_PREP,
            route("Photosynthesis ko gaon ke example se kaise samjhau?", AppMode.TEACHER, photo),
        )
    }

    @Test
    fun `viva triggers in Hinglish and English start a viva`() {
        val triggers = listOf(
            "Chapter 4 ka viva lo",
            "Viva quiz",
            "viva",
            "Quiz karo",
            "mera test lo",
            "Test lo",
            "please take my test",
            "VIVA!",
            "वाइवा लो",
        )
        for (text in triggers) {
            assertEquals(text, VoiceIntent.VIVA_START, route(text))
            assertTrue(text, IntentRouter.isVivaTrigger(text))
        }
    }

    @Test
    fun `a viva trigger wins over a topic and over teacher mode`() {
        assertEquals(VoiceIntent.VIVA_START, route("Ohm's law ka viva lo", topic = ohm))
        assertEquals(VoiceIntent.VIVA_START, route("Photosynthesis quiz", AppMode.TEACHER, photo))
    }

    @Test
    fun `words that only look like a viva trigger do not start one`() {
        assertEquals(VoiceIntent.DOUBT, route("litmus test kya hota hai", topic = ohm))
        assertFalse(IntentRouter.isVivaTrigger("litmus test kya hota hai"))
        assertFalse(IntentRouter.isVivaTrigger("vivah kab hai"))
        assertFalse(IntentRouter.isVivaTrigger("yeh contest lo"))
    }

    @Test
    fun `everything is a viva answer while a viva question is pending`() {
        assertEquals(VoiceIntent.VIVA_ANSWER, route("volt", vivaPending = true))
        assertEquals(VoiceIntent.VIVA_ANSWER, route("viva quiz", vivaPending = true))
        assertEquals(VoiceIntent.VIVA_ANSWER, route("Ohm's law samjhao", topic = ohm, vivaPending = true))
        assertEquals(VoiceIntent.VIVA_ANSWER, route("pata nahi", AppMode.TEACHER, vivaPending = true))
        assertEquals(VoiceIntent.VIVA_ANSWER, route("", vivaPending = true))
    }

    @Test
    fun `a request to explain with no recognisable topic is vague`() {
        val vague = listOf(
            "Yeh formula samjhao",
            "yeh samjhao",
            "explain this",
            "mujhe ek doubt hai",
            "Chapter 4 samjhaiye",
            "ek sawal hai",
            "यह समझाओ",
        )
        for (text in vague) assertEquals(text, VoiceIntent.VAGUE, route(text))
    }

    @Test
    fun `a generic request stays vague even when the lookup matched a filler word`() {
        // A full-text search can match "formula" inside a topic's keywords.
        assertEquals(VoiceIntent.VAGUE, route("Yeh formula samjhao", topic = ohm))
        assertEquals(VoiceIntent.VAGUE, route("class 9 science ka sawal samjhao", AppMode.TEACHER, ohm))
    }

    @Test
    fun `anything else with no topic is out of syllabus`() {
        val outside = listOf(
            "aaj ka cricket score kya hai",
            "Aaj ka cricket score kya hai?",
            "mausam kaisa hai",
            "tell me a joke",
            "",
            "   ",
            "?!",
        )
        for (text in outside) assertEquals(text, VoiceIntent.OUT_OF_SYLLABUS, route(text))
        assertEquals(VoiceIntent.OUT_OF_SYLLABUS, route("gaana sunao", AppMode.TEACHER))
    }

    @Test
    fun `routing is deterministic`() {
        repeat(3) {
            assertEquals(VoiceIntent.DOUBT, route("Ohm's law samjhao", topic = ohm))
            assertEquals(VoiceIntent.VAGUE, route("Yeh formula samjhao"))
        }
    }

    // --- normalisation ---------------------------------------------------------------------

    @Test
    fun `normalize lower-cases and drops apostrophes and collapses punctuation`() {
        assertEquals("class 9 science ohms law samjhao", IntentRouter.normalize("Class 9 Science, Ohm's law samjhao."))
        assertEquals("v i r", IntentRouter.normalize("  V = I × R  "))
        assertEquals("", IntentRouter.normalize(" ?! "))
        assertEquals("one half", IntentRouter.normalize("one-half"))
    }

    @Test
    fun `normalize keeps Devanagari and Tamil words intact`() {
        assertEquals("यह समझाओ", IntentRouter.normalize("यह समझाओ।"))
        assertEquals("क्विज़ लो", IntentRouter.normalize("क्विज़ लो!"))
        assertEquals("ஒளிச்சேர்க்கை", IntentRouter.normalize("ஒளிச்சேர்க்கை?"))
    }

    // --- keyword evaluation ----------------------------------------------------------------

    @Test
    fun `an answer containing an expected keyword is correct`() {
        val keys = ohm.socraticExpectedKeywords
        assertTrue(IntentRouter.matchesAnyKeyword("Kam hoga", keys))
        assertTrue(IntentRouter.matchesAnyKeyword("current ghatega", keys))
        assertTrue(IntentRouter.matchesAnyKeyword("It will DECREASE.", keys))
        assertTrue(IntentRouter.matchesAnyKeyword("aadha ho jayega", keys))
        assertTrue(IntentRouter.matchesAnyKeyword("one-half", keys))
    }

    @Test
    fun `an answer without any expected keyword is wrong`() {
        val keys = ohm.socraticExpectedKeywords
        assertFalse(IntentRouter.matchesAnyKeyword("badhega", keys))
        assertFalse(IntentRouter.matchesAnyKeyword("pata nahi", keys))
        assertFalse(IntentRouter.matchesAnyKeyword("", keys))
        assertFalse(IntentRouter.matchesAnyKeyword("kam hoga", emptyList()))
        assertFalse(IntentRouter.matchesAnyKeyword("kam hoga", listOf("", "  ")))
    }

    @Test
    fun `short keywords do not match inside unrelated words`() {
        assertFalse(IntentRouter.matchesAnyKeyword("ekam hoga", listOf("kam")))
        assertTrue(IntentRouter.matchesAnyKeyword("kamti hoga", listOf("kam")))
        assertFalse(IntentRouter.matchesAnyKeyword("15", listOf("5")))
        assertTrue(IntentRouter.matchesAnyKeyword("hypotenuse 5 hoga", listOf("5")))
        assertFalse(IntentRouter.matchesAnyKeyword("phir se batao", listOf("ph")))
        assertTrue(IntentRouter.matchesAnyKeyword("iska pH 7 hai", listOf("ph")))
    }

    @Test
    fun `multi-word and symbol keywords are normalised before matching`() {
        assertTrue(IntentRouter.matchesAnyKeyword("woh Carbon-Dioxide lete hain", listOf("carbon dioxide")))
        assertTrue(IntentRouter.matchesAnyKeyword("V = I R", listOf("v = i × r", "v i r")))
        assertTrue(IntentRouter.matchesAnyKeyword("photosynthesis", listOf("synthesis")))
    }

    // --- Viva triggers in the newer languages (docs/REVAMP_SPEC.md §00.4.1) ------------------

    @Test
    fun `viva words of the newer languages start a viva`() {
        for (words in listOf("ভাইভা নাও", "వైవా తీసుకో", "وائیوا لو", "ਵਾਈਵਾ ਲਓ", "വൈവ എടുക്കൂ", "व्हायवा घ्या")) {
            assertTrue(words, IntentRouter.isVivaTrigger(words))
        }
    }

    @Test
    fun `a viva request or a request to explain a recognised topic abandons a pending viva question`() {
        assertTrue(IntentRouter.abandonsViva("Class 9 Science, Ohm's law samjhao.", ohm))
        assertTrue(IntentRouter.abandonsViva("Photosynthesis ko gaon ke example se kaise samjhau?", photo))
        assertTrue(IntentRouter.abandonsViva("please explain photosynthesis", photo))
        assertTrue(IntentRouter.abandonsViva("viva lo", null))
        assertTrue(IntentRouter.abandonsViva("Photosynthesis quiz", photo))
    }

    @Test
    fun `an answer keeps the pending viva question`() {
        // Naming a topic is what many answers do.
        assertFalse(IntentRouter.abandonsViva("ohm", ohm))
        assertFalse(IntentRouter.abandonsViva("Ohm's law ka formula", ohm))
        // A request to explain with no recognised topic.
        assertFalse(IntentRouter.abandonsViva("samajh nahi aaya", null))
        assertFalse(IntentRouter.abandonsViva("Yeh formula samjhao", ohm))
        assertFalse(IntentRouter.abandonsViva("pata nahi", null))
        assertFalse(IntentRouter.abandonsViva("", null))
    }

    @Test
    fun `only a viva trigger or an explaining verb makes a viva answer worth a topic lookup`() {
        assertTrue(IntentRouter.mayAbandonViva("Ohm's law samjhao"))
        assertTrue(IntentRouter.mayAbandonViva("samajh nahi aaya"))
        assertTrue(IntentRouter.mayAbandonViva("quiz"))
        assertFalse(IntentRouter.mayAbandonViva("ohm"))
        assertFalse(IntentRouter.mayAbandonViva("Ohm's law ka formula"))
        assertFalse(IntentRouter.mayAbandonViva("Mera jawab number 1"))
        assertFalse(IntentRouter.mayAbandonViva(""))
    }

    @Test
    fun `explain cues are recognised`() {
        assertTrue(IntentRouter.isExplainRequest("yeh samjhao"))
        assertTrue(IntentRouter.isExplainRequest("Please EXPLAIN"))
        assertTrue(IntentRouter.isExplainRequest("ek formula"))
        assertFalse(IntentRouter.isExplainRequest("aaj ka cricket score kya hai"))
        assertFalse(IntentRouter.isExplainRequest("kam hoga"))
    }
}
