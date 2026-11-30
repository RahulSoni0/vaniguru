package com.vaniguru.app.domain

import com.vaniguru.app.engine.stt.SttError
import com.vaniguru.app.engine.stt.SttEvent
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val VIVA_SMOKE = "D/VaniGuru: SMOKE "

private val FIVE_LINES =
    "Q: Current ki unit kya hai? || A: Ampere\n" +
        "Q: Potential difference ki unit kya hai? || A: Volt\n" +
        "Q: Resistance ki unit kya hai? || A: Ohm\n" +
        "Q: Ohm ka niyam kya kehta hai? || A: V barabar I guna R\n" +
        "Q: Charge ki unit kya hai? || A: Coulomb\n"

/** The chapters of [TestChapters] with a few chunks of text each. */
internal class FakeChapterCatalog(private val list: List<ChapterRef> = TestChapters.ALL) : ChapterCatalog {
    var chaptersCalls = 0
    override suspend fun chapters(): List<ChapterRef> {
        chaptersCalls++
        return list
    }

    override suspend fun chapterPassages(ref: ChapterRef, max: Int): List<Passage> = (1..ref.chunks).map { n ->
        Passage(
            text = "Section $n of ${ref.title} explains electric current, potential difference and resistance in a circuit. " +
                "The SI unit of current is the ampere and of resistance the ohm.",
            grade = ref.grade, subject = ref.subject, book = ref.book, chapter = ref.chapter,
            chapterTitle = ref.title, language = "en", score = 0.0,
        )
    }.take(max)
}

@OptIn(ExperimentalCoroutinesApi::class)
private class VivaHarness(private val scheduler: TestCoroutineScheduler, scope: CoroutineScope, autoListen: Boolean) {
    val stt = FakeSttEngine()
    val llm = FakeLlmEngine().apply { becomeGenerative() }
    val tts = FakeTtsEngine()
    val curriculum = FakeCurriculumRepository()
    val knowledge = FakeKnowledgeRepository().apply {
        on(
            "ohm",
            Passage(
                "Ohm's law states that the current through a conductor is proportional to the potential difference.",
                10, "Science", "Science", 11, "Electricity", "en", 9.0,
            ),
        )
    }
    val catalog = FakeChapterCatalog()
    val logger = RecordingVgLogger()
    val orchestrator = VoiceOrchestrator(
        stt = stt, llm = llm, tts = tts, curriculum = curriculum, knowledge = knowledge,
        scope = scope, logger = logger, clock = { scheduler.currentTime }, chapters = catalog, autoListen = autoListen,
    )
    val events = mutableListOf<LearningEvent>()

    init {
        scope.launch { orchestrator.learningEvents.collect { events += it } }
        orchestrator.start()
        scheduler.advanceUntilIdle()
    }

    val state: OrchestratorState get() = orchestrator.state.value

    fun smoke(): List<String> = logger.lines.filter { it.startsWith(VIVA_SMOKE) }.map { it.removePrefix(VIVA_SMOKE) }

    fun settle() = scheduler.advanceUntilIdle()

    fun ask(text: String) {
        orchestrator.injectTranscript(text)
        settle()
    }

    fun pick(id: String) {
        orchestrator.chooseVivaOption(id)
        settle()
    }

    fun advanceUntil(what: String, condition: () -> Boolean) {
        repeat(4_000) {
            if (condition()) return
            scheduler.advanceTimeBy(5)
            scheduler.runCurrent()
        }
        throw AssertionError("never reached: $what (${smoke().takeLast(8)})")
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun vivaTest(autoListen: Boolean = false, block: VivaHarness.() -> Unit) = runTest {
    val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
    try {
        VivaHarness(testScheduler, scope, autoListen).block()
    } finally {
        scope.cancel()
    }
}

/** The viva intake and the generated chapter viva in the orchestrator (docs/REVAMP_SPEC.md §00.4). */
class VoiceOrchestratorVivaTest {

    @Test
    fun `Viva lo walks name, class, subject and chapter, then a 5-question viva ends with the name`() = vivaTest {
        llm.reply(PromptKind.VIVA_QUESTIONS, FIVE_LINES)
        llm.reply(PromptKind.JUDGE_VIVA, "[SAHI] Bilkul sahi!")

        ask("Viva lo")
        assertTrue("viva.intake step=name source=ask" in smoke())
        assertEquals(IntakeStep.NAME, state.vivaIntake?.step)
        assertEquals(VoiceState.FOLLOW_UP, state.voiceState)

        ask("Mera naam Riya hai")
        assertTrue("viva.intake.answer step=name via=voice ok=true" in smoke())
        assertTrue("viva.intake step=class source=ask" in smoke())
        assertTrue(state.vivaIntake!!.prompt.contains("Riya"))

        ask("Class 10")
        assertTrue("viva.intake step=subject source=ask" in smoke())
        pick("subject:Science")
        assertTrue("viva.intake.answer step=subject via=tap ok=true" in smoke())
        assertTrue("viva.intake step=chapter source=ask" in smoke())
        assertTrue(state.vivaIntake!!.options.any { it.label == "Ch 11 · Electricity" })

        ask("Electricity")
        assertTrue(smoke().toString(), "viva.chapter grade=10 subject=\"Science\" book=\"Science\" chapter=11 chunks=4" in smoke())
        assertTrue(smoke().any { it.startsWith("viva.generated n=5 ") })
        assertTrue("viva.question n=1" in smoke())
        assertNull(state.vivaIntake)
        assertEquals(VivaProgress("Electricity", 1, 5, 0), state.viva)
        assertTrue(tts.spoken.any { it == "Theek hai Riya. Class 10 Science, Electricity. 5 sawal aa rahe hain." })
        assertEquals(1, llm.count(PromptKind.VIVA_QUESTIONS))
        // One digest passage in the prompt (MAX_PROMPT_PASSAGES = 1).
        val prompt = llm.lastPrompt(PromptKind.VIVA_QUESTIONS)!!
        assertEquals(1, Regex("Passage \\d").findAll(prompt).count())
        assertTrue(prompt.contains("Write exactly five lines"))

        repeat(5) { ask("Pata nahi") }
        assertTrue(smoke().toString(), "viva.score score=5 total=5 named=true" in smoke())
        assertTrue(tts.spoken.last().startsWith("Riya, "))
        assertEquals(VoiceState.IDLE, state.voiceState)
        val review = events.filterIsInstance<LearningEvent.VivaReview>().single()
        assertEquals(5, review.pairs.size)
        // The name is never in a marker except the debug transcript and answer lines.
        assertTrue(smoke().filter { it.contains("Riya") }.all { it.startsWith("heard text=") || it.startsWith("answer.text") })
    }

    @Test
    fun `question 1 is asked while the rest are still being written`() = vivaTest {
        llm.reply(PromptKind.VIVA_QUESTIONS, FIVE_LINES)
        llm.tokenDelayMs = 50
        orchestrator.startViva()
        settle()
        pick(VivaIntake.SKIP_NAME)
        pick("class:10")
        pick("subject:Science")
        orchestrator.chooseVivaOption("chapter:10|Science|Science|11")
        advanceUntil("question 1") { "viva.question n=1" in smoke() }
        assertTrue("the generation is still running", llm.count(PromptKind.VIVA_QUESTIONS) == 1 && llm.completedStreams == 0)
        assertFalse(smoke().any { it.startsWith("viva.generated") })
        settle()
        val generated = smoke().single { it.startsWith("viva.generated") }
        assertTrue(generated, Regex("viva.generated n=5 ms=\\d+ first_ms=\\d+").matches(generated))
        assertEquals(5, state.viva?.total)
    }

    @Test
    fun `fewer than 3 questions get one retry, then the chapter list again with a message`() = vivaTest {
        llm.reply(PromptKind.VIVA_QUESTIONS, "Q: Current ki unit kya hai? || A: Ampere\n")
        orchestrator.startViva()
        settle()
        pick(VivaIntake.SKIP_NAME)
        pick("class:10")
        pick("subject:Science")
        pick("chapter:10|Science|Science|11")
        assertEquals("one retry from other parts of the chapter", 2, llm.count(PromptKind.VIVA_QUESTIONS))
        assertTrue(smoke().any { it.startsWith("viva.generated n=1 ") })
        assertEquals(IntakeStep.CHAPTER, state.vivaIntake?.step)
        assertTrue(tts.spoken.contains(Phrases.vivaNoQuestions(AppLanguage.HINGLISH)))
        assertNull(state.viva)
    }

    @Test
    fun `fewer than 3 questions on a chapter with a curated topic run the curated viva`() = runTest {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        try {
            val ohmChapter = ChapterRef(10, "Science", "Science", 20, "Ohm's Law and Current", "en", 900, 903, 4)
            val llm = FakeLlmEngine().apply { becomeGenerative() }
            llm.reply(PromptKind.VIVA_QUESTIONS, "nothing usable")
            val logger = RecordingVgLogger()
            val orchestrator = VoiceOrchestrator(
                stt = FakeSttEngine(), llm = llm, tts = FakeTtsEngine(), curriculum = FakeCurriculumRepository(),
                knowledge = FakeKnowledgeRepository(), scope = scope, logger = logger, clock = { 0L },
                chapters = FakeChapterCatalog(listOf(ohmChapter)),
            )
            orchestrator.start()
            testScheduler.advanceUntilIdle()
            orchestrator.setMode(AppMode.STUDENT)
            orchestrator.startViva()
            testScheduler.advanceUntilIdle()
            orchestrator.chooseVivaOption(VivaIntake.SKIP_NAME)
            testScheduler.advanceUntilIdle()
            // One class, one subject, one chapter: each is still one tap.
            orchestrator.chooseVivaOption("class:10")
            testScheduler.advanceUntilIdle()
            orchestrator.chooseVivaOption("subject:Science")
            testScheduler.advanceUntilIdle()
            orchestrator.chooseVivaOption(ohmChapter.optionId)
            testScheduler.advanceUntilIdle()
            val smoke = logger.lines.filter { it.startsWith(VIVA_SMOKE) }.map { it.removePrefix(VIVA_SMOKE) }
            assertEquals(2, llm.count(PromptKind.VIVA_QUESTIONS))
            assertTrue(smoke.toString(), "viva.start topic=ohms_law" in smoke)
            assertEquals(3, orchestrator.state.value.viva?.total)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `after an Ohm's law answer, a viva request offers its chapter after the name`() = vivaTest {
        llm.reply(PromptKind.GROUNDED_ANSWER, "Ohm's law kehta hai V = I × R.")
        ask("Ohm's law kya hai?")
        llm.reply(PromptKind.VIVA_QUESTIONS, FIVE_LINES)
        ask("Quiz lo")
        assertTrue("viva.intake step=name source=ask" in smoke())
        ask("Aman")
        assertTrue(smoke().toString(), "viva.intake step=chapter source=session" in smoke())
        assertTrue(state.vivaIntake!!.offer)
        assertEquals("Class 10 Science, Electricity par viva karein?", state.vivaIntake!!.prompt)
        ask("Haan")
        assertTrue(smoke().any { it.startsWith("viva.chapter grade=10 subject=\"Science\"") })
    }

    @Test
    fun `a real question during the intake ends it and is answered`() = vivaTest {
        orchestrator.startViva()
        settle()
        pick(VivaIntake.SKIP_NAME)
        llm.reply(PromptKind.GENERAL_ANSWER, "Bharat ki rajdhani Nayi Dilli hai.")
        ask("Bharat ki rajdhani kya hai?")
        assertTrue("viva.cancel reason=new_question" in smoke())
        assertTrue("intent=GENERAL topic=none" in smoke())
        assertNull(state.vivaIntake)
        assertEquals(VoiceState.IDLE, state.voiceState)
    }

    @Test
    fun `the X and cancel words leave the intake`() = vivaTest {
        orchestrator.startViva()
        settle()
        orchestrator.cancelViva()
        settle()
        assertTrue("viva.cancel reason=user" in smoke())
        assertNull(state.vivaIntake)
        assertEquals(Phrases.vivaCancelled(AppLanguage.HINGLISH), tts.spoken.last())

        orchestrator.startViva()
        settle()
        ask("ruko")
        assertEquals(2, smoke().count { it == "viva.cancel reason=user" })
        assertEquals(VoiceState.IDLE, state.voiceState)
    }

    @Test
    fun `resetSession clears the name and the intake, and a new viva asks the name again`() = vivaTest {
        orchestrator.startViva()
        settle()
        ask("Riya")
        assertEquals(IntakeStep.CLASS, state.vivaIntake?.step)
        orchestrator.resetSession()
        settle()
        assertNull(state.vivaIntake)
        assertTrue("viva.cancel reason=session_end" in smoke())
        orchestrator.startViva()
        settle()
        assertEquals(IntakeStep.NAME, state.vivaIntake?.step)
    }

    @Test
    fun `a teacher gets the questions and answers as a list, without the name or judging`() = vivaTest {
        orchestrator.setMode(AppMode.TEACHER)
        llm.reply(PromptKind.VIVA_QUESTIONS, FIVE_LINES)
        orchestrator.startViva()
        settle()
        assertEquals(IntakeStep.CLASS, state.vivaIntake?.step)
        pick("class:10")
        pick("subject:Science")
        pick("chapter:10|Science|Science|11")
        assertTrue("viva.teacher_list n=5" in smoke())
        assertEquals(VoiceState.IDLE, state.voiceState)
        assertNull(state.viva)
        assertTrue(state.spokenText.contains("Class se poochne ke liye 5 sawal."))
        assertTrue(state.spokenText.contains("Jawab: Ampere."))
        assertEquals(0, llm.count(PromptKind.JUDGE_VIVA))
    }

    @Test
    fun `viva answers and intake steps are not chain turns`() = vivaTest {
        llm.reply(PromptKind.VIVA_QUESTIONS, FIVE_LINES)
        orchestrator.startViva()
        settle()
        ask("Riya")
        ask("10")
        ask("Science")
        ask("chapter 11")
        repeat(5) { ask("pata nahi") }
        assertEquals(0, orchestrator.answeredTurns)
    }

    @Test
    fun `inside the intake the mic opens by itself once, and silence leaves the step waiting`() = vivaTest(autoListen = true) {
        orchestrator.startViva()
        settle()
        assertTrue(stt.listening)
        assertEquals(VoiceState.LISTENING, state.voiceState)
        stt.emit(SttEvent.Error(SttError.NO_SPEECH))
        settle()
        // No noise line, no second automatic listen: the card waits for a tap.
        assertFalse(smoke().contains("fallback kind=NOISE"))
        assertEquals(VoiceState.FOLLOW_UP, state.voiceState)
        assertEquals(IntakeStep.NAME, state.vivaIntake?.step)
        assertEquals(1, stt.listenCount)
        pick(VivaIntake.SKIP_NAME)
        assertEquals(2, stt.listenCount)
    }

    @Test
    fun `ordinary answers never open the mic by themselves`() = vivaTest(autoListen = true) {
        llm.reply(PromptKind.GENERAL_ANSWER, "Bharat ki rajdhani Nayi Dilli hai.")
        ask("Bharat ki rajdhani kya hai?")
        assertEquals(VoiceState.IDLE, state.voiceState)
        assertEquals(0, stt.listenCount)
    }

    @Test
    fun `the chapter list is read once`() = vivaTest {
        orchestrator.startViva()
        settle()
        orchestrator.cancelViva()
        settle()
        orchestrator.startViva()
        settle()
        assertEquals(1, catalog.chaptersCalls)
    }
}
