package com.vaniguru.app.ui.onboarding

import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.AppMode
import com.vaniguru.app.domain.FakeSttEngine
import com.vaniguru.app.domain.FakeTtsEngine
import com.vaniguru.app.engine.stt.SttEvent
import com.vaniguru.app.session.MicOutcome
import com.vaniguru.app.session.RecordingStartController
import com.vaniguru.app.util.RecordingVgLogger
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val SMOKE = "D/VaniGuru: SMOKE "

/** The start flow on every launch, L → R (→ P) (docs/REVAMP_SPEC.md §0.3), in virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingViewModelTest {

    private val main = StandardTestDispatcher()

    init {
        Dispatchers.setMain(main)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class Harness(
        mic: Boolean,
        canAsk: Boolean = true,
        locale: AppLanguage? = null,
        voiceless: Set<AppLanguage> = emptySet(),
    ) {
        val tts = FakeTtsEngine().apply { this.voiceless += voiceless }
        val stt = FakeSttEngine()
        val controller = RecordingStartController()
        val logger = RecordingVgLogger()
        var micGranted = mic
        var canAskMic = canAsk
        val vm = OnboardingViewModel(
            tts = tts,
            progress = tts,
            controller = controller,
            logger = logger,
            micGranted = { micGranted },
            canAskMic = { canAskMic },
            localeLanguage = locale,
            stt = { stt },
        )

        val state get() = vm.state.value
        fun smoke() = logger.lines.filter { it.startsWith(SMOKE) }.map { it.removePrefix(SMOKE) }
    }

    private fun onbTest(block: suspend TestScope.() -> Unit) = runTest(main) { block() }

    // --- L --------------------------------------------------------------------------------

    @Test
    fun `every launch starts on L, with no splash and no step before it`() = onbTest {
        val h = Harness(mic = true)
        runCurrent()
        assertEquals(OnbStep.LANGUAGE, h.state.step)
        assertEquals(listOf(OnbStep.LANGUAGE, OnbStep.ROLE, OnbStep.MIC), OnbStep.entries.toList())
        assertFalse(h.state.showBack)
        assertEquals("2 steps with the mic granted", 2, h.state.totalSteps)
        assertEquals(3, Harness(mic = false).state.totalSteps)
        assertEquals("P cannot appear: 2 steps", 2, Harness(mic = false, canAsk = false).state.totalSteps)
    }

    @Test
    fun `the tour speaks the first 4 tiles that have a voice, then says more languages are below (S-3, R7)`() = onbTest {
        val h = Harness(mic = false, voiceless = setOf(AppLanguage.BENGALI, AppLanguage.ODIA))
        advanceTimeBy(1_500)
        assertTrue("waits for the engine", h.tts.initializeCount >= 1)
        val prompts = h.smoke().filter { it.startsWith("onb.prompt") }
        assertEquals(listOf("onb.prompt lang=HINGLISH", "onb.prompt lang=HINDI", "onb.prompt lang=ENGLISH"), prompts)
        assertEquals(
            listOf(
                StartCopy.languageTour(AppLanguage.HINGLISH),
                StartCopy.languageTour(AppLanguage.HINDI),
                StartCopy.languageTour(AppLanguage.ENGLISH),
                StartCopy.moreLanguages(AppLanguage.HINGLISH),
            ),
            h.tts.spoken,
        )
        assertEquals(setOf(AppLanguage.BENGALI, AppLanguage.ODIA), h.state.voiceless)
        // lang.voice for every offered language (§00.10.3).
        assertEquals(14, h.smoke().count { it.startsWith("lang.voice lang=") })
        assertTrue("lang.voice lang=ODIA installed=false" in h.smoke())
        assertTrue("lang.voice lang=TAMIL installed=true" in h.smoke())
    }

    @Test
    fun `L shows all 14 languages in the fixed order, and a tapped tile advances after 1 s`() = onbTest {
        val h = Harness(mic = false)
        assertEquals(14, h.state.languageOrder.size)
        assertEquals(
            listOf(
                AppLanguage.HINGLISH, AppLanguage.HINDI, AppLanguage.ENGLISH, AppLanguage.BENGALI, AppLanguage.MARATHI,
                AppLanguage.TELUGU, AppLanguage.TAMIL, AppLanguage.GUJARATI, AppLanguage.URDU, AppLanguage.KANNADA,
                AppLanguage.ODIA, AppLanguage.MALAYALAM, AppLanguage.PUNJABI, AppLanguage.ASSAMESE,
            ),
            h.state.languageOrder,
        )
        assertEquals(1_000L, h.state.advanceMs)
        advanceTimeBy(300)
        h.vm.onLanguageTapped(AppLanguage.MARATHI)
        advanceTimeBy(900)
        assertEquals(OnbStep.LANGUAGE, h.state.step)
        advanceTimeBy(200)
        assertEquals(OnbStep.ROLE, h.state.step)
        assertEquals(AppLanguage.MARATHI, h.state.labelLanguage)
    }

    @Test
    fun `the tour loops after 8 s at most twice, then stays silent`() = onbTest {
        val h = Harness(mic = false)
        advanceUntilIdle()
        assertEquals(12, h.smoke().count { it.startsWith("onb.prompt") })
        assertNull(h.state.tourHighlight)
    }

    @Test
    fun `the phone locale's language is listed first unless it is English, the rest keep their order`() {
        val tamilFirst = OnboardingViewModel.languageOrder(AppLanguage.TAMIL)
        assertEquals(AppLanguage.TAMIL, tamilFirst.first())
        assertEquals(OnboardingViewModel.DEFAULT_ORDER - AppLanguage.TAMIL, tamilFirst.drop(1))
        assertEquals(OnboardingViewModel.DEFAULT_ORDER, OnboardingViewModel.languageOrder(null))
        // Many Indian phones are left on English: Hinglish stays first for them (§00.6.1).
        assertEquals(OnboardingViewModel.DEFAULT_ORDER, OnboardingViewModel.languageOrder(AppLanguage.ENGLISH))
        assertEquals(AppLanguage.HINGLISH, OnboardingViewModel.DEFAULT_ORDER.first())
        assertEquals(AppLanguage.HINDI, OnboardingViewModel.languageOfLocale(Locale("hi", "IN")))
        assertEquals(AppLanguage.BENGALI, OnboardingViewModel.languageOfLocale(Locale("bn", "IN")))
        assertEquals(AppLanguage.URDU, OnboardingViewModel.languageOfLocale(Locale("ur", "IN")))
        assertNull(OnboardingViewModel.languageOfLocale(Locale("fr", "FR")))
    }

    @Test
    fun `the L title is in the phone's language, else English with a Hindi gloss`() {
        assertEquals("Choose your language" to "अपनी भाषा चुनिए", StartCopy.languageTitle(null))
        assertEquals("Choose your language" to "अपनी भाषा चुनिए", StartCopy.languageTitle(AppLanguage.ENGLISH))
        assertEquals("আপনার ভাষা বেছে নিন" to "Choose your language", StartCopy.languageTitle(AppLanguage.BENGALI))
    }

    @Test
    fun `one tap on a language stops the tour, confirms it and advances within 2 s (S-4)`() = onbTest {
        val h = Harness(mic = false)
        advanceTimeBy(300)
        h.vm.onLanguageTapped(AppLanguage.TAMIL)
        runCurrent()
        assertTrue("the tour is stopped", h.tts.stopCount >= 1)
        assertEquals(AppLanguage.TAMIL, h.state.countdown)
        assertEquals(StartCopy.languageConfirm(AppLanguage.TAMIL), h.tts.spoken.last())
        assertTrue("the Sherpa model starts loading", "setLanguage(TAMIL)" in h.controller.calls)
        assertTrue("onb.step name=language value=TAMIL" in h.smoke())
        advanceTimeBy(1_600)
        assertEquals(OnbStep.ROLE, h.state.step)
        assertEquals(AppLanguage.TAMIL, h.state.labelLanguage)
    }

    @Test
    fun `tapping another tile during the countdown switches to it`() = onbTest {
        val h = Harness(mic = false)
        runCurrent()
        h.vm.onLanguageTapped(AppLanguage.HINDI)
        advanceTimeBy(1_000)
        h.vm.onLanguageTapped(AppLanguage.ENGLISH)
        advanceTimeBy(1_000)
        assertEquals(OnbStep.LANGUAGE, h.state.step)
        advanceTimeBy(600)
        assertEquals(OnbStep.ROLE, h.state.step)
        assertEquals(AppLanguage.ENGLISH, h.state.language)
    }

    // --- R --------------------------------------------------------------------------------

    @Test
    fun `with the mic granted, L then R reaches Main in 2 taps, and no class is asked`() = onbTest {
        val h = Harness(mic = true)
        goToRole(h, AppLanguage.ENGLISH)
        advanceTimeBy(500)
        assertEquals(StartCopy.rolePrompt(AppLanguage.ENGLISH), h.tts.spoken.last())
        assertTrue("the mic row shows when the mic is allowed (R5)", h.state.micRowVisible)
        h.vm.onRoleTapped(AppMode.TEACHER)
        runCurrent()
        assertEquals(OnboardingResult(AppLanguage.ENGLISH, AppMode.TEACHER, MicOutcome.GRANTED), h.vm.completed.value)
        assertTrue("onb.step name=role value=TEACHER" in h.smoke())
        assertFalse(h.smoke().any { it.contains("name=class") })
    }

    @Test
    fun `without the mic, R goes to P`() = onbTest {
        val h = Harness(mic = false)
        goToRole(h)
        assertFalse("the mic row is hidden without the permission", h.state.micRowVisible)
        h.vm.onRoleTapped(AppMode.STUDENT)
        advanceTimeBy(500)
        assertEquals(OnbStep.MIC, h.state.step)
        assertEquals(3, h.state.totalSteps)
        assertEquals(StartCopy.micPrompt(AppLanguage.HINGLISH), h.tts.spoken.last())
        assertNull(h.vm.completed.value)
    }

    @Test
    fun `when the mic dialog can no longer appear, P is skipped and the result is denied`() = onbTest {
        val h = Harness(mic = false, canAsk = false)
        goToRole(h)
        h.vm.onRoleTapped(AppMode.STUDENT)
        runCurrent()
        assertEquals(MicOutcome.DENIED, h.vm.completed.value!!.mic)
        assertEquals(OnbStep.ROLE, h.state.step)
    }

    @Test
    fun `prompts replay after 8 s with no input, at most twice`() = onbTest {
        val h = Harness(mic = false)
        runCurrent()
        h.vm.onLanguageTapped(AppLanguage.ENGLISH)
        advanceTimeBy(1_600)
        advanceUntilIdle()
        assertEquals(3, h.tts.spoken.count { it == StartCopy.rolePrompt(AppLanguage.ENGLISH) })
    }

    // --- P --------------------------------------------------------------------------------

    @Test
    fun `P - a denial swaps the body, Aage badhein finishes denied`() = onbTest {
        val h = Harness(mic = false)
        goToMic(h)
        h.vm.onMicResult(granted = false, permanentlyDenied = false)
        assertTrue(h.state.micDenied)
        assertFalse(h.state.micPermanentlyDenied)
        assertNull(h.vm.completed.value)
        h.vm.onMicResult(granted = false, permanentlyDenied = true)
        assertTrue(h.state.micPermanentlyDenied)
        h.vm.onMicNotNow()
        assertEquals(MicOutcome.DENIED, h.vm.completed.value!!.mic)
    }

    @Test
    fun `P - Abhi nahi before asking finishes skipped`() = onbTest {
        val h = Harness(mic = false)
        goToMic(h)
        h.vm.onMicNotNow()
        assertEquals(OnboardingResult(AppLanguage.HINGLISH, AppMode.STUDENT, MicOutcome.SKIPPED), h.vm.completed.value)
    }

    @Test
    fun `P - a grant finishes granted, and nothing happens after that`() = onbTest {
        val h = Harness(mic = false)
        goToMic(h)
        h.vm.onMicResult(granted = true, permanentlyDenied = false)
        assertEquals(MicOutcome.GRANTED, h.vm.completed.value!!.mic)
        val spokenBefore = h.tts.spoken.size
        h.vm.onBack()
        h.vm.onReplay()
        advanceUntilIdle()
        assertEquals(spokenBefore, h.tts.spoken.size)
        assertEquals(OnbStep.MIC, h.state.step)
    }

    // --- Back, voice ----------------------------------------------------------------------

    @Test
    fun `back - R to L clears the role, P to R, and L closes the app`() = onbTest {
        val h = Harness(mic = false)
        goToMic(h)
        h.vm.onBack()
        runCurrent()
        assertEquals(OnbStep.ROLE, h.state.step)
        h.vm.onBack()
        runCurrent()
        assertEquals(OnbStep.LANGUAGE, h.state.step)
        assertNull("the role is cleared", h.state.role)
        assertFalse(h.vm.exit.value)
        h.vm.onBack()
        assertTrue(h.vm.exit.value)
    }

    @Test
    fun `a spoken role keyword selects it, a miss re-speaks the prompt once (S-5)`() = onbTest {
        val h = Harness(mic = true)
        goToRole(h)

        h.vm.onVoiceTapped()
        runCurrent()
        assertTrue(h.state.listening)
        h.stt.emit(SttEvent.Final("pata nahi kya", 1f))
        runCurrent()
        assertEquals(OnbStep.ROLE, h.state.step)
        assertTrue("onb.voice step=role matched=false" in h.smoke())

        h.vm.onVoiceTapped()
        runCurrent()
        h.stt.emit(SttEvent.Final("main shikshak hoon", 1f))
        runCurrent()
        assertEquals(AppMode.TEACHER, h.vm.completed.value!!.role)
    }

    @Test
    fun `voice keywords for the role`() {
        assertEquals(AppMode.STUDENT, VoiceKeywords.role("Main vidyarthi hoon"))
        assertEquals(AppMode.TEACHER, VoiceKeywords.role("मैं शिक्षक हूँ"))
        assertNull(VoiceKeywords.role("student aur teacher dono"))
        assertNull(VoiceKeywords.role("namaste"))
    }

    private fun TestScope.goToRole(h: Harness, language: AppLanguage = AppLanguage.HINGLISH) {
        runCurrent()
        h.vm.onLanguageTapped(language)
        advanceTimeBy(1_600)
        runCurrent()
        assertEquals(OnbStep.ROLE, h.state.step)
    }

    private fun TestScope.goToMic(h: Harness) {
        goToRole(h)
        h.vm.onRoleTapped(AppMode.STUDENT)
        advanceTimeBy(500)
        assertEquals(OnbStep.MIC, h.state.step)
    }
}
