package com.vaniguru.app.ui

import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.AppMode
import com.vaniguru.app.ui.main.MainCopy
import com.vaniguru.app.ui.onboarding.StartCopy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Plain labels (docs/REVAMP_SPEC.md §00.5, acceptance 8): no "vidyarthi", "shikshak" or the other
 * formal words in the UI chrome or the spoken lines. Voice keyword lists may still accept them (P4).
 */
class PlainLabelsTest {

    private val banned = listOf(
        "vidyarthi", "shikshak", "विद्यार्थी", "शिक्षक", "Bhasha /", "Kaun /", "Jawab kaise", "Aapki baari",
        "Naya session", "कक्षा के लिए",
        // The everyday "student/teacher" words of the other scripts are the formal ones too (owner, 28 Nov).
        "વિદ્યાર્થી", "ವಿದ್ಯಾರ್ಥಿ", "വിദ്യാർത്ഥി", "ਵਿਦਿਆਰਥੀ", "విద్యార్థి", "শিক্ষক", "ଶିକ୍ଷକ", "શિક્ષક", "ಶಿಕ್ಷಕ",
    )

    private fun sources(): List<File> {
        val main = File("src/main/java/com/vaniguru/app")
        val copy = File(main, "ui").walkTopDown().filter { it.isFile && it.name.endsWith("Copy.kt") }.toList()
        return copy + listOf(File(main, "ui/onboarding/StartCopy.kt"), File(main, "domain/Phrases.kt")) +
            File(main, "ui/copy").walkTopDown().filter { it.isFile && it.name.endsWith(".kt") } +
            File(main, "domain/spoken").walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }
    }

    @Test
    fun `no copy source carries a banned label`() {
        val files = sources()
        assertTrue("found the copy sources", files.size >= 30)
        for (file in files) {
            val text = file.readText()
            for (word in banned) assertFalse("${file.path}: $word", text.contains(word, ignoreCase = true))
        }
    }

    @Test
    fun `role tiles and the top bar read Student and Teacher`() {
        assertEquals("Student", StartCopy.student(AppLanguage.HINGLISH))
        assertEquals("Teacher", StartCopy.teacher(AppLanguage.HINGLISH))
        assertEquals("स्टूडेंट", StartCopy.student(AppLanguage.HINDI))
        assertEquals("टीचर", StartCopy.teacher(AppLanguage.HINDI))
        assertEquals("Student", StartCopy.student(AppLanguage.ENGLISH))
        assertEquals("Student · Hinglish", MainCopy.roleAndLanguage(AppLanguage.HINGLISH, AppMode.STUDENT))
        assertEquals("टीचर · हिंदी", MainCopy.roleAndLanguage(AppLanguage.HINDI, AppMode.TEACHER))
        assertEquals("Aap student hain ya teacher? Ek dabaiye.", StartCopy.rolePrompt(AppLanguage.HINGLISH))
    }

    @Test
    fun `Hinglish chrome uses the plain English word, spoken lines stay Hinglish`() {
        val l = AppLanguage.HINGLISH
        assertEquals("New session", MainCopy.newSession(l))
        assertEquals("Repeat", MainCopy.again(l))
        assertEquals("Slow", MainCopy.slow(l))
        assertEquals("Language", MainCopy.languageHeader(l))
        assertEquals("Answers", MainCopy.answersHeader(l))
        assertEquals("Voice + text", MainCopy.voiceAndText(l))
        assertEquals("Text only", MainCopy.textOnly(l))
        assertEquals("Close", MainCopy.close(l))
        assertEquals("For your class", MainCopy.forYourClass(l))
        assertEquals("Ask the class", MainCopy.askTheClass(l))
        assertEquals("Teacher mode", MainCopy.roleChanged(l, AppMode.TEACHER))
        assertEquals("Language: Hinglish", MainCopy.languageChanged(l))
        assertEquals("Language: Hinglish. Tap to change.", MainCopy.languageStatus(l))
        assertEquals("Question 2/5", MainCopy.vivaQuestion(l, 2, 5))
        assertEquals("Another viva", MainCopy.vivaAgain(l))
        assertEquals("No voice yet", StartCopy.noVoice(l))
        // Speech is not chrome: the mic instruction stays natural Hinglish.
        assertEquals("Dabaiye aur boliye", MainCopy.micLabel(l, com.vaniguru.app.ui.main.MicState.IDLE))
        assertEquals("Session band karne ke liye phir se peeche dabaiye", MainCopy.backAgainToEnd(l))
        // Hindi keeps its everyday words.
        assertEquals("नया सेशन", MainCopy.newSession(AppLanguage.HINDI))
        assertEquals("क्लास के लिए", MainCopy.forYourClass(AppLanguage.HINDI))
    }
}
