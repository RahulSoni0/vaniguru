package com.vaniguru.app.ui.components

import com.vaniguru.app.domain.AppLanguage
import org.junit.Assert.assertEquals
import org.junit.Test

/** The test tags and chip labels are a contract with UI tests and the demo runbook. */
class TestTagContractTest {

    @Test
    fun `demo chips keep their tags, labels and order`() {
        assertEquals(
            listOf(
                "chip_ohms_law" to "Ohm's Law",
                "chip_photosynthesis_teacher" to "Photosynthesis (Teacher)",
                "chip_viva" to "Viva Quiz",
                "chip_noise" to "Simulate Noise Error",
            ),
            DemoChip.entries.map { it.testTag to it.label },
        )
    }

    @Test
    fun `interactive elements keep their tags`() {
        assertEquals("mic_button", MIC_BUTTON_TEST_TAG)
        assertEquals("btn_dheere_bolo", BottomVoiceControlsTags.DHEERE_BOLO)
        assertEquals("btn_dobara_bolo", BottomVoiceControlsTags.DOBARA_BOLO)
        assertEquals("btn_viva_quiz", BottomVoiceControlsTags.VIVA_QUIZ)
        assertEquals("toggle_student", TopStatusBarTags.TOGGLE_STUDENT)
        assertEquals("toggle_teacher", TopStatusBarTags.TOGGLE_TEACHER)
        assertEquals("chip_language", TopStatusBarTags.LANGUAGE_CHIP)
        assertEquals("pill_offline", TopStatusBarTags.OFFLINE_PILL)
        assertEquals("pill_noise", TopStatusBarTags.NOISE_PILL)
        assertEquals("subtitle_card", SubtitleCardTags.CARD)
    }

    @Test
    fun `version 2 elements have their tags and copy`() {
        assertEquals("source_line", SubtitleCardTags.SOURCE_LINE)
        assertEquals("pill_ncert", TopStatusBarTags.NCERT_PILL)
        // En dash (U+2013), exactly as KRD §10.5 writes it.
        assertEquals("NCERT 6\u201312", NCERT_PILL_LABEL)
        assertEquals("Source: ", SOURCE_PREFIX)
    }

    @Test
    fun `language menu has one tagged entry per language`() {
        assertEquals(
            listOf(
                "lang_HINGLISH", "lang_HINDI", "lang_TAMIL", "lang_ENGLISH", "lang_BENGALI", "lang_MARATHI",
                "lang_TELUGU", "lang_GUJARATI", "lang_URDU", "lang_KANNADA", "lang_ODIA", "lang_MALAYALAM",
                "lang_PUNJABI", "lang_ASSAMESE",
            ),
            AppLanguage.entries.map(TopStatusBarTags::languageOption),
        )
    }

    @Test
    fun `fixed copy matches the KRD`() {
        assertEquals("Shor zyada hai", NOISE_PILL_LABEL)
        assertEquals("Aapne kaha: ", HEARD_PREFIX)
        assertEquals("VaniGuru: ", SPOKEN_PREFIX)
    }

    @Test
    fun `the guest-session tags (docs REVAMP_SPEC 0_7, 0_6_5)`() {
        assertEquals("new_session", com.vaniguru.app.ui.main.MainTags.NEW_SESSION)
        assertEquals("main_title", com.vaniguru.app.ui.main.MainTags.TITLE)
        assertEquals("turn_link", com.vaniguru.app.ui.answer.AnswerTags.TURN_LINK)
        assertEquals("settings_new_session", com.vaniguru.app.ui.settings.SettingsTags.NEW_SESSION)
        assertEquals(
            listOf("onb_language", "onb_role", "onb_mic"),
            listOf(
                com.vaniguru.app.ui.onboarding.OnboardingTags.LANGUAGE,
                com.vaniguru.app.ui.onboarding.OnboardingTags.ROLE,
                com.vaniguru.app.ui.onboarding.OnboardingTags.MIC,
            ),
        )
        // The removed controls have no tags any more: the profile, Progress and erase rows, the
        // class grid, the avatar, the splash and the class steps.
        val removed = listOf("SWITCH_PROFILE", "PROGRESS", "ERASE_ALL", "AVATAR", "SPLASH", "CLASS", "CLASSES")
        for (holder in listOf(
            com.vaniguru.app.ui.settings.SettingsTags::class.java,
            com.vaniguru.app.ui.main.MainTags::class.java,
            com.vaniguru.app.ui.onboarding.OnboardingTags::class.java,
        )) {
            val fields = holder.declaredFields.map { it.name }
            for (name in removed) org.junit.Assert.assertFalse("${holder.simpleName}.$name", name in fields)
        }
    }
}
