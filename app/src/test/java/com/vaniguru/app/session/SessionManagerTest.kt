package com.vaniguru.app.session

import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.AppMode
import com.vaniguru.app.domain.GreetingKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guest sessions and when they end (docs/REVAMP_SPEC.md §0.4), on a fake clock in virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionManagerTest {

    private val modesCalls = mutableListOf<String>()
    private val shown = mutableSetOf<AppLanguage>()

    private fun TestScope.harness(mic: Boolean = true): Pair<StartFlowHarness, MutableList<SessionManager.Change>> {
        lateinit var h: StartFlowHarness
        val output = OutputModes(
            setMuted = { modesCalls += "muted($it)" },
            speakOnce = {},
            hasVoice = { true },
            noticeShown = { it in shown },
            markNoticeShown = { shown += it },
            forgetNotices = { shown.clear() },
        )
        h = StartFlowHarness(this, micGranted = mic, output = output)
        val changes = mutableListOf<SessionManager.Change>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { h.session.changes.toList(changes) }
        return h to changes
    }

    @Test
    fun `start applies language and role, greets, and logs session start`() = runTest {
        val (h, changes) = harness()
        h.session.start(AppLanguage.TAMIL, AppMode.TEACHER, MicOutcome.SKIPPED)
        val calls = h.controller.calls
        assertTrue(calls.toString(), calls.indexOf("resetSession") < calls.indexOf("setLanguage(TAMIL)"))
        assertTrue("setMode(TEACHER)" in calls)
        assertEquals(GreetingKind.FIRST, h.controller.greetings.single().first)
        assertEquals(AppLanguage.TAMIL, h.session.current.value?.language)
        assertEquals(AppMode.TEACHER, h.session.current.value?.role)
        assertTrue(h.smoke().contains("session.start lang=TAMIL role=TEACHER mic=skipped kind=start source=ui"))
        assertEquals(listOf<SessionManager.Change>(SessionManager.Change.Started("start")), changes)
    }

    @Test
    fun `a denied mic is told to the controller before the greeting`() = runTest {
        val (h, _) = harness(mic = false)
        h.session.start(AppLanguage.HINGLISH, AppMode.STUDENT, MicOutcome.DENIED)
        val calls = h.controller.calls
        assertTrue(calls.toString(), calls.indexOf("micDenied") in 0 until calls.indexOf("greet(FIRST)"))
    }

    @Test
    fun `Naya session keeps language, role, slow speech and answer mode, and clears the conversation`() = runTest {
        val (h, changes) = harness()
        h.session.start(AppLanguage.HINDI, AppMode.TEACHER, MicOutcome.GRANTED)
        h.session.toggleSlowSpeech()
        h.session.changeOutputMode(true)
        h.turns = 3
        h.controller.calls.clear()

        h.session.newSession()

        val state = h.controller.state.value
        assertEquals(AppLanguage.HINDI, state.language)
        assertEquals(AppMode.TEACHER, state.mode)
        assertTrue(state.slowSpeech)
        assertEquals("muted(true)", modesCalls.last())
        assertEquals(listOf("resetSession", "greet(PLAIN)"), h.controller.calls.filter { it == "resetSession" || it.startsWith("greet") })
        assertTrue(h.smoke().contains("session.clear reason=new_session turns=3"))
        assertTrue(h.smoke().contains("session.start lang=HINDI role=TEACHER mic=granted kind=new source=ui"))
        assertEquals(SessionManager.Change.Started("new"), changes.last())
        assertEquals(AppLanguage.HINDI, h.session.current.value?.language)
    }

    @Test
    fun `Naya session without a session does nothing`() = runTest {
        val (h, changes) = harness()
        h.session.newSession()
        assertTrue(h.controller.calls.isEmpty())
        assertTrue(changes.isEmpty())
    }

    @Test
    fun `end clears everything, puts the controller back to its defaults and logs once`() = runTest {
        val (h, changes) = harness()
        h.session.start(AppLanguage.ENGLISH, AppMode.TEACHER, MicOutcome.GRANTED)
        h.session.toggleSlowSpeech()
        h.session.changeOutputMode(true)
        shown += AppLanguage.TAMIL
        h.turns = 2

        h.session.end(ClearReason.SWIPE)
        h.session.end(ClearReason.SWIPE)
        h.session.end(ClearReason.RELAUNCH)

        val state = h.controller.state.value
        assertEquals(AppMode.STUDENT, state.mode)
        assertEquals(AppLanguage.HINGLISH, state.language)
        assertFalse(state.slowSpeech)
        assertEquals("voice plus text again", "muted(false)", modesCalls.last())
        assertTrue("the notices will show again", shown.isEmpty())
        assertNull(h.session.current.value)
        assertEquals(1, h.smoke().count { it.startsWith("session.clear") })
        assertTrue(h.smoke().contains("session.clear reason=swipe turns=2"))
        assertEquals(SessionManager.Change.Ended(ClearReason.SWIPE), changes.last())
    }

    @Test
    fun `back from the start flow's first step still logs a clear with no turns`() = runTest {
        val (h, _) = harness()
        h.session.end(ClearReason.BACK)
        assertTrue(h.smoke().contains("session.clear reason=back turns=0"))
    }

    @Test
    fun `4 min 59 s in the background keeps the session, 5 minutes clears it`() = runTest {
        val (h, changes) = harness()
        h.session.start(AppLanguage.HINGLISH, AppMode.STUDENT, MicOutcome.GRANTED)
        h.session.onBackground(testScheduler.currentTime)
        advanceTimeBy(SessionManager.BACKGROUND_TIMEOUT_MS - 1_000)
        runCurrent()
        assertFalse(h.session.onForeground(testScheduler.currentTime))
        assertTrue(h.smoke().none { it.startsWith("session.clear") })
        assertTrue(h.session.current.value != null)

        h.session.onBackground(testScheduler.currentTime)
        advanceTimeBy(SessionManager.BACKGROUND_TIMEOUT_MS + 1)
        runCurrent()
        assertNull(h.session.current.value)
        assertTrue(h.smoke().toString(), h.smoke().contains("session.clear reason=background turns=0 away_s=300"))
        assertEquals(SessionManager.Change.Ended(ClearReason.BACKGROUND), changes.last())
        assertFalse("already cleared", h.session.onForeground(testScheduler.currentTime))
    }

    @Test
    fun `the elapsed-time check clears on return when the timer did not fire (Doze)`() = runTest {
        val (h, _) = harness()
        h.session.start(AppLanguage.HINGLISH, AppMode.STUDENT, MicOutcome.GRANTED)
        h.session.onBackground(0L)
        // The timer has not run (no virtual time passed), but the clock says 6 minutes went by.
        assertTrue(h.session.onForeground(6 * 60_000L))
        assertTrue(h.smoke().contains("session.clear reason=background turns=0 away_s=360"))
    }

    @Test
    fun `a quick switch keeps the session and a later timer does not fire`() = runTest {
        val (h, _) = harness()
        h.session.start(AppLanguage.HINGLISH, AppMode.STUDENT, MicOutcome.GRANTED)
        h.session.onBackground(testScheduler.currentTime)
        advanceTimeBy(2_000)
        h.session.onForeground(testScheduler.currentTime)
        advanceTimeBy(SessionManager.BACKGROUND_TIMEOUT_MS * 2)
        runCurrent()
        assertTrue(h.session.current.value != null)
        assertTrue(h.smoke().none { it.startsWith("session.clear") })
    }

    @Test
    fun `the background rule does nothing without a session`() = runTest {
        val (h, _) = harness()
        h.session.onBackground(0L)
        advanceTimeBy(SessionManager.BACKGROUND_TIMEOUT_MS * 2)
        assertFalse(h.session.onForeground(SessionManager.BACKGROUND_TIMEOUT_MS * 2))
        assertTrue(h.smoke().none { it.startsWith("session.clear") })
    }

    @Test
    fun `debug builds can shorten the timeout in RAM, release builds cannot`() = runTest {
        val (h, _) = harness()
        h.session.setDebugTimeout(5_000)
        assertEquals(5_000, h.session.backgroundTimeoutMs)
        h.session.start(AppLanguage.HINGLISH, AppMode.STUDENT, MicOutcome.GRANTED)
        h.session.onBackground(testScheduler.currentTime)
        advanceTimeBy(5_001)
        runCurrent()
        assertNull(h.session.current.value)
        h.session.setDebugTimeout(null)
        assertEquals(SessionManager.BACKGROUND_TIMEOUT_MS, h.session.backgroundTimeoutMs)

        val release = StartFlowHarness(this, isDebugBuild = false)
        release.session.setDebugTimeout(5_000)
        assertEquals(SessionManager.BACKGROUND_TIMEOUT_MS, release.session.backgroundTimeoutMs)
    }

    @Test
    fun `settings changes reach the controller and the session, and are spoken`() = runTest {
        val (h, _) = harness()
        h.session.start(AppLanguage.HINGLISH, AppMode.STUDENT, MicOutcome.GRANTED)
        h.session.changeLanguage(AppLanguage.ENGLISH)
        h.session.changeRole(AppMode.TEACHER)
        assertEquals(AppLanguage.ENGLISH, h.session.current.value?.language)
        assertEquals(AppMode.TEACHER, h.session.current.value?.role)
        assertEquals(listOf("Language: English", "Teacher mode"), h.controller.prompts)
        h.session.changeRole(AppMode.TEACHER)
        assertEquals("no repeat for the same role", 2, h.controller.prompts.size)
    }
}
