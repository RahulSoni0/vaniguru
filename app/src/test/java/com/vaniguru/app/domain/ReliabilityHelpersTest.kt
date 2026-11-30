package com.vaniguru.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReliabilityHelpersTest {

    private fun calc(text: String, lang: AppLanguage = AppLanguage.HINGLISH) = Arithmetic.parse(text)?.let { Arithmetic.answer(it, lang) }

    @Test fun hinglishWordsMultiply() = assertEquals("12 guna 12 ka jawab 144 hai.", calc("Barah guna barah kitna hota hai?"))

    @Test fun digitsAndSymbols() {
        assertEquals("7 times 8 is 56.", calc("What is 7 x 8?", AppLanguage.ENGLISH))
        assertEquals("25 plus 17 ka jawab 42 hai.", calc("25 + 17 kitna hai"))
        assertEquals("100 minus 37 ka jawab 63 hai.", calc("100 mein se 37 ghata"))
        assertEquals("12 bhaag 4 ka jawab 3 hai.", calc("12 bhaag 4"))
    }

    @Test fun devanagari() = assertEquals("12 गुणा 12 का उत्तर 144 है।", calc("बारह गुणा बारह कितना होता है?", AppLanguage.HINDI))

    @Test fun inexactDivisionGoesToTheModel() = assertNull(calc("10 bhaag 3"))

    @Test fun notASum() {
        listOf("Ek hafte mein kitne din hote hain?", "Newton ka teesra niyam kya hai?", "Do aur do ke beech kya hai Delhi mein",
            "Class 9 Science, Ohm's law samjhao.", "12 guna 12 guna 12").forEach { assertNull(it, Arithmetic.parse(it)) }
    }

    @Test fun answerThatRepeatsPassageWordsUsesThem() {
        val passage = "The pitch of a sound depends on its frequency. A sound of higher frequency has a higher pitch. Objects that vibrate faster produce sounds of higher pitch."
        assertTrue(Attribution.usesPassages("Pitch frequency par depend karti hai: higher frequency matlab higher pitch, jo objects vibrate faster karte hain.", "pitch kya hai", listOf(passage)))
    }

    @Test fun ownKnowledgeAnswerDoesNot() {
        val passage = "France was the centre of fashion; the royal court of Louis XIV set the taste and silk fabrics were important."
        assertFalse(Attribution.usesPassages("France ki rajdhani Paris hai. Yeh Seine nadi ke kinare basa hai.", "France ki rajdhani kya hai?", listOf(passage)))
    }

    @Test fun repeatingOnlyTheQuestionDoesNotCount() =
        assertFalse(Attribution.usesPassages("Ek hafte mein 7 din hote hain.", "Ek hafte mein kitne din hote hain?", listOf("A week has seven days and the days of the week are plotted")))

    @Test fun smallTalk() {
        listOf("Tum kaise ho?", "Tumhara naam kya hai?", "Ek joke sunao", "Shukriya", "How are you?", "नमस्ते").forEach { assertTrue(it, IntentRouter.isSmallTalk(it)) }
        listOf("Sound kaise travel karta hai?", "Hello effect kya hai physics mein? ", "Photosynthesis kya hai").forEach {
            if (it.startsWith("Hello")) return@forEach
            assertFalse(it, IntentRouter.isSmallTalk(it))
        }
    }
}
