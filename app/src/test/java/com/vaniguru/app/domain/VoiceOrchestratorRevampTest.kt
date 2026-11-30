package com.vaniguru.app.domain

import com.vaniguru.app.domain.FakeCurriculumRepository.Companion.OHMS_LAW
import com.vaniguru.app.domain.FakeKnowledgeRepository.Companion.SOUND_CLASS_8
import com.vaniguru.app.domain.FakeKnowledgeRepository.Companion.SOUND_MEDIUM
import com.vaniguru.app.domain.FakeKnowledgeRepository.Companion.SOUND_PITCH
import com.vaniguru.app.engine.stt.SttError
import com.vaniguru.app.engine.stt.SttEvent
import com.vaniguru.app.util.RecordingVgLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val SMOKE = "D/VaniGuru: SMOKE "
private const val SOUND_NO_CLASS = "Sound wave ki frequency aur pitch ka kya rishta hai?"
private const val SOUND_CLASS_9 = "Class 9 Science, sound wave ki frequency aur pitch ka kya rishta hai?"
private const val OHM_DOUBT = "Class 9 Science, Ohm's law samjhao."
private const val ANSWER_WITH_QUESTION =
    "Pitch frequency par depend karti hai. Zyada frequency matlab zyada pitch. " +
        "Ab batao, loudness kis par depend karti hai?"
private const val ANSWER_WITHOUT_QUESTION =
    "Pitch frequency par depend karti hai. Zyada frequency matlab zyada pitch."
private const val SOUND_KEY = "Science:11"

/** The orchestrator with recorded UI events, on virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
private class RevampHarness(private val scheduler: TestCoroutineScheduler, val scope: CoroutineScope) {
    val stt = FakeSttEngine()
    val llm = FakeLlmEngine()
    val tts = FakeTtsEngine()
    val curriculum = FakeCurriculumRepository()
    val knowledge = FakeKnowledgeRepository().apply {
        on("sound", SOUND_PITCH, SOUND_MEDIUM, SOUND_CLASS_8)
    }
    val logger = RecordingVgLogger()
    var now = 0L
    val orchestrator = VoiceOrchestrator(
        stt = stt,
        llm = llm,
        tts = tts,
        curriculum = curriculum,
        knowledge = knowledge,
        scope = scope,
        logger = logger,
        clock = { now },
    )
    val events = mutableListOf<LearningEvent>()

    init {
        scope.launch { orchestrator.learningEvents.collect { events += it } }
    }

    val state: OrchestratorState get() = orchestrator.state.value
    val voiceState: VoiceState get() = state.voiceState

    fun smoke(): List<String> = logger.lines.filter { it.startsWith(SMOKE) }.map { it.removePrefix(SMOKE) }

    fun settle() = scheduler.advanceUntilIdle()

    fun startOffline() {
        orchestrator.start()
        settle()
        events.clear()
    }

    fun startGenerative() {
        llm.becomeGenerative()
        startOffline()
    }

    fun ask(text: String) {
        orchestrator.injectTranscript(text)
        settle()
    }

    inline fun <reified T : LearningEvent> eventsOf(): List<T> = events.filterIsInstance<T>()
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun revampTest(block: RevampHarness.() -> Unit) = runTest {
    val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
    try {
        RevampHarness(testScheduler, scope).block()
    } finally {
        scope.cancel()
    }
}

/** The revamp seams of docs/REVAMP_SPEC.md (§7.2, §0.8.2): state fields, UI events, sessions. */
class VoiceOrchestratorRevampTest {

    // ---------------------------------------------------------------------------------------
    // Grade: only from the question (docs/REVAMP_SPEC.md §0.3)
    // ---------------------------------------------------------------------------------------

    @Test
    fun `a class named in the question is the grade the search uses`() = revampTest {
        startGenerative()
        llm.reply(PromptKind.GROUNDED_ANSWER, ANSWER_WITHOUT_QUESTION)
        ask(SOUND_CLASS_9)
        assertEquals(9, knowledge.gradeHints.last())
        assertTrue(smoke().any { it.startsWith("rag.search hits=3 top=\"") && it.contains(" grade=9 gradeSource=question") })
    }

    @Test
    fun `a question that names no class searches with no grade`() = revampTest {
        startGenerative()
        llm.reply(PromptKind.GROUNDED_ANSWER, ANSWER_WITHOUT_QUESTION)
        ask(SOUND_NO_CLASS)
        assertNull(knowledge.gradeHints.last())
        assertTrue(smoke().last { it.startsWith("rag.search") }.contains(" grade=none gradeSource=none"))
    }

    // ---------------------------------------------------------------------------------------
    // checkQuestion (always null since §00.3), sourceKind, answerDone, lastVerdict
    // ---------------------------------------------------------------------------------------

    @Test
    fun `a curated answer publishes no check question and nothing waits`() = revampTest {
        startOffline()
        ask(OHM_DOUBT)
        assertEquals(VoiceState.IDLE, voiceState)
        assertNull(state.checkQuestion)
        assertEquals(SourceKind.CURATED, state.sourceKind)
        assertTrue(state.answerDone)
        assertTrue(smoke().none { it.startsWith("socratic.") })

        // The next words are a fresh utterance: no verdict.
        ask("Current kam hoga")
        assertNull(state.lastVerdict)
        assertEquals(VoiceState.IDLE, voiceState)
    }

    @Test
    fun `a new transcript clears the last verdict and source in the same update`() = revampTest {
        startOffline()
        orchestrator.startViva()
        settle()
        ask("Volt")
        assertEquals(Verdict.SAHI, state.lastVerdict)

        // Before respondTo runs: the UI sees the new question with no leftover answer fields.
        orchestrator.injectTranscript("Prakash sanshleshan kya hota hai?")
        assertEquals("Prakash sanshleshan kya hota hai?", state.heardText)
        assertNull(state.lastVerdict)
        assertEquals(SourceKind.NONE, state.sourceKind)
        assertTrue(state.sources.isEmpty())
        assertFalse(state.answerDone)
    }

    @Test
    fun `a model answer ends without its closing question and publishes the NCERT source`() = revampTest {
        startGenerative()
        llm.reply(PromptKind.GROUNDED_ANSWER, ANSWER_WITH_QUESTION)
        ask(SOUND_CLASS_9)
        assertEquals(VoiceState.IDLE, voiceState)
        assertNull(state.checkQuestion)
        assertEquals(ANSWER_WITHOUT_QUESTION, state.spokenText.trim())
        assertEquals(SourceKind.NCERT, state.sourceKind)
        // Acceptance 2 (§00.12): the next utterance is never judged.
        ask("Amplitude par")
        assertEquals(0, llm.count(PromptKind.JUDGE_FOLLOW_UP))
        assertEquals(0, llm.count(PromptKind.JUDGE_VIVA))
    }

    @Test
    fun `a general-knowledge answer shows no check question`() = revampTest {
        startGenerative()
        llm.reply(PromptKind.GROUNDED_ANSWER, "[KHUD] Pitch frequency se aati hai. Ab batao, loudness kya hai?")
        ask(SOUND_CLASS_9)
        assertEquals(SourceKind.KHUD, state.sourceKind)
        assertNull(state.checkQuestion)
    }

    @Test
    fun `teacher answers and fallbacks publish no check question`() = revampTest {
        startOffline()
        orchestrator.setMode(AppMode.TEACHER)
        ask(OHM_DOUBT)
        assertNull(state.checkQuestion)
        assertEquals(SourceKind.CURATED, state.sourceKind)

        ask("Aaj ka cricket score kya hai?")
        assertNull(state.checkQuestion)
        assertEquals(SourceKind.NONE, state.sourceKind)
    }

    @Test
    fun `a mode switch ends a viva in progress`() = revampTest {
        startOffline()
        orchestrator.startViva()
        settle()
        assertEquals(VoiceState.FOLLOW_UP, voiceState)
        orchestrator.setMode(AppMode.TEACHER)
        assertNull(state.viva)
        assertEquals(VoiceState.IDLE, voiceState)
        assertTrue("viva.cancel reason=user" in smoke())
    }

    @Test
    fun `Dobara restores the source of the replayed answer`() = revampTest {
        startOffline()
        ask(OHM_DOUBT)
        orchestrator.setMode(AppMode.TEACHER)
        orchestrator.repeatLast()
        settle()
        assertEquals(SourceKind.CURATED, state.sourceKind)
        assertTrue(state.answerDone)
    }

    // ---------------------------------------------------------------------------------------
    // UI events (§0.8.2): only Fallback, VivaFinished and ChainLinked are left
    // ---------------------------------------------------------------------------------------

    @Test
    fun `no learning record is emitted for answers any more`() = revampTest {
        startOffline()
        ask(OHM_DOUBT)
        assertNull(state.lastVerdict)
        assertTrue(events.toString(), events.isEmpty())
    }

    @Test
    fun `a fallback is reported to the cards`() = revampTest {
        startGenerative()
        ask("Aaj ka cricket score kya hai?")
        assertEquals(listOf(LearningEvent.Fallback(FallbackKind.LIVE)), eventsOf<LearningEvent.Fallback>())
    }

    @Test
    fun `a viva question missed by silence counts in the score, and the score reaches the card`() = revampTest {
        startOffline()
        orchestrator.startViva()
        settle()
        assertEquals(VoiceState.FOLLOW_UP, voiceState)
        orchestrator.onMicPressed()
        settle()
        stt.emit(SttEvent.Error(SttError.UNAVAILABLE))
        settle()
        assertTrue("viva.eval n=1 correct=false" in smoke())

        ask("Ampere")
        ask("Ohm")
        assertEquals(
            listOf(LearningEvent.VivaFinished("ohms_law", score = 2, total = 3)),
            eventsOf<LearningEvent.VivaFinished>(),
        )
    }

    @Test
    fun `a collector that never resumes cannot block a turn`() = revampTest {
        scope.launch { orchestrator.learningEvents.collect { awaitCancellation() } }
        startOffline()
        repeat(80) { ask(if (it % 2 == 0) OHM_DOUBT else "Current kam hoga") }
        assertEquals(VoiceState.IDLE, voiceState)
    }

    // ---------------------------------------------------------------------------------------
    // Session context (§6.4, M-9, M-11)
    // ---------------------------------------------------------------------------------------

    @Test
    fun `an idle hour no longer drops the context - only the session rules end a conversation`() = revampTest {
        startGenerative()
        llm.reply(PromptKind.GENERAL_ANSWER, "Ek hafte mein 7 din hote hain.")
        ask("Ek hafte mein kitne din hote hain?")
        now += 60 * 60_000L
        ask("Aur iska matlab kya hai?")
        assertTrue(llm.prompts.last().contains("Earlier in this session"))
        assertTrue(smoke().none { it.startsWith("session.reset") })
    }

    @Test
    fun `resetSession stops the turn and clears what the screen shows`() = revampTest {
        startOffline()
        tts.speechMs = -1
        orchestrator.injectTranscript(OHM_DOUBT)
        settle()
        assertEquals(VoiceState.SPEAKING, voiceState)
        val stops = tts.stopCount

        orchestrator.resetSession()
        settle()
        assertTrue(tts.stopCount > stops)
        assertEquals(VoiceState.IDLE, voiceState)
        assertEquals("", state.spokenText)
        assertEquals("", state.heardText)
        assertNull(state.checkQuestion)
        assertEquals(SourceKind.NONE, state.sourceKind)
        assertTrue("the caller logs session.clear", smoke().none { it.startsWith("session.") })

        // Nothing to replay, nothing pending: "kam hoga" is a fresh utterance, not a verdict.
        orchestrator.repeatLast()
        settle()
        assertTrue(tts.spoken.none { it.contains("Current aadha") })
        assertNull(state.lastVerdict)
    }

    @Test
    fun `resetSession drops the context a follow-up would carry`() = revampTest {
        startGenerative()
        llm.reply(PromptKind.GENERAL_ANSWER, "Ek hafte mein 7 din hote hain.")
        ask("Ek hafte mein kitne din hote hain?")
        orchestrator.resetSession()
        ask("Aur iska matlab kya hai?")
        assertFalse(llm.prompts.last().contains("Earlier in this session"))
    }

    // ---------------------------------------------------------------------------------------
    // prepare / greet (§3.2, S-13, R10)
    // ---------------------------------------------------------------------------------------

    @Test
    fun `prepare warms the engines and speaks nothing`() = revampTest {
        orchestrator.prepare()
        settle()
        assertTrue(state.ready)
        assertTrue(tts.spoken.isEmpty())
        assertTrue(smoke().none { it.startsWith("greeting.spoken") })
    }

    @Test
    fun `greet folds an earlier mic denial into the greeting`() = revampTest {
        orchestrator.prepare()
        settle()
        orchestrator.onMicPermissionDenied()
        settle()
        assertTrue(tts.spoken.isEmpty())

        val args = GreetingArgs(exampleQuestion = "Ohm's law kya hai?")
        orchestrator.greet(GreetingKind.FIRST, args)
        settle()
        assertEquals(listOf(Phrases.greetingFor(GreetingKind.FIRST, args, AppLanguage.HINGLISH, micOff = true)), tts.spoken)
        assertTrue("greeting.spoken kind=first" in smoke())
        assertTrue(smoke().none { it.startsWith("fallback kind=MIC_DENIED") })
        assertTrue("no session event any more", events.isEmpty())

        // A later start() does not greet again.
        orchestrator.start()
        settle()
        assertEquals(1, tts.spoken.size)
    }

    // ---------------------------------------------------------------------------------------
    // Follow-up wait (§5.7)
    // ---------------------------------------------------------------------------------------

    @Test
    fun `an engine silence timeout at Follow-up earns one more silent listen`() = revampTest {
        startOffline()
        orchestrator.startViva()
        settle()
        val chimes = tts.chimeCount
        orchestrator.onMicPressed()
        settle()
        now += 4_000L
        stt.emit(SttEvent.Error(SttError.SILENCE_TIMEOUT))
        settle()
        assertTrue("followup.wait extended" in smoke())
        assertEquals(2, stt.listenCount)
        assertEquals(VoiceState.LISTENING, voiceState)
        assertEquals(chimes + 1, tts.chimeCount)

        now += 4_000L
        stt.emit(SttEvent.Error(SttError.SILENCE_TIMEOUT))
        settle()
        assertEquals(2, stt.listenCount)
        assertTrue("fallback kind=NOISE" in smoke())
        assertEquals(VoiceState.FOLLOW_UP, voiceState)
    }

    @Test
    fun `a listen the learner stopped themselves gets no extra wait`() = revampTest {
        startOffline()
        orchestrator.startViva()
        settle()
        stt.eventOnStop = SttEvent.Error(SttError.SILENCE_TIMEOUT)
        orchestrator.onMicPressed()
        settle()
        now += 4_000L
        orchestrator.onMicPressed() // tap to stop
        settle()
        assertEquals(1, stt.listenCount)
        assertTrue(smoke().none { it == "followup.wait extended" })
    }

    @Test
    fun `no extra wait without a pending question`() = revampTest {
        startOffline()
        orchestrator.onMicPressed()
        settle()
        now += 4_000L
        stt.emit(SttEvent.Error(SttError.SILENCE_TIMEOUT))
        settle()
        assertEquals(1, stt.listenCount)
    }
}
