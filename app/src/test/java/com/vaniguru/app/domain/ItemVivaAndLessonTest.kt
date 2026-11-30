package com.vaniguru.app.domain

import com.vaniguru.app.domain.lesson.LessonAction
import com.vaniguru.app.domain.lesson.LessonPart
import com.vaniguru.app.domain.lesson.LessonPhase
import com.vaniguru.app.domain.lesson.LessonPlan
import com.vaniguru.app.domain.viva.KeyPoint
import com.vaniguru.app.domain.viva.VivaItem
import com.vaniguru.app.domain.viva.VivaItemType
import com.vaniguru.app.domain.viva.VivaItemUi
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

private const val SMOKE_PREFIX = "D/VaniGuru: SMOKE "

private fun mcq(id: Long, answer: Int) = VivaItem(
    id = id, uid = "jeep112-q$id", grade = 10, subject = "Science", book = "Science", chapter = 11, source = "exemplar",
    section = "Exemplar · MCQ", number = "$id", page = 0, type = VivaItemType.MCQ,
    stem = "Question $id about resistance –", stemSpoken = "Question $id about resistance –",
    options = listOf("1/5 Ω", "10 Ω", "5 Ω", "1 Ω"), optionsSpoken = emptyList(), answerIndex = answer, answerText = null,
    refAnswer = "", keyPoints = emptyList(), support = "Resistance depends on length.", supportChunk = id,
    concept = "", difficulty = 2, flags = "", keySource = "exemplar_official",
)

private fun short(id: Long, type: VivaItemType = VivaItemType.SHORT) = VivaItem(
    id = id, uid = "jesc111-t$id", grade = 10, subject = "Science", book = "Science", chapter = 11, source = "intext",
    section = "In-text", number = "$id", page = 200, type = type, stem = "Why are heater coils made of alloys?",
    stemSpoken = "Why are heater coils made of alloys?", options = emptyList(), optionsSpoken = emptyList(),
    answerIndex = null, answerText = null, refAnswer = "Alloys have higher resistivity and do not oxidise.",
    keyPoints = listOf(
        KeyPoint("higher resistivity", 0.5, false, listOf("resistivity", "resistance zyada"), emptyList()),
        KeyPoint("do not oxidise", 0.5, false, listOf("oxidise", "jalta nahi"), emptyList()),
    ),
    support = "Alloys do not oxidise readily at high temperatures.", supportChunk = id, concept = "", difficulty = 3,
    flags = "", keySource = "authored",
)

private fun lessonPart(k: Int, n: Int, hinglish: String?) = LessonPart(
    k = k, n = n, title = "Part $k title", headingNo = "11.$k", firstId = 1, lastId = 4, keyPoints = listOf("kp"),
    digest = "Electric current is the rate of flow of charge. Its unit is ampere.",
    scriptEn = null, scriptHinglish = hinglish, scriptHi = null, scriptSrc = if (hinglish != null) "authored" else "extractive",
    checkGroup = 1, checkItemIds = emptyList(), minutes = 1.0,
)

private class PackCatalog(
    private val items: List<VivaItem>,
    private val parts: List<LessonPart>,
) : ChapterCatalog by FakeChapterCatalog() {
    override suspend fun hasVivaItems(): Boolean = true
    override suspend fun vivaItems(ref: ChapterRef): List<VivaItem> = if (ref.chapter == 11 && ref.grade == 10) items else emptyList()
    override suspend fun lessonPlan(ref: ChapterRef): LessonPlan? =
        if (ref.chapter == 11 && ref.grade == 10) LessonPlan(ref, parts, 1, "Current is the flow of charge.") else null
}

@OptIn(ExperimentalCoroutinesApi::class)
private class PackHarness(private val scheduler: TestCoroutineScheduler, scope: CoroutineScope, catalog: ChapterCatalog) {
    val stt = FakeSttEngine()
    val llm = FakeLlmEngine().apply { becomeGenerative() }
    val tts = FakeTtsEngine()
    val logger = RecordingVgLogger()
    val knowledge = FakeKnowledgeRepository().apply {
        on("unit", Passage("The SI unit of electric current is ampere.", 10, "Science", "Science", 11, "Electricity", "en", 9.0))
    }
    val orchestrator: VoiceOrchestrator

    init {
        VoiceFlags.reset()
        orchestrator = VoiceOrchestrator(
            stt = stt, llm = llm, tts = tts, curriculum = FakeCurriculumRepository(), knowledge = knowledge,
            scope = scope, logger = logger, clock = { scheduler.currentTime }, chapters = catalog, logAnswers = false,
        )
        orchestrator.start()
        scheduler.advanceUntilIdle()
    }

    val state: OrchestratorState get() = orchestrator.state.value
    fun smoke() = logger.lines.filter { it.startsWith(SMOKE_PREFIX) }.map { it.removePrefix(SMOKE_PREFIX) }
    fun settle() = scheduler.advanceUntilIdle()
    fun ask(text: String) {
        orchestrator.injectTranscript(text)
        settle()
    }
    fun pick(id: String) {
        orchestrator.chooseVivaOption(id)
        settle()
    }
    fun spoken(): String = tts.spoken.joinToString(" | ")
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun packTest(
    items: List<VivaItem> = listOf(mcq(1, 3), mcq(2, 0), mcq(3, 2), mcq(4, 1), short(5), short(6, VivaItemType.LONG)),
    parts: List<LessonPart> = listOf(lessonPart(1, 3, "Socho bulb kaise jalta hai. Current charge ka flow hai."), lessonPart(2, 3, "Ampere current ki unit hai."), lessonPart(3, 3, "Yaad rakhiye: I = Q/t.")),
    block: PackHarness.() -> Unit,
) = runTest {
    val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
    try {
        PackHarness(testScheduler, scope, PackCatalog(items, parts)).block()
    } finally {
        scope.cancel()
        VoiceFlags.reset()
    }
}

/** The NCERT item viva (docs/VIVA_SPEC.md §4.2, §5, §6) and guided lessons (LESSON_SPEC §5, §6). */
class ItemVivaAndLessonTest {

    private fun PackHarness.toElectricityViva() {
        ask("Viva lo")
        pick(VivaIntake.SKIP_NAME)
        ask("Class 10")
        pick("subject:Science")
        ask("Electricity")
    }

    @Test
    fun `the chapter's items are asked with no model call and graded by voice and tap`() = packTest {
        toElectricityViva()
        assertTrue(smoke().toString(), smoke().any { it.startsWith("viva.items chapter=10|Science|Science|11 n=6 usable=6") })
        assertTrue(smoke().contains("viva.set n=6 types=mcq:4,short:1,long:1 converted=0"))
        assertEquals(0, llm.count(PromptKind.VIVA_QUESTIONS))
        val first = state.vivaItem!!
        assertEquals("mcq", first.type)
        assertEquals("NCERT Exemplar · Q1", first.citation)
        // Spoken forms (V-9): "1/5 Ω" → "1 by 5 ohm", and no trailing dash on the stem.
        assertTrue(spoken(), spoken().contains("A: 1 by 5 ohm."))
        assertFalse(spoken(), spoken().contains("resistance –"))
        assertTrue(smoke().contains("viva.item k=1/6 type=mcq id=1 src=exemplar"))

        ask("D")
        assertTrue(smoke().toString(), smoke().any { it.startsWith("viva.grade k=1 type=mcq score=1.00 pass=true band=PASS model=false") })
        pick(VivaItemUi.OPTION_PREFIX + "1") // item 2's key is A: wrong
        assertTrue(smoke().any { it.startsWith("viva.answer k=2 via=tap parsed=option") })
        assertTrue(smoke().any { it.startsWith("viva.grade k=2 type=mcq score=0.00 pass=false band=WRONG") })
    }

    @Test
    fun `an unclear MCQ answer is re-asked once`() = packTest {
        toElectricityViva()
        ask("mujhe lagta hai shayad")
        assertTrue(smoke().contains("viva.answer k=1 via=voice parsed=none reask=1"))
        assertEquals(1, state.vivaItem!!.k)
    }

    @Test
    fun `open answers use key points, the judge only when lexical falls short, and the name is never logged`() = packTest {
        llm.reply(PromptKind.KEY_POINT_JUDGE, "1Y 2Y")
        ask("Viva lo")
        ask("Mera naam Riya hai")
        ask("Class 10")
        pick("subject:Science")
        ask("Electricity")
        repeat(4) { pick(VivaItemUi.DONT_KNOW) }
        // Item 5: lexical pass, no model call.
        ask("alloy ka resistance zyada hota hai aur woh jalta nahi")
        assertEquals(0, llm.count(PromptKind.KEY_POINT_JUDGE))
        assertTrue(smoke().any { it.startsWith("viva.grade k=5 type=short score=1.00 pass=true band=PASS model=false") })
        // Item 6: lexical short of a pass → one judge call with the V-5 cap (4 + 2 × 2 = 8).
        ask("garam hone par bhi metal ki tarah kharab nahi hota")
        assertEquals(1, llm.count(PromptKind.KEY_POINT_JUDGE))
        assertEquals(8, llm.maxTokensSeen.last())
        assertTrue(smoke().any { it.startsWith("viva.grade k=6 type=long") && it.contains("model=true") })
        assertTrue(smoke().contains("viva.score score=2 total=6 named=true"))
        assertTrue(spoken().contains("Riya, 6 mein se 2 sahi!"))
        assertTrue(logger.lines.filter { it.contains("Riya") }.toString(), logger.lines.none { it.contains("Riya") })
        assertNull(state.vivaItem)
    }

    @Test
    fun `a chapter with no items is said honestly and the list comes back`() = packTest(items = emptyList()) {
        toElectricityViva()
        assertTrue(smoke().contains("viva.fallback reason=no_items n=0"))
        assertEquals(0, llm.count(PromptKind.VIVA_QUESTIONS))
        assertEquals(IntakeStep.CHAPTER, state.vivaIntake?.step)
    }

    @Test
    fun `a lesson request plays the outline and authored parts with checkpoints, a doubt, and resumes`() = packTest {
        ask("Class 10 Science Electricity padhao")
        assertTrue(smoke().toString(), smoke().contains("lesson.request source=voice resolved=full start=1"))
        assertTrue(smoke().any { it.startsWith("lesson.plan chapter=10|Science|Science|11 n=3 groups=1 source=pack script=pre") })
        assertTrue(smoke().any { it.startsWith("lesson.segment k=1 n=3 src=pre") })
        assertTrue(spoken(), spoken().contains("Electricity ka lesson: 3 hisse. Pehla hissa: Part 1 title."))
        assertTrue(spoken().contains("Aage badhein, ya koi doubt hai?"))
        assertEquals(LessonPhase.CHECKPOINT, state.lesson?.phase)
        assertEquals(VoiceState.FOLLOW_UP, state.voiceState)
        // No model call for authored parts (V-1).
        assertEquals(0, llm.count(PromptKind.LESSON_SEGMENT))

        // A doubt is answered, then the checkpoint returns.
        ask("current ki unit kya hai")
        assertTrue(smoke().toString(), smoke().any { it.startsWith("lesson.doubt k=1 scope=chapter") })
        assertTrue(spoken().contains("Aur koi doubt, ya aage badhein?"))
        assertEquals(LessonPhase.CHECKPOINT, state.lesson?.phase)

        ask("aage")
        assertTrue(smoke().any { it.startsWith("lesson.segment k=2 n=3 src=pre") })
        orchestrator.lessonAction(LessonAction.CONTINUE)
        settle()
        assertTrue(smoke().any { it.startsWith("lesson.segment k=3 n=3 src=pre") })
        assertTrue(smoke().contains("lesson.end reason=done covered=3/3 skipped=0 checks=0/0"))
        assertNull(state.lesson)
        assertTrue(spoken().contains("Electricity ka lesson poora!"))
    }

    @Test
    fun `parts without an authored script are generated on a GPU model with the lesson cap`() = packTest(
        parts = listOf(lessonPart(1, 2, null), lessonPart(2, 2, null)),
    ) {
        llm.reply(PromptKind.LESSON_SEGMENT, "Socho torch ka bulb kaise jalta hai. Current charge ka flow hai, aur iski unit ampere hai. Yaad rakhiye: current charge ka flow hai.")
        ask("Electricity padhao class 10")
        assertTrue(smoke().any { it.startsWith("lesson.plan") && it.contains("script=gen") })
        assertTrue(llm.count(PromptKind.LESSON_SEGMENT) >= 1)
        assertEquals(PromptBuilder.MAX_LESSON_TOKENS, llm.maxTokensSeen.first())
        assertTrue(smoke().any { it.startsWith("lesson.segment k=1 n=2 src=gen") })
    }

    @Test
    fun `stop pauses the lesson and continue resumes`() = packTest {
        ask("Class 10 Science Electricity padhao")
        ask("ruko")
        assertTrue(smoke().contains("lesson.pause k=1"))
        assertEquals(LessonPhase.PAUSED, state.lesson?.phase)
        assertEquals(VoiceState.IDLE, state.voiceState)
        ask("aage badhiye")
        assertTrue(smoke().any { it.startsWith("lesson.segment k=2") })
    }

    @Test
    fun `a new session ends the lesson and nothing is kept`() = packTest {
        ask("Class 10 Science Electricity padhao")
        assertNotNull(state.lesson)
        orchestrator.resetSession()
        settle()
        assertNull(state.lesson)
        assertTrue(smoke().any { it.startsWith("lesson.end reason=session_end") })
    }
}
