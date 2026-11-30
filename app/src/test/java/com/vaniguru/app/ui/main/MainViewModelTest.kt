package com.vaniguru.app.ui.main

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.AppMode
import com.vaniguru.app.domain.FakeTtsEngine
import com.vaniguru.app.domain.FallbackKind
import com.vaniguru.app.domain.LearningEvent
import com.vaniguru.app.domain.OrchestratorState
import com.vaniguru.app.domain.Passage
import com.vaniguru.app.domain.SourceKind
import com.vaniguru.app.domain.VoiceController
import com.vaniguru.app.domain.VoiceState
import com.vaniguru.app.ui.VaniGuruViewModel
import com.vaniguru.app.ui.components.DemoChip
import com.vaniguru.app.ui.components.SourceLine
import com.vaniguru.app.ui.isEmulatorBuild
import com.vaniguru.app.util.RecordingVgLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The Main screen's ViewModel. Split from the pre-revamp `VaniGuruViewModelTest` (docs/REVAMP_SPEC.md
 * §7.4, R24): the behaviour that stays (state mirroring, mic and dock forwarding, demo chips now in
 * Settings, permission handling, sources) moved here unchanged; the demo-strip expansion tests and
 * the offline-pill label tests went with those features; the status-label tests were rewritten to
 * the §4.2 wording. New: history, highlight by text (R11), layout markers, session reset.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var controller: RecordingVoiceController
    private lateinit var tts: FakeTtsEngine
    private lateinit var logger: RecordingVgLogger
    private lateinit var sessions: MutableSharedFlow<Any?>

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        controller = RecordingVoiceController()
        tts = FakeTtsEngine()
        logger = RecordingVgLogger()
        sessions = MutableSharedFlow(extraBufferCapacity = 4)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private var now = 0L
    private var stops = 0

    private fun viewModel(demoAvailable: Boolean = false) =
        MainViewModel(controller, tts, logger, sessions, demoAvailable = demoAvailable, stopTurn = { stops++ }, clock = { now })

    /** One answered question on screen. */
    private fun answered(question: String = "Ohm's law samjhao") {
        state { copy(heardText = question, voiceState = VoiceState.THINKING) }
        state { copy(voiceState = VoiceState.SPEAKING, spokenText = "V = I × R hota hai. Paani ke pipe ko socho.") }
        state { copy(voiceState = VoiceState.IDLE, answerDone = true) }
    }

    private fun TestScope.subscribe(viewModel: MainViewModel) {
        backgroundScope.launch(dispatcher) { viewModel.uiState.collect { } }
    }

    private fun smoke() = logger.lines.filter { "SMOKE" in it }.map { it.substringAfter("SMOKE ") }

    private fun state(change: OrchestratorState.() -> OrchestratorState) = controller.mutableState.update(change)

    // --- start-up -------------------------------------------------------------------------

    @Test
    fun `init does not start the controller - the start flow greets`() {
        viewModel()

        assertTrue(controller.calls.isEmpty())
    }

    @Test
    fun `the legacy entry point starts the controller exactly once`() {
        val legacy = VaniGuruViewModel(controller, demoStripExpandedByDefault = true)

        assertEquals(listOf("start"), controller.calls)
        assertTrue(legacy.demoAvailable)
    }

    @Test
    fun `initial ui state mirrors the controller before anyone subscribes`() {
        controller.mutableState.value = OrchestratorState(
            voiceState = VoiceState.SPEAKING,
            ready = true,
            engineLabel = "LiteRT-LM",
            spokenText = "Namaste!",
        )

        val state = viewModel().uiState.value

        assertEquals(VoiceState.SPEAKING, state.voice.voiceState)
        assertEquals("Namaste!", state.voice.spokenText)
        assertEquals(MicState.SPEAKING, state.mic)
    }

    @Test
    fun `ui state follows the controller while subscribed`() = runTest(dispatcher) {
        val viewModel = viewModel()
        subscribe(viewModel)

        state { copy(voiceState = VoiceState.LISTENING, heardText = "Ohm's law", inputLevelDb = 61f) }

        val ui = viewModel.uiState.value
        assertEquals(VoiceState.LISTENING, ui.voice.voiceState)
        assertEquals("Ohm's law", ui.voice.heardText)
        assertEquals(61f, ui.voice.inputLevelDb, 0f)
        assertEquals(MicState.LISTENING, ui.mic)
    }

    // --- sources and readiness ------------------------------------------------------------

    @Test
    fun `sources and knowledgeReady are carried with the state`() = runTest(dispatcher) {
        val viewModel = viewModel()
        subscribe(viewModel)

        state { copy(knowledgeReady = true, engineLabel = "LiteRT-LM") }
        assertTrue(viewModel.uiState.value.fullyReady)

        val citations = listOf("NCERT Class 9 Science · Ch 11 Sound", "NCERT Class 8 Science · Ch 10 Sound")
        state { copy(voiceState = VoiceState.SPEAKING, sources = citations) }
        assertEquals(citations, viewModel.uiState.value.voice.sources)

        state { copy(engineLabel = "Offline RAG") }
        assertFalse("basic mode is amber", viewModel.uiState.value.fullyReady)
    }

    @Test
    fun `source line shows a single source without a count`() {
        val line = SourceLine.of(listOf("NCERT Class 9 Science · Ch 11 Sound"))

        assertEquals(SourceLine(citation = "NCERT Class 9 Science · Ch 11 Sound", moreCount = 0), line)
        assertNull(line?.moreLabel)
        assertEquals("Source: NCERT Class 9 Science · Ch 11 Sound", line?.text)
    }

    @Test
    fun `source line shows the best source and counts the others`() {
        val line = SourceLine.of(
            listOf(
                "NCERT Class 9 Science · Ch 11 Sound",
                "NCERT Class 8 Science · Ch 10 Sound",
                "NCERT Class 11 Physics · Ch 14 Waves",
            ),
        )

        assertEquals("NCERT Class 9 Science · Ch 11 Sound", line?.citation)
        assertEquals("+2", line?.moreLabel)
    }

    @Test
    fun `source line counts passages from the same chapter once`() {
        val line = SourceLine.of(
            listOf(
                "NCERT Class 9 Science · Ch 11 Sound",
                "NCERT Class 9 Science · Ch 11 Sound",
                "NCERT Class 8 Science · Ch 10 Sound",
            ),
        )

        assertEquals("Source: NCERT Class 9 Science · Ch 11 Sound +1", line?.text)
    }

    @Test
    fun `source line ignores blank citations and flattens line breaks`() {
        assertNull(SourceLine.of(emptyList()))
        assertNull(SourceLine.of(listOf("", "   ", "\n")))

        val line = SourceLine.of(listOf(" ", "  NCERT Class 7 Science · Ch 1\nNutrition   in Plants ", ""))

        assertEquals("Source: NCERT Class 7 Science · Ch 1 Nutrition in Plants", line?.text)
    }

    @Test
    fun `source line is worded from the passage citation of the knowledge contract`() {
        val passage = Passage(
            text = "Sound is produced by vibrating objects.",
            grade = 9,
            subject = "Science",
            book = "Science",
            chapter = 11,
            chapterTitle = "Sound",
            language = "en",
            score = 4.2,
        )

        assertEquals("Source: NCERT Class 9 Science · Ch 11 Sound", SourceLine.of(listOf(passage.citation))?.text)
    }

    // --- demo chips (Settings → Demo, debug builds and emulators only) ---------------------

    @Test
    fun `demo availability is passed through to the state`() {
        assertTrue(viewModel(demoAvailable = true).uiState.value.demoAvailable)
        assertFalse(viewModel(demoAvailable = false).uiState.value.demoAvailable)
    }

    @Test
    fun `ohms law chip injects the student doubt`() {
        val viewModel = viewModel()

        viewModel.onDemoChip(DemoChip.OHMS_LAW)

        assertEquals(listOf("inject(Class 9 Science, Ohm's law samjhao.)"), controller.calls)
    }

    @Test
    fun `ohms law chip leaves teacher mode before injecting the student doubt`() {
        val viewModel = viewModel()
        viewModel.onDemoChip(DemoChip.PHOTOSYNTHESIS_TEACHER)
        controller.calls.clear()

        viewModel.onDemoChip(DemoChip.OHMS_LAW)

        assertEquals(listOf("setMode(STUDENT)", "inject(Class 9 Science, Ohm's law samjhao.)"), controller.calls)
    }

    @Test
    fun `photosynthesis chip switches to teacher and then injects the question`() {
        val viewModel = viewModel()

        viewModel.onDemoChip(DemoChip.PHOTOSYNTHESIS_TEACHER)

        assertEquals(
            listOf("setMode(TEACHER)", "inject(Photosynthesis ko gaon ke example se kaise samjhau?)"),
            controller.calls,
        )
    }

    @Test
    fun `viva and noise chips call their controller actions`() {
        val viewModel = viewModel()

        viewModel.onDemoChip(DemoChip.VIVA)
        viewModel.onDemoChip(DemoChip.NOISE)

        assertEquals(listOf("startViva", "simulateNoiseError"), controller.calls)
    }

    // --- forwarding -----------------------------------------------------------------------

    @Test
    fun `voice events are forwarded one to one`() {
        val viewModel = viewModel()

        viewModel.onMicPressed()
        viewModel.onMicReleased()
        viewModel.onDheereBolo()
        viewModel.onDobaraBolo()
        viewModel.onVivaQuiz()

        assertEquals(
            listOf("onMicPressed", "onMicReleased", "toggleSlowSpeech", "repeatLast", "startViva"),
            controller.calls,
        )
    }

    @Test
    fun `card Dheere toggles slow speech and replays`() {
        viewModel().onSlowReplay()

        assertEquals(listOf("toggleSlowSpeech", "repeatLast"), controller.calls)
    }

    @Test
    fun `a starter chip takes the demo-chip path`() {
        viewModel().onStarter("Ohm's law kya hai?")

        assertEquals(listOf("inject(Ohm's law kya hai?)"), controller.calls)
    }

    @Test
    fun `say again listens, but never stops a listen in progress`() {
        val viewModel = viewModel()
        viewModel.onSayAgain()
        state { copy(voiceState = VoiceState.LISTENING) }
        viewModel.onSayAgain()

        assertEquals(listOf("onMicPressed"), controller.calls)
    }

    @Test
    fun `labels are spoken through the controller`() {
        viewModel().onSpeak("Dobara")

        assertEquals(listOf("speakPrompt(Dobara)"), controller.calls)
    }

    @Test
    fun `mode and language are forwarded only when they change`() {
        val viewModel = viewModel()

        viewModel.onModeSelected(AppMode.STUDENT)
        viewModel.onLanguageSelected(AppLanguage.HINGLISH)
        assertTrue("re-selecting the active option is a no-op", controller.calls.isEmpty())

        viewModel.onModeSelected(AppMode.TEACHER)
        viewModel.onLanguageSelected(AppLanguage.TAMIL)
        assertEquals(listOf("setMode(TEACHER)", "setLanguage(TAMIL)"), controller.calls)
    }

    // --- mic permission -------------------------------------------------------------------

    @Test
    fun `a grant is reported once however often the activity starts`() {
        val viewModel = viewModel()

        repeat(3) { viewModel.onMicPermissionGranted() }

        assertEquals(listOf("onMicPermissionGranted"), controller.calls)
    }

    @Test
    fun `a grant after a denial is reported again`() {
        val viewModel = viewModel()
        viewModel.onMicPermissionGranted()
        controller.calls.clear()

        viewModel.onMicPermissionDenied()
        viewModel.onMicPermissionGranted()
        viewModel.onMicPermissionGranted()

        assertEquals(listOf("onMicPermissionDenied", "onMicPermissionGranted"), controller.calls)
    }

    @Test
    fun `a grant clears a denial the controller learned about elsewhere`() {
        val viewModel = viewModel()
        viewModel.onMicPermissionGranted()
        controller.calls.clear()
        controller.mutableState.update { it.copy(micPermissionDenied = true) }

        viewModel.onMicPermissionGranted()

        assertEquals(listOf("onMicPermissionGranted"), controller.calls)
    }

    @Test
    fun `still-denied is forwarded only when the controller does not know yet`() {
        val viewModel = viewModel()

        viewModel.onMicPermissionStillDenied()
        viewModel.onMicPermissionStillDenied()

        assertEquals(listOf("onMicPermissionDenied"), controller.calls)
    }

    // --- lifecycle ------------------------------------------------------------------------

    @Test
    fun `factory builds the view model and clearing it leaves the controller open`() {
        val store = ViewModelStore()
        val provider = ViewModelProvider(store, MainViewModel.factory(controller, tts, logger, sessions, demoAvailable = false))

        val viewModel = provider[MainViewModel::class.java]
        assertSame(viewModel, provider[MainViewModel::class.java])
        assertTrue("the start flow greets, not the view model", controller.calls.isEmpty())

        store.clear()

        assertFalse("the controller is application-scoped", controller.calls.contains("close"))
    }

    // --- mic state and labels (§4.2) -------------------------------------------------------

    @Test
    fun `mic state is derived from the voice state`() {
        fun mic(s: OrchestratorState) = MicState.of(s)
        val ready = OrchestratorState(ready = true)

        assertEquals(MicState.WARMING, mic(OrchestratorState(ready = false)))
        assertEquals(MicState.IDLE, mic(ready))
        assertEquals(MicState.LISTENING, mic(ready.copy(voiceState = VoiceState.LISTENING)))
        assertEquals(MicState.TRANSCRIBING, mic(ready.copy(voiceState = VoiceState.TRANSCRIBING)))
        assertEquals(MicState.THINKING, mic(ready.copy(voiceState = VoiceState.THINKING)))
        assertEquals(MicState.SPEAKING, mic(ready.copy(voiceState = VoiceState.SPEAKING)))
        assertEquals(MicState.FOLLOW_UP, mic(ready.copy(voiceState = VoiceState.FOLLOW_UP)))
        assertEquals(MicState.DENIED, mic(ready.copy(micPermissionDenied = true)))
        assertEquals(MicState.DENIED, mic(OrchestratorState(ready = false, micPermissionDenied = true)))
        assertEquals(MicState.DENIED, mic(ready.copy(voiceState = VoiceState.FOLLOW_UP, micPermissionDenied = true)))
        assertEquals("speech still stops on a tap", MicState.SPEAKING, mic(ready.copy(voiceState = VoiceState.SPEAKING, micPermissionDenied = true)))
    }

    @Test
    fun `status labels use the spec wording`() {
        val l = AppLanguage.HINGLISH
        assertEquals("Taiyaar ho raha hoon…", MainCopy.micLabel(l, MicState.WARMING))
        assertEquals("Dabaiye aur boliye", MainCopy.micLabel(l, MicState.IDLE))
        assertEquals("Sun raha hoon… ho jaye toh dabaiye", MainCopy.micLabel(l, MicState.LISTENING))
        assertEquals("Samajh raha hoon…", MainCopy.micLabel(l, MicState.TRANSCRIBING))
        assertEquals("Soch raha hoon…", MainCopy.micLabel(l, MicState.THINKING))
        assertEquals("Bol raha hoon · beech mein poochne ke liye dabaiye", MainCopy.micLabel(l, MicState.SPEAKING))
        // FOLLOW_UP is used only inside a viva (docs/REVAMP_SPEC.md §00.3, §00.5).
        assertEquals("Jawab boliye", MainCopy.micLabel(l, MicState.FOLLOW_UP))
        assertEquals("Say your answer", MainCopy.micLabel(AppLanguage.ENGLISH, MicState.FOLLOW_UP))
        assertEquals("Mic band hai — sawal dabaiye", MainCopy.micLabel(l, MicState.DENIED))
        assertEquals("Tap and speak", MainCopy.micLabel(AppLanguage.ENGLISH, MicState.IDLE))
        for (language in AppLanguage.entries) for (mic in MicState.entries) {
            assertTrue(MainCopy.micLabel(language, mic).isNotBlank())
        }
    }

    // --- history, highlight, markers ------------------------------------------------------

    private fun answerOhm() {
        state { copy(ready = true, heardText = "Ohm's law samjhao", voiceState = VoiceState.THINKING) }
        state { copy(voiceState = VoiceState.SPEAKING, sourceKind = SourceKind.CURATED, spokenText = "V = I × R hota hai. Paani ke pipe ko socho.") }
    }

    @Test
    fun `the history holds the greeting and then the answer`() = runTest(dispatcher) {
        val viewModel = viewModel()
        subscribe(viewModel)
        state { copy(ready = true, voiceState = VoiceState.SPEAKING, spokenText = "Namaste!") }
        state { copy(voiceState = VoiceState.IDLE) }
        assertTrue(viewModel.uiState.value.emptyState)
        assertEquals("Namaste!", viewModel.uiState.value.greeting)

        answerOhm()

        val ui = viewModel.uiState.value
        assertFalse(ui.emptyState)
        assertEquals(listOf(CardKind.SYSTEM, CardKind.ANSWER), ui.turns.map { it.turn.kind })
        assertEquals("V = I × R hota hai.", ui.turns.last().sections?.keyFact)
    }

    @Test
    fun `the spoken chunk highlights its sentence by text`() = runTest(dispatcher) {
        val viewModel = viewModel()
        subscribe(viewModel)
        answerOhm()

        tts.emitChunk(0, "V = I × R hota hai.")
        val first = viewModel.uiState.value.highlight
        tts.emitChunk(1, "Paani ke pipe ko socho.")

        val latest = viewModel.uiState.value.turns.last().turn.id
        assertEquals(Highlight(latest, 0), first)
        assertEquals(Highlight(latest, 1), viewModel.uiState.value.highlight)
        assertEquals("Paani ke pipe ko socho.", viewModel.uiState.value.speakingChunk)
        assertFalse(smoke().contains("answer.highlight miss"))
    }

    @Test
    fun `a curated question spoken separately highlights the check block`() = runTest(dispatcher) {
        val viewModel = viewModel()
        subscribe(viewModel)
        answerOhm()
        state {
            copy(
                spokenText = "V = I × R hota hai. Paani ke pipe ko socho. Resistance double ho toh current?",
                checkQuestion = "Resistance double ho toh current?",
            )
        }

        tts.emitChunk(0, "Resistance double ho toh current?")

        val view = viewModel.uiState.value.turns.last()
        assertEquals(2, viewModel.uiState.value.highlight?.index)
        assertEquals("Resistance double ho toh current?", view.displayed[2])
    }

    @Test
    fun `a chunk that matches no sentence highlights nothing and logs one miss`() = runTest(dispatcher) {
        val viewModel = viewModel()
        subscribe(viewModel)
        answerOhm()

        tts.emitChunk(0, "Main ek AI tutor hoon.")
        tts.emitChunk(0, "Main ek AI tutor hoon.")

        assertNull(viewModel.uiState.value.highlight)
        assertEquals(1, smoke().count { it == "answer.highlight miss" })
    }

    @Test
    fun `nothing is highlighted once speech has stopped`() = runTest(dispatcher) {
        val viewModel = viewModel()
        subscribe(viewModel)
        answerOhm()
        tts.emitChunk(0, "V = I × R hota hai.")

        state { copy(voiceState = VoiceState.IDLE, answerDone = true) }

        assertNull(viewModel.uiState.value.highlight)
        assertNull(viewModel.uiState.value.speakingChunk)
    }

    @Test
    fun `the greeting chunk is not an answer miss`() = runTest(dispatcher) {
        val viewModel = viewModel()
        subscribe(viewModel)
        state { copy(ready = true, voiceState = VoiceState.SPEAKING, spokenText = "Namaste! Jaise: Ohm's law kya hai?") }

        tts.emitChunk(1, "Jaise: Ohm's law kya hai?")

        assertNull(viewModel.uiState.value.highlight)
        assertEquals("Jaise: Ohm's law kya hai?", viewModel.uiState.value.speakingChunk)
        assertFalse(smoke().contains("answer.highlight miss"))
    }

    @Test
    fun `layout markers are logged at the boundary and at stream end`() = runTest(dispatcher) {
        viewModel()
        answerOhm()
        state { copy(voiceState = VoiceState.IDLE, answerDone = true) }

        assertEquals(listOf("answer.layout keyFact=true check=false source=CURATED"), smoke())

        state { copy(heardText = "Ohm's law kya hai?", voiceState = VoiceState.THINKING, answerDone = false, sourceKind = SourceKind.NONE) }
        state { copy(voiceState = VoiceState.SPEAKING, sourceKind = SourceKind.NCERT, spokenText = "Achha sawal! Ohm ka niyam V = I × R hai.") }
        state { copy(voiceState = VoiceState.IDLE, answerDone = true) }

        assertEquals(
            listOf(
                "answer.layout keyFact=true check=false source=CURATED",
                "answer.layout plain reason=filler",
                "answer.layout keyFact=false check=false source=NCERT",
            ),
            smoke(),
        )
    }

    @Test
    fun `a fallback event makes the I-cant card`() = runTest(dispatcher) {
        val viewModel = viewModel()
        subscribe(viewModel)
        state { copy(ready = true, heardText = "Aaj ka score?", voiceState = VoiceState.THINKING) }
        state { copy(voiceState = VoiceState.SPEAKING, spokenText = "Yeh meri kitaabon mein nahi hai.") }

        controller.events.tryEmit(LearningEvent.Fallback(FallbackKind.OUT_OF_SYLLABUS))

        assertEquals(CardKind.CANNOT, viewModel.uiState.value.turns.last().turn.kind)
    }

    @Test
    fun `a profile entry clears the history`() = runTest(dispatcher) {
        val viewModel = viewModel()
        subscribe(viewModel)
        answerOhm()
        state { copy(voiceState = VoiceState.IDLE) }
        // resetSession() then the next profile's greeting.
        state { OrchestratorState(ready = true, voiceState = VoiceState.SPEAKING, spokenText = "Namaste! Mic dabakar sawal poochiye.") }

        sessions.tryEmit(Unit)

        val turns = viewModel.uiState.value.turns
        assertEquals(1, turns.size)
        assertEquals(CardKind.SYSTEM, turns[0].turn.kind)
        assertTrue(viewModel.uiState.value.emptyState)
    }

    // --- emulator detection ---------------------------------------------------------------

    @Test
    fun `emulator builds are detected from fingerprint or model`() {
        assertTrue(isEmulatorBuild("google/sdk_gphone64_arm64/emu64a:14/UE1A/1:userdebug/dev-keys", "x"))
        assertTrue(isEmulatorBuild("generic/vbox86p/vbox86p:9/PI/1:userdebug/test-keys", "x"))
        assertTrue(isEmulatorBuild("x", "sdk_gphone64_arm64"))
        assertTrue(isEmulatorBuild("x", "Android SDK built for x86 Emulator"))
    }

    @Test
    fun `real devices and missing build fields are not emulators`() {
        assertFalse(isEmulatorBuild("samsung/a12nsxx/a12:12/SP1A.210812.016/A125FXXS3CWI1:user/release-keys", "SM-A125F"))
        assertFalse(isEmulatorBuild("Xiaomi/olivelite/olivelite:10/QKQ1.191014.001/V12.5.2.0:user/release-keys", "Redmi 8A"))
        assertFalse(isEmulatorBuild(null, null))
        assertFalse(isEmulatorBuild("", ""))
    }

    // --- Back and "Naya session" (docs/REVAMP_SPEC.md §0.4, §0.7) -----------------------------

    @Test
    fun `with no answer on screen one back leaves, and Naya session is disabled`() = runTest(dispatcher) {
        val vm = viewModel()
        subscribe(vm)
        state { copy(voiceState = VoiceState.SPEAKING, spokenText = "Namaste! Mic dabakar sawal poochiye.") }
        state { copy(voiceState = VoiceState.IDLE, answerDone = true) }
        assertFalse(vm.uiState.value.newSessionEnabled)
        assertEquals(MainViewModel.BackResult.LEAVE, vm.onBack())
        assertTrue(smoke().none { it == "session.back_hint" })
    }

    @Test
    fun `with an answer the first back shows and speaks the hint, the second within 4 s leaves`() = runTest(dispatcher) {
        val vm = viewModel()
        subscribe(vm)
        answered()
        assertTrue(vm.uiState.value.newSessionEnabled)

        assertEquals(MainViewModel.BackResult.CONSUMED, vm.onBack())
        assertTrue(vm.uiState.value.backHint)
        assertTrue("session.back_hint" in smoke())
        assertTrue(controller.calls.contains("speakPrompt(${MainCopy.backAgainToEnd(AppLanguage.HINGLISH)})"))
        // The hint is being spoken: the second back still leaves.
        state { copy(voiceState = VoiceState.SPEAKING) }
        now += 500
        assertEquals(MainViewModel.BackResult.LEAVE, vm.onBack())
        assertEquals(0, stops)
    }

    @Test
    fun `a second back after 4 s shows the hint again`() = runTest(dispatcher) {
        val vm = viewModel()
        subscribe(vm)
        answered()
        vm.onBack()
        now += MainViewModel.BACK_HINT_MS + 1
        assertEquals(MainViewModel.BackResult.CONSUMED, vm.onBack())
        assertEquals(2, smoke().count { it == "session.back_hint" })
    }

    @Test
    fun `back while thinking or speaking stops the turn first`() = runTest(dispatcher) {
        val vm = viewModel()
        subscribe(vm)
        answered()
        state { copy(heardText = "Aur?", voiceState = VoiceState.THINKING) }
        assertEquals(MainViewModel.BackResult.CONSUMED, vm.onBack())
        assertEquals(1, stops)
        assertFalse(vm.uiState.value.backHint)
    }

    @Test
    fun `a session change clears the history, Naya session included`() = runTest(dispatcher) {
        val vm = viewModel()
        subscribe(vm)
        answered()
        assertEquals(1, vm.uiState.value.turns.count { it.turn.kind != CardKind.SYSTEM })
        controller.mutableState.update { it.copy(heardText = "", spokenText = "") }
        sessions.tryEmit(com.vaniguru.app.session.SessionManager.Change.Started("new"))
        assertTrue(vm.uiState.value.emptyState)
        assertFalse(vm.uiState.value.newSessionEnabled)
    }

    @Test
    fun `a chained turn shows its link line`() = runTest(dispatcher) {
        val vm = viewModel()
        subscribe(vm)
        answered()
        state { copy(heardText = "Iski unit kya hai?", voiceState = VoiceState.THINKING, answerDone = false) }
        controller.events.tryEmit(LearningEvent.ChainLinked("Ohm's Law"))
        state { copy(voiceState = VoiceState.SPEAKING, spokenText = "Resistance ki unit ohm hai.") }
        assertEquals("Ohm's Law", vm.uiState.value.turns.last().turn.chainLabel)
        assertEquals(null, vm.uiState.value.turns.first().turn.chainLabel)
    }
}

/** Records every call and applies the state changes the UI logic depends on. */
private class RecordingVoiceController : VoiceController {
    val mutableState = MutableStateFlow(OrchestratorState())
    val calls = mutableListOf<String>()
    val events = MutableSharedFlow<LearningEvent>(extraBufferCapacity = 8)

    override val state: StateFlow<OrchestratorState> = mutableState
    override val learningEvents: SharedFlow<LearningEvent> = events

    override fun start() { calls += "start" }
    override fun onMicPressed() { calls += "onMicPressed" }
    override fun onMicReleased() { calls += "onMicReleased" }
    override fun injectTranscript(text: String) { calls += "inject($text)" }
    override fun simulateNoiseError() { calls += "simulateNoiseError" }

    override fun setMode(mode: AppMode) {
        calls += "setMode($mode)"
        mutableState.update { it.copy(mode = mode) }
    }

    override fun setLanguage(language: AppLanguage) {
        calls += "setLanguage($language)"
        mutableState.update { it.copy(language = language) }
    }

    override fun toggleSlowSpeech() { calls += "toggleSlowSpeech" }
    override fun repeatLast() { calls += "repeatLast" }
    override fun startViva() { calls += "startViva" }
    override fun speakPrompt(text: String) { calls += "speakPrompt($text)" }

    override fun onMicPermissionDenied() {
        calls += "onMicPermissionDenied"
        mutableState.update { it.copy(micPermissionDenied = true) }
    }

    override fun onMicPermissionGranted() {
        calls += "onMicPermissionGranted"
        mutableState.update { it.copy(micPermissionDenied = false) }
    }

    override fun onTrimMemory() { calls += "onTrimMemory" }
    override fun close() { calls += "close" }
}
