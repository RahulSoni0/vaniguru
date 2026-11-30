package com.vaniguru.app.domain

import com.vaniguru.app.util.RecordingVgLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val SMOKE = "D/VaniGuru: SMOKE "
private const val OHM_DOUBT = "Class 9 Science, Ohm's law samjhao."
private const val OHM_UNIT = "Iski unit kya hai?"
private const val CAPITAL = "Bharat ki rajdhani kya hai?"

private val OHM_PASSAGE = Passage(
    text = "The SI unit of electric resistance is ohm. Ohm's law states that the potential difference " +
        "across a conductor is proportional to the current through it.",
    grade = 10, subject = "Science", book = "Science", chapter = 12, chapterTitle = "Electricity",
    language = "en", score = 8.0,
)

/** The orchestrator with a scriptable model, a fake pack and recorded UI events, on virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
private class ChainHarness(private val scheduler: TestCoroutineScheduler, scope: CoroutineScope) {
    val stt = FakeSttEngine()
    val llm = FakeLlmEngine().apply { becomeGenerative() }
    val tts = FakeTtsEngine()
    val curriculum = FakeCurriculumRepository()
    val knowledge = FakeKnowledgeRepository().apply {
        on("unit", OHM_PASSAGE)
        on("sound", FakeKnowledgeRepository.SOUND_PITCH)
    }
    val logger = RecordingVgLogger()
    val orchestrator = VoiceOrchestrator(
        stt = stt, llm = llm, tts = tts, curriculum = curriculum, knowledge = knowledge,
        scope = scope, logger = logger, clock = { 0L },
    )
    val events = mutableListOf<LearningEvent>()
    private var mark = 0

    init {
        scope.launch { orchestrator.learningEvents.collect { events += it } }
        orchestrator.start()
        scheduler.advanceUntilIdle()
    }

    fun viva() {
        orchestrator.startViva()
        scheduler.advanceUntilIdle()
    }

    fun ask(text: String) {
        mark = logger.lines.size
        orchestrator.injectTranscript(text)
        scheduler.advanceUntilIdle()
    }

    /** Markers of the last [ask]. */
    fun turn(): List<String> = logger.lines.drop(mark).filter { it.startsWith(SMOKE) }.map { it.removePrefix(SMOKE) }

    fun chainBlockOf(prompt: String): String =
        prompt.lines().dropWhile { !it.startsWith("Earlier in this session") }.takeWhile { !it.startsWith("The learner's new question") }
            .joinToString("\n")

    /** Ohm's law (curated), answered with nothing asked back (§00.3): the thread is "Ohm's Law". */
    fun ohmThread() {
        llm.reply(PromptKind.GROUNDED_ANSWER, "Ohm's law kehta hai V = I × R. Voltage, current aur resistance ka rishta hai.")
        ask(OHM_DOUBT)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun chainTest(block: ChainHarness.() -> Unit) = runTest {
    val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
    try {
        ChainHarness(testScheduler, scope).block()
    } finally {
        scope.cancel()
    }
}

/** The orchestrator's use of the session chain (docs/REVAMP_SPEC.md §0.6). */
class VoiceOrchestratorChainTest {

    @Test
    fun `a follow-up after Ohm's law carries the thread in its prompt and its search`() = chainTest {
        ohmThread()
        assertTrue("the first question has nothing to relate to", "chain.relation kind=none thread=\"none\"" in logger.lines.map { it.removePrefix(SMOKE) })
        llm.reply(PromptKind.GROUNDED_ANSWER, "[NCERT] Resistance ki unit ohm hai.")
        ask(OHM_UNIT)

        assertTrue(turn().toString(), "chain.relation kind=follow_up thread=\"Ohm's Law\"" in turn())
        assertTrue(turn().any { it.startsWith("chain.context turns=1 chars=") })
        val block = chainBlockOf(llm.prompts.last())
        assertTrue(block, block.contains("Ohm"))
        assertTrue(block.startsWith("Earlier in this session, for reference only (topic: Ohm's Law)."))
        assertTrue("the search is the thread's", knowledge.queries.last().startsWith("Ohm's Law"))
        assertTrue(knowledge.queries.last().endsWith(OHM_UNIT))
        assertEquals(listOf(LearningEvent.ChainLinked("Ohm's Law")), events.filterIsInstance<LearningEvent.ChainLinked>())
    }

    @Test
    fun `an unrelated question gets no chain at all`() = chainTest {
        ohmThread()
        llm.reply(PromptKind.GROUNDED_ANSWER, "[NCERT] Resistance ki unit ohm hai.")
        ask(OHM_UNIT)
        llm.reply(PromptKind.GENERAL_ANSWER, "Bharat ki rajdhani Nayi Dilli hai.")
        ask(CAPITAL)

        assertTrue(turn().toString(), "chain.relation kind=new_topic thread=\"none\"" in turn())
        assertTrue("chain.context turns=0 chars=0" in turn())
        val prompt = llm.prompts.last()
        assertFalse(prompt.contains("Ohm"))
        assertFalse(prompt.contains("resistance"))
        assertFalse(prompt.contains("Earlier in this session"))
        assertEquals("byte-identical to a prompt with no session", PromptBuilder.generalAnswer(CAPITAL, AppLanguage.HINGLISH), prompt)
        assertEquals("only linked answers get the line", 1, events.filterIsInstance<LearningEvent.ChainLinked>().size)
    }

    @Test
    fun `after resetSession a follow-up gets no chain`() = chainTest {
        ohmThread()
        orchestrator.resetSession()
        llm.reply(PromptKind.GROUNDED_ANSWER, "[NCERT] Resistance ki unit ohm hai.")
        ask(OHM_UNIT)
        assertTrue("chain.relation kind=none thread=\"none\"" in turn())
        assertFalse(llm.prompts.last().contains("Earlier in this session"))
        assertEquals("only the new question", 1, orchestrator.answeredTurns)
    }

    @Test
    fun `a memory trim keeps the chain (acceptance 15)`() = chainTest {
        ohmThread()
        orchestrator.onTrimMemory()
        llm.reply(PromptKind.GROUNDED_ANSWER, "[NCERT] Resistance ki unit ohm hai.")
        ask(OHM_UNIT)
        assertTrue(turn().any { it.startsWith("chain.context turns=1 ") })
        assertTrue(llm.prompts.last().contains("Earlier in this session"))
    }

    @Test
    fun `viva answers are not chain turns`() = chainTest {
        llm.reply(PromptKind.GROUNDED_ANSWER, "Ohm's law kehta hai V = I × R.")
        ask(OHM_DOUBT)
        assertEquals(1, orchestrator.answeredTurns)

        viva()
        ask("Volt hoti hai")
        ask("Ampere")
        ask("Watt")
        assertTrue(logger.lines.any { it.contains("viva.score") })
        assertEquals(1, orchestrator.answeredTurns)
    }

    @Test
    fun `a two-hop follow-up still searches the thread's topic`() = chainTest {
        llm.reply(PromptKind.GROUNDED_ANSWER, "[NCERT] Sound ek wave hai.")
        ask("Class 9 sound kya hai?")
        llm.reply(PromptKind.GROUNDED_ANSWER, "[NCERT] Pitch frequency par depend karti hai.")
        ask("Iski pitch kis par depend karti hai?")
        ask("Aur yeh kaise chalti hai?")
        assertTrue(turn().toString(), turn().any { it.startsWith("chain.relation kind=follow_up thread=\"Sound\"") })
        assertTrue(knowledge.queries.last(), knowledge.queries.last().contains("sound"))
        assertTrue(turn().any { it.startsWith("chain.context turns=2 ") })
    }

    @Test
    fun `small talk is answered but never joins the chain`() = chainTest {
        ohmThread()
        llm.reply(PromptKind.GENERAL_ANSWER, "Main theek hoon.")
        ask("Tum kaise ho?")
        assertTrue("chain.relation kind=none thread=\"none\"" in turn())
        assertTrue("chain.context turns=0 chars=0" in turn())
        assertEquals(1, orchestrator.answeredTurns)
    }

    @Test
    fun `dumpChain reports the turns and the thread`() = chainTest {
        ohmThread()
        orchestrator.dumpChain()
        assertTrue(logger.lines.last().contains("chain.dump turns=1 thread=\"Ohm's Law\""))
    }

    @Test
    fun `a follow-up asked while the last answer is still being spoken keeps its relation`() = chainTest {
        llm.reply(PromptKind.GROUNDED_ANSWER, "[NCERT] Sound ek wave hai jo medium mein chalti hai.")
        tts.speechMs = -1 // the answer keeps speaking until interrupted
        ask("Class 9 sound kya hai?")
        assertEquals(VoiceState.SPEAKING, orchestrator.state.value.voiceState)
        tts.speechMs = 0
        llm.reply(PromptKind.GROUNDED_ANSWER, "[NCERT] Pitch frequency par depend karti hai.")
        ask("Iski pitch kis par depend karti hai?")
        val relations = turn().filter { it.startsWith("chain.relation") }
        assertEquals(relations.toString(), listOf("chain.relation kind=follow_up thread=\"Sound\""), relations)
        assertTrue(turn().any { it.startsWith("chain.context turns=1 ") })
    }
}
