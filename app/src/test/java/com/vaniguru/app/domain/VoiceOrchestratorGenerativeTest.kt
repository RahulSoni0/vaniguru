package com.vaniguru.app.domain

import com.vaniguru.app.domain.FakeKnowledgeRepository.Companion.CONSTITUTION
import com.vaniguru.app.domain.FakeKnowledgeRepository.Companion.SOUND_8_CITATION
import com.vaniguru.app.domain.FakeKnowledgeRepository.Companion.SOUND_9_CITATION
import com.vaniguru.app.domain.FakeKnowledgeRepository.Companion.SOUND_CLASS_8
import com.vaniguru.app.domain.FakeKnowledgeRepository.Companion.SOUND_MEDIUM
import com.vaniguru.app.domain.FakeKnowledgeRepository.Companion.SOUND_PITCH
import com.vaniguru.app.engine.llm.LlmPromptProtocol
import com.vaniguru.app.engine.stt.SttEvent
import com.vaniguru.app.util.RecordingVgLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val GRADE_FIELDS = Regex(" grade=\\S+ gradeSource=\\S+( ms=\\d+)?$")
private const val SMOKE = "D/VaniGuru: SMOKE "

/** `keywords.rewrite … ms=` (docs/REVAMP_SPEC.md §00.9): the timing is tested elsewhere. */
private val REWRITE_MS = Regex("(?<=\")\\s+ms=\\d+$")
private const val SOUND_QUERY = "Class 9 Science, sound wave ki frequency aur pitch ka kya rishta hai?"
private const val CAPITAL_QUERY = "Bharat ki rajdhani kya hai?"
private const val CRICKET = "Aaj ka cricket score kya hai?"
private const val OHM_DOUBT = "Class 9 Science, Ohm's law samjhao."

private const val ANSWER_WITH_QUESTION =
    "Pitch frequency par depend karti hai. Zyada frequency matlab zyada pitch. " +
        "Ab batao, loudness kis par depend karti hai?"
private const val ANSWER_WITHOUT_QUESTION =
    "Pitch frequency par depend karti hai. Zyada frequency matlab zyada pitch."
private const val GENERAL_ANSWER = "Bharat ki rajdhani Nayi Dilli hai."
private const val VIVA_LINES =
    "Q: Pitch kis par depend karti hai? || A: Frequency par\n" +
        "Q: Loudness kis par depend karti hai? || A: Amplitude par\n" +
        "Q: Sound kis mein sabse tez chalti hai? || A: Solids mein"

/** The orchestrator with a scriptable model and a fake NCERT pack, on virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
private class GenerativeHarness(private val scheduler: TestCoroutineScheduler, scope: CoroutineScope) {
    init {
        // Defaults on: A1's first-chunk gate runs in these tests.
        VoiceFlags.reset()
    }

    val stt = FakeSttEngine()
    val llm = FakeLlmEngine()
    val tts = FakeTtsEngine()
    val curriculum = FakeCurriculumRepository()
    val knowledge = FakeKnowledgeRepository().apply {
        on("sound", SOUND_PITCH, SOUND_MEDIUM, SOUND_CLASS_8)
        on("constitution", CONSTITUTION)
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
    private var markIndex = 0

    val state: OrchestratorState get() = orchestrator.state.value
    val voiceState: VoiceState get() = state.voiceState

    fun smoke(): List<String> =
        logger.lines.drop(markIndex).filter { it.startsWith(SMOKE) }.map { it.removePrefix(SMOKE) }
            .filterNot { it.startsWith("chain.") || DIAGNOSTIC_MARKERS.any(it::startsWith) }
            .map { it.replace(GRADE_FIELDS, "").replace(REWRITE_MS, "") }

    /**
     * Markers since the last [mark], without the state changes, the llm brackets and the session
     * chain markers (docs/REVAMP_SPEC.md §0.8.4, tested in VoiceOrchestratorChainTest). The grade
     * fields after `top="…"` are dropped too: they are always there now and tested elsewhere.
     */
    fun events(): List<String> =
        smoke().filterNot { it.startsWith("state ") || it.startsWith("llm.") || it.startsWith("heard ") }

    fun mark() {
        markIndex = logger.lines.size
    }

    fun settle() = scheduler.advanceUntilIdle()

    fun advance(ms: Long) {
        scheduler.advanceTimeBy(ms)
        scheduler.runCurrent()
    }

    /** Cold start with a real model loaded, through the greeting. */
    fun startGenerative() {
        llm.becomeGenerative()
        orchestrator.start()
        settle()
        mark()
    }

    fun startOffline() {
        orchestrator.start()
        settle()
        mark()
    }

    fun ask(text: String) {
        orchestrator.injectTranscript(text)
        settle()
    }

    /** Advance in small steps until [condition] holds; fails the test if it never does. */
    fun advanceUntil(what: String, condition: () -> Boolean) {
        repeat(2_000) {
            if (condition()) return
            advance(5)
        }
        throw AssertionError("never reached: $what (state $voiceState, markers ${smoke()})")
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun generativeTest(block: GenerativeHarness.() -> Unit) = runTest {
    val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
    try {
        GenerativeHarness(testScheduler, scope).block()
    } finally {
        scope.cancel()
    }
}

/**
 * The generative rows of docs/KRD.md §10.3, with a fake model that reports
 * `isGenerative = true` and a fake NCERT pack (docs/KRD.md §10.8, DOMAIN).
 */
class VoiceOrchestratorGenerativeTest {

    // ---------------------------------------------------------------------------------------
    // Start-up
    // ---------------------------------------------------------------------------------------

    @Test
    fun `start opens the pack once and reports it`() = generativeTest {
        llm.becomeGenerative()
        orchestrator.start()
        settle()

        assertTrue(state.knowledgeReady)
        assertEquals("LiteRT-LM", state.engineLabel)
        assertEquals(1, knowledge.statsCount)
        assertEquals(listOf("knowledge.ready chunks=480"), smoke().filter { it.startsWith("knowledge.") })
        assertTrue("app.ready engine=LiteRT-LM" in smoke())
    }

    @Test
    fun `an empty or failing pack is reported absent and never searched`() = generativeTest {
        knowledge.stats = KnowledgeStats(available = true, chunks = 0)
        startGenerative()
        assertFalse(state.knowledgeReady)

        llm.reply(PromptKind.GENERAL_ANSWER, GENERAL_ANSWER)
        ask(SOUND_QUERY)

        assertTrue(knowledge.queries.isEmpty())
        assertEquals(listOf("intent=GENERAL topic=none"), events())
        assertEquals(VoiceState.IDLE, voiceState)
    }

    @Test
    fun `a pack that throws on opening leaves the app running without it`() = generativeTest {
        knowledge.statsFailure = IllegalStateException("disk")
        llm.becomeGenerative()
        orchestrator.start()
        settle()

        assertFalse(state.knowledgeReady)
        assertTrue("knowledge.absent" in smoke())
        assertTrue("greeting.spoken" in smoke())
        assertEquals(VoiceState.IDLE, voiceState)
    }

    // ---------------------------------------------------------------------------------------
    // NCERT-grounded answer
    // ---------------------------------------------------------------------------------------

    @Test
    fun `a question outside the curated topics is answered by the model from NCERT passages`() = generativeTest {
        startGenerative()
        llm.reply(PromptKind.GROUNDED_ANSWER, ANSWER_WITH_QUESTION)

        ask(SOUND_QUERY)

        assertEquals(
            listOf(
                "rag.search hits=3 top=\"$SOUND_9_CITATION\"",
                "intent=DOUBT topic=ncert",
                "rag.used source=UNTAGGED used=true",
            ),
            events(),
        )
        // docs/REVAMP_SPEC.md §00.3: the model's closing question is dropped, nothing waits.
        assertEquals(VoiceState.IDLE, voiceState)
        assertEquals(listOf(SOUND_9_CITATION, SOUND_8_CITATION), state.sources)
        assertEquals(ANSWER_WITHOUT_QUESTION, state.spokenText.trim())
        assertEquals(ANSWER_WITHOUT_QUESTION, tts.streamedText.trim())

        // The search: the learner's own words, the class they named, three passages.
        assertEquals(listOf(SOUND_QUERY), knowledge.queries)
        assertEquals(listOf<Int?>(9), knowledge.gradeHints)
        assertEquals(listOf(PromptBuilder.MAX_PASSAGES), knowledge.limits)

        // The prompt: the passage in the context block, no grounded block (§00.9 F-b).
        assertEquals(listOf(PromptKind.GROUNDED_ANSWER), llm.promptKinds)
        assertEquals(listOf(PromptBuilder.MAX_GENERATED_TOKENS), llm.maxTokensSeen)
        val prompt = llm.prompts.single()
        val context = LlmPromptProtocol.extractContext(prompt)
        assertNotNull(context)
        assertTrue(context!!.contains(SOUND_9_CITATION))
        assertTrue(context.contains("The pitch of a sound depends on its frequency."))
        // Only the best passage reaches the model; all three are still the answer's sources.
        assertFalse(context.contains("Sound needs a material medium to travel."))
        assertNull(LlmPromptProtocol.extractGrounded(prompt))
        assertTrue(prompt.contains("Do not end with a question."))
        assertTrue(prompt.contains("natural Hinglish"))
        assertTrue(prompt.trimEnd().endsWith("Learner said: $SOUND_QUERY"))
    }

    @Test
    fun `a KHUD answer hides the sources, never shows the tag and starts no follow-up from the passages`() = generativeTest {
        startGenerative()
        llm.reply(PromptKind.GROUNDED_ANSWER, "[KHUD] France ki rajdhani Paris hai.")

        ask(SOUND_QUERY)

        assertTrue("rag.used source=KHUD used=false" in events())
        assertEquals(emptyList<String>(), state.sources)
        assertEquals("France ki rajdhani Paris hai.", state.spokenText.trim())
        assertFalse(tts.streamedText.contains("KHUD"))
        assertFalse(state.spokenText.contains("["))
        assertTrue(llm.prompts.single().contains(PromptBuilder.TAG_KHUD))
    }

    @Test
    fun `a KHUD answer that ends in a question leaves nothing pending (no check block, spec O-7)`() = generativeTest {
        startGenerative()
        llm.reply(PromptKind.GROUNDED_ANSWER, "[KHUD] France ki rajdhani Paris hai. Kya aap Paris gaye hain?")

        ask(SOUND_QUERY)

        assertFalse("followup.asked" in events())
        assertEquals(VoiceState.IDLE, voiceState)
        assertNull(state.checkQuestion)
    }

    @Test
    fun `an NCERT answer split across fragments keeps the sources and strips the tag`() = generativeTest {
        startGenerative()
        llm.reply(PromptKind.GROUNDED_ANSWER, "[NCERT] Pitch frequency par depend karti hai.")

        ask(SOUND_QUERY)

        assertTrue("rag.used source=NCERT used=true" in events())
        assertEquals(listOf(SOUND_9_CITATION, SOUND_8_CITATION), state.sources)
        assertEquals("Pitch frequency par depend karti hai.", state.spokenText.trim())
        assertFalse(tts.streamedText.contains("NCERT"))
    }

    @Test
    fun `a fresh question after an answer carries no earlier conversation, a follow-up does`() = generativeTest {
        startGenerative()
        llm.reply(PromptKind.GENERAL_ANSWER, "Ek hafte mein 7 din hote hain.")
        ask("Ek hafte mein kitne din hote hain?")
        ask("Bharat ka rashtriya pashu kaun sa hai?")
        assertFalse(llm.prompts.last().contains("Earlier in this session"))
        assertFalse(llm.prompts.last().contains("hafte"))

        ask("Aur iska matlab kya hai?")
        assertTrue(llm.prompts.last().contains("Earlier in this session"))
    }

    @Test
    fun `the answer streams through subtitles and TTS between the llm markers`() = generativeTest {
        startGenerative()
        llm.reply(PromptKind.GROUNDED_ANSWER, ANSWER_WITH_QUESTION)

        orchestrator.injectTranscript(SOUND_QUERY)
        advanceUntil("speaking") { voiceState == VoiceState.SPEAKING }
        val early = state.spokenText
        // The trailing-question filter releases whole sentences (§00.3).
        assertTrue(early.isNotEmpty() && early.length < ANSWER_WITH_QUESTION.length)
        // Untagged answer: sources appear once the answer is complete and judged (KRD §11.2).
        assertEquals(emptyList<String>(), state.sources)
        settle()
        assertEquals(listOf(SOUND_9_CITATION, SOUND_8_CITATION), state.sources)

        val words = ANSWER_WITH_QUESTION.split(' ').size
        val markers = smoke()
        assertEquals(
            listOf(
                "state IDLE->TRANSCRIBING",
                "heard text=\"$SOUND_QUERY\"",
                "state TRANSCRIBING->THINKING",
                "rag.search hits=3 top=\"$SOUND_9_CITATION\"",
                "intent=DOUBT topic=ncert",
                "llm.start",
                "state THINKING->SPEAKING",
                "llm.end tokens=$words",
                "rag.used source=UNTAGGED used=true",
                "state SPEAKING->IDLE",
            ),
            markers,
        )
        assertEquals(1, tts.flushCount)
        assertTrue(tts.spoken.none { it.contains("Pitch") })
    }

    @Test
    fun `an answer that does not end with a question returns to IDLE`() = generativeTest {
        startGenerative()
        llm.reply(PromptKind.GROUNDED_ANSWER, ANSWER_WITHOUT_QUESTION)

        ask(SOUND_QUERY)

        assertFalse("followup.asked" in events())
        assertEquals(VoiceState.IDLE, voiceState)
        assertEquals(listOf(SOUND_9_CITATION, SOUND_8_CITATION), state.sources)
    }

    @Test
    fun `teacher mode asks for no check question`() = generativeTest {
        startGenerative()
        orchestrator.setMode(AppMode.TEACHER)
        llm.reply(PromptKind.TEACHER_ANALOGY, "Dholak socho. Tez thaap se awaaz tez hoti hai. Kya awaaz hawa ke bina chalegi?")

        ask("Sound ko gaon ke example se kaise samjhau?")

        assertEquals(
            listOf(
                "rag.search hits=3 top=\"$SOUND_9_CITATION\"",
                "intent=TEACHER_PREP topic=ncert",
                "teacher.analogy topic=ncert",
            ),
            events(),
        )
        assertEquals(listOf(PromptBuilder.MAX_LONG_TOKENS), llm.maxTokensSeen)
        val prompt = llm.lastPrompt(PromptKind.TEACHER_ANALOGY)!!
        assertTrue(prompt.contains("exactly two short discussion questions"))
        assertTrue(prompt.trimEnd().endsWith("Teacher said: Sound ko gaon ke example se kaise samjhau?"))
        assertNotNull(LlmPromptProtocol.extractContext(prompt))
        // An analogy that ends in a discussion question is not a check question for the teacher.
        assertEquals(VoiceState.IDLE, voiceState)
        assertEquals(listOf(SOUND_9_CITATION, SOUND_8_CITATION), state.sources)
    }

    @Test
    fun `sources are cleared when the next turn starts`() = generativeTest {
        startGenerative()
        llm.reply(PromptKind.GROUNDED_ANSWER, ANSWER_WITHOUT_QUESTION)
        llm.reply(PromptKind.GENERAL_ANSWER, "Main offline hoon, isliye aaj ka score nahi bata sakta.")
        ask(SOUND_QUERY)
        assertTrue(state.sources.isNotEmpty())

        orchestrator.injectTranscript("Bharat ka rashtriya pashu kaun sa hai?")
        advanceUntil("thinking") { voiceState == VoiceState.THINKING }
        assertTrue(state.sources.isEmpty())
        settle()

        assertTrue(state.sources.isEmpty())
    }

    @Test
    fun `an unrelated next question carries the selected language but not the previous exchange`() = generativeTest {
        startGenerative()
        llm.reply(PromptKind.GROUNDED_ANSWER, ANSWER_WITHOUT_QUESTION)
        ask(SOUND_QUERY)
        orchestrator.setLanguage(AppLanguage.HINDI)

        ask("Constitution kab lagu hua tha?")

        val prompt = llm.prompts.last()
        assertEquals(PromptKind.GROUNDED_ANSWER, llm.promptKinds.last())
        // docs/KRD.md §11.2: only a follow-up carries the earlier exchange.
        assertFalse(prompt.contains("Earlier in this session"))
        assertFalse(prompt.contains(ANSWER_WITHOUT_QUESTION))
        assertTrue(prompt.contains("simple Hindi written in Devanagari script"))
        assertTrue(LlmPromptProtocol.extractContext(prompt)!!.contains("26 January 1950"))
    }

    @Test
    fun `Dobara Bolo replays a generated answer with its sources`() = generativeTest {
        startGenerative()
        llm.reply(PromptKind.GROUNDED_ANSWER, ANSWER_WITHOUT_QUESTION)
        llm.reply(PromptKind.GENERAL_ANSWER, GENERAL_ANSWER)
        ask(SOUND_QUERY)
        mark()

        orchestrator.repeatLast()
        settle()

        assertEquals(ANSWER_WITHOUT_QUESTION, tts.spoken.last().trim())
        assertEquals(listOf(SOUND_9_CITATION, SOUND_8_CITATION), state.sources)
        assertEquals(1, llm.prompts.size)
    }

    // ---------------------------------------------------------------------------------------
    // Curated topics with a model
    // ---------------------------------------------------------------------------------------

    @Test
    fun `a curated doubt is answered from the curated text plus passages and asks nothing back`() =
        generativeTest {
            startGenerative()
            knowledge.on("ohm", SOUND_MEDIUM)
            llm.reply(PromptKind.GROUNDED_ANSWER, "Ohm ka niyam kehta hai ki V barabar I guna R. Kya samjhe?")

            ask(OHM_DOUBT)

            val ohm = FakeCurriculumRepository.OHMS_LAW
            assertEquals(
                listOf(
                    "intent=DOUBT topic=ohms_law",
                    "rag.search hits=1 top=\"$SOUND_9_CITATION\"",
                    "rag.used source=UNTAGGED used=false",
                ),
                events(),
            )
            val prompt = llm.prompts.single()
            assertEquals(ohm.hinglishExplanation, LlmPromptProtocol.extractGrounded(prompt))
            assertTrue(LlmPromptProtocol.extractContext(prompt)!!.contains("Sound needs a material medium"))
            assertTrue(prompt.contains("Do not end with a question."))
            assertTrue(prompt.contains("Topic: Ohm's Law"))
            // The curated Ohm's Law answer does not use the sound passage: no citation (KRD §11.2).
            assertEquals(emptyList<String>(), state.sources)
            // §00.3: the curated Socratic question is not spoken, and the model's "Kya samjhe?" is dropped.
            assertTrue(tts.spoken.none { it == ohm.socraticQuestion })
            assertEquals("Ohm ka niyam kehta hai ki V barabar I guna R.", state.spokenText.trim())
            assertEquals(VoiceState.IDLE, voiceState)
            assertEquals(0, llm.count(PromptKind.SOCRATIC_FEEDBACK))
        }

    @Test
    fun `teacher mode on a curated topic has the model write the analogy the teacher asked for`() = generativeTest {
        startGenerative()
        orchestrator.setMode(AppMode.TEACHER)
        val request = "Photosynthesis ko gaon ke example se kaise samjhau?"
        llm.reply(PromptKind.TEACHER_ANALOGY, "Khet socho. Dhoop se fasal pakti hai. Bachchon se poochiye, dhoop na ho toh?")

        ask(request)

        assertEquals(
            listOf("intent=TEACHER_PREP topic=photosynthesis", "teacher.analogy topic=photosynthesis"),
            events().filterNot { it.startsWith("rag.") },
        )
        val prompt = llm.prompts.single()
        assertEquals(PromptKind.TEACHER_ANALOGY, llm.promptKinds.single())
        assertEquals(FakeCurriculumRepository.PHOTOSYNTHESIS.teacherAnalogy, LlmPromptProtocol.extractGrounded(prompt))
        assertTrue(prompt.trimEnd().endsWith("Teacher said: $request"))
        assertEquals(listOf(PromptBuilder.MAX_LONG_TOKENS), llm.maxTokensSeen)
        assertTrue(state.spokenText.startsWith("Khet socho."))
        assertEquals(VoiceState.IDLE, voiceState)
    }

    // ---------------------------------------------------------------------------------------
    // No check questions (docs/REVAMP_SPEC.md §00.3): nothing is judged outside a viva
    // ---------------------------------------------------------------------------------------

    @Test
    fun `an answer that ends with a question is not left waiting, the question is dropped, the next words are a new question`() =
        generativeTest {
            startGenerative()
            llm.reply(PromptKind.GROUNDED_ANSWER, ANSWER_WITH_QUESTION)
            ask(SOUND_QUERY)

            assertEquals(VoiceState.IDLE, voiceState)
            assertNull(state.checkQuestion)
            assertFalse(state.spokenText.trim().endsWith("?"))
            assertTrue(logger.lines.any { it.endsWith("SMOKE answer.trailing_question dropped=1") })
            assertTrue(events().none { it.startsWith("followup.") || it.startsWith("socratic.") })
            mark()

            ask("Amplitude par")

            // Never judged: the reply is routed like any fresh utterance.
            assertEquals(0, llm.count(PromptKind.JUDGE_FOLLOW_UP))
            assertTrue(events().none { it.startsWith("followup.eval") })
        }

    // ---------------------------------------------------------------------------------------
    // General questions and the keyword rewrite
    // ---------------------------------------------------------------------------------------

    @Test
    fun `a live-information question gets the fixed offline line, unsearched and without the model`() = generativeTest {
        startGenerative()

        ask(CRICKET)

        // docs/KRD.md §11.2: live information is never left to the model, which guesses.
        assertEquals(listOf("intent=GENERAL topic=none", "fallback kind=LIVE"), events())
        assertTrue(knowledge.queries.isEmpty())
        assertTrue(llm.prompts.isEmpty())
        assertEquals(Phrases.offlineLive(AppLanguage.HINGLISH), state.spokenText.trim())
    }

    @Test
    fun `a general answer that ends with a question does not wait for a reply`() = generativeTest {
        startGenerative()
        llm.reply(PromptKind.GENERAL_ANSWER, "France ki rajdhani Paris hai. Aur kuch poochna hai?")

        ask("What is the capital of France?")

        // Plain English with no hits: no rewrite, straight to the model.
        assertEquals(listOf("rag.search hits=0 top=\"none\"", "intent=GENERAL topic=none"), events())
        assertEquals(0, llm.count(PromptKind.KEYWORD_REWRITE))
        assertEquals(VoiceState.IDLE, voiceState)
    }

    @Test
    fun `a Hinglish question with no hits is rewritten into English keywords and searched again`() = generativeTest {
        startGenerative()
        llm.reply(PromptKind.KEYWORD_REWRITE, "Keywords: Sound, wave, vibration, medium.")
        llm.reply(PromptKind.GROUNDED_ANSWER, ANSWER_WITHOUT_QUESTION)
        val question = "Kaksha 8 mein dhwani ki tarang kya hoti hai?"

        ask(question)

        assertEquals(
            listOf(
                "rag.search hits=0 top=\"none\"",
                "keywords.rewrite terms=\"sound wave vibration medium\"",
                "rag.search hits=3 top=\"$SOUND_9_CITATION\"",
                "intent=DOUBT topic=ncert",
                "rag.used source=UNTAGGED used=true",
            ),
            events(),
        )
        assertEquals(listOf(question, "sound wave vibration medium"), knowledge.queries)
        // The class number comes from the learner's own words, not from the keywords.
        assertEquals(listOf<Int?>(8, 8), knowledge.gradeHints)
        assertEquals(listOf(PromptKind.KEYWORD_REWRITE, PromptKind.GROUNDED_ANSWER), llm.promptKinds)
        assertEquals(PromptBuilder.MAX_KEYWORD_TOKENS, llm.maxTokensSeen.first())
        // The keywords are for the search only; the model answers the learner's own question.
        assertTrue(llm.prompts.last().trimEnd().endsWith("Learner said: $question"))
        assertTrue(tts.tokens.none { it.contains("Keywords") })
        assertEquals(listOf(SOUND_9_CITATION, SOUND_8_CITATION), state.sources)
    }

    @Test
    fun `a Devanagari question with no hits even after the rewrite is a general question`() = generativeTest {
        startGenerative()
        llm.reply(PromptKind.KEYWORD_REWRITE, "capital india delhi")
        llm.reply(PromptKind.GENERAL_ANSWER, GENERAL_ANSWER)

        ask("भारत की राजधानी क्या है?")

        assertEquals(
            listOf(
                "rag.search hits=0 top=\"none\"",
                "keywords.rewrite terms=\"capital india delhi\"",
                "rag.search hits=0 top=\"none\"",
                "intent=GENERAL topic=none",
            ),
            events(),
        )
        assertEquals(GENERAL_ANSWER, state.spokenText.trim())
        assertEquals(VoiceState.IDLE, voiceState)
    }

    @Test
    fun `a vague request is still the clarifying question`() = generativeTest {
        startGenerative()

        ask("Yeh formula samjhao")

        assertEquals(listOf("intent=VAGUE topic=none", "fallback kind=VAGUE"), events())
        assertTrue(llm.prompts.isEmpty())
        assertTrue(knowledge.queries.isEmpty())
    }

    // ---------------------------------------------------------------------------------------
    // Without a model
    // ---------------------------------------------------------------------------------------

    @Test
    fun `without a model the opening sentences of the best passage are spoken`() = generativeTest {
        startOffline()

        ask(SOUND_QUERY)

        val extract = "The pitch of a sound depends on its frequency. A sound of higher frequency has a " +
            "higher pitch. Objects that vibrate faster produce sounds of higher pitch."
        assertEquals(
            listOf(
                "rag.search hits=3 top=\"$SOUND_9_CITATION\"",
                "intent=DOUBT topic=ncert",
                "rag.extract chars=${extract.length}",
            ),
            events(),
        )
        assertEquals(extract, tts.spoken.last())
        assertEquals(extract, state.spokenText)
        assertEquals(listOf(SOUND_9_CITATION, SOUND_8_CITATION), state.sources)
        assertTrue(llm.prompts.isEmpty())
        assertEquals(VoiceState.IDLE, voiceState)
    }

    @Test
    fun `without a model a question with no hits is declined as in version 1`() = generativeTest {
        startOffline()

        ask(CAPITAL_QUERY)
        assertEquals(
            listOf("rag.search hits=0 top=\"none\"", "intent=OUT_OF_SYLLABUS topic=none", "fallback kind=OUT_OF_SYLLABUS"),
            events(),
        )
        mark()

        ask(CRICKET)
        assertEquals(listOf("intent=OUT_OF_SYLLABUS topic=none", "fallback kind=OUT_OF_SYLLABUS"), events())
        assertTrue(llm.prompts.isEmpty())
        assertEquals(1, knowledge.queries.size)
    }

    @Test
    fun `a viva without a model after an extractive answer uses a curated topic`() = generativeTest {
        startOffline()
        ask(SOUND_QUERY)
        mark()

        orchestrator.startViva()
        settle()

        assertEquals(listOf("viva.start topic=ohms_law", "viva.question n=1"), events())
        assertTrue(llm.prompts.isEmpty())
        assertEquals(VoiceState.FOLLOW_UP, voiceState)
    }

    // ---------------------------------------------------------------------------------------
    // Model-written viva
    // ---------------------------------------------------------------------------------------

    @Test
    fun `a viva after an NCERT answer asks three model-written questions and the model judges them`() = generativeTest {
        startGenerative()
        llm.reply(PromptKind.GROUNDED_ANSWER, ANSWER_WITHOUT_QUESTION)
        ask(SOUND_QUERY)
        mark()
        llm.reply(PromptKind.VIVA_QUESTIONS, VIVA_LINES)

        orchestrator.startViva()
        settle()

        assertEquals(listOf("viva.generated n=3", "viva.start topic=ncert", "viva.question n=1"), events())
        assertEquals(PromptKind.VIVA_QUESTIONS, llm.promptKinds.last())
        assertEquals(PromptBuilder.MAX_LONG_TOKENS, llm.maxTokensSeen.last())
        assertNotNull(LlmPromptProtocol.extractContext(llm.prompts.last()))
        assertEquals(VivaProgress("Sound", 1, 3, 0), state.viva)
        assertEquals(listOf(SOUND_9_CITATION, SOUND_8_CITATION), state.sources)
        assertEquals("Pehla sawal. Pitch kis par depend karti hai?", tts.spoken.last())
        assertTrue(tts.tokens.none { it.contains("Q:") || it.contains("||") })
        assertEquals(VoiceState.FOLLOW_UP, voiceState)

        mark()
        llm.replies[PromptKind.JUDGE_VIVA] = listOf("[SAHI", "] ", "Bahut ", "badhiya! ")
        ask("Frequency par")
        assertEquals(listOf("intent=VIVA_ANSWER topic=ncert", "viva.eval n=1 correct=true", "viva.question n=2"), events())
        val judge = llm.lastPrompt(PromptKind.JUDGE_VIVA)!!
        assertTrue(judge.contains("Question: Pitch kis par depend karti hai?"))
        assertTrue(judge.contains("Expected answer: Frequency par"))
        assertTrue(judge.trimEnd().endsWith("Learner said: Frequency par"))
        assertTrue(state.spokenText.startsWith("Bahut badhiya!"))
        assertEquals(VivaProgress("Sound", 2, 3, 1), state.viva)

        mark()
        llm.replies[PromptKind.JUDGE_VIVA] = listOf("[GALAT] ", "Sahi ", "jawab ", "amplitude ", "hai. ")
        ask("Pata nahi")
        assertEquals(listOf("intent=VIVA_ANSWER topic=ncert", "viva.eval n=2 correct=false", "viva.question n=3"), events())

        mark()
        llm.replies[PromptKind.JUDGE_VIVA] = listOf("[SAHI] ", "Shabash! ")
        ask("Solids mein")
        assertEquals(
            listOf("intent=VIVA_ANSWER topic=ncert", "viva.eval n=3 correct=true", "viva.score score=2 total=3 named=false"),
            events(),
        )
        assertEquals(Phrases.vivaScore(AppLanguage.HINGLISH, 2, 3), tts.spoken.last())
        assertTrue(tts.tokens.none { it.contains("SAHI") || it.contains("GALAT") })
        assertEquals(VoiceState.IDLE, voiceState)
        assertNull(state.viva)
    }

    @Test
    fun `fewer than three parsed viva questions fall back to a curated topic`() = generativeTest {
        startGenerative()
        llm.reply(PromptKind.GROUNDED_ANSWER, ANSWER_WITHOUT_QUESTION)
        ask(SOUND_QUERY)
        mark()
        llm.reply(PromptKind.VIVA_QUESTIONS, "Q: Pitch kis par depend karti hai? || A: Frequency par\nSorry, bas itna hi.")

        orchestrator.startViva()
        settle()

        assertEquals(listOf("viva.generated n=1", "viva.start topic=ohms_law", "viva.question n=1"), events())
        assertEquals("Ohm's Law", state.viva?.topicTitle)
        assertTrue(state.sources.isEmpty())
        assertEquals("Pehla sawal. Voltage ki unit kya hai?", tts.spoken.last())

        // Curated questions are graded by keyword, with no judge call.
        mark()
        ask("Volt")
        assertTrue("viva.eval n=1 correct=true" in events())
        assertEquals(0, llm.count(PromptKind.JUDGE_VIVA))
    }

    @Test
    fun `a viva with a curated topic active stays curated even with a model`() = generativeTest {
        startGenerative()
        llm.reply(PromptKind.GROUNDED_ANSWER, "Ohm ka niyam V barabar I guna R hai.")
        ask(OHM_DOUBT)
        mark()

        orchestrator.startViva()
        settle()

        assertEquals(listOf("viva.start topic=ohms_law", "viva.question n=1"), events())
        assertEquals(0, llm.count(PromptKind.VIVA_QUESTIONS))
    }

    @Test
    fun `a model-written viva answer is graded by keyword once the model has gone`() = generativeTest {
        startGenerative()
        llm.reply(PromptKind.GROUNDED_ANSWER, ANSWER_WITHOUT_QUESTION)
        ask(SOUND_QUERY)
        llm.reply(PromptKind.VIVA_QUESTIONS, VIVA_LINES)
        orchestrator.startViva()
        settle()
        mark()
        llm.retireModel()

        ask("Frequency par depend karti hai")

        assertEquals(listOf("intent=VIVA_ANSWER topic=ncert", "viva.eval n=1 correct=true", "viva.question n=2"), events())
        assertEquals(0, llm.count(PromptKind.JUDGE_VIVA))
        assertEquals(Phrases.vivaCorrect(AppLanguage.HINGLISH), tts.spoken[tts.spoken.size - 2])
    }

    // ---------------------------------------------------------------------------------------
    // Barge-in
    // ---------------------------------------------------------------------------------------

    @Test
    fun `barge-in during a generated answer cancels the generation and leaves no pending question`() =
        generativeTest {
            startGenerative()
            llm.reply(PromptKind.GROUNDED_ANSWER, ANSWER_WITH_QUESTION)
            orchestrator.injectTranscript(SOUND_QUERY)
            advanceUntil("speaking") { voiceState == VoiceState.SPEAKING }
            val stopsBefore = tts.stopCount

            now = 1_000
            orchestrator.onMicPressed()
            settle()

            assertTrue("bargein elapsedMs=0" in smoke())
            assertEquals(stopsBefore + 1, tts.stopCount)
            assertEquals(1, llm.cancelledStreams)
            assertEquals(1, llm.cancelCount)
            assertFalse("followup.asked" in smoke())
            assertEquals(VoiceState.LISTENING, voiceState)

            // What is said next is a fresh question, not an answer to a question never asked.
            llm.reply(PromptKind.GENERAL_ANSWER, GENERAL_ANSWER)
            stt.emit(SttEvent.Final(CAPITAL_QUERY, 0.9f))
            settle()
            assertEquals(0, llm.count(PromptKind.JUDGE_FOLLOW_UP))
            assertEquals(VoiceState.IDLE, voiceState)
        }

    @Test
    fun `barge-in while viva questions are being written abandons the viva`() = generativeTest {
        startGenerative()
        llm.reply(PromptKind.GROUNDED_ANSWER, ANSWER_WITHOUT_QUESTION)
        ask(SOUND_QUERY)
        mark()
        llm.reply(PromptKind.VIVA_QUESTIONS, VIVA_LINES)
        orchestrator.startViva()
        advanceUntil("writing questions") { llm.count(PromptKind.VIVA_QUESTIONS) == 1 && llm.emittedTokens > 12 }
        assertEquals(VoiceState.THINKING, voiceState)

        orchestrator.onMicPressed()
        settle()

        assertTrue(smoke().any { it.startsWith("bargein elapsedMs=") })
        assertTrue(smoke().none { it.startsWith("viva.") })
        assertNull(state.viva)
        assertEquals(VoiceState.LISTENING, voiceState)
    }

    @Test
    fun `barge-in during the keyword rewrite stops the turn before any answer`() = generativeTest {
        startGenerative()
        llm.reply(PromptKind.KEYWORD_REWRITE, "sound wave vibration medium energy particle")
        orchestrator.injectTranscript("Dhwani ki tarang kya hoti hai?")
        advanceUntil("rewriting") { llm.count(PromptKind.KEYWORD_REWRITE) == 1 && llm.emittedTokens >= 2 }

        orchestrator.onMicPressed()
        settle()

        assertTrue(smoke().none { it.startsWith("keywords.rewrite") || it.startsWith("intent=") })
        assertEquals(listOf(PromptKind.KEYWORD_REWRITE), llm.promptKinds)
        assertEquals(VoiceState.LISTENING, voiceState)
    }

    // ---------------------------------------------------------------------------------------
    // The model retiring in the middle of a session
    // ---------------------------------------------------------------------------------------

    @Test
    fun `a model retired during its own answer leaves no question waiting`() = generativeTest {
        startGenerative()
        llm.reply(PromptKind.GROUNDED_ANSWER, ANSWER_WITH_QUESTION)
        llm.onGenerate = { llm.retireModel() }

        ask(SOUND_QUERY)

        assertFalse("followup.asked" in events())
        assertEquals(VoiceState.IDLE, voiceState)
        assertEquals("Offline RAG", state.engineLabel)
    }

    @Test
    fun `a model retired during the keyword rewrite does not search for the fallback line`() = generativeTest {
        startGenerative()
        // What AutoFallbackLlmEngine streams once LiteRT-LM is gone: the out-of-syllabus line.
        llm.reply(PromptKind.KEYWORD_REWRITE, "Yeh topic abhi offline pack mein nahi hai.")
        llm.onGenerate = { kind -> if (kind == PromptKind.KEYWORD_REWRITE) llm.retireModel() }

        ask("Dhwani ki tarang kya hoti hai?")

        assertEquals(1, knowledge.queries.size)
        assertTrue(events().none { it.startsWith("keywords.rewrite") })
        assertEquals("fallback kind=OUT_OF_SYLLABUS", events().last())
        assertEquals(VoiceState.IDLE, voiceState)
    }

    @Test
    fun `a model that is still loading does not hold up an extractive answer for long`() = generativeTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        llm.initGate = gate
        orchestrator.start()
        advance(2_000)
        mark()

        orchestrator.injectTranscript(SOUND_QUERY)
        advance(8_000)

        assertTrue(events().any { it.startsWith("rag.extract chars=") })
        assertTrue(llm.prompts.isEmpty())
        gate.complete(Unit)
        settle()
        assertEquals(VoiceState.IDLE, voiceState)
    }

    // ---------------------------------------------------------------------------------------
    // Speech input through the model
    // ---------------------------------------------------------------------------------------

    @Test
    fun `releasing the mic shows TRANSCRIBING while the model writes down the speech`() = generativeTest {
        startGenerative()
        llm.supportsAudio = true
        llm.reply(PromptKind.GENERAL_ANSWER, GENERAL_ANSWER)
        // The model's transcript arrives some time after capture ends.
        stt.eventOnStop = SttEvent.Partial("")

        orchestrator.onMicPressed()
        settle()
        assertEquals(VoiceState.LISTENING, voiceState)
        orchestrator.onMicReleased()
        settle()
        assertEquals(VoiceState.TRANSCRIBING, voiceState)
        assertEquals(1, stt.stopListeningCount)

        stt.emit(SttEvent.Final(CAPITAL_QUERY, 1f))
        settle()

        assertTrue("heard text=\"$CAPITAL_QUERY\"" in smoke())
        assertTrue("state LISTENING->TRANSCRIBING" in smoke())
        assertTrue("state TRANSCRIBING->THINKING" in smoke())
        assertEquals(VoiceState.IDLE, voiceState)
    }

    @Test
    fun `without model audio releasing the mic stays in LISTENING until the recogniser answers`() = generativeTest {
        startGenerative()
        stt.eventOnStop = SttEvent.Partial("")

        orchestrator.onMicPressed()
        settle()
        orchestrator.onMicReleased()
        settle()

        assertEquals(VoiceState.LISTENING, voiceState)
    }
}
