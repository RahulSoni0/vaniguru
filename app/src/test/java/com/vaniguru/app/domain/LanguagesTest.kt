package com.vaniguru.app.domain

import com.vaniguru.app.ui.copy.UiStrings
import com.vaniguru.app.ui.main.MainCopy
import com.vaniguru.app.ui.main.Starters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * The 14 languages of docs/REVAMP_SPEC.md §00.6: every one has every UI and spoken string, in its
 * own script, with its TTS tag, STT order and prompt lines.
 */
class LanguagesTest {

    @Test
    fun `there are 14 languages in the owner's order`() {
        assertEquals(14, AppLanguage.entries.size)
        assertEquals(AppLanguage.entries.toSet(), Languages.ORDER.toSet())
        assertEquals(
            listOf("Hinglish", "Hindi", "English", "Bengali", "Marathi", "Telugu", "Tamil", "Gujarati", "Urdu", "Kannada", "Odia", "Malayalam", "Punjabi", "Assamese"),
            Languages.ORDER.map { it.label },
        )
        // The four original constants keep their place (contract: additions only).
        assertEquals(listOf("HINGLISH", "HINDI", "TAMIL", "ENGLISH"), AppLanguage.entries.take(4).map { it.name })
    }

    @Test
    fun `every language has its own voice tag and no cross-language fallback for the new ones`() {
        for (language in AppLanguage.entries) {
            assertTrue(language.name, language.ttsTags.isNotEmpty())
            assertTrue(language.name, language.sttTag.endsWith("-IN"))
        }
        assertEquals(listOf("bn-IN"), AppLanguage.BENGALI.ttsTags)
        assertEquals(listOf("ur-IN", "ur-PK"), AppLanguage.URDU.ttsTags)
        assertEquals(listOf("or-IN"), AppLanguage.ODIA.ttsTags)
        for (language in Languages.MACHINE_WRITTEN) {
            assertTrue(language.name, language.ttsTags.all { it.substringBefore('-') == language.sttTag.substringBefore('-') })
        }
    }

    private fun strings(any: Any): Map<String, Any?> =
        any.javaClass.declaredFields.filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .associate { field -> field.isAccessible = true; field.name to field.get(any) }

    @Test
    fun `every language has every UI and spoken string, non-blank, with its placeholders`() {
        for (language in AppLanguage.entries) {
            for ((name, value) in strings(UiStrings.of(language)) + strings(SpokenStrings.of(language))) {
                when (value) {
                    is String -> assertTrue("$language $name", value.isNotBlank())
                    is List<*> -> assertEquals("$language $name", 5, value.size)
                    is Map<*, *> -> Unit
                }
            }
            val s = SpokenStrings.of(language)
            for ((field, keys) in listOf(
                s.intro to listOf("{how}", "{example}"),
                s.vivaIntro to listOf("{topic}", "{total}"),
                s.scoreSome to listOf("{score}", "{total}"),
                s.askClass to listOf("{name}"),
                s.offerChapter to listOf("{chapter}"),
                s.vivaGenerating to listOf("{lead}", "{chapter}", "{total}"),
                s.namePrefix to listOf("{name}"),
                s.teacherList to listOf("{total}"),
                UiStrings.of(language).vivaQuestion to listOf("{n}", "{total}"),
                UiStrings.of(language).noVoice to listOf("{name}"),
            )) {
                keys.forEach { assertTrue("$language: $field misses $it", field.contains(it)) }
            }
        }
    }

    @Test
    fun `native-script strings are written in that script`() {
        for (language in AppLanguage.entries) {
            val s = SpokenStrings.of(language)
            val u = UiStrings.of(language)
            for (text in listOf(s.noise, s.outOfSyllabus, s.askName, s.askSubject, s.vivaCorrect, u.micIdle, u.languageTour, u.rolePrompt)) {
                assertTrue("$language: $text", Languages.inScript(text, language))
            }
            assertTrue(language.name, Languages.inScript(Languages.nativeName(language), language))
        }
    }

    @Test
    fun `every language names its reply language in the prompts`() {
        for (language in AppLanguage.entries) {
            val prompt = PromptBuilder.generalAnswer("q", language)
            if (language != AppLanguage.HINGLISH) assertTrue(language.name, prompt.contains("Reply language:"))
            assertTrue(language.name, prompt.contains(if (language == AppLanguage.HINGLISH) "Hinglish" else language.label))
        }
        assertTrue(PromptBuilder.generalAnswer("q", AppLanguage.PUNJABI).contains("Gurmukhi"))
        assertTrue(PromptBuilder.generalAnswer("q", AppLanguage.URDU).contains("Urdu"))
    }

    @Test
    fun `speech is recognised by Sherpa, Gemma or the Android recogniser in the spec's order`() {
        assertEquals(Languages.SttPath.SHERPA, Languages.sttPath(AppLanguage.HINDI, sherpaInstalled = true, modelHearsAudio = true))
        assertEquals(Languages.SttPath.GEMMA, Languages.sttPath(AppLanguage.ENGLISH, sherpaInstalled = false, modelHearsAudio = true))
        assertEquals(Languages.SttPath.ANDROID, Languages.sttPath(AppLanguage.BENGALI, sherpaInstalled = false, modelHearsAudio = true))
        assertTrue(Languages.prefersAndroidStt(AppLanguage.TELUGU))
        assertFalse(Languages.prefersAndroidStt(AppLanguage.TAMIL))
    }

    @Test
    fun `the system language comes first unless it is English, and only offered languages count`() {
        assertEquals(AppLanguage.BENGALI, Languages.order(AppLanguage.BENGALI).first())
        assertEquals(Languages.ORDER, Languages.order(AppLanguage.ENGLISH))
        assertEquals(Languages.ORDER, Languages.order(null))
        assertEquals(AppLanguage.MARATHI, Languages.ofLocale(Locale("mr", "IN")))
        val released = Languages.offered(debug = false)
        assertTrue(released.containsAll(Languages.ORIGINAL))
        assertEquals(Languages.ORDER, Languages.offered(debug = true))
        if (AppLanguage.ODIA !in released) assertEquals(released, Languages.order(AppLanguage.ODIA, released))
    }

    @Test
    fun `starter chips and the intro exist in every language`() {
        for (language in AppLanguage.entries) {
            val chips = Starters.chips(AppMode.STUDENT, null, language)
            assertEquals(3, chips.size)
            assertTrue(language.name, IntentRouter.isVivaTrigger(chips.last().text))
            assertNotNull(Starters.first(AppMode.TEACHER, null, language))
            assertTrue(language.name, MainCopy.roleAndLanguage(language, AppMode.STUDENT).contains(Languages.nativeName(language)))
        }
    }

    @Test
    fun `machine-written files are marked for native review`() {
        val dir = java.io.File("src/main/java/com/vaniguru/app/domain/spoken")
        val ui = java.io.File("src/main/java/com/vaniguru/app/ui/copy/strings")
        for (language in Languages.MACHINE_WRITTEN) {
            val name = language.label
            for (file in listOf(java.io.File(dir, "${name}Spoken.kt"), java.io.File(ui, "${name}Ui.kt"))) {
                assertTrue(file.path, file.isFile)
                assertTrue(file.path, file.readText().contains("[MT] machine-written, needs native review"))
            }
        }
    }
}
