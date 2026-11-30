package com.vaniguru.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fixed greeting templates (docs/REVAMP_SPEC.md §0.3, §0.4, §00.7): no picture, no name, no class. */
class GreetingTemplatesTest {

    private val h = AppLanguage.HINGLISH

    private fun words(text: String) = text.split(Regex("\\s+")).count { it.isNotEmpty() }

    @Test
    fun `the entry greeting is the fuller intro and reads the example question last`() {
        val text = Phrases.greetingFor(GreetingKind.FIRST, GreetingArgs(exampleQuestion = "Ohm's law kya hai?"), h, micOff = false)
        assertEquals(
            "Namaste! Main VaniGuru hoon, aapka offline AI tutor. Class 6 se 12 tak, har subject ke sawal ka " +
                "jawab NCERT kitaabon se milega, bina internet ke. Bas mic dabaiye aur apni bhasha mein bolkar " +
                "poochiye. Teacher hain toh lesson ki taiyaari bhi yahin kijiye. Practice ke liye boliye: Viva lo. " +
                "Yahan kuch bhi save nahi hota. Jaise poochiye: Ohm's law kya hai?",
            text,
        )
    }

    @Test
    fun `the intro is 50 to 70 words and says what VaniGuru is in Hinglish, Hindi and English`() {
        // docs/REVAMP_SPEC.md §00.7 / acceptance 12.
        for (language in listOf(AppLanguage.HINGLISH, AppLanguage.HINDI, AppLanguage.ENGLISH)) {
            val text = Phrases.greetingFor(GreetingKind.FIRST, GreetingArgs(), language, micOff = false)
            assertTrue("$language ${words(text)}: $text", words(text) in 50..70)
            assertTrue(text, text.contains("NCERT"))
            assertTrue(text, text.contains("12"))
        }
        val hinglish = Phrases.intro(h).lowercase()
        for (part in listOf("offline", "class 6 se 12", "ncert", "har subject", "apni bhasha", "teacher", "viva", "save nahi", "jaise poochiye")) {
            assertTrue(part, hinglish.contains(part))
        }
        val english = Phrases.intro(AppLanguage.ENGLISH).lowercase()
        for (part in listOf("offline", "classes 6 to 12", "ncert", "any subject", "your own language", "teachers", "viva", "nothing you say is saved", "try asking")) {
            assertTrue(part, english.contains(part))
        }
    }

    @Test
    fun `every language has its intro, with the example last`() {
        for (language in AppLanguage.entries) {
            val text = Phrases.greetingFor(GreetingKind.FIRST, GreetingArgs(exampleQuestion = "Q?"), language, micOff = false)
            assertTrue(language.name, text.endsWith("Q?"))
            assertTrue(language.name, text.contains("NCERT"))
            assertTrue(language.name, words(text) >= 30)
        }
    }

    @Test
    fun `the old avatar and class arguments are ignored`() {
        val text = Phrases.greetingFor(
            GreetingKind.FIRST,
            GreetingArgs(avatarName = "Tota", grade = 9, reviewTopic = "Electricity", exampleQuestion = "Ohm's law kya hai?"),
            h,
            micOff = false,
        )
        assertFalse(text, text.contains("Tota"))
        assertFalse(text, text.contains("class 9"))
        assertFalse(text, text.contains("Electricity"))
    }

    @Test
    fun `the entry greeting with the mic off says to tap a question instead`() {
        val text = Phrases.greetingFor(GreetingKind.FIRST, GreetingArgs(), h, micOff = true)
        assertTrue(text, text.contains("Mic band hai, toh neeche ka sawal dabaiye."))
        assertFalse(text, text.contains("Bas mic dabaiye"))
        assertTrue(text, text.endsWith("Jaise poochiye: Ohm's law kya hai?"))
    }

    @Test
    fun `the English entry greeting`() {
        val text = Phrases.greetingFor(GreetingKind.FIRST, GreetingArgs(exampleQuestion = "What is Ohm's law?"), AppLanguage.ENGLISH, false)
        assertEquals(
            "Hello! I'm VaniGuru, your offline AI tutor. Ask about any subject from classes 6 to 12 and I'll answer " +
                "from the NCERT books, with no internet needed. Just tap the mic and ask in your own language. " +
                "Teachers can prepare lessons here too. To practise, say: take a viva. Nothing you say is saved. " +
                "Try asking: What is Ohm's law?",
            text,
        )
    }

    @Test
    fun `New session greets plainly`() {
        assertEquals("New session. Mic dabakar sawal poochiye.", Phrases.greetingFor(GreetingKind.PLAIN, GreetingArgs(), h, false))
        assertEquals("New session. Mic band hai, neeche ka sawal dabaiye.", Phrases.greetingFor(GreetingKind.PLAIN, GreetingArgs(), h, true))
        assertEquals("New session. Tap the mic and ask a question.", Phrases.greetingFor(GreetingKind.PLAIN, GreetingArgs(), AppLanguage.ENGLISH, false))
    }

    @Test
    fun `no greeting in any language names an avatar, a class or a guest`() {
        val banned = listOf(
            "nishaan", "निशान", "picture", "அடையாளம்", "tota", "titli", "khargosh", "parrot", "mehmaan", "मेहमान",
            "class 9", "कक्षा 9", "9 ஆம்", "pichhli baar", "last time",
        )
        val args = GreetingArgs(avatarName = "Tota", grade = 9, reviewTopic = "Electricity", recentTopic = "Sound", exampleQuestion = "Q?")
        for (language in AppLanguage.entries) for (kind in GreetingKind.entries) for (micOff in listOf(false, true)) {
            val text = Phrases.greetingFor(kind, args, language, micOff).lowercase()
            for (word in banned) assertFalse("$language $kind: $text", text.contains(word.lowercase()))
            assertFalse(text, text.contains("kal "))
            assertFalse(text, text.contains("math ya science"))
            assertTrue(text, text.isNotBlank())
        }
        assertTrue(Phrases.greetingFor(GreetingKind.FIRST, GreetingArgs(), AppLanguage.HINDI, false).any { it in 'ऀ'..'ॿ' })
        assertTrue(Phrases.greetingFor(GreetingKind.PLAIN, GreetingArgs(), AppLanguage.TAMIL, false).any { it in '஀'..'௿' })
    }
}
