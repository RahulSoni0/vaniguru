package com.vaniguru.app.session

import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.AppMode
import com.vaniguru.app.domain.OrchestratorState
import com.vaniguru.app.util.RecordingVgLogger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Output modes (docs/REVAMP_SPEC.md §5.7): text-only, the no-voice fallback (O-9), Dobara. */
@OptIn(ExperimentalCoroutinesApi::class)
class OutputModesTest {

    private val voiceless = mutableSetOf<AppLanguage>()
    private val muted = mutableListOf<Boolean>()
    private var speakOnceCalls = 0
    /** The in-RAM record of notices shown this session, as AppContainer keeps it (§0.4). */
    private val shown = mutableSetOf<AppLanguage>()
    private val logger = RecordingVgLogger()

    private fun modes(calls: MutableList<String>? = null) = OutputModes(
        setMuted = {
            muted += it
            calls?.add("muted($it)")
        },
        speakOnce = { speakOnceCalls++ },
        hasVoice = { it !in voiceless },
        noticeShown = { it in shown },
        markNoticeShown = { shown += it },
        logger = logger,
        forgetNotices = { shown.clear() },
    )

    private fun smoke() = logger.lines.filter { "SMOKE" in it }.map { it.substringAfter("SMOKE ") }

    @Test
    fun `voice plus text is the default`() {
        val modes = modes()
        modes.enter(textOnlyChosen = false, language = AppLanguage.HINGLISH, ttsReady = true)
        assertFalse(modes.status.value.textOnly)
        assertEquals(false, muted.last())
        assertNull(modes.status.value.noVoiceNotice)
    }

    @Test
    fun `Sirf Text mutes speech and Awaaz plus Text brings it back`() {
        val modes = modes()
        modes.enter(false, AppLanguage.HINGLISH, ttsReady = true)

        modes.choose(true)
        assertTrue(modes.status.value.textOnly)
        assertTrue(modes.status.value.chosen)
        assertEquals(true, muted.last())
        assertTrue(smoke().contains("output.mode text=true reason=chosen lang=HINGLISH"))

        modes.choose(false)
        assertFalse(modes.status.value.textOnly)
        assertEquals(false, muted.last())
        assertTrue(smoke().contains("output.mode text=false reason=voice lang=HINGLISH"))
    }

    @Test
    fun `O-9 a language with no voice switches to text-only automatically, with a one-time notice`() {
        voiceless += AppLanguage.TAMIL
        val modes = modes()

        modes.enter(false, AppLanguage.TAMIL, ttsReady = true)

        val status = modes.status.value
        assertTrue(status.textOnly)
        assertFalse("not the learner's choice", status.chosen)
        assertEquals(AppLanguage.TAMIL, status.noVoice)
        assertEquals(AppLanguage.TAMIL, status.noVoiceNotice)
        assertEquals(true, muted.last())
        assertTrue(smoke().contains("output.mode text=true reason=no_voice lang=TAMIL"))
        assertEquals(1, smoke().count { it == "output.notice no_voice lang=TAMIL" })

        // Entered again in the same session: still text-only, and the notice is not shown again.
        modes.enter(false, AppLanguage.TAMIL, ttsReady = true)
        assertTrue(modes.status.value.textOnly)
        assertNull(modes.status.value.noVoiceNotice)
        assertTrue(AppLanguage.TAMIL in shown)
        assertEquals(1, smoke().count { it.startsWith("output.notice") })

        // A new session forgets it (§0.4 item 4): the notice shows again.
        modes.endSession()
        assertTrue(shown.isEmpty())
        modes.enter(false, AppLanguage.TAMIL, ttsReady = true)
        assertEquals(AppLanguage.TAMIL, modes.status.value.noVoiceNotice)
        assertEquals(2, smoke().count { it.startsWith("output.notice") })
    }

    @Test
    fun `choosing voice in a language with no voice stays text-only`() {
        voiceless += AppLanguage.TAMIL
        val modes = modes()
        modes.enter(true, AppLanguage.TAMIL, ttsReady = true)
        modes.choose(false)
        assertTrue(modes.status.value.textOnly)
        assertEquals(true, muted.last())
    }

    @Test
    fun `no voice is only judged once TTS is ready, then follows the controller`() = runTest {
        voiceless += AppLanguage.TAMIL
        val modes = modes()
        val state = MutableStateFlow(OrchestratorState(language = AppLanguage.TAMIL, ready = false))
        modes.start(state, backgroundScope)
        testScheduler.runCurrent()

        modes.enter(false, AppLanguage.TAMIL, ttsReady = false)
        assertFalse("before init every language reads as voiceless", modes.status.value.textOnly)

        state.update { it.copy(ready = true) }
        testScheduler.runCurrent()
        assertTrue(modes.status.value.textOnly)
        assertEquals(AppLanguage.TAMIL, modes.status.value.noVoiceNotice)

        // A language change elsewhere (debug `lang`, Settings) is followed too.
        state.update { it.copy(language = AppLanguage.HINDI) }
        testScheduler.runCurrent()
        assertFalse(modes.status.value.textOnly)
        assertNull(modes.status.value.noVoiceNotice)
        assertEquals(false, muted.last())
    }

    @Test
    fun `a Settings language change to a voiceless language mutes at once`() {
        voiceless += AppLanguage.TAMIL
        val modes = modes()
        modes.enter(false, AppLanguage.HINGLISH, ttsReady = true)
        modes.onLanguage(AppLanguage.TAMIL)
        assertTrue(modes.status.value.textOnly)
        assertEquals(AppLanguage.TAMIL, modes.status.value.noVoiceNotice)
    }

    @Test
    fun `Dobara speaks once only while text-only`() {
        val modes = modes()
        modes.enter(false, AppLanguage.HINGLISH, ttsReady = true)
        modes.replayOnce()
        assertEquals(0, speakOnceCalls)
        modes.choose(true)
        modes.replayOnce()
        assertEquals(1, speakOnceCalls)
    }

    @Test
    fun `the debug voiceless override shows O-9 on a phone with every voice`() {
        val modes = modes()
        modes.enter(false, AppLanguage.TAMIL, ttsReady = true)
        assertFalse(modes.status.value.textOnly)
        modes.debugVoiceless = setOf(AppLanguage.TAMIL)
        assertTrue(modes.status.value.textOnly)
        modes.debugVoiceless = emptySet()
        assertFalse(modes.status.value.textOnly)
    }

    // --- Through SessionManager (docs/REVAMP_SPEC.md §0.4, §0.7) -------------------------------

    private fun TestScope.harness(): StartFlowHarness {
        lateinit var h: StartFlowHarness
        val modes = OutputModes(
            setMuted = { h.controller.calls += "muted($it)" },
            speakOnce = { speakOnceCalls++ },
            hasVoice = { it !in voiceless },
            noticeShown = { it in shown },
            markNoticeShown = { shown += it },
            logger = logger,
            forgetNotices = { shown.clear() },
        )
        h = StartFlowHarness(this, output = modes)
        h.controller.mutableState.update { it.copy(ready = true) }
        return h
    }

    @Test
    fun `a session starts with voice plus text, and a text-only choice lives for that session only`() = runTest {
        val h = harness()
        h.session.start(AppLanguage.HINGLISH, AppMode.STUDENT, MicOutcome.GRANTED)
        assertEquals("muted(false)", h.controller.calls.last { it.startsWith("muted") })

        h.session.changeOutputMode(true)
        assertEquals("muted(true)", h.controller.calls.last { it.startsWith("muted") })

        // "Naya session" keeps the answer mode (§0.4).
        h.session.newSession()
        assertEquals("muted(true)", h.controller.calls.last { it.startsWith("muted") })

        // Leaving clears it: the next session speaks again.
        h.session.end(ClearReason.BACK)
        h.session.start(AppLanguage.HINGLISH, AppMode.STUDENT, MicOutcome.GRANTED)
        assertEquals("muted(false)", h.controller.calls.last { it.startsWith("muted") })
    }

    @Test
    fun `a Tamil session on a phone with no Tamil voice is muted before its greeting (O-9)`() = runTest {
        voiceless += AppLanguage.TAMIL
        val h = harness()

        h.session.start(AppLanguage.TAMIL, AppMode.STUDENT, MicOutcome.GRANTED)

        val calls = h.controller.calls
        assertTrue(calls.toString(), calls.lastIndexOf("muted(true)") in 0 until calls.indexOf("greet(FIRST)"))
    }

    @Test
    fun `dock Dheere toggles slow speech for the session, and the next session starts at normal speed`() = runTest {
        val h = harness()
        h.session.start(AppLanguage.HINGLISH, AppMode.STUDENT, MicOutcome.GRANTED)

        h.session.toggleSlowSpeech()
        assertTrue(h.controller.state.value.slowSpeech)
        h.session.newSession()
        assertTrue("Naya session keeps slow speech", h.controller.state.value.slowSpeech)

        h.session.end(ClearReason.BACK)
        assertFalse(h.controller.state.value.slowSpeech)
        h.session.start(AppLanguage.HINGLISH, AppMode.STUDENT, MicOutcome.GRANTED)
        assertFalse(h.controller.state.value.slowSpeech)
    }
}
