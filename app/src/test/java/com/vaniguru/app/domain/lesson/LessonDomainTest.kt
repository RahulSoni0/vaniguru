package com.vaniguru.app.domain.lesson

import com.vaniguru.app.domain.AppLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

internal fun part(k: Int, src: String = "authored", hinglish: String? = "Hinglish script $k.", en: String? = "English script $k.") = LessonPart(
    k = k, n = 3, title = "Part $k", headingNo = "11.$k", firstId = 1, lastId = 2, keyPoints = listOf("kp"),
    digest = "Digest sentence $k.", scriptEn = en, scriptHinglish = hinglish, scriptHi = null, scriptSrc = src,
    checkGroup = 1, checkItemIds = emptyList(), minutes = 1.5,
)

/** PM ruling V-1: which script each lesson part plays. */
class LessonScriptsTest {
    @Test fun `an authored script plays without the model`() {
        assertEquals(ScriptSource.AUTHORED, LessonScripts.choose(part(1), AppLanguage.HINGLISH, modelUsable = true))
        assertEquals(ScriptSource.AUTHORED, LessonScripts.choose(part(1), AppLanguage.HINGLISH, modelUsable = false))
    }

    @Test fun `a missing or extractive Hinglish script is generated on a GPU model`() {
        assertEquals(ScriptSource.GENERATED, LessonScripts.choose(part(1, hinglish = null), AppLanguage.HINGLISH, true))
        assertEquals(ScriptSource.GENERATED, LessonScripts.choose(part(1, src = "extractive"), AppLanguage.HINGLISH, true))
        assertEquals(ScriptSource.GENERATED, LessonScripts.choose(part(1), AppLanguage.TAMIL, true))
    }

    @Test fun `the extractive script plays only with no model or CPU only`() {
        assertEquals(ScriptSource.EXTRACTIVE, LessonScripts.choose(part(1, src = "extractive"), AppLanguage.HINGLISH, false))
        assertEquals("English script 1.", LessonScripts.extractive(part(1, hinglish = null), AppLanguage.HINGLISH))
        assertEquals("Digest sentence 1.", LessonScripts.extractive(part(1, hinglish = null, en = null), AppLanguage.TAMIL))
    }
}

class LessonCuesTest {
    @Test fun `lesson requests and doubts`() {
        assertTrue(LessonCues.isLessonRequest("Class 10 Science Electricity padhao"))
        assertTrue(LessonCues.isLessonRequest("teach me electricity"))
        assertFalse(LessonCues.isLessonRequest("Ohm's law samjhao"))
        assertFalse(LessonCues.isLessonRequest("lesson kya hota hai?"))
    }

    @Test fun `checkpoint words`() {
        assertEquals(LessonCues.Choice.CONTINUE, LessonCues.choiceOf("haan aage"))
        assertEquals(LessonCues.Choice.CONTINUE, LessonCues.choiceOf("continue"))
        assertEquals(LessonCues.Choice.STOP, LessonCues.choiceOf("ruko"))
        assertEquals(LessonCues.Choice.DOUBT_INTENT, LessonCues.choiceOf("doubt hai"))
        assertEquals(LessonCues.Choice.END, LessonCues.choiceOf("lesson khatam karo"))
        assertEquals(LessonCues.Choice.QUESTION, LessonCues.choiceOf("resistance ki unit kya hai"))
        assertEquals(LessonCues.Choice.PROGRESS, LessonCues.choiceOf("kitna baaki hai"))
    }
}
