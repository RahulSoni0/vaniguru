package com.vaniguru.app

import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.AppMode
import com.vaniguru.app.domain.GreetingKind
import com.vaniguru.app.session.ClearReason
import com.vaniguru.app.session.MicOutcome
import com.vaniguru.app.session.StartFlowHarness
import com.vaniguru.app.ui.onboarding.OnboardingResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The two routes and the moves between them (docs/REVAMP_SPEC.md §0.3, §0.4, §0.8.2). */
@OptIn(ExperimentalCoroutinesApi::class)
class RootRouteTest {

    private val main = UnconfinedTestDispatcher()

    init {
        Dispatchers.setMain(main)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun routeTest(block: suspend TestScope.(StartFlowHarness) -> Unit) = runTest(main) {
        block(StartFlowHarness(this))
    }

    private fun StartFlowHarness.root() = RootViewModel(controller, session, logger)

    @Test
    fun `there are only two routes`() {
        assertEquals(listOf("Onboarding", "Main"), listOf(AppRoute.Onboarding, AppRoute.Main).map { it.name })
    }

    @Test
    fun `every launch opens the start flow, warms the engines and greets nobody (S-1, S-13)`() = routeTest { h ->
        val root = h.root()
        assertEquals(AppRoute.Onboarding, root.route.value)
        assertEquals("prepare", h.controller.calls.first())
        assertTrue(h.controller.greetings.isEmpty())
        assertTrue(h.smoke().contains("route name=Onboarding"))
    }

    @Test
    fun `completing the start flow starts a session and opens Main with the first greeting`() = routeTest { h ->
        val root = h.root()
        root.onOnboardingCommitted(OnboardingResult(AppLanguage.ENGLISH, AppMode.TEACHER, MicOutcome.GRANTED))
        assertEquals(AppRoute.Main, root.route.value)
        assertEquals(GreetingKind.FIRST, h.controller.greetings.single().first)
        assertEquals(AppLanguage.ENGLISH, root.current.value?.language)
        assertEquals(AppMode.TEACHER, root.current.value?.role)
        assertTrue(h.smoke().contains("session.start lang=ENGLISH role=TEACHER mic=granted kind=start source=ui"))
        assertTrue(h.smoke().contains("route name=Main"))
    }

    @Test
    fun `a second commit while the first is running is ignored`() = routeTest { h ->
        val root = h.root()
        val result = OnboardingResult(AppLanguage.HINGLISH, AppMode.STUDENT, MicOutcome.SKIPPED)
        root.onOnboardingCommitted(result)
        root.onOnboardingCommitted(result)
        assertEquals(1, h.smoke().count { it.startsWith("session.start") })
    }

    @Test
    fun `leaving ends the session and goes back to a fresh start flow`() = routeTest { h ->
        val root = h.root()
        root.onOnboardingCommitted(OnboardingResult(AppLanguage.HINDI, AppMode.STUDENT, MicOutcome.GRANTED))
        val run = root.onboarding.value.runId

        root.onLeave()

        assertEquals(AppRoute.Onboarding, root.route.value)
        assertEquals(run + 1, root.onboarding.value.runId)
        assertEquals(null, root.current.value)
        assertTrue(h.smoke().any { it.startsWith("session.clear reason=back") })
        // The next run can commit again.
        root.onOnboardingCommitted(OnboardingResult(AppLanguage.HINGLISH, AppMode.STUDENT, MicOutcome.GRANTED))
        assertEquals(AppRoute.Main, root.route.value)
    }

    @Test
    fun `any session end routes to the start flow`() = routeTest { h ->
        val root = h.root()
        for (reason in listOf(ClearReason.BACKGROUND, ClearReason.DEBUG, ClearReason.SWIPE)) {
            h.session.start(AppLanguage.HINGLISH, AppMode.STUDENT, MicOutcome.GRANTED, source = "debug")
            assertEquals(AppRoute.Main, root.route.value)
            h.session.end(reason)
            assertEquals(reason.name, AppRoute.Onboarding, root.route.value)
        }
    }

    @Test
    fun `Naya session stays on Main`() = routeTest { h ->
        val root = h.root()
        root.onOnboardingCommitted(OnboardingResult(AppLanguage.HINGLISH, AppMode.STUDENT, MicOutcome.GRANTED))
        root.onNewSession()
        assertEquals(AppRoute.Main, root.route.value)
        assertFalse(h.smoke().contains("route name=WhoIsIt"))
        assertEquals(listOf(GreetingKind.FIRST, GreetingKind.PLAIN), h.controller.greetings.map { it.first })
    }

    @Test
    fun `a debug session start opens Main from the start flow`() = routeTest { h ->
        val root = h.root()
        h.session.start(AppLanguage.HINGLISH, AppMode.STUDENT, MicOutcome.GRANTED, source = "debug")
        assertEquals(AppRoute.Main, root.route.value)
        assertTrue(h.smoke().contains("session.start lang=HINGLISH role=STUDENT mic=granted kind=start source=debug"))
    }
}
