package com.vaniguru.app.domain

import com.vaniguru.app.util.RecordingVgLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The timing and greeting markers of docs/REVAMP_SPEC.md §00.7 and §00.9. */
@OptIn(ExperimentalCoroutinesApi::class)
class VoiceOrchestratorRevision2Test {

    private val smokePrefix = "D/VaniGuru: SMOKE "

    @Test
    fun `every generation logs where its prompt characters go, and the turn logs its first audio`() = runTest {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        try {
            val chunks = MutableStateFlow<Any?>(null)
            val llm = FakeLlmEngine().apply { becomeGenerative() }
            llm.reply(PromptKind.GROUNDED_ANSWER, "Pitch frequency par depend karti hai. Zyada frequency matlab zyada pitch.")
            val logger = RecordingVgLogger()
            val knowledge = FakeKnowledgeRepository().apply { on("sound", FakeKnowledgeRepository.SOUND_PITCH) }
            val orchestrator = VoiceOrchestrator(
                stt = FakeSttEngine(), llm = llm, tts = FakeTtsEngine(), curriculum = FakeCurriculumRepository(),
                knowledge = knowledge, scope = scope, logger = logger, clock = { testScheduler.currentTime },
                audioStarts = chunks, thermalStatus = { 2 },
            )
            orchestrator.start()
            testScheduler.advanceUntilIdle()
            orchestrator.injectTranscript("Class 9 sound ki pitch kis par depend karti hai?")
            testScheduler.advanceTimeBy(300)
            chunks.value = "Pitch frequency par depend karti hai."
            testScheduler.advanceUntilIdle()

            val smoke = logger.lines.filter { it.startsWith(smokePrefix) }.map { it.removePrefix(smokePrefix) }
            val prompt = smoke.single { it.startsWith("llm.prompt kind=grounded ") }
            val fields = Regex("(\\w+)=(\\S+)").findAll(prompt).associate { it.groupValues[1] to it.groupValues[2] }
            assertEquals(llm.prompts.single().length.toString(), fields["chars"])
            assertEquals("0", fields["grounded"])
            assertTrue(fields["passage"]!!.toInt() > 100)
            assertEquals("0", fields["chain"])
            assertEquals("HINGLISH", fields["lang"])
            assertTrue(smoke.any { it.startsWith("gen.first_sentence ms=") })
            assertTrue(smoke.toString(), "turn.first_audio ms=300" in smoke)
            assertTrue("device.thermal status=2" in smoke)
            assertTrue(smoke.any { Regex("rag\\.search hits=1 top=\".*\" grade=9 gradeSource=question ms=\\d+").matches(it) })
            assertTrue("answer.trailing_question dropped=0" in smoke)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a tap during the intro stops it and logs greeting skipped`() = runTest {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        try {
            val tts = FakeTtsEngine().apply { speechMs = -1 }
            val logger = RecordingVgLogger()
            val orchestrator = VoiceOrchestrator(
                stt = FakeSttEngine(), llm = FakeLlmEngine(), tts = tts, curriculum = FakeCurriculumRepository(),
                scope = scope, logger = logger, clock = { testScheduler.currentTime },
            )
            orchestrator.prepare()
            testScheduler.advanceUntilIdle()
            orchestrator.greet(GreetingKind.FIRST, GreetingArgs(exampleQuestion = "Ohm's law kya hai?"))
            testScheduler.advanceUntilIdle()
            assertEquals(VoiceState.SPEAKING, orchestrator.state.value.voiceState)
            assertTrue(tts.spoken.single().startsWith("Namaste! Main VaniGuru hoon, aapka offline AI tutor."))
            testScheduler.advanceTimeBy(1_500)

            orchestrator.stopTurn()

            val smoke = logger.lines.filter { it.startsWith(smokePrefix) }.map { it.removePrefix(smokePrefix) }
            assertTrue(smoke.toString(), smoke.any { Regex("greeting\\.skipped at_ms=\\d+").matches(it) })
            assertEquals(VoiceState.IDLE, orchestrator.state.value.voiceState)
            assertTrue(tts.stopCount >= 1)
        } finally {
            scope.cancel()
        }
    }
}
