package com.vaniguru.app.domain

import com.vaniguru.app.engine.llm.LlmPromptProtocol
import com.vaniguru.app.engine.stt.SttError
import com.vaniguru.app.engine.stt.SttEvent
import com.vaniguru.app.util.RecordingVgLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val SMOKE_PREFIX = "D/VaniGuru: SMOKE "
private const val OHM_QUERY = "Class 9 Science, Ohm's law samjhao."
private const val TEACHER_QUERY = "Photosynthesis ko gaon ke example se kaise samjhau?"
private const val CRICKET_QUERY = "Aaj ka cricket score kya hai?"
private const val VAGUE_QUERY = "Yeh formula samjhao"

private val OHM = FakeCurriculumRepository.OHMS_LAW
private val PHOTO = FakeCurriculumRepository.PHOTOSYNTHESIS
private val H = AppLanguage.HINGLISH

/** The timing markers of docs/REVAMP_SPEC.md §00.9, pinned by VoiceOrchestratorRevision2Test. */
internal val DIAGNOSTIC_MARKERS = listOf(
    "llm.prompt ", "gen.first_sentence ", "turn.first_audio ", "device.thermal ", "answer.trailing_question ",
    "tts.first_chunk ", "turn.eos_to_audio ", "lesson.gap ",
)

/** One orchestrator wired to fakes on the test scheduler, with virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
private class Harness(private val scheduler: TestCoroutineScheduler, scope: CoroutineScope) {
    val stt = FakeSttEngine()
    val llm = FakeLlmEngine()
    val tts = FakeTtsEngine()
    val curriculum = FakeCurriculumRepository()
    val logger = RecordingVgLogger()
    var now = 0L

    init {
        // These tests follow the stream token by token; A1's first-chunk gate is covered in
        // FirstChunkStreamingTest.
        VoiceFlags.reset()
        VoiceFlags.firstChunk = false
    }

    val orchestrator = VoiceOrchestrator(stt, llm, tts, curriculum, scope, logger, clock = { now })

    private var markIndex = 0

    val state: OrchestratorState get() = orchestrator.state.value
    val voiceState: VoiceState get() = state.voiceState

    /** Every SMOKE marker so far, without the logcat prefix. */
    fun smoke(): List<String> = markers(logger.lines)

    /** SMOKE markers logged after the last [mark]. */
    fun smokeSinceMark(): List<String> = markers(logger.lines.drop(markIndex))

    /** "FROM->TO" for every state change after the last [mark]. */
    fun transitions(): List<String> =
        smokeSinceMark().filter { it.startsWith("state ") }.map { it.removePrefix("state ") }

    fun mark() {
        markIndex = logger.lines.size
    }

    /** Run everything, advancing virtual time as far as needed. */
    fun settle() = scheduler.advanceUntilIdle()

    fun runCurrent() = scheduler.runCurrent()

    fun advance(ms: Long) {
        scheduler.advanceTimeBy(ms)
        scheduler.runCurrent()
    }

    /** Cold start through the greeting, then forget the start-up markers. */
    fun startAndSettle() {
        orchestrator.start()
        settle()
        mark()
    }

    /** A complete Ohm's Law doubt: answered, nothing asked back, the mic at rest (docs/REVAMP_SPEC.md §00.3). */
    fun askOhmsLaw() {
        orchestrator.injectTranscript(OHM_QUERY)
        settle()
        assertEquals(VoiceState.IDLE, voiceState)
    }

    /**
     * The markers, without the session chain's (docs/REVAMP_SPEC.md §0.8.4): those are pinned by
     * VoiceOrchestratorChainTest, and every sequence here predates them.
     */
    private fun markers(lines: List<String>): List<String> =
        lines.filter { it.startsWith(SMOKE_PREFIX) }.map { it.removePrefix(SMOKE_PREFIX) }
            .filterNot { it.startsWith("chain.") || DIAGNOSTIC_MARKERS.any(it::startsWith) }
}

/**
 * @param immediate run the orchestrator on an unconfined dispatcher, which resumes and cancels
 *   coroutines inline the way Dispatchers.Main.immediate does in the app. The default queues
 *   every resumption, which makes the order of events explicit.
 */
@OptIn(ExperimentalCoroutinesApi::class)
private fun orchestratorTest(immediate: Boolean = false, block: Harness.() -> Unit) = runTest {
    val dispatcher =
        if (immediate) UnconfinedTestDispatcher(testScheduler) else StandardTestDispatcher(testScheduler)
    val scope = CoroutineScope(dispatcher + SupervisorJob())
    try {
        Harness(testScheduler, scope).block()
    } finally {
        scope.cancel()
    }
}

private fun wordCount(text: String): Int = text.split(' ').count { it.isNotEmpty() }

class VoiceOrchestratorTest {

    // ---------------------------------------------------------------------------------------
    // Start-up and greeting
    // ---------------------------------------------------------------------------------------

    @Test
    fun `start initialises the engines and speaks the greeting`() = orchestratorTest {
        assertFalse(state.ready)
        orchestrator.start()
        assertFalse(state.ready)
        settle()

        assertTrue(state.ready)
        assertEquals("Offline RAG", state.engineLabel)
        assertEquals(VoiceState.IDLE, voiceState)
        assertEquals(Phrases.greeting(H), state.spokenText)
        assertEquals(listOf(Phrases.greeting(H)), tts.spoken)
        assertEquals(1, tts.initializeCount)
        assertEquals(1, llm.initializeCount)
        // Version 2 (KRD §10.6): the content pack is looked for once during start-up.
        assertEquals(
            listOf(
                "knowledge.absent",
                "app.ready engine=Offline RAG",
                "state IDLE->SPEAKING",
                "greeting.spoken",
                "state SPEAKING->IDLE",
            ),
            smoke(),
        )
        assertFalse(state.knowledgeReady)
        assertTrue(state.sources.isEmpty())
    }

    @Test
    fun `start is idempotent`() = orchestratorTest {
        orchestrator.start()
        orchestrator.start()
        settle()
        orchestrator.start()
        settle()

        assertEquals(1, tts.initializeCount)
        assertEquals(1, llm.initializeCount)
        assertEquals(1, smoke().count { it == "greeting.spoken" })
        assertEquals(1, smoke().count { it.startsWith("app.ready") })
    }

    @Test
    fun `the engine label comes from the LLM engine after initialisation`() = orchestratorTest {
        llm.engineLabel = "LiteRT-LM"
        orchestrator.start()
        settle()

        assertEquals("LiteRT-LM", state.engineLabel)
        assertTrue(smoke().contains("app.ready engine=LiteRT-LM"))
    }

    @Test
    fun `start waits for the curriculum seed before anything else`() = orchestratorTest {
        val gate = CompletableDeferred<Unit>()
        curriculum.seedGate = gate
        orchestrator.start()
        settle()

        assertFalse(state.ready)
        assertEquals(0, tts.initializeCount)
        assertTrue(smoke().isEmpty())

        gate.complete(Unit)
        settle()

        assertTrue(state.ready)
        assertTrue(smoke().contains("greeting.spoken"))
    }

    @Test
    fun `a missing TTS engine means silent mode and the app still becomes ready`() = orchestratorTest {
        tts.initResult = Result.failure(IllegalStateException("no tts engine"))
        orchestrator.start()
        settle()

        assertTrue(state.ready)
        assertEquals(1, llm.initializeCount)
        assertTrue(smoke().contains("greeting.spoken"))
        assertEquals(VoiceState.IDLE, voiceState)
    }

    @Test
    fun `an LLM that fails to initialise does not block start-up`() = orchestratorTest {
        llm.initResult = Result.failure(IllegalStateException("no model"))
        orchestrator.start()
        settle()

        assertTrue(state.ready)
        assertTrue(smoke().contains("app.ready engine=Offline RAG"))
        assertTrue(smoke().contains("greeting.spoken"))
    }

    @Test
    fun `engines that throw during start-up do not block it either`() = orchestratorTest {
        llm.initFailure = UnsatisfiedLinkError("liblitertlm.so")
        curriculum.seedFailure = IllegalStateException("disk full")
        orchestrator.start()
        settle()

        assertTrue(state.ready)
        assertTrue(smoke().contains("greeting.spoken"))
        assertTrue(logger.lines.any { it.startsWith("E/VoiceOrchestrator: LLM initialisation failed") })
        assertTrue(logger.lines.any { it.startsWith("E/VoiceOrchestrator: Curriculum seeding failed") })
    }

    @Test
    fun `a transcript injected before the engines are ready waits and replaces the greeting`() = orchestratorTest {
        val gate = CompletableDeferred<Unit>()
        curriculum.seedGate = gate
        orchestrator.start()
        orchestrator.injectTranscript(OHM_QUERY)
        settle()
        assertEquals(VoiceState.TRANSCRIBING, voiceState)

        gate.complete(Unit)
        settle()

        assertEquals(VoiceState.IDLE, voiceState)
        assertFalse(smoke().contains("greeting.spoken"))
        assertTrue(smoke().contains("intent=DOUBT topic=ohms_law"))
    }

    @Test
    fun `a turn before start initialises the engines on demand`() = orchestratorTest {
        orchestrator.injectTranscript(OHM_QUERY)
        settle()

        assertEquals(1, tts.initializeCount)
        assertEquals(1, llm.initializeCount)
        assertTrue(state.ready)
        assertEquals(VoiceState.IDLE, voiceState)
        assertFalse(smoke().contains("greeting.spoken"))
    }

    @Test
    fun `the greeting does not wait for the LLM to load`() = orchestratorTest {
        val loading = CompletableDeferred<Unit>()
        llm.initGate = loading
        orchestrator.start()
        settle()

        // KRD §5.1: Room is seeded and TTS is up, so the greeting plays while the model loads.
        assertTrue(state.ready)
        assertEquals(1, llm.initializeCount)
        assertEquals("Offline RAG", state.engineLabel)
        assertEquals(listOf(Phrases.greeting(H)), tts.spoken)
        assertEquals(
            listOf("knowledge.absent", "state IDLE->SPEAKING", "greeting.spoken", "state SPEAKING->IDLE"),
            smoke(),
        )

        llm.engineLabel = "LiteRT-LM"
        loading.complete(Unit)
        settle()

        assertEquals("LiteRT-LM", state.engineLabel)
        assertEquals("app.ready engine=LiteRT-LM", smoke().last())
        assertEquals(1, smoke().count { it.startsWith("app.ready") })
        assertEquals(listOf(Phrases.greeting(H)), tts.spoken)
    }

    @Test
    fun `the viva and teacher mode and the fixed prompts work while the LLM is loading`() = orchestratorTest {
        llm.initGate = CompletableDeferred()
        startAndSettle()

        orchestrator.startViva()
        settle()
        assertTrue(smokeSinceMark().contains("viva.question n=1"))
        assertEquals(VoiceState.FOLLOW_UP, voiceState)
        orchestrator.injectTranscript("volt")
        settle()
        assertTrue(smokeSinceMark().contains("viva.eval n=1 correct=true"))

        orchestrator.setMode(AppMode.TEACHER)
        orchestrator.injectTranscript(TEACHER_QUERY)
        settle()
        assertTrue(smokeSinceMark().contains("teacher.analogy topic=photosynthesis"))
        assertEquals(PHOTO.teacherAnalogy, tts.spoken.last())

        orchestrator.simulateNoiseError()
        settle()
        assertEquals(Phrases.noiseRetry(H), tts.spoken.last())

        orchestrator.injectTranscript(CRICKET_QUERY)
        settle()
        assertEquals(Phrases.outOfSyllabus(H), tts.spoken.last())
        assertEquals(VoiceState.IDLE, voiceState)

        assertFalse(smoke().any { it.startsWith("app.ready") })
        assertFalse(logger.lines.any { it.startsWith("E/") })
    }

    @Test
    fun `a doubt asked while the LLM is loading gets the curated answer after a bounded wait`() = orchestratorTest {
        llm.initGate = CompletableDeferred()
        startAndSettle()

        orchestrator.injectTranscript(OHM_QUERY)
        advance(5_900)
        assertEquals(VoiceState.THINKING, voiceState)
        assertEquals(listOf(Phrases.greeting(H)), tts.spoken)

        advance(200)
        assertEquals(VoiceState.SPEAKING, voiceState)
        settle()

        assertEquals(
            listOf(
                "state IDLE->TRANSCRIBING",
                "heard text=\"$OHM_QUERY\"",
                "state TRANSCRIBING->THINKING",
                "intent=DOUBT topic=ohms_law",
                "state THINKING->SPEAKING",
                "state SPEAKING->IDLE",
            ),
            smokeSinceMark(),
        )
        // docs/REVAMP_SPEC.md §00.3: the curated Socratic question is no longer spoken.
        assertEquals(listOf(Phrases.greeting(H), OHM.hinglishExplanation), tts.spoken)
        assertEquals(OHM.hinglishExplanation, state.spokenText)
        assertTrue(llm.prompts.isEmpty())
        assertTrue(tts.tokens.isEmpty())
        assertTrue(logger.lines.any { it.startsWith("W/VoiceOrchestrator: The LLM is still initialising") })
    }

    @Test
    fun `a doubt asked shortly before the LLM is ready is generated by it`() = orchestratorTest {
        val loading = CompletableDeferred<Unit>()
        llm.initGate = loading
        startAndSettle()

        orchestrator.injectTranscript(OHM_QUERY)
        advance(3_000)
        assertEquals(VoiceState.THINKING, voiceState)

        loading.complete(Unit)
        settle()

        assertEquals(1, llm.prompts.size)
        assertTrue(smokeSinceMark().contains("app.ready engine=Offline RAG"))
        assertTrue(smokeSinceMark().contains("llm.end tokens=${wordCount(OHM.hinglishExplanation)}"))
        assertEquals(OHM.hinglishExplanation, tts.streamedText.trim())
        assertEquals(VoiceState.IDLE, voiceState)
        assertFalse(logger.lines.any { it.startsWith("W/") })
    }

    @Test
    fun `barge-in while a doubt waits for the LLM to load cancels the wait`() = orchestratorTest {
        llm.initGate = CompletableDeferred()
        startAndSettle()
        orchestrator.injectTranscript(OHM_QUERY)
        advance(2_000)
        assertEquals(VoiceState.THINKING, voiceState)

        orchestrator.onMicPressed()
        advance(10_000)

        assertEquals(VoiceState.LISTENING, voiceState)
        assertEquals(listOf(Phrases.greeting(H)), tts.spoken)
        assertFalse(smokeSinceMark().any { it.startsWith("socratic.asked") })
    }

    // ---------------------------------------------------------------------------------------
    // Student doubt: answered, nothing asked back (docs/REVAMP_SPEC.md §00.3)
    // ---------------------------------------------------------------------------------------

    @Test
    fun `a doubt streams the explanation and returns to IDLE without asking anything`() = orchestratorTest {
        startAndSettle()
        orchestrator.injectTranscript(OHM_QUERY)

        assertEquals(VoiceState.TRANSCRIBING, voiceState)
        assertEquals(OHM_QUERY, state.heardText)
        settle()

        assertEquals(VoiceState.IDLE, voiceState)
        assertEquals(
            listOf(
                "state IDLE->TRANSCRIBING",
                "heard text=\"$OHM_QUERY\"",
                "state TRANSCRIBING->THINKING",
                "intent=DOUBT topic=ohms_law",
                "llm.start",
                "state THINKING->SPEAKING",
                "llm.end tokens=${wordCount(OHM.hinglishExplanation)}",
                "state SPEAKING->IDLE",
            ),
            smokeSinceMark(),
        )
        assertEquals(OHM.hinglishExplanation, state.spokenText.trim())
        assertNull(state.checkQuestion)
        assertEquals(OHM.hinglishExplanation, tts.streamedText.trim())
        assertEquals(1, tts.flushCount)
        assertEquals(listOf(Phrases.greeting(H)), tts.spoken)
        assertEquals("flush", tts.calls.last())
        assertEquals(listOf(128), llm.maxTokensSeen)
        assertEquals(OHM.hinglishExplanation, LlmPromptProtocol.extractGrounded(llm.prompts.single()))
        assertTrue(llm.prompts.single().endsWith("Learner said: $OHM_QUERY"))
    }

    @Test
    fun `subtitles and TTS grow token by token while the explanation streams`() = orchestratorTest {
        startAndSettle()
        orchestrator.injectTranscript(OHM_QUERY)
        runCurrent()
        assertEquals(VoiceState.THINKING, voiceState)

        advance(35)

        assertEquals(VoiceState.SPEAKING, voiceState)
        assertEquals("Ohm's Law kehta ", state.spokenText)
        assertEquals(listOf("Ohm's ", "Law ", "kehta "), tts.tokens)
        assertEquals(0, tts.flushCount)
    }

    @Test
    fun `what the learner says after an answer is a fresh utterance, never judged`() = orchestratorTest {
        startAndSettle()
        askOhmsLaw()
        mark()

        orchestrator.injectTranscript("Kam hoga")
        settle()

        assertFalse(smokeSinceMark().any { it.startsWith("socratic.") || it.startsWith("followup.") })
        assertTrue(smokeSinceMark().contains("fallback kind=OUT_OF_SYLLABUS"))
        assertEquals("state IDLE->TRANSCRIBING", smokeSinceMark().first())
        assertEquals(VoiceState.IDLE, voiceState)
    }

    @Test
    fun `a fresh topic after an answer is answered as usual`() = orchestratorTest {
        startAndSettle()
        askOhmsLaw()
        mark()

        orchestrator.injectTranscript("Photosynthesis samjhao")
        settle()

        assertTrue(smokeSinceMark().contains("intent=DOUBT topic=photosynthesis"))
        assertEquals(VoiceState.IDLE, voiceState)
        assertEquals(PHOTO.hinglishExplanation, state.spokenText.trim())
    }

    @Test
    fun `a viva request after an answer starts the viva on its topic`() = orchestratorTest {
        startAndSettle()
        askOhmsLaw()
        mark()

        orchestrator.injectTranscript("Chapter 4 ka viva lo")
        settle()

        assertTrue(smokeSinceMark().contains("intent=VIVA_START topic=none"))
        assertTrue(smokeSinceMark().contains("viva.start topic=ohms_law"))
        assertEquals(VoiceState.FOLLOW_UP, voiceState)
    }

    @Test
    fun `a new turn cancels the one in flight`() = orchestratorTest {
        startAndSettle()
        llm.tokenDelayMs = 50
        orchestrator.injectTranscript(OHM_QUERY)
        advance(120)
        assertEquals(VoiceState.SPEAKING, voiceState)

        orchestrator.injectTranscript("Photosynthesis samjhao")
        settle()

        assertEquals(1, llm.cancelledStreams)
        assertEquals(1, tts.stopCount)
        assertTrue(smoke().contains("intent=DOUBT topic=photosynthesis"))
        assertEquals(PHOTO.hinglishExplanation, state.spokenText.trim())
    }

    @Test
    fun `an LLM that produces nothing falls back to the curated explanation`() = orchestratorTest {
        startAndSettle()
        llm.script = emptyList()

        orchestrator.injectTranscript(OHM_QUERY)
        settle()

        assertTrue(smokeSinceMark().contains("llm.end tokens=0"))
        assertEquals(OHM.hinglishExplanation, tts.spoken.last())
        assertEquals(VoiceState.IDLE, voiceState)
    }

    @Test
    fun `the heard transcript is trimmed and its whitespace collapsed`() = orchestratorTest {
        startAndSettle()
        orchestrator.injectTranscript("  Ohm's   law \n samjhao ")
        settle()

        assertTrue(smokeSinceMark().contains("heard text=\"Ohm's law samjhao\""))
        assertEquals("Ohm's law samjhao", state.heardText)
    }

    // ---------------------------------------------------------------------------------------
    // Barge-in
    // ---------------------------------------------------------------------------------------

    @Test
    fun `barge-in while speaking stops TTS and cancels the generation synchronously`() = orchestratorTest {
        startAndSettle()
        tts.speechMs = -1
        llm.tokenDelayMs = 50
        orchestrator.injectTranscript(OHM_QUERY)
        advance(120)
        assertEquals(VoiceState.SPEAKING, voiceState)
        assertEquals(2, tts.tokens.size)
        now = 1_000
        tts.onStop = { now += 7 }
        mark()

        orchestrator.onMicPressed()

        // Everything below holds before the scheduler runs a single task.
        assertEquals(1, tts.stopCount)
        assertEquals(1, llm.cancelCount)
        assertEquals(1, tts.chimeCount)
        assertEquals(VoiceState.LISTENING, voiceState)
        assertEquals(listOf("bargein elapsedMs=7", "state SPEAKING->LISTENING"), smokeSinceMark())
        assertEquals(listOf("stop", "chime"), tts.calls.takeLast(2))

        advance(5_000)

        assertEquals(1, llm.cancelledStreams)
        assertEquals(2, tts.tokens.size)
        assertEquals("Ohm's Law ", state.spokenText)
        assertFalse(smoke().any { it.startsWith("socratic.asked") })
        assertTrue(smokeSinceMark().contains("llm.end tokens=2"))
        assertTrue(stt.listening)
        assertEquals(VoiceState.LISTENING, voiceState)
    }

    @Test
    fun `barge-in while thinking cancels the generation before the first token`() = orchestratorTest {
        startAndSettle()
        llm.tokenDelayMs = 1_000
        orchestrator.injectTranscript(OHM_QUERY)
        advance(10)
        assertEquals(VoiceState.THINKING, voiceState)
        mark()

        orchestrator.onMicPressed()
        runCurrent()

        assertEquals(listOf("bargein elapsedMs=0", "state THINKING->LISTENING", "llm.end tokens=0"), smokeSinceMark())
        assertEquals(1, tts.stopCount)
        assertEquals(1, llm.cancelCount)
        assertEquals(1, llm.cancelledStreams)
        assertEquals(0, llm.emittedTokens)
    }

    @Test
    fun `barge-in on the greeting starts listening`() = orchestratorTest {
        tts.speechMs = -1
        orchestrator.start()
        settle()
        assertEquals(VoiceState.SPEAKING, voiceState)

        orchestrator.onMicPressed()
        runCurrent()

        assertEquals(1, tts.stopCount)
        assertEquals(VoiceState.LISTENING, voiceState)
        assertTrue(smoke().any { it.startsWith("bargein elapsedMs=") })
        assertTrue(stt.listening)
    }

    // ---------------------------------------------------------------------------------------
    // Listening
    // ---------------------------------------------------------------------------------------

    @Test
    fun `a spoken doubt walks the whole state machine`() = orchestratorTest {
        startAndSettle()

        orchestrator.onMicPressed()

        assertEquals(VoiceState.LISTENING, voiceState)
        assertEquals(1, tts.chimeCount)
        assertEquals(0, tts.stopCount)
        runCurrent()
        assertTrue(stt.listening)
        assertEquals(AppLanguage.HINGLISH, stt.lastLanguage)

        stt.emit(SttEvent.Partial("Class 9"))
        runCurrent()
        assertEquals("Class 9", state.heardText)
        assertEquals(VoiceState.LISTENING, voiceState)

        stt.emit(SttEvent.Final(OHM_QUERY, 0.92f))
        settle()

        assertEquals(
            listOf(
                "IDLE->LISTENING",
                "LISTENING->TRANSCRIBING",
                "TRANSCRIBING->THINKING",
                "THINKING->SPEAKING",
                "SPEAKING->IDLE",
            ),
            transitions(),
        )
        assertTrue(smokeSinceMark().contains("heard text=\"$OHM_QUERY\""))
        assertFalse(smokeSinceMark().any { it.startsWith("bargein") })
        assertFalse(stt.listening)
        assertEquals(1, stt.listenCount)
    }

    @Test
    fun `the input level and the noise warning are mirrored only while listening`() = orchestratorTest {
        startAndSettle()
        stt.level.value = 80f
        runCurrent()
        assertEquals(0f, state.inputLevelDb)
        assertFalse(state.noiseWarning)

        orchestrator.onMicPressed()
        runCurrent()
        assertEquals(80f, state.inputLevelDb)
        assertTrue(state.noiseWarning)

        stt.level.value = 72f
        runCurrent()
        assertEquals(72f, state.inputLevelDb)
        assertFalse(state.noiseWarning)

        stt.level.value = 72.5f
        runCurrent()
        assertTrue(state.noiseWarning)

        stt.emit(SttEvent.Final(OHM_QUERY, 1f))
        settle()
        assertEquals(0f, state.inputLevelDb)
        assertFalse(state.noiseWarning)

        stt.level.value = 85f
        runCurrent()
        assertEquals(0f, state.inputLevelDb)
        assertFalse(state.noiseWarning)
    }

    @Test
    fun `a second tap while listening asks the recogniser to finish`() = orchestratorTest {
        startAndSettle()
        orchestrator.onMicPressed()
        runCurrent()

        orchestrator.onMicPressed()

        assertEquals(1, stt.stopListeningCount)
        assertEquals(1, stt.listenCount)
        settle()
        assertTrue(smokeSinceMark().contains("fallback kind=NOISE"))
        assertEquals(VoiceState.IDLE, voiceState)
        assertEquals(listOf("IDLE->LISTENING", "LISTENING->SPEAKING", "SPEAKING->IDLE"), transitions())
    }

    @Test
    fun `releasing the mic matters only while listening`() = orchestratorTest {
        startAndSettle()
        orchestrator.onMicReleased()
        assertEquals(0, stt.stopListeningCount)

        orchestrator.onMicPressed()
        runCurrent()
        stt.eventOnStop = SttEvent.Final(OHM_QUERY, 0.8f)
        orchestrator.onMicReleased()

        assertEquals(1, stt.stopListeningCount)
        settle()
        assertEquals(VoiceState.IDLE, voiceState)
    }

    @Test
    fun `an injected transcript takes the microphone away from a listening session`() = orchestratorTest {
        startAndSettle()
        orchestrator.onMicPressed()
        runCurrent()
        assertTrue(stt.listening)

        orchestrator.injectTranscript(OHM_QUERY)
        settle()

        assertFalse(stt.listening)
        assertEquals(listOf("IDLE->LISTENING", "LISTENING->TRANSCRIBING"), transitions().take(2))
        assertEquals(VoiceState.IDLE, voiceState)
    }

    @Test
    fun `listening uses the selected language`() = orchestratorTest {
        startAndSettle()
        orchestrator.setLanguage(AppLanguage.TAMIL)
        orchestrator.onMicPressed()
        runCurrent()

        assertEquals(AppLanguage.TAMIL, stt.lastLanguage)
    }

    // ---------------------------------------------------------------------------------------
    // Fallbacks
    // ---------------------------------------------------------------------------------------

    @Test
    fun `low confidence takes the noise fallback`() = orchestratorTest {
        startAndSettle()
        orchestrator.onMicPressed()
        stt.emit(SttEvent.Final("ohm ka kuch", 0.2f))
        settle()

        assertEquals(
            listOf("state IDLE->LISTENING", "state LISTENING->SPEAKING", "fallback kind=NOISE", "state SPEAKING->IDLE"),
            smokeSinceMark(),
        )
        assertEquals(Phrases.noiseRetry(H), tts.spoken.last())
        assertEquals(Phrases.noiseRetry(H), state.spokenText)
        assertTrue(llm.prompts.isEmpty())
    }

    @Test
    fun `a blank final transcript takes the noise fallback`() = orchestratorTest {
        startAndSettle()
        orchestrator.onMicPressed()
        stt.emit(SttEvent.Final("   ", 1f))
        settle()

        assertTrue(smokeSinceMark().contains("fallback kind=NOISE"))
        assertFalse(smokeSinceMark().any { it.startsWith("heard") })
        assertEquals(VoiceState.IDLE, voiceState)
    }

    @Test
    fun `every recogniser error takes the noise fallback`() = orchestratorTest {
        startAndSettle()
        val errors = SttError.entries.filter { it != SttError.PERMISSION_DENIED }
        for (error in errors) {
            mark()
            orchestrator.onMicPressed()
            stt.emit(SttEvent.Error(error))
            settle()

            assertTrue(error.name, smokeSinceMark().contains("fallback kind=NOISE"))
            assertEquals(error.name, VoiceState.IDLE, voiceState)
        }
        assertEquals(errors.size, tts.spoken.count { it == Phrases.noiseRetry(H) })
    }

    @Test
    fun `a permission error from the recogniser explains the microphone setting`() = orchestratorTest {
        startAndSettle()
        orchestrator.onMicPressed()
        stt.emit(SttEvent.Error(SttError.PERMISSION_DENIED))
        settle()

        assertTrue(smokeSinceMark().contains("fallback kind=MIC_DENIED"))
        assertTrue(state.micPermissionDenied)
        assertEquals(Phrases.micDenied(H), tts.spoken.last())
        assertEquals(VoiceState.IDLE, voiceState)
    }

    @Test
    fun `simulateNoiseError speaks the retry line and returns to IDLE`() = orchestratorTest {
        startAndSettle()
        orchestrator.simulateNoiseError()
        settle()

        assertEquals(listOf("state IDLE->SPEAKING", "fallback kind=NOISE", "state SPEAKING->IDLE"), smokeSinceMark())
        assertEquals("Thoda shor aa raha hai, mic paas laakar phir se boliye.", tts.spoken.last())
    }

    @Test
    fun `simulateNoiseError interrupts whatever is being said`() = orchestratorTest {
        startAndSettle()
        orchestrator.setMode(AppMode.TEACHER)
        tts.speechMs = -1
        orchestrator.injectTranscript(TEACHER_QUERY)
        settle()
        assertEquals(VoiceState.SPEAKING, voiceState)
        tts.speechMs = 200

        orchestrator.simulateNoiseError()
        settle()

        assertEquals(1, tts.stopCount)
        assertEquals(Phrases.noiseRetry(H), tts.spoken.last())
        assertEquals(VoiceState.IDLE, voiceState)
    }

    @Test
    fun `a vague request gets the clarifying question`() = orchestratorTest {
        startAndSettle()
        orchestrator.injectTranscript(VAGUE_QUERY)
        settle()

        assertEquals(
            listOf(
                "state IDLE->TRANSCRIBING",
                "heard text=\"$VAGUE_QUERY\"",
                "state TRANSCRIBING->THINKING",
                "intent=VAGUE topic=none",
                "state THINKING->SPEAKING",
                "fallback kind=VAGUE",
                "state SPEAKING->IDLE",
            ),
            smokeSinceMark(),
        )
        assertEquals("Kaunsa topic? Ohm's Law, Photosynthesis, ya Pythagoras?", tts.spoken.last())
        assertTrue(llm.prompts.isEmpty())
    }

    @Test
    fun `an out-of-syllabus question is declined politely`() = orchestratorTest {
        startAndSettle()
        orchestrator.injectTranscript(CRICKET_QUERY)
        settle()

        assertTrue(smokeSinceMark().contains("intent=OUT_OF_SYLLABUS topic=none"))
        assertTrue(smokeSinceMark().contains("fallback kind=OUT_OF_SYLLABUS"))
        assertEquals(
            "Yeh meri kitaabon mein nahi hai. Class 6 se 12 ki kisi bhi kitaab se poochiye.",
            tts.spoken.last(),
        )
        assertEquals(VoiceState.IDLE, voiceState)
        assertTrue(llm.prompts.isEmpty())
    }

    @Test
    fun `a blank injected transcript takes the noise fallback`() = orchestratorTest {
        startAndSettle()
        orchestrator.injectTranscript("   ")
        settle()

        assertFalse(smokeSinceMark().any { it.startsWith("heard") })
        assertTrue(smokeSinceMark().contains("fallback kind=NOISE"))
        assertEquals(VoiceState.IDLE, voiceState)
    }

    // ---------------------------------------------------------------------------------------
    // Microphone permission
    // ---------------------------------------------------------------------------------------

    @Test
    fun `a denied microphone is explained aloud and flagged for the UI`() = orchestratorTest {
        startAndSettle()
        orchestrator.onMicPermissionDenied()
        assertTrue(state.micPermissionDenied)
        settle()

        assertEquals(listOf("state IDLE->SPEAKING", "fallback kind=MIC_DENIED", "state SPEAKING->IDLE"), smokeSinceMark())
        assertEquals(Phrases.micDenied(H), tts.spoken.last())
    }

    @Test
    fun `a denial that arrives before the greeting is explained right after it`() = orchestratorTest {
        orchestrator.start()
        orchestrator.onMicPermissionDenied()
        settle()

        assertTrue(state.micPermissionDenied)
        assertEquals(listOf(Phrases.greeting(H), Phrases.micDenied(H)), tts.spoken)
        assertEquals(
            listOf(
                "knowledge.absent",
                "app.ready engine=Offline RAG",
                "state IDLE->SPEAKING",
                "greeting.spoken",
                "fallback kind=MIC_DENIED",
                "state SPEAKING->IDLE",
            ),
            smoke(),
        )
    }

    @Test
    fun `pressing the mic without permission explains again instead of listening`() = orchestratorTest {
        startAndSettle()
        orchestrator.onMicPermissionDenied()
        settle()
        mark()

        orchestrator.onMicPressed()
        settle()

        assertEquals(0, stt.listenCount)
        assertEquals(0, tts.chimeCount)
        assertTrue(smokeSinceMark().contains("fallback kind=MIC_DENIED"))
        assertEquals(VoiceState.IDLE, voiceState)
    }

    @Test
    fun `barge-in still silences speech when the microphone is denied`() = orchestratorTest {
        startAndSettle()
        orchestrator.onMicPermissionDenied()
        settle()
        llm.tokenDelayMs = 50
        orchestrator.injectTranscript(OHM_QUERY)
        advance(120)
        mark()

        orchestrator.onMicPressed()

        assertEquals(1, tts.stopCount)
        assertEquals(listOf("bargein elapsedMs=0"), smokeSinceMark())
        settle()
        assertEquals(0, stt.listenCount)
        assertTrue(smokeSinceMark().contains("fallback kind=MIC_DENIED"))
        assertEquals(VoiceState.IDLE, voiceState)
    }

    @Test
    fun `granting the microphone later clears the flag and listening works`() = orchestratorTest {
        startAndSettle()
        orchestrator.onMicPermissionDenied()
        settle()

        orchestrator.onMicPermissionGranted()
        assertFalse(state.micPermissionDenied)
        orchestrator.onMicPressed()
        runCurrent()

        assertEquals(VoiceState.LISTENING, voiceState)
        assertEquals(1, stt.listenCount)
    }

    // ---------------------------------------------------------------------------------------
    // Viva
    // ---------------------------------------------------------------------------------------

    @Test
    fun `the viva asks three questions and announces the score`() = orchestratorTest {
        startAndSettle()

        orchestrator.startViva()
        assertEquals(VoiceState.THINKING, voiceState)
        settle()

        assertEquals(
            listOf(
                "state IDLE->THINKING",
                "viva.start topic=ohms_law",
                "state THINKING->SPEAKING",
                "viva.question n=1",
                "state SPEAKING->FOLLOW_UP",
            ),
            smokeSinceMark(),
        )
        assertEquals(1, curriculum.randomCount)
        assertEquals(VivaProgress("Ohm's Law", 1, 3, 0), state.viva)
        assertEquals(
            "Chaliye, Ohm's Law ka viva shuru karte hain. 3 sawal honge. Pehla sawal. Voltage ki unit kya hai?",
            state.spokenText,
        )

        mark()
        orchestrator.injectTranscript("Volt hoti hai")
        settle()
        assertEquals(
            listOf(
                "state FOLLOW_UP->TRANSCRIBING",
                "heard text=\"Volt hoti hai\"",
                "state TRANSCRIBING->THINKING",
                "intent=VIVA_ANSWER topic=ohms_law",
                "viva.eval n=1 correct=true",
                "state THINKING->SPEAKING",
                "viva.question n=2",
                "state SPEAKING->FOLLOW_UP",
            ),
            smokeSinceMark(),
        )
        assertEquals(VivaProgress("Ohm's Law", 2, 3, 1), state.viva)
        assertEquals("Bilkul sahi! Doosra sawal. Current ki unit kya hai?", state.spokenText)

        mark()
        orchestrator.injectTranscript("pata nahi")
        settle()
        assertTrue(smokeSinceMark().contains("viva.eval n=2 correct=false"))
        assertTrue(smokeSinceMark().contains("viva.question n=3"))
        assertEquals(VivaProgress("Ohm's Law", 3, 3, 1), state.viva)
        assertEquals(
            "Chaliye saath mein dekhte hain: Ampere. Teesra sawal. Resistance ki unit kya hai?",
            state.spokenText,
        )
        assertEquals(VoiceState.FOLLOW_UP, voiceState)

        mark()
        orchestrator.injectTranscript("ohm")
        settle()
        assertEquals(
            listOf(
                "state FOLLOW_UP->TRANSCRIBING",
                "heard text=\"ohm\"",
                "state TRANSCRIBING->THINKING",
                "intent=VIVA_ANSWER topic=ohms_law",
                "viva.eval n=3 correct=true",
                "state THINKING->SPEAKING",
                "viva.score score=2 total=3 named=false",
                "state SPEAKING->IDLE",
            ),
            smokeSinceMark(),
        )
        assertEquals("3 mein se 2 sahi. Jo chhoot gaye, unke jawab card par hain.", tts.spoken.last())
        assertNull(state.viva)

        // Viva answers are never looked up as topics and never reach the LLM.
        assertTrue(curriculum.queries.isEmpty())
        assertTrue(llm.prompts.isEmpty())

        // The viva is over: the next utterance is routed normally again.
        mark()
        orchestrator.injectTranscript("volt")
        settle()
        assertFalse(smokeSinceMark().any { it.startsWith("viva.eval") })
    }

    @Test
    fun `the final score stays on the viva card until it has been spoken`() = orchestratorTest {
        startAndSettle()
        orchestrator.startViva()
        settle()
        orchestrator.injectTranscript("volt")
        settle()
        orchestrator.injectTranscript("ampere")
        settle()
        tts.speechMs = -1

        orchestrator.injectTranscript("ohm")
        settle()

        assertEquals(VoiceState.SPEAKING, voiceState)
        assertEquals(VivaProgress("Ohm's Law", 3, 3, 3), state.viva)
        assertTrue(smoke().contains("viva.score score=3 total=3 named=false"))

        tts.finishSpeaking()
        settle()
        assertEquals(VoiceState.IDLE, voiceState)
        assertNull(state.viva)
    }

    @Test
    fun `the viva uses the active topic when there is one`() = orchestratorTest {
        startAndSettle()
        orchestrator.injectTranscript("Photosynthesis samjhao")
        settle()
        mark()

        orchestrator.startViva()
        settle()

        assertTrue(smokeSinceMark().contains("viva.start topic=photosynthesis"))
        assertEquals(0, curriculum.randomCount)
        assertEquals("Photosynthesis", state.viva?.topicTitle)

        // The Socratic question was abandoned: this is a viva answer.
        mark()
        orchestrator.injectTranscript("oxygen")
        settle()
        assertTrue(smokeSinceMark().contains("viva.eval n=1 correct=false"))
        assertFalse(smokeSinceMark().any { it.startsWith("socratic.eval") })
    }

    @Test
    fun `a spoken viva request can name its topic`() = orchestratorTest {
        startAndSettle()
        orchestrator.injectTranscript("Photosynthesis ka viva lo")
        settle()

        assertTrue(smokeSinceMark().contains("intent=VIVA_START topic=photosynthesis"))
        assertTrue(smokeSinceMark().contains("viva.start topic=photosynthesis"))
        assertEquals(VoiceState.FOLLOW_UP, voiceState)
    }

    @Test
    fun `an answer given while the viva question is still being spoken is evaluated`() = orchestratorTest {
        startAndSettle()
        tts.speechMs = -1
        orchestrator.startViva()
        settle()
        assertEquals(VoiceState.SPEAKING, voiceState)
        tts.speechMs = 200
        mark()

        orchestrator.injectTranscript("Mera jawab number 1")
        settle()

        assertEquals(1, tts.stopCount)
        assertTrue(smokeSinceMark().contains("viva.eval n=1 correct=false"))
        assertTrue(smokeSinceMark().contains("viva.question n=2"))
        assertEquals(VoiceState.FOLLOW_UP, voiceState)
    }

    @Test
    fun `starting a viva again restarts it from the first question`() = orchestratorTest {
        startAndSettle()
        orchestrator.startViva()
        settle()
        orchestrator.injectTranscript("volt")
        settle()
        assertEquals(VivaProgress("Ohm's Law", 2, 3, 1), state.viva)
        mark()

        orchestrator.startViva()
        settle()

        assertTrue(smokeSinceMark().contains("viva.start topic=ohms_law"))
        assertTrue(smokeSinceMark().contains("viva.question n=1"))
        assertEquals(VivaProgress("Ohm's Law", 1, 3, 0), state.viva)
    }

    @Test
    fun `a topic without viva questions is declined instead of crashing`() = orchestratorTest {
        startAndSettle()
        curriculum.randomTopicId = FakeCurriculumRepository.PYTHAGORAS.id

        orchestrator.startViva()
        settle()

        assertFalse(smokeSinceMark().any { it.startsWith("viva.start") })
        assertTrue(smokeSinceMark().contains("fallback kind=OUT_OF_SYLLABUS"))
        assertEquals(VoiceState.IDLE, voiceState)
        assertNull(state.viva)
    }

    @Test
    fun `switching mode abandons a viva in progress`() = orchestratorTest {
        startAndSettle()
        orchestrator.startViva()
        settle()
        assertEquals(VoiceState.FOLLOW_UP, voiceState)
        mark()

        orchestrator.setMode(AppMode.TEACHER)

        assertEquals(VoiceState.IDLE, voiceState)
        assertNull(state.viva)

        orchestrator.injectTranscript(TEACHER_QUERY)
        settle()
        assertFalse(smokeSinceMark().any { it.startsWith("viva.eval") })
        assertTrue(smokeSinceMark().contains("teacher.analogy topic=photosynthesis"))
    }

    @Test
    fun `without a recogniser every viva question counts as unanswered and the score is still announced`() = orchestratorTest {
        startAndSettle()
        orchestrator.startViva()
        settle()
        assertEquals(VoiceState.FOLLOW_UP, voiceState)

        mark()
        orchestrator.onMicPressed()
        stt.emit(SttEvent.Error(SttError.UNAVAILABLE))
        settle()
        assertEquals(
            listOf(
                "state FOLLOW_UP->LISTENING",
                "viva.eval n=1 correct=false",
                "state LISTENING->SPEAKING",
                "viva.question n=2",
                "state SPEAKING->FOLLOW_UP",
            ),
            smokeSinceMark(),
        )
        assertEquals("Chaliye saath mein dekhte hain: Volt. Doosra sawal. Current ki unit kya hai?", state.spokenText)
        assertEquals(VivaProgress("Ohm's Law", 2, 3, 0), state.viva)

        mark()
        orchestrator.onMicPressed()
        stt.emit(SttEvent.Error(SttError.UNAVAILABLE))
        settle()
        assertTrue(smokeSinceMark().contains("viva.eval n=2 correct=false"))
        assertTrue(smokeSinceMark().contains("viva.question n=3"))

        mark()
        orchestrator.onMicPressed()
        stt.emit(SttEvent.Error(SttError.UNAVAILABLE))
        settle()
        assertEquals(
            listOf(
                "state FOLLOW_UP->LISTENING",
                "viva.eval n=3 correct=false",
                "state LISTENING->SPEAKING",
                "viva.score score=0 total=3 named=false",
                "state SPEAKING->IDLE",
            ),
            smokeSinceMark(),
        )
        assertEquals("Koi baat nahi, jawab card par hain. Ek baar chapter phir padhiye.", tts.spoken.last())
        assertNull(state.viva)
        assertFalse(smoke().any { it.startsWith("fallback") })
        assertFalse(smoke().any { it.startsWith("heard") })
    }

    @Test
    fun `silence on a viva question gets one retry prompt and then the viva moves on`() = orchestratorTest {
        startAndSettle()
        orchestrator.startViva()
        settle()

        mark()
        orchestrator.onMicPressed()
        stt.emit(SttEvent.Error(SttError.SILENCE_TIMEOUT))
        settle()
        assertEquals(
            listOf(
                "state FOLLOW_UP->LISTENING",
                "state LISTENING->SPEAKING",
                "fallback kind=NOISE",
                "state SPEAKING->FOLLOW_UP",
            ),
            smokeSinceMark(),
        )
        assertEquals(VivaProgress("Ohm's Law", 1, 3, 0), state.viva)

        mark()
        orchestrator.onMicPressed()
        stt.emit(SttEvent.Error(SttError.NO_SPEECH))
        settle()
        assertFalse(smokeSinceMark().any { it.startsWith("fallback") })
        assertTrue(smokeSinceMark().contains("viva.eval n=1 correct=false"))
        assertTrue(smokeSinceMark().contains("viva.question n=2"))
        assertEquals(VivaProgress("Ohm's Law", 2, 3, 0), state.viva)

        // Every question gets its own retry.
        mark()
        orchestrator.onMicPressed()
        stt.emit(SttEvent.Final("am", 0.1f))
        settle()
        assertTrue(smokeSinceMark().contains("fallback kind=NOISE"))
        assertFalse(smokeSinceMark().any { it.startsWith("viva.eval") })
        assertEquals(VoiceState.FOLLOW_UP, voiceState)

        mark()
        orchestrator.onMicPressed()
        stt.emit(SttEvent.Final("ampere", 0.9f))
        settle()
        assertTrue(smokeSinceMark().contains("viva.eval n=2 correct=true"))
        assertEquals(VivaProgress("Ohm's Law", 3, 3, 1), state.viva)
    }

    @Test
    fun `a request to explain a topic during a viva abandons it`() = orchestratorTest {
        startAndSettle()
        orchestrator.startViva()
        settle()
        assertEquals(VivaProgress("Ohm's Law", 1, 3, 0), state.viva)
        mark()
        tts.speechMs = -1

        // What the Ohm's Law demo chip sends.
        orchestrator.injectTranscript(OHM_QUERY)
        settle()

        assertEquals(VoiceState.SPEAKING, voiceState)
        assertNull(state.viva)
        assertTrue(smokeSinceMark().contains("intent=DOUBT topic=ohms_law"))
        assertFalse(smokeSinceMark().any { it.startsWith("viva.") })
        assertEquals(OHM.hinglishExplanation, tts.streamedText.trim())

        tts.speechMs = 200
        tts.finishSpeaking()
        settle()
        // Nothing waits after the explanation (§00.3).
        assertEquals(VoiceState.IDLE, voiceState)
        assertFalse(smokeSinceMark().any { it.startsWith("viva.") || it.startsWith("socratic.") })
    }

    @Test
    fun `the teacher request during a viva in teacher mode speaks the analogy`() = orchestratorTest {
        startAndSettle()
        orchestrator.setMode(AppMode.TEACHER)
        orchestrator.startViva()
        settle()
        assertEquals(VoiceState.FOLLOW_UP, voiceState)
        mark()

        // What the Photosynthesis (Teacher) demo chip sends; the mode is already Teacher.
        orchestrator.setMode(AppMode.TEACHER)
        orchestrator.injectTranscript(TEACHER_QUERY)
        settle()

        assertTrue(smokeSinceMark().contains("intent=TEACHER_PREP topic=photosynthesis"))
        assertTrue(smokeSinceMark().contains("teacher.analogy topic=photosynthesis"))
        assertFalse(smokeSinceMark().any { it.startsWith("viva.") })
        assertEquals(PHOTO.teacherAnalogy, tts.spoken.last())
        assertEquals(VoiceState.IDLE, voiceState)
        assertNull(state.viva)
    }

    @Test
    fun `a spoken viva request during a viva starts a new one`() = orchestratorTest {
        startAndSettle()
        orchestrator.startViva()
        settle()
        orchestrator.injectTranscript("volt")
        settle()
        assertEquals(VivaProgress("Ohm's Law", 2, 3, 1), state.viva)
        mark()

        orchestrator.injectTranscript("Photosynthesis ka viva lo")
        settle()

        assertTrue(smokeSinceMark().contains("intent=VIVA_START topic=photosynthesis"))
        assertTrue(smokeSinceMark().contains("viva.start topic=photosynthesis"))
        assertFalse(smokeSinceMark().any { it.startsWith("viva.eval") })
        assertEquals(VivaProgress("Photosynthesis", 1, 3, 0), state.viva)
    }

    @Test
    fun `a viva answer that only names a topic or asks nothing recognisable stays an answer`() = orchestratorTest {
        startAndSettle()
        orchestrator.startViva()
        settle()
        mark()

        // A topic and a study word, but no request to explain: not looked up at all.
        orchestrator.injectTranscript("Ohm's law ka formula")
        settle()
        assertTrue(smokeSinceMark().contains("intent=VIVA_ANSWER topic=ohms_law"))
        assertTrue(smokeSinceMark().contains("viva.eval n=1 correct=false"))
        assertTrue(curriculum.queries.isEmpty())

        // A request to explain that names no topic is looked up, and is still the answer.
        mark()
        orchestrator.injectTranscript("samajh nahi aaya")
        settle()
        assertTrue(smokeSinceMark().contains("viva.eval n=2 correct=false"))
        assertEquals(listOf("samajh nahi aaya"), curriculum.queries)
        assertEquals(VivaProgress("Ohm's Law", 3, 3, 0), state.viva)

        mark()
        orchestrator.injectTranscript("Yeh formula samjhao")
        settle()
        assertTrue(smokeSinceMark().contains("viva.eval n=3 correct=false"))
        assertTrue(smokeSinceMark().contains("viva.score score=0 total=3 named=false"))
    }

    // ---------------------------------------------------------------------------------------
    // Teacher mode
    // ---------------------------------------------------------------------------------------

    @Test
    fun `teacher mode speaks the curated analogy verbatim`() = orchestratorTest {
        startAndSettle()
        orchestrator.setMode(AppMode.TEACHER)
        assertEquals(AppMode.TEACHER, state.mode)

        orchestrator.injectTranscript(TEACHER_QUERY)
        settle()

        assertEquals(
            listOf(
                "state IDLE->TRANSCRIBING",
                "heard text=\"$TEACHER_QUERY\"",
                "state TRANSCRIBING->THINKING",
                "intent=TEACHER_PREP topic=photosynthesis",
                "state THINKING->SPEAKING",
                "teacher.analogy topic=photosynthesis",
                "state SPEAKING->IDLE",
            ),
            smokeSinceMark(),
        )
        assertEquals(PHOTO.teacherAnalogy, tts.spoken.last())
        assertEquals(PHOTO.teacherAnalogy, state.spokenText)
        assertTrue(llm.prompts.isEmpty())
        assertTrue(tts.tokens.isEmpty())
    }

    @Test
    fun `the same request in student mode is a doubt`() = orchestratorTest {
        startAndSettle()
        orchestrator.injectTranscript(TEACHER_QUERY)
        settle()

        assertTrue(smokeSinceMark().contains("intent=DOUBT topic=photosynthesis"))
        assertFalse(smokeSinceMark().any { it.startsWith("teacher.analogy") })
    }

    @Test
    fun `switching mode while the analogy plays does not interrupt it`() = orchestratorTest {
        startAndSettle()
        orchestrator.setMode(AppMode.TEACHER)
        tts.speechMs = -1
        orchestrator.injectTranscript(TEACHER_QUERY)
        settle()

        orchestrator.setMode(AppMode.STUDENT)

        assertEquals(VoiceState.SPEAKING, voiceState)
        assertEquals(0, tts.stopCount)
        assertEquals(AppMode.STUDENT, state.mode)
    }

    // ---------------------------------------------------------------------------------------
    // Dheere Bolo, Dobara Bolo, language
    // ---------------------------------------------------------------------------------------

    @Test
    fun `Dheere Bolo toggles the TTS speed between 0_85x and 1_0x`() = orchestratorTest {
        startAndSettle()

        orchestrator.toggleSlowSpeech()
        assertTrue(state.slowSpeech)
        assertEquals(listOf(0.85f), tts.speeds)

        orchestrator.toggleSlowSpeech()
        assertFalse(state.slowSpeech)
        assertEquals(listOf(0.85f, 1.0f), tts.speeds)

        assertEquals(listOf("tts.speed rate=0.85", "tts.speed rate=1.0"), smokeSinceMark())
        assertEquals(VoiceState.IDLE, voiceState)
        assertEquals(0, tts.stopCount)
    }

    @Test
    fun `Dobara Bolo replays the last full response`() = orchestratorTest {
        startAndSettle()
        askOhmsLaw()
        val response = state.spokenText
        mark()

        orchestrator.repeatLast()
        assertEquals(VoiceState.SPEAKING, voiceState)
        settle()

        assertEquals(
            listOf("repeat.last chars=${response.length}", "state IDLE->SPEAKING", "state SPEAKING->IDLE"),
            smokeSinceMark(),
        )
        assertEquals(response, tts.spoken.last())
        assertEquals(response, state.spokenText)
    }

    @Test
    fun `Dobara Bolo with nothing said yet does nothing`() = orchestratorTest {
        orchestrator.repeatLast()
        settle()

        assertEquals(listOf("repeat.last chars=0"), smoke())
        assertTrue(tts.spoken.isEmpty())
        assertEquals(VoiceState.IDLE, voiceState)
    }

    @Test
    fun `Dobara Bolo after only the greeting replays the greeting`() = orchestratorTest {
        startAndSettle()
        orchestrator.repeatLast()
        settle()

        assertEquals(listOf(Phrases.greeting(H), Phrases.greeting(H)), tts.spoken)
        assertTrue(smokeSinceMark().contains("repeat.last chars=${Phrases.greeting(H).length}"))
        assertEquals(VoiceState.IDLE, voiceState)
    }

    @Test
    fun `Dobara Bolo does not replay the noise retry line`() = orchestratorTest {
        startAndSettle()
        askOhmsLaw()
        val answer = state.spokenText
        orchestrator.simulateNoiseError()
        settle()

        orchestrator.repeatLast()
        settle()

        assertEquals(answer, tts.spoken.last())
    }

    @Test
    fun `Dobara Bolo interrupts a response in flight and replays the previous full one`() = orchestratorTest {
        startAndSettle()
        llm.tokenDelayMs = 50
        orchestrator.injectTranscript(OHM_QUERY)
        advance(120)
        mark()

        orchestrator.repeatLast()
        settle()

        assertEquals(1, tts.stopCount)
        assertEquals(1, llm.cancelledStreams)
        assertEquals(Phrases.greeting(H), tts.spoken.last())
        assertEquals(VoiceState.IDLE, voiceState)
    }

    @Test
    fun `speed set before a replay is applied before the text is queued`() = orchestratorTest {
        startAndSettle()
        orchestrator.toggleSlowSpeech()
        orchestrator.repeatLast()
        settle()

        assertEquals(listOf(0.85f), tts.speeds)
        assertEquals("speak:${Phrases.greeting(H)}", tts.calls.last())
    }

    @Test
    fun `setLanguage switches TTS and the fixed prompts`() = orchestratorTest {
        startAndSettle()
        orchestrator.setLanguage(AppLanguage.HINDI)

        assertEquals(AppLanguage.HINDI, state.language)
        assertEquals(listOf(AppLanguage.HINDI), tts.languages)

        orchestrator.injectTranscript(CRICKET_QUERY)
        settle()
        assertEquals(Phrases.outOfSyllabus(AppLanguage.HINDI), tts.spoken.last())

        orchestrator.setLanguage(AppLanguage.ENGLISH)
        orchestrator.injectTranscript(OHM_QUERY)
        settle()
        assertTrue(llm.prompts.last().contains("Indian English"))
    }

    @Test
    fun `settings chosen before the engines are ready are applied once they are`() = orchestratorTest {
        orchestrator.setLanguage(AppLanguage.TAMIL)
        orchestrator.toggleSlowSpeech()
        orchestrator.start()
        settle()

        assertEquals(listOf(AppLanguage.TAMIL, AppLanguage.TAMIL), tts.languages)
        assertEquals(listOf(0.85f, 0.85f), tts.speeds)
        assertEquals(listOf(Phrases.greeting(AppLanguage.TAMIL)), tts.spoken)
    }

    // ---------------------------------------------------------------------------------------
    // Memory pressure
    // ---------------------------------------------------------------------------------------

    @Test
    fun `onTrimMemory cancels a generation and keeps the session`() = orchestratorTest {
        startAndSettle()
        llm.tokenDelayMs = 50
        orchestrator.injectTranscript(OHM_QUERY)
        advance(120)
        assertEquals(VoiceState.SPEAKING, voiceState)
        mark()

        orchestrator.onTrimMemory()

        assertEquals(1, llm.cancelCount)
        assertEquals(1, llm.trimCount)
        assertEquals(1, tts.stopCount)
        assertEquals(VoiceState.IDLE, voiceState)
        assertEquals(listOf("state SPEAKING->IDLE", "trim.memory"), smokeSinceMark())
        settle()
        assertEquals(1, llm.cancelledStreams)

        // docs/REVAMP_SPEC.md §0.4: a background trim no longer ends the conversation. The last
        // finished response (the greeting) still replays, and a viva still knows the active topic.
        mark()
        orchestrator.repeatLast()
        assertTrue(smokeSinceMark().single { it.startsWith("repeat.last") } != "repeat.last chars=0")
        settle()
        mark()
        curriculum.randomTopicId = PHOTO.id
        orchestrator.startViva()
        settle()
        assertTrue(smokeSinceMark().toString(), smokeSinceMark().contains("viva.start topic=ohms_law"))
        assertEquals(0, curriculum.randomCount)
    }

    @Test
    fun `onTrimMemory at rest only trims the model`() = orchestratorTest {
        startAndSettle()
        askOhmsLaw()
        mark()

        orchestrator.onTrimMemory()

        assertEquals(listOf("trim.memory"), smokeSinceMark())
        assertEquals(1, llm.trimCount)
        assertEquals(1, llm.cancelCount)
        assertEquals(0, tts.stopCount)
    }

    @Test
    fun `onTrimMemory leaves curated speech playing`() = orchestratorTest {
        startAndSettle()
        orchestrator.setMode(AppMode.TEACHER)
        tts.speechMs = -1
        orchestrator.injectTranscript(TEACHER_QUERY)
        settle()
        assertEquals(VoiceState.SPEAKING, voiceState)

        orchestrator.onTrimMemory()

        assertEquals(0, tts.stopCount)
        assertEquals(1, llm.trimCount)
        assertEquals(VoiceState.SPEAKING, voiceState)
        assertTrue(smoke().contains("trim.memory"))

        tts.finishSpeaking()
        settle()
        assertEquals(VoiceState.IDLE, voiceState)
    }

    @Test
    fun `onTrimMemory keeps a viva waiting for its answer`() = orchestratorTest {
        startAndSettle()
        orchestrator.startViva()
        settle()

        orchestrator.onTrimMemory()

        // The S9+ trims several times a minute in the background; the viva must survive it.
        assertEquals(VoiceState.FOLLOW_UP, voiceState)
        assertEquals(1, state.viva?.questionNumber)
        orchestrator.injectTranscript("volt")
        settle()
        assertTrue(smoke().contains("viva.eval n=1 correct=true"))
    }

    // ---------------------------------------------------------------------------------------
    // Engine failures
    // ---------------------------------------------------------------------------------------

    @Test
    fun `an LLM exception mid-stream becomes the spoken fallback and IDLE`() = orchestratorTest {
        startAndSettle()
        llm.failAtToken = 2

        orchestrator.injectTranscript(OHM_QUERY)
        settle()

        assertEquals(
            listOf(
                "state IDLE->TRANSCRIBING",
                "heard text=\"$OHM_QUERY\"",
                "state TRANSCRIBING->THINKING",
                "intent=DOUBT topic=ohms_law",
                "llm.start",
                "state THINKING->SPEAKING",
                "llm.end tokens=2",
                "fallback kind=NOISE",
                "state SPEAKING->IDLE",
            ),
            smokeSinceMark(),
        )
        assertEquals(1, tts.stopCount)
        assertEquals(Phrases.noiseRetry(H), tts.spoken.last())
        assertEquals(Phrases.noiseRetry(H), state.spokenText)
        assertTrue(logger.lines.contains("E/VoiceOrchestrator: Turn failed"))

        // The next turn works again.
        llm.failAtToken = null
        mark()
        orchestrator.injectTranscript(OHM_QUERY)
        settle()
        assertEquals(VoiceState.IDLE, voiceState)
        assertTrue(smokeSinceMark().contains("intent=DOUBT topic=ohms_law"))
    }

    @Test
    fun `an LLM exception before the first token becomes the spoken fallback`() = orchestratorTest {
        startAndSettle()
        llm.failAtToken = 0

        orchestrator.injectTranscript(OHM_QUERY)
        settle()

        assertEquals(listOf("IDLE->TRANSCRIBING", "TRANSCRIBING->THINKING", "THINKING->SPEAKING", "SPEAKING->IDLE"), transitions())
        assertTrue(smokeSinceMark().contains("llm.end tokens=0"))
        assertTrue(smokeSinceMark().contains("fallback kind=NOISE"))
    }

    @Test
    fun `a cancellation leaking out of an engine does not strand the state machine`() = orchestratorTest {
        startAndSettle()
        llm.failAtToken = 1
        llm.failure = CancellationException("engine-internal timeout")

        orchestrator.injectTranscript(OHM_QUERY)
        settle()

        assertEquals(VoiceState.IDLE, voiceState)
        assertTrue(smokeSinceMark().contains("fallback kind=NOISE"))
    }

    @Test
    fun `a curriculum lookup failure becomes the spoken fallback`() = orchestratorTest {
        startAndSettle()
        curriculum.findFailure = IllegalStateException("database closed")

        orchestrator.injectTranscript(OHM_QUERY)
        settle()

        assertTrue(smokeSinceMark().contains("fallback kind=NOISE"))
        assertEquals(VoiceState.IDLE, voiceState)
        assertFalse(smokeSinceMark().any { it.startsWith("intent=") })
    }

    @Test
    fun `a failure during a viva ends it`() = orchestratorTest {
        startAndSettle()
        orchestrator.startViva()
        settle()
        tts.speakFailure = IllegalStateException("tts died")

        orchestrator.injectTranscript("volt")
        settle()

        assertEquals(VoiceState.IDLE, voiceState)
        assertNull(state.viva)
    }

    @Test
    fun `even a broken TTS engine cannot crash a turn`() = orchestratorTest {
        startAndSettle()
        tts.speakFailure = IllegalStateException("tts died")

        orchestrator.injectTranscript(CRICKET_QUERY)
        settle()

        assertEquals(VoiceState.IDLE, voiceState)
        assertTrue(logger.lines.contains("E/VoiceOrchestrator: Turn failed"))
        assertTrue(logger.lines.contains("E/VoiceOrchestrator: Fallback prompt failed"))

        tts.speakFailure = null
        orchestrator.injectTranscript(CRICKET_QUERY)
        settle()
        assertEquals(Phrases.outOfSyllabus(H), tts.spoken.last())
    }

    // ---------------------------------------------------------------------------------------
    // close
    // ---------------------------------------------------------------------------------------

    @Test
    fun `close silences everything and leaves the engines to their owner`() = orchestratorTest {
        startAndSettle()
        llm.tokenDelayMs = 50
        orchestrator.injectTranscript(OHM_QUERY)
        advance(120)

        orchestrator.close()
        settle()

        assertEquals(VoiceState.IDLE, voiceState)
        assertEquals(1, tts.stopCount)
        assertEquals(1, llm.cancelledStreams)
        assertEquals(0, tts.closeCount)
        assertEquals(0, llm.closeCount)
        assertEquals(0, stt.closeCount)
        assertFalse(smoke().any { it.startsWith("socratic.asked") })
    }

    @Test
    fun `start after close greets again without re-initialising the engines`() = orchestratorTest {
        startAndSettle()
        orchestrator.close()

        orchestrator.start()
        settle()

        assertEquals(1, tts.initializeCount)
        assertEquals(1, llm.initializeCount)
        assertEquals(2, tts.spoken.count { it == Phrases.greeting(H) })
        assertEquals(VoiceState.IDLE, voiceState)
    }
}

/**
 * The same flows on an immediate dispatcher, where a cancelled turn unwinds inside `cancel()`
 * and a launched turn runs inline up to its first suspension, as on the app's main thread.
 */
class VoiceOrchestratorImmediateDispatchTest {

    @Test
    fun `start greets inline once the engines are ready`() = orchestratorTest(immediate = true) {
        tts.speechMs = -1
        orchestrator.start()

        assertTrue(state.ready)
        assertEquals(VoiceState.SPEAKING, voiceState)
        assertEquals(
            listOf("knowledge.absent", "app.ready engine=Offline RAG", "state IDLE->SPEAKING", "greeting.spoken"),
            smoke(),
        )

        tts.finishSpeaking()
        assertEquals(VoiceState.IDLE, voiceState)
    }

    @Test
    fun `a doubt and the next utterance emit the same markers in the same order`() = orchestratorTest(immediate = true) {
        startAndSettle()
        orchestrator.injectTranscript(OHM_QUERY)
        settle()

        assertEquals(
            listOf(
                "state IDLE->TRANSCRIBING",
                "heard text=\"$OHM_QUERY\"",
                "state TRANSCRIBING->THINKING",
                "intent=DOUBT topic=ohms_law",
                "llm.start",
                "state THINKING->SPEAKING",
                "llm.end tokens=${wordCount(OHM.hinglishExplanation)}",
                "state SPEAKING->IDLE",
            ),
            smokeSinceMark(),
        )

        mark()
        orchestrator.injectTranscript("current badhega")
        settle()
        assertFalse(smokeSinceMark().any { it.startsWith("socratic.") })
        assertEquals(listOf("IDLE->TRANSCRIBING", "TRANSCRIBING->THINKING", "THINKING->SPEAKING", "SPEAKING->IDLE"), transitions())
    }

    @Test
    fun `barge-in unwinds the cancelled turn without disturbing the new one`() = orchestratorTest(immediate = true) {
        startAndSettle()
        tts.speechMs = -1
        llm.tokenDelayMs = 50
        orchestrator.injectTranscript(OHM_QUERY)
        advance(120)
        assertEquals(VoiceState.SPEAKING, voiceState)
        now = 500
        tts.onStop = { now += 3 }
        mark()

        orchestrator.onMicPressed()

        assertEquals(VoiceState.LISTENING, voiceState)
        assertEquals(1, tts.stopCount)
        assertEquals(1, llm.cancelCount)
        assertEquals(1, llm.cancelledStreams)
        assertTrue(stt.listening)
        val markers = smokeSinceMark()
        assertTrue(markers.contains("bargein elapsedMs=3"))
        assertTrue(markers.indexOf("bargein elapsedMs=3") < markers.indexOf("state SPEAKING->LISTENING"))
        assertFalse(markers.any { it.startsWith("fallback") })

        stt.level.value = 75f
        assertTrue(state.noiseWarning)

        advance(5_000)
        assertEquals(VoiceState.LISTENING, voiceState)
        assertEquals(2, tts.tokens.size)
        assertEquals(75f, state.inputLevelDb)

        tts.speechMs = 200
        stt.emit(SttEvent.Final("Photosynthesis samjhao", 0.9f))
        settle()
        assertEquals(VoiceState.IDLE, voiceState)
        assertEquals(0f, state.inputLevelDb)
        assertTrue(smokeSinceMark().contains("intent=DOUBT topic=photosynthesis"))
    }

    @Test
    fun `an engine failure still ends in the spoken fallback and IDLE`() = orchestratorTest(immediate = true) {
        startAndSettle()
        llm.failAtToken = 1

        orchestrator.injectTranscript(OHM_QUERY)
        settle()

        assertEquals(VoiceState.IDLE, voiceState)
        assertEquals(Phrases.noiseRetry(H), tts.spoken.last())
        assertTrue(smokeSinceMark().contains("fallback kind=NOISE"))
    }

    @Test
    fun `interrupting a turn from another control leaves exactly one turn running`() = orchestratorTest(immediate = true) {
        startAndSettle()
        llm.tokenDelayMs = 50
        orchestrator.injectTranscript(OHM_QUERY)
        advance(120)

        orchestrator.startViva()
        settle()

        assertEquals(1, llm.cancelledStreams)
        assertEquals(VoiceState.FOLLOW_UP, voiceState)
        assertEquals(VivaProgress("Ohm's Law", 1, 3, 0), state.viva)
        assertFalse(smoke().any { it.startsWith("socratic.asked") })
    }
}

/**
 * The seven-point walk of scripts/smoke_test.sh, command for command, with speech that is still
 * playing whenever the script sends its next command. Each expectation is the script's own regex.
 */
class SmokeScriptScenarioTest {

    private fun Harness.expect(pattern: String) {
        val regex = Regex("SMOKE $pattern")
        assertTrue(
            "no marker matching /$pattern/ in ${smokeSinceMark()}",
            smokeSinceMark().any { regex.containsMatchIn("SMOKE $it") },
        )
    }

    private fun Harness.resting(): Boolean =
        smokeSinceMark().lastOrNull { it.startsWith("state ") }?.let { it.endsWith("->IDLE") || it.endsWith("->FOLLOW_UP") } == true

    @Test
    fun `the smoke script passes point by point`() = orchestratorTest(immediate = true) {
        // Point 1: cold greeting.
        orchestrator.start()
        settle()
        expect("""app\.ready engine=(LiteRT-LM|Offline RAG)""")
        expect("""greeting\.spoken""")
        assertTrue(resting())

        // Point 2: Ohm's Law doubt, answered without a question (docs/REVAMP_SPEC.md §00.3).
        mark()
        orchestrator.injectTranscript(OHM_QUERY)
        settle()
        expect("heard text=")
        expect("intent=DOUBT topic=ohms_law")
        expect("""llm\.end tokens=[1-9]""")
        expect("state SPEAKING->IDLE")
        assertTrue(smokeSinceMark().none { it.startsWith("socratic.") || it.startsWith("followup.asked") })
        assertTrue(resting())

        // Point 3: barge-in a second into the answer, then a second tap with nothing said.
        mark()
        tts.speechMs = -1
        orchestrator.injectTranscript(OHM_QUERY)
        advance(1_000)
        expect("state [A-Z_]+->SPEAKING")
        orchestrator.onMicPressed()
        expect("bargein elapsedMs=[0-9]+")
        expect("state [A-Z_]+->LISTENING")
        assertTrue(tts.stopCount > 0)
        mark()
        tts.speechMs = 200
        orchestrator.onMicPressed()
        settle()
        assertTrue(resting())

        // Point 4: Dheere Bolo and Dobara Bolo.
        mark()
        tts.speechMs = -1
        orchestrator.toggleSlowSpeech()
        expect("""tts\.speed rate=0\.85""")
        orchestrator.repeatLast()
        expect("""repeat\.last chars=[1-9]""")
        assertEquals(0.85f, tts.speeds.last())
        assertTrue(tts.calls.last().startsWith("speak:"))
        mark()
        orchestrator.toggleSlowSpeech()
        expect("""tts\.speed rate=1\.0""")

        // Point 5: the viva, answering while each question is still being spoken.
        mark()
        orchestrator.startViva()
        settle()
        expect("""viva\.start topic=""")
        for (n in 1..3) {
            expect("""viva\.question n=$n""")
            mark()
            orchestrator.injectTranscript("Mera jawab number $n")
            settle()
            expect("""viva\.eval n=$n correct=(true|false)""")
        }
        expect("""viva\.score score=[0-3] total=3""")
        tts.finishSpeaking()
        settle()
        assertTrue(resting())

        // Point 6: teacher mode.
        mark()
        orchestrator.setMode(AppMode.TEACHER)
        orchestrator.injectTranscript(TEACHER_QUERY)
        settle()
        expect("intent=TEACHER_PREP topic=photosynthesis")
        expect("""teacher\.analogy topic=photosynthesis""")
        orchestrator.setMode(AppMode.STUDENT)

        // Point 7: fallbacks, the first one cutting into the analogy.
        mark()
        tts.speechMs = 200
        orchestrator.simulateNoiseError()
        settle()
        expect("fallback kind=NOISE")
        assertTrue(resting())
        mark()
        orchestrator.injectTranscript(CRICKET_QUERY)
        settle()
        expect("fallback kind=OUT_OF_SYLLABUS")
        assertTrue(resting())
        mark()
        orchestrator.injectTranscript(VAGUE_QUERY)
        settle()
        expect("fallback kind=VAGUE")
        assertTrue(resting())

        assertFalse(logger.lines.any { it.startsWith("E/") })
    }
}

