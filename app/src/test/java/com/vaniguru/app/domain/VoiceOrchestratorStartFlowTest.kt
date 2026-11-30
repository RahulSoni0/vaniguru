package com.vaniguru.app.domain

import com.vaniguru.app.util.RecordingVgLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val SMOKE = "D/VaniGuru: SMOKE "

/** The orchestrator side of profile entry (docs/REVAMP_SPEC.md §3.2 P, §6.4, R10, R16). */
@OptIn(ExperimentalCoroutinesApi::class)
class VoiceOrchestratorStartFlowTest {

    @Test
    fun `a mic denial between a profile switch and its greeting is folded into the greeting`() = runTest {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        try {
            val tts = FakeTtsEngine()
            val logger = RecordingVgLogger()
            val orchestrator = VoiceOrchestrator(
                stt = FakeSttEngine(), llm = FakeLlmEngine(), tts = tts, curriculum = FakeCurriculumRepository(),
                knowledge = FakeKnowledgeRepository(), scope = scope, logger = logger, clock = { 0L },
            )
            fun smoke() = logger.lines.filter { it.startsWith(SMOKE) }.map { it.removePrefix(SMOKE) }

            // First profile, greeted normally.
            orchestrator.prepare()
            testScheduler.advanceUntilIdle()
            orchestrator.greet(GreetingKind.RETURN, GreetingArgs())
            testScheduler.advanceUntilIdle()
            assertEquals(1, tts.spoken.size)

            // Switch: reset, the grant is found gone, then the greeting.
            orchestrator.resetSession()
            orchestrator.onMicPermissionDenied()
            orchestrator.greet(GreetingKind.RETURN, GreetingArgs())
            testScheduler.advanceUntilIdle()

            assertEquals(Phrases.greetingFor(GreetingKind.RETURN, GreetingArgs(), AppLanguage.HINGLISH, micOff = true), tts.spoken.last())
            assertEquals(2, tts.spoken.size)
            assertTrue(smoke().none { it.startsWith("fallback kind=MIC_DENIED") })
            assertTrue(orchestrator.state.value.micPermissionDenied)

            // Once greeted, a later denial (a mic tap) is explained on its own again.
            orchestrator.onMicPressed()
            testScheduler.advanceUntilIdle()
            assertTrue(smoke().any { it.startsWith("fallback kind=MIC_DENIED") })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `setLanguage logs the language for the device checks (S-16)`() = runTest {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        try {
            val logger = RecordingVgLogger()
            val orchestrator = VoiceOrchestrator(
                stt = FakeSttEngine(), llm = FakeLlmEngine(), tts = FakeTtsEngine(), curriculum = FakeCurriculumRepository(),
                knowledge = FakeKnowledgeRepository(), scope = scope, logger = logger, clock = { 0L },
            )
            orchestrator.setLanguage(AppLanguage.TAMIL)
            assertTrue(logger.lines.contains("${SMOKE}tts.lang=TAMIL"))
        } finally {
            scope.cancel()
        }
    }
}
