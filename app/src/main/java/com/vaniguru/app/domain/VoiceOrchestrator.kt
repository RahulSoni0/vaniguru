package com.vaniguru.app.domain

import com.vaniguru.app.domain.lesson.LessonAction
import com.vaniguru.app.domain.lesson.LessonCues
import com.vaniguru.app.domain.lesson.LessonPhase
import com.vaniguru.app.domain.lesson.LessonPlan
import com.vaniguru.app.domain.lesson.LessonScripts
import com.vaniguru.app.domain.lesson.LessonUi
import com.vaniguru.app.domain.lesson.ScriptSource
import com.vaniguru.app.domain.viva.AnswerGrader
import com.vaniguru.app.engine.tts.SentenceChunker
import com.vaniguru.app.domain.viva.Band
import com.vaniguru.app.domain.viva.Grade
import com.vaniguru.app.domain.viva.VivaItem
import com.vaniguru.app.domain.viva.VivaItemType
import com.vaniguru.app.domain.viva.VivaItemUi
import com.vaniguru.app.domain.viva.VivaLines
import com.vaniguru.app.domain.viva.VivaSetBuilder
import com.vaniguru.app.engine.llm.LlmEngine
import com.vaniguru.app.engine.stt.SttEngine
import com.vaniguru.app.engine.stt.SttError
import com.vaniguru.app.engine.stt.SttEvent
import com.vaniguru.app.engine.tts.TtsEngine
import com.vaniguru.app.util.VgLogger
import com.vaniguru.app.util.smoke
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.BufferOverflow
import com.vaniguru.app.engine.llm.LlmPromptProtocol
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * The voice state machine of docs/KRD.md §5:
 * `IDLE → LISTENING → TRANSCRIBING → THINKING → SPEAKING → FOLLOW_UP`.
 *
 * Pure Kotlin. It depends only on the engine interfaces, an injected [scope], a [logger] and a
 * [clock], so the whole flow runs in plain JVM tests.
 *
 * Threading: every public method must be called on the thread of [scope]'s dispatcher (the main
 * thread in the app). All mutable fields are confined to that thread; nothing here blocks and
 * nothing creates a dispatcher.
 *
 * One turn runs at a time. A turn is a coroutine that listens or responds and always ends by
 * settling into IDLE, or FOLLOW_UP while a question is waiting for its answer. Starting a new
 * turn cancels the previous one first.
 *
 * The engines are owned by the application container, so [close] quiets this controller without
 * closing them, and [start] may be called again afterwards.
 *
 * Version 2 (docs/KRD.md §10.3) adds the generative paths. Whether a real model is available is
 * asked of [LlmEngine.isGenerative] each time a turn is handled, never cached: the model loads in
 * the background after the greeting and the engine can retire it in the middle of a session.
 * Without a model every turn behaves as in version 1, plus the extractive NCERT answer.
 */
class VoiceOrchestrator(
    private val stt: SttEngine,
    private val llm: LlmEngine,
    private val tts: TtsEngine,
    private val curriculum: CurriculumRepository,
    private val knowledge: KnowledgeRepository = EmptyKnowledgeRepository,
    private val scope: CoroutineScope,
    private val logger: VgLogger,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /**
     * Debug builds: log every finished answer in full so tools/eval can score it.
     */
    private val logAnswers: Boolean = false,
    /**
     * Whether `heard text="…"` carries what the learner said. Release builds pass false and log
     * `heard chars=<n>` instead (docs/REVAMP_SPEC.md §0.5); debug builds and tests keep the text.
     */
    private val logTranscripts: Boolean = true,
    /** The pack's chapters, for the viva intake (docs/REVAMP_SPEC.md §00.4.4). Empty: the curated viva. */
    private val chapters: ChapterCatalog = EmptyChapterCatalog,
    /**
     * Open the mic by itself after each viva intake prompt and viva question (§00.4.3). The app
     * passes true; tests that inject every answer leave it off.
     */
    private val autoListen: Boolean = false,
    /** Emits whenever TTS starts a chunk (`TtsProgress.spokenChunk`), for `turn.first_audio` (§00.9). */
    private val audioStarts: Flow<Any?> = emptyFlow(),
    /** `PowerManager.getCurrentThermalStatus()` on API 29+, else null (§00.9). */
    private val thermalStatus: () -> Int? = { null },
) : VoiceController {

    /**
     * The version 1 argument order, with no content pack. It keeps positional callers compiling
     * now that [knowledge] sits in the middle of the primary constructor. [clock] has no default
     * here on purpose, so a call with named arguments can never match both constructors.
     */
    constructor(
        stt: SttEngine,
        llm: LlmEngine,
        tts: TtsEngine,
        curriculum: CurriculumRepository,
        scope: CoroutineScope,
        logger: VgLogger,
        clock: () -> Long,
    ) : this(stt, llm, tts, curriculum, EmptyKnowledgeRepository, scope, logger, clock)

    private val _state = MutableStateFlow(OrchestratorState())
    override val state: StateFlow<OrchestratorState> = _state.asStateFlow()

    /**
     * In-RAM UI events (docs/REVAMP_SPEC.md §0.8.2): buffered and only ever sent with `tryEmit`,
     * so a slow or absent collector can never suspend a turn.
     */
    private val _learningEvents = MutableSharedFlow<LearningEvent>(
        extraBufferCapacity = LEARNING_EVENT_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val learningEvents: SharedFlow<LearningEvent> = _learningEvents.asSharedFlow()

    /**
     * Curriculum seeding and TTS initialisation: all the greeting and a turn need (KRD §5.1).
     * Launched once, by [start] or by the first turn that needs it.
     */
    private var initJob: Job? = null

    /**
     * LLM initialisation, launched by [initJob] once seeding and TTS are done. Loading a model can
     * take a long time on a low-end CPU, so only a generation waits for it, and only for
     * [LLM_READY_WAIT_MS].
     */
    private var llmInitJob: Job? = null

    /** Waits for [initJob], then speaks the greeting. Active only until the greeting is decided. */
    private var startJob: Job? = null

    private var turnJob: Job? = null

    /** The turn that is collecting an LLM stream right now, if any. */
    private var generatingJob: Job? = null

    private var started = false

    /** A mic-permission denial arrived before the greeting: explain it right after the greeting. */
    private var micExplanationDue = false

    /** The turn that already spent its bounded wait for a model that is still loading. */
    private var llmWaitSpentBy: Job? = null

    /**
     * The curated topic of the last doubt, teacher request or viva. A viva with no topic named
     * uses it. At most one of this and [activeKnowledge] is set.
     */
    private var activeTopic: Topic? = null

    /** The passages behind the last NCERT-grounded answer: what a model-written viva is about. */
    private var activeKnowledge: KnowledgeContext? = null

    /**
     * What the learner's next words answer: a viva question or a viva intake step. Since
     * docs/REVAMP_SPEC.md §00.3 nothing else waits for an answer: no answer ends with a question,
     * so [OrchestratorState.checkQuestion] stays null and nothing is ever judged outside a viva.
     * Setting it publishes the intake card; clearing it takes the card off the screen.
     */
    private var pending: PendingQuestion? = null
        set(value) {
            field = value
            publishIntake()
        }

    /**
     * The student's name for this session's vivas (§00.4.5). RAM only: never written, never
     * logged (markers say `named=true`), cleared by [resetSession].
     */
    private var vivaName: String? = null

    /** The name step was answered or skipped this session: "Another viva" does not ask again. */
    private var vivaNameAsked = false

    /** The guided lesson of this session (docs/LESSON_SPEC.md §6.4). RAM only. */
    private var lesson: LessonRun? = null

    /** After a doubt answered mid-lesson, the checkpoint returns once the answer is spoken. */
    private var lessonAfterAnswer: LessonRun? = null

    /** The next generated part being written while the current one is spoken (LESSON_SPEC §5.3). */
    private var prefetchJob: Job? = null
    private var prefetchEpoch = 0

    /** `lesson.gap`: from "aage" to the next part's first audio. */
    private var lessonGapAt = 0L
    private var lessonGapK = 0

    /** The next intake that completes starts a lesson, not a viva. */
    private var intakeForLesson = false

    /** Viva item ids asked this session (VIVA_SPEC §4.2). RAM only; cleared with the session. */
    private val askedItems = HashSet<Long>()

    /** Whether the pack has viva items at all; read once. */
    private var packHasItems: Boolean? = null

    /** The chapter of the last viva, so "Another viva" opens on the same class and subject. */
    private var lastVivaChapter: ChapterRef? = null

    /** The class the learner last named in a question, for the intake's class step. */
    private var sessionGrade: Int? = null

    /** The pack's chapters, read once (§00.4.4). */
    private var chapterList: List<ChapterRef>? = null

    /** The listen that is running was opened by itself after a viva prompt (§00.4.3). */
    private var autoListening = false

    /** [clock] when the current transcript was accepted, and whether its first audio is still due. */
    private var heardAt = 0L
    private var firstAudioDue = false

    /** [SttEngine.lastEndpointAtMs] of the utterance being answered; 0 for typed or injected text. */
    private var eosAt = 0L

    /** A trim closed the prefilled prefaces (A2): warm them again when the learner next speaks. */
    private var rewarmDue = false

    /**
     * Events that count only once the response has been spoken to the end (a viva finished).
     * Sent by [finishResponse] after the audio drains; a barge-in cancels the turn before that.
     */
    private val onCompletion = ArrayList<LearningEvent>()

    /** Set by [prepare]: the new start flow greets later, with [greet], not with [start]. */
    private var prepared = false

    /**
     * Set by [resetSession]: a profile is being entered and its greeting comes next, so a mic
     * denial reported in between is folded into that greeting (docs/REVAMP_SPEC.md §3.2 P, R10)
     * instead of being spoken on its own and pre-empting it. Cleared by [greet] and by anything
     * the learner does.
     */
    private var greetingExpected = false

    /** [clock] when the current listening session started, and whether the user ended it. */
    private var listenStartedAt = 0L
    private var userStoppedListening = false

    /** Where [lastResponse] came from, restored by "Dobara". */
    private var lastSourceKind = SourceKind.NONE

    /** What "Dobara Bolo" replays: the last response that was handed to TTS in full. */
    private var lastResponse = ""

    /** The citations that were on screen with [lastResponse]. */
    private var lastSources: List<String> = emptyList()

    /**
     * The connected conversation of this session (docs/REVAMP_SPEC.md §0.6): the answered turns
     * and the topic thread. Cleared only by [resetSession]; a memory trim keeps it (§0.4).
     */
    private val chain = SessionChain()

    /** The relation of the question being answered, once decided; null until then (one per turn). */
    private var turnRelation: ChainRelation? = null

    /**
     * The turn [turnRelation] belongs to. A turn cancelled by the next question unwinds after that
     * question's turn has started; it must not settle the new turn's relation on its way out.
     */
    private var relationTurn: Job? = null

    /** The §00.7 intro is being spoken; a tap that cuts it short logs `greeting.skipped`. */
    private var greetingSpeaking = false
    private var greetingAt = 0L

    init {
        // turn.first_audio (§00.9): from the transcript being accepted to the first chunk TTS starts.
        scope.launch {
            audioStarts.collect { chunk ->
                if (chunk != null) {
                    lesson?.takeIf { it.phase == LessonPhase.PART }?.let { it.chunksHeard++ }
                    if (lessonGapAt > 0L) {
                        logger.smoke("lesson.gap k=$lessonGapK ms=${clock() - lessonGapAt}")
                        lessonGapAt = 0L
                    }
                }
                if (chunk != null && firstAudioDue) {
                    firstAudioDue = false
                    logger.smoke("turn.first_audio ms=${clock() - heardAt}")
                    // A3: from the end of speech (the number a student feels), when it is known.
                    if (eosAt > 0L) logger.smoke("turn.eos_to_audio ms=${clock() - eosAt}")
                    eosAt = 0L
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // VoiceController
    // ---------------------------------------------------------------------------------------

    override fun start() {
        if (started) return
        started = true
        val init = ensureInitialised()
        startJob = scope.launch {
            init.join()
            val explainMic = micExplanationDue
            micExplanationDue = false
            // A turn that started while the engines were warming up takes the greeting's place.
            if (!isTurnActive() && _state.value.voiceState == VoiceState.IDLE) {
                launchTurn { greet(explainMic) }
            }
        }
    }

    override fun onMicPressed() {
        val pressedAt = clock()
        greetingExpected = false
        when (_state.value.voiceState) {
            VoiceState.LISTENING -> finishListening()

            VoiceState.TRANSCRIBING, VoiceState.THINKING, VoiceState.SPEAKING -> {
                // Barge-in. Nothing suspends between the press and the marker.
                interruptTurn()
                logger.smoke("bargein elapsedMs=${clock() - pressedAt}")
                listenOrExplainMic()
            }

            VoiceState.IDLE, VoiceState.FOLLOW_UP -> {
                interruptIfBusy()
                listenOrExplainMic()
            }
        }
    }

    override fun onMicReleased() {
        if (_state.value.voiceState == VoiceState.LISTENING) finishListening()
    }

    override fun injectTranscript(text: String) {
        greetingExpected = false
        interruptIfBusy()
        val transcript = cleanTranscript(text)
        if (transcript.isEmpty()) {
            launchFallbackTurn(FallbackKind.NOISE)
            return
        }
        setVoiceState(VoiceState.TRANSCRIBING)
        acceptTranscript(transcript)
        launchTurn { respondTo(transcript) }
    }

    override fun simulateNoiseError() {
        launchFallbackTurn(FallbackKind.NOISE)
    }

    override fun setMode(mode: AppMode) {
        if (_state.value.mode == mode) return
        _state.update { it.copy(mode = mode) }
        // A mode switch is a change of context: an unanswered question or intake no longer applies.
        if (pending != null) logger.smoke("viva.cancel reason=${VivaCancel.USER.marker}")
        pending = null
        dropFinishedViva()
        if (_state.value.voiceState == VoiceState.FOLLOW_UP) setVoiceState(VoiceState.IDLE)
    }

    override fun setLanguage(language: AppLanguage) {
        val changed = _state.value.language != language
        _state.update { it.copy(language = language) }
        quietly("tts.setLanguage") { tts.setLanguage(language) }
        logger.smoke("tts.lang=${language.name}")
        // A6: load this language's recogniser now, not on the first question.
        if (VoiceFlags.asrPreload) quietly("stt.prepare") { stt.prepare(language) }
        if (changed || warmedLanguage != language) warmPrefaces()
    }

    override fun toggleSlowSpeech() {
        val slow = !_state.value.slowSpeech
        _state.update { it.copy(slowSpeech = slow) }
        quietly("tts.setSpeed") { tts.setSpeed(if (slow) SLOW_RATE else NORMAL_RATE) }
        logger.smoke("tts.speed rate=${if (slow) "0.85" else "1.0"}")
    }

    override fun repeatLast() {
        val text = lastResponse
        logger.smoke("repeat.last chars=${text.length}")
        if (text.isBlank()) return
        val sources = lastSources
        val kind = lastSourceKind
        interruptIfBusy()
        beginResponse(sources)
        setSourceKind(kind)
        launchTurn {
            speakCurated(text)
            finishResponse()
        }
    }

    override fun startViva() {
        interruptIfBusy()
        greetingExpected = false
        endLessonQuietly("viva")
        intakeForLesson = false
        pending = null
        dropFinishedViva()
        setVoiceState(VoiceState.THINKING)
        clearSources()
        resetAnswerState()
        launchTurn {
            awaitReady()
            beginIntake(requested = null, request = null)
        }
    }

    override fun chooseVivaOption(optionId: String) {
        val itemSession = (pending as? PendingQuestion.Viva)?.session?.takeIf { it.items != null }
        if (itemSession != null &&
            (optionId.startsWith(VivaItemUi.OPTION_PREFIX) || optionId == VivaItemUi.DONT_KNOW)
        ) {
            val index = optionId.removePrefix(VivaItemUi.OPTION_PREFIX).toIntOrNull()
            interruptIfBusy()
            greetingExpected = false
            setVoiceState(VoiceState.THINKING)
            launchTurn {
                awaitReady()
                resetAnswerState()
                answerVivaItem(itemSession, answer = "", tapIndex = index, dontKnowTap = optionId == VivaItemUi.DONT_KNOW)
            }
            return
        }
        val intake = (pending as? PendingQuestion.Intake)?.intake ?: return
        interruptIfBusy()
        greetingExpected = false
        setVoiceState(VoiceState.THINKING)
        launchTurn {
            awaitReady()
            val step = intake.step
            val outcome = intake.onOption(optionId)
            logger.smoke(
                "viva.intake.answer step=${step.marker} via=${if (optionId == VivaIntake.SKIP_NAME) "skip" else "tap"} " +
                    "ok=${outcome !is VivaIntake.Outcome.Retry}",
            )
            continueIntake(intake, outcome)
        }
    }

    override fun startLesson(request: String?) {
        interruptIfBusy()
        greetingExpected = false
        pending = null
        dropFinishedViva()
        setVoiceState(VoiceState.THINKING)
        clearSources()
        resetAnswerState()
        launchTurn {
            awaitReady()
            beginLesson(request, source = if (request?.startsWith("chapter:") == true) "chip" else "chip")
        }
    }

    override fun lessonAction(action: LessonAction) {
        val run = lesson ?: return
        interruptIfBusy()
        greetingExpected = false
        val choice = when (action) {
            LessonAction.CONTINUE -> LessonCues.Choice.CONTINUE
            LessonAction.DOUBT -> LessonCues.Choice.DOUBT_INTENT
            LessonAction.STOP -> LessonCues.Choice.STOP
            LessonAction.REPEAT -> LessonCues.Choice.REPEAT
            LessonAction.SKIP -> LessonCues.Choice.SKIP
            LessonAction.BACK -> LessonCues.Choice.BACK
            LessonAction.END -> LessonCues.Choice.END
        }
        pending = null
        launchTurn {
            awaitReady()
            applyLessonChoice(run, choice, transcript = "", tappedAt = clock())
        }
    }

    override fun cancelViva() {
        if (pending == null && _state.value.viva == null) return
        interruptIfBusy()
        launchTurn {
            awaitReady()
            leaveViva(VivaCancel.USER, speak = true)
        }
    }

    override fun onMicPermissionDenied() {
        _state.update { it.copy(micPermissionDenied = true) }
        explainMicDenied()
    }

    override fun onMicPermissionGranted() {
        micExplanationDue = false
        _state.update { it.copy(micPermissionDenied = false) }
    }

    override fun onTrimMemory() {
        if (generatingJob?.isActive == true) {
            interruptTurn()
            setVoiceState(VoiceState.IDLE)
        } else {
            // Curated speech is cheap and keeps playing; only a generation is worth cancelling.
            quietly("llm.cancelCurrentGeneration") { llm.cancelCurrentGeneration() }
        }
        // The session chain is kept (docs/REVAMP_SPEC.md §0.4): the S9+ sends background trims
        // several times a minute, and a short switch must not break the conversation. Only the
        // session rules end it, through resetSession(). A viva question or intake step stays: it
        // waits for a tap or a spoken answer, and nothing about it lives in the model.
        quietly("llm.onTrimMemory") { llm.onTrimMemory() }
        rewarmDue = true
        logger.smoke("trim.memory")
    }

    override fun close() {
        startJob?.cancel()
        startJob = null
        micExplanationDue = false
        interruptTurn()
        pending = null
        dropFinishedViva()
        setVoiceState(VoiceState.IDLE)
        started = false
    }

    override fun prepare() {
        prepared = true
        ensureInitialised()
    }

    override fun greet(kind: GreetingKind, args: GreetingArgs) {
        // A later start() must not greet a second time.
        started = true
        greetingExpected = false
        val init = ensureInitialised()
        startJob?.cancel()
        startJob = scope.launch {
            init.join()
            // A denial reported before the greeting is folded into it, not spoken separately.
            val micOff = micExplanationDue || _state.value.micPermissionDenied
            micExplanationDue = false
            if (!isTurnActive() && _state.value.voiceState == VoiceState.IDLE) {
                launchTurn { speakGreeting(kind, args, micOff) }
            }
        }
    }

    override fun speakPrompt(text: String) {
        val prompt = cleanTranscript(text)
        if (prompt.isEmpty()) return
        interruptIfBusy()
        launchTurn {
            awaitReady()
            setVoiceState(VoiceState.SPEAKING)
            tts.speak(prompt)
            tts.awaitIdle()
            settle()
        }
    }

    /**
     * A session ends or a new one starts (docs/REVAMP_SPEC.md §0.4, R16): the turn in progress
     * stops, and the session chain, the replay, any pending question and everything the screen
     * shows are cleared, so the next person never sees or continues the last one's conversation.
     * The caller logs `session.clear`.
     */
    override fun resetSession() {
        startJob?.cancel()
        startJob = null
        interruptTurn()
        activeTopic = null
        activeKnowledge = null
        if (pending != null) logger.smoke("viva.cancel reason=${VivaCancel.SESSION_END.marker}")
        pending = null
        vivaName = null
        vivaNameAsked = false
        askedItems.clear()
        endLessonQuietly("session_end")
        intakeForLesson = false
        lastVivaChapter = null
        sessionGrade = null
        autoListening = false
        firstAudioDue = false
        lastResponse = ""
        lastSources = emptyList()
        lastSourceKind = SourceKind.NONE
        chain.clear()
        turnRelation = null
        relationTurn = null
        _state.update {
            it.copy(
                heardText = "",
                spokenText = "",
                sources = emptyList(),
                viva = null,
                checkQuestion = null,
                vivaIntake = null,
                vivaItem = null,
                lesson = null,
                lastVerdict = null,
                answerDone = false,
                sourceKind = SourceKind.NONE,
            )
        }
        setVoiceState(VoiceState.IDLE)
        greetingExpected = true
    }

    /** Answered turns in this session's chain, for `session.clear turns=` (§0.8.4). */
    val answeredTurns: Int get() = chain.turns.size

    /**
     * Back on Main while thinking or speaking (docs/REVAMP_SPEC.md §0.4): the turn stops, speech
     * and generation with it, and nothing starts listening. The conversation is kept.
     */
    fun stopTurn() {
        if (!isTurnActive() && _state.value.voiceState == VoiceState.IDLE) return
        interruptTurn()
        settle()
    }

    /** `dbg chain`: what the session chain holds (docs/REVAMP_SPEC.md §0.8.4). */
    fun dumpChain() {
        val thread = chain.thread
        logger.smoke(
            "chain.dump turns=${chain.turns.size} thread=\"${thread?.label?.replace('"', '\'') ?: "none"}\" " +
                "keys=${thread?.keys?.size ?: 0}",
        )
    }

    // ---------------------------------------------------------------------------------------
    // Start-up
    // ---------------------------------------------------------------------------------------

    private fun ensureInitialised(): Job =
        initJob ?: scope.launch { initialiseEngines() }.also { initJob = it }

    private suspend fun awaitReady() {
        ensureInitialised().join()
    }

    /** No failure here may block the app: TTS falls back to silent mode, the LLM to offline RAG. */
    private suspend fun initialiseEngines() {
        attempt("Curriculum seeding") { curriculum.awaitSeeded() }
        openKnowledge()
        attempt("TTS initialisation") {
            tts.initialize().onFailure { logger.w(TAG, "No TTS engine; continuing in silent mode", it) }
        }
        // Settings changed while the engines were still binding.
        val settings = _state.value
        if (settings.language != AppLanguage.HINGLISH) {
            quietly("tts.setLanguage") { tts.setLanguage(settings.language) }
        }
        if (settings.slowSpeech) quietly("tts.setSpeed") { tts.setSpeed(SLOW_RATE) }

        // The greeting, the viva, the teacher analogy and the fixed prompts need no LLM, so the
        // model loads in its own job and nothing but a generation waits for it.
        llmInitJob = scope.launch { initialiseLlm() }
        _state.update { it.copy(ready = true) }
    }

    /** Every engine has finished initialising once this returns: the label is reliable now. */
    private suspend fun initialiseLlm() {
        attempt("LLM initialisation") {
            llm.initialize().onFailure { logger.w(TAG, "LLM init failed; the engine falls back", it) }
        }
        refreshEngineLabel()
        logger.smoke("app.ready engine=${_state.value.engineLabel}")
        warmPrefaces(loaded = true)
    }

    /** The language whose prefaces were last warmed (A2). */
    private var warmedLanguage: AppLanguage? = null

    /** A2: prefill the language's fixed instructions while nobody is waiting. */
    private fun warmPrefaces(loaded: Boolean = llmInitJob?.isCompleted == true) {
        if (!VoiceFlags.prefaceClone || !loaded || !isGenerative()) return
        val language = _state.value.language
        warmedLanguage = language
        PromptBuilder.warmPrefaces(language).forEach { preface ->
            quietly("llm.warmPreface") { llm.warmPreface(preface) }
        }
    }

    /**
     * The NCERT content pack (docs/KRD.md §10.2). Opening it is quick and happens once; a missing
     * or broken pack only means there is nothing to retrieve.
     */
    private suspend fun openKnowledge() {
        val stats = try {
            knowledge.stats()
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            logger.w(TAG, "The knowledge pack could not be opened", t)
            KnowledgeStats(available = false)
        }
        val ready = stats.available && stats.chunks > 0
        _state.update { it.copy(knowledgeReady = ready) }
        logger.smoke(if (ready) "knowledge.ready chunks=${stats.chunks}" else "knowledge.absent")
        // The chapter list is read once, right after the pack opens, off the main thread (§00.4.4).
        if (ready) scope.launch { chapterList() }
    }

    /**
     * True when the LLM engine can generate. A model that is still loading is given
     * [LLM_READY_WAIT_MS], once per turn; after that the caller speaks the curated text instead
     * of waiting on.
     */
    private suspend fun awaitLlm(): Boolean {
        val job = llmInitJob ?: return false
        if (job.isCompleted) return true
        val turn = currentCoroutineContext()[Job]
        if (turn != null && llmWaitSpentBy === turn) return false
        val ready = withTimeoutOrNull(LLM_READY_WAIT_MS) { job.join() } != null
        if (!ready) llmWaitSpentBy = turn
        return ready
    }

    /**
     * True when a real model can generate text right now (docs/KRD.md §10.3). Asked afresh for
     * every decision, because the model appears some time after the greeting and can be retired
     * after a failure. A model that is still loading gets the bounded wait of [awaitLlm].
     */
    private suspend fun generativeNow(): Boolean = awaitLlm() && isGenerative()

    private fun isGenerative(): Boolean = try {
        llm.isGenerative
    } catch (e: Exception) {
        logger.w(TAG, "llm.isGenerative failed", e)
        false
    }

    private fun supportsAudio(): Boolean = try {
        llm.supportsAudio
    } catch (e: Exception) {
        logger.w(TAG, "llm.supportsAudio failed", e)
        false
    }

    private suspend fun greet(explainMic: Boolean) {
        val language = _state.value.language
        beginResponse()
        speakCurated(Phrases.greeting(language))
        logger.smoke("greeting.spoken")
        if (explainMic) {
            speakCurated(Phrases.micDenied(language))
            logger.smoke("fallback kind=${FallbackKind.MIC_DENIED.name}")
        }
        finishResponse()
    }

    private suspend fun speakGreeting(kind: GreetingKind, args: GreetingArgs, micOff: Boolean) {
        val language = _state.value.language
        beginResponse()
        speakCurated(Phrases.greetingFor(kind, args, language, micOff))
        logger.smoke("greeting.spoken kind=${kind.name.lowercase(Locale.ROOT)}")
        greetingSpeaking = true
        greetingAt = clock()
        try {
            finishResponse()
        } finally {
            greetingSpeaking = false
        }
    }

    // ---------------------------------------------------------------------------------------
    // Turn management
    // ---------------------------------------------------------------------------------------

    private fun isTurnActive(): Boolean = turnJob?.isActive == true

    private fun launchTurn(block: suspend () -> Unit) {
        turnJob = scope.launch {
            try {
                block()
            } catch (t: Throwable) {
                // Cancellation of this turn (barge-in, a newer turn) propagates. Anything else,
                // including a cancellation that leaked out of an engine, is an engine failure.
                currentCoroutineContext().ensureActive()
                logger.e(TAG, "Turn failed", t)
                recoverFromFailure()
            }
        }
    }

    /** Engine failure: drop what was being said, speak the gentle retry line, return to IDLE. */
    private suspend fun recoverFromFailure() {
        pending = null
        try {
            tts.stop()
            speakFallback(FallbackKind.NOISE)
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            logger.e(TAG, "Fallback prompt failed", t)
            clearInputLevel()
            settle()
        }
    }

    /**
     * Stop speech, cancel the running turn and the generation behind it. Synchronous, and the
     * first thing it does is silence TTS, which is what makes barge-in feel instant.
     *
     * A cancelled turn only unwinds; whoever interrupts it decides the next state.
     */
    private fun interruptTurn() {
        if (greetingSpeaking) {
            // Any mic tap, chip tap or tap on the card stops the intro at once (§00.7).
            greetingSpeaking = false
            logger.smoke("greeting.skipped at_ms=${clock() - greetingAt}")
        }
        onCompletion.clear()
        quietly("tts.stop") { tts.stop() }
        cancelPrefetch()
        lesson?.takeIf { it.phase == LessonPhase.PART }?.let { run ->
            // Resume from the start of the interrupted sentence (LESSON_SPEC §6.3).
            run.resumePending = true
            run.resumeChunk = (run.chunksHeard - 1 - run.leadChunks).coerceAtLeast(0) + run.resumeBase
            logger.smoke("lesson.bargein k=${run.index + 1} sentence=${run.resumeChunk}")
        }
        turnJob?.cancel()
        turnJob = null
        quietly("llm.cancelCurrentGeneration") { llm.cancelCurrentGeneration() }
        clearInputLevel()
        dropFinishedViva()
    }

    private fun interruptIfBusy() {
        if (isTurnActive()) interruptTurn()
    }

    private fun launchFallbackTurn(kind: FallbackKind) {
        interruptIfBusy()
        launchTurn {
            awaitReady()
            speakFallback(kind)
        }
    }

    private fun setVoiceState(next: VoiceState) {
        val previous = _state.value.voiceState
        if (previous == next) return
        _state.update { it.copy(voiceState = next) }
        logger.smoke("state ${previous.name}->${next.name}")
    }

    /**
     * End of a turn: wait for the answer while a viva question or intake step is pending,
     * otherwise rest. After an ordinary answer the mic is simply back to IDLE (§00.3).
     */
    private fun settle() {
        dropFinishedViva()
        setVoiceState(if (pending != null) VoiceState.FOLLOW_UP else VoiceState.IDLE)
    }

    /**
     * Inside a viva intake or a viva, the mic opens by itself once the prompt has been spoken,
     * exactly once (§00.4.3). Never after ordinary answers, never without the mic permission.
     */
    private fun maybeAutoListen() {
        if (!autoListen || pending == null || _state.value.micPermissionDenied) return
        if (_state.value.voiceState != VoiceState.FOLLOW_UP) return
        autoListening = true
        beginListening()
    }

    // ---------------------------------------------------------------------------------------
    // Listening
    // ---------------------------------------------------------------------------------------

    private fun listenOrExplainMic() {
        if (_state.value.micPermissionDenied) explainMicDenied() else beginListening()
    }

    private fun explainMicDenied() {
        val idle = !isTurnActive() && _state.value.voiceState == VoiceState.IDLE
        // With the new start flow the greeting comes later, from greet(), which folds the
        // explanation into its mic-off template (§3.2 P, R10).
        val greetingStillAhead =
            idle && (startJob?.isActive == true || (prepared && !started) || greetingExpected)
        if (greetingStillAhead) {
            micExplanationDue = true
        } else {
            launchFallbackTurn(FallbackKind.MIC_DENIED)
        }
    }

    /**
     * The learner is done speaking. When the model's own audio encoder does the recognition, the
     * transcript arrives some seconds after capture ends, and that wait is TRANSCRIBING
     * (docs/KRD.md §10.4). The platform recogniser answers at once, so LISTENING stands for it.
     */
    private fun finishListening() {
        userStoppedListening = true
        quietly("stt.stopListening") { stt.stopListening() }
        if (supportsAudio()) setVoiceState(VoiceState.TRANSCRIBING)
    }

    private fun beginListening() {
        // A3: viva, intake and lesson answers get the longer end-of-speech wait.
        quietly("stt.setPatientEndpoint") { stt.setPatientEndpoint(pending != null) }
        if (rewarmDue) {
            rewarmDue = false
            warmPrefaces()
        }
        quietly("tts.playListenChime") { tts.playListenChime() }
        _state.update { it.copy(heardText = "") }
        setVoiceState(VoiceState.LISTENING)
        launchTurn { listenTurn() }
    }

    private suspend fun listenTurn() {
        val opened = autoListening
        autoListening = false
        var event = listen(_state.value.language)
        if (waitsLonger(event)) {
            // Follow-up wait time (docs/REVAMP_SPEC.md §5.7): one more silent listen, no chime.
            logger.smoke("followup.wait extended")
            event = listen(_state.value.language)
        }
        val transcript = (event as? SttEvent.Final)
            ?.takeIf { it.confidence >= MIN_CONFIDENCE }
            ?.let { cleanTranscript(it.text) }
            .orEmpty()
        when {
            transcript.isNotEmpty() -> {
                setVoiceState(VoiceState.TRANSCRIBING)
                acceptTranscript(transcript)
                eosAt = try { stt.lastEndpointAtMs } catch (e: Exception) { 0L }
                respondTo(transcript)
            }

            event is SttEvent.Error && event.reason == SttError.PERMISSION_DENIED -> {
                _state.update { it.copy(micPermissionDenied = true) }
                speakFallback(FallbackKind.MIC_DENIED)
            }

            else -> {
                logger.d(TAG, "Listening ended without a usable transcript: ${describe(event)}")
                val question = pending
                if (opened && question != null) {
                    // A listen VaniGuru opened by itself heard nothing: the step stays on screen,
                    // waiting for a tap; nothing is spoken and nothing is lost (§00.4.2).
                    clearInputLevel()
                    settle()
                    return
                }
                // Without a recogniser, asking the learner to say it again cannot help.
                val cannotHear = event is SttEvent.Error && event.reason == SttError.UNAVAILABLE
                when {
                    question == null -> speakFallback(FallbackKind.NOISE)
                    cannotHear || question.missedTurns >= MAX_MISSED_TURNS -> moveOnUnanswered(question)
                    else -> {
                        question.missedTurns++
                        speakFallback(FallbackKind.NOISE)
                    }
                }
            }
        }
    }

    /**
     * True when a Follow-up listen ended in the engine's own silence timeout with nothing heard
     * at all, and the learner did not end it themselves: they get a second, silent listen
     * (docs/REVAMP_SPEC.md §5.7, R10). A timeout that arrives sooner than the engine could have
     * measured its silence is not a wait that ran out, and keeps today's behaviour.
     */
    private fun waitsLonger(event: SttEvent): Boolean =
        pending != null &&
            event is SttEvent.Error && event.reason == SttError.SILENCE_TIMEOUT &&
            !userStoppedListening &&
            _state.value.heardText.isEmpty() &&
            clock() - listenStartedAt >= MIN_ENGINE_SILENCE_MS

    /**
     * The pending question could not be answered by voice: no recogniser, or nothing usable was
     * heard even after the retry prompt. It counts as not answered and the flow moves on, so a
     * viva always reaches its score and a Socratic check always ends, instead of waiting in
     * FOLLOW_UP for ever.
     */
    private suspend fun moveOnUnanswered(question: PendingQuestion) {
        when (question) {
            is PendingQuestion.Viva -> answerViva(question.session, answer = "")
            // An intake step waits for a tap: nothing is lost by not hearing it (§00.4.2).
            is PendingQuestion.Intake -> {
                clearInputLevel()
                settle()
            }
            // A checkpoint heard nothing: the lesson pauses; nothing counts against anyone (§6.3).
            is PendingQuestion.Lesson -> {
                logger.smoke("lesson.checkpoint k=${question.run.index + 1} choice=silence")
                pauseLesson(question.run, speak = false)
            }
        }
    }

    /**
     * Collect one listening session and return its terminal event. While it runs, the engine's
     * input level is mirrored into the state for the amplitude ring and the noise pill.
     */
    private suspend fun listen(language: AppLanguage): SttEvent = coroutineScope {
        listenStartedAt = clock()
        userStoppedListening = false
        val meter = launch {
            stt.levelDb.collect { db ->
                _state.update { it.copy(inputLevelDb = db, noiseWarning = db > NOISE_WARNING_DB) }
            }
        }
        try {
            stt.listen(language)
                .onEach { event ->
                    if (event is SttEvent.Partial) _state.update { it.copy(heardText = event.text) }
                }
                .firstOrNull { it !is SttEvent.Partial }
                ?: SttEvent.Error(SttError.NO_SPEECH)
        } finally {
            meter.cancel()
            clearInputLevel()
        }
    }

    private fun clearInputLevel() {
        _state.update { it.copy(inputLevelDb = 0f, noiseWarning = false) }
    }

    private fun acceptTranscript(transcript: String) {
        // The previous answer's card fields go in the same update as the new transcript: the UI
        // adopts whatever is set when the transcript lands, and respondTo only resets them later
        // (after awaitReady), so a stale "Sahi!" would otherwise be stamped onto the new question.
        _state.update {
            it.copy(
                heardText = transcript,
                sources = emptyList(),
                sourceKind = SourceKind.NONE,
                answerDone = false,
                lastVerdict = null,
            )
        }
        // What a learner said reaches logcat only on debug builds (docs/REVAMP_SPEC.md §0.5).
        // The viva name is never logged, not even in debug builds (PM ruling V-11).
        val namingStep = (pending as? PendingQuestion.Intake)?.intake?.step == IntakeStep.NAME
        if (logTranscripts && !namingStep) {
            logger.smoke("heard text=\"$transcript\"")
        } else {
            logger.smoke("heard chars=${transcript.length}")
        }
        heardAt = clock()
        firstAudioDue = true
        eosAt = 0L
        thermalStatus()?.let { logger.smoke("device.thermal status=$it") }
    }

    // ---------------------------------------------------------------------------------------
    // Responding
    // ---------------------------------------------------------------------------------------

    /**
     * Every learner question logs its relation to the session chain once (docs/REVAMP_SPEC.md
     * §0.8.4): the answering paths decide it; anything else (a check reply, a viva answer, small
     * talk, a fallback) is `none`.
     */
    private suspend fun respondTo(transcript: String) {
        val turn = currentCoroutineContext()[Job]
        relationTurn = turn
        turnRelation = null
        try {
            respondToQuestion(transcript)
        } finally {
            if (relationTurn === turn && turnRelation == null) settleRelation(ChainRelation.NONE)
        }
    }

    private suspend fun respondToQuestion(transcript: String) {
        awaitReady()
        setVoiceState(VoiceState.THINKING)
        clearSources()
        resetAnswerState()

        // A viva intake step: the words answer it, unless they ask for a new viva (§00.4.1),
        // cancel it, or are a real question, which ends the intake and is answered below.
        val intake = (pending as? PendingQuestion.Intake)?.intake
        if (intake != null && !IntentRouter.isVivaTrigger(transcript)) {
            val step = intake.step
            val outcome = intake.onVoice(transcript)
            logger.smoke("viva.intake.answer step=${step.marker} via=voice ok=${outcome !is VivaIntake.Outcome.Retry}")
            if (outcome !is VivaIntake.Outcome.NewQuestion) {
                logIntent(VoiceIntent.VIVA_ANSWER, null)
                continueIntake(intake, outcome)
                return
            }
            logger.smoke("viva.cancel reason=${VivaCancel.NEW_QUESTION.marker}")
            pending = null
        }

        // A guided lesson: checkpoint words, a doubt, or words that interrupted a part (§6).
        val run = lesson
        if (run != null && !IntentRouter.isVivaTrigger(transcript) &&
            (pending is PendingQuestion.Lesson || run.phase == LessonPhase.PART || run.phase == LessonPhase.PAUSED)
        ) {
            pending = null
            logIntent(VoiceIntent.GENERAL, null)
            onLessonWords(run, transcript)
            return
        }
        if (LessonCues.isLessonRequest(transcript) && _state.value.knowledgeReady) {
            dropPendingQuestion()
            beginLesson(transcript, source = "voice")
            return
        }

        // A viva answer is not looked up as a topic, unless it reads like a new request.
        val answersViva = pending is PendingQuestion.Viva && !IntentRouter.mayAbandonViva(transcript)
        val topic = if (answersViva) null else curriculum.findTopic(transcript)

        // Read again after the lookup: a mode switch may have cleared it.
        val vivaSession = (pending as? PendingQuestion.Viva)?.session
            ?.takeUnless { IntentRouter.abandonsViva(transcript, topic) }

        val intent = IntentRouter.route(
            transcript = transcript,
            mode = _state.value.mode,
            topic = topic,
            vivaQuestionPending = vivaSession != null,
        )
        when {
            intent == VoiceIntent.VIVA_ANSWER && vivaSession != null -> {
                logIntent(intent, vivaSession.topicId)
                answerViva(vivaSession, transcript)
            }

            intent == VoiceIntent.VIVA_START -> {
                logIntent(intent, topic?.id)
                dropPendingQuestion()
                beginIntake(requested = topic, request = transcript)
            }

            intent == VoiceIntent.DOUBT && topic != null -> {
                logIntent(intent, topic.id)
                dropPendingQuestion()
                explain(topic, transcript)
            }

            intent == VoiceIntent.TEACHER_PREP && topic != null -> {
                logIntent(intent, topic.id)
                dropPendingQuestion()
                teach(topic, transcript)
            }

            // The router judged that the utterance names no curated topic, whatever the lookup
            // matched. Version 1 stopped here; version 2 looks in the NCERT pack first.
            else -> {
                dropPendingQuestion()
                answerUncurated(transcript)
            }
        }
    }

    /** The answer-card state of the previous turn no longer applies. */
    private fun resetAnswerState() {
        onCompletion.clear()
        val current = _state.value
        if (current.sourceKind != SourceKind.NONE || current.answerDone || current.lastVerdict != null) {
            _state.update { it.copy(sourceKind = SourceKind.NONE, answerDone = false, lastVerdict = null) }
        }
    }

    // ---------------------------------------------------------------------------------------
    // The session chain (docs/REVAMP_SPEC.md §0.6)
    // ---------------------------------------------------------------------------------------

    /**
     * Fixes this turn's relation (once), logs `chain.relation` and, when the answer continues a
     * labelled thread, tells the cards with [LearningEvent.ChainLinked]. Returns the relation.
     */
    private fun settleRelation(relation: ChainRelation): ChainRelation {
        turnRelation?.let { return it }
        turnRelation = relation
        val label = chain.thread?.label?.takeIf { relation.linked }
        logger.smoke("chain.relation kind=${relation.marker} thread=\"${label?.replace('"', '\'') ?: "none"}\"")
        if (label != null) emit(LearningEvent.ChainLinked(label))
        return relation
    }

    /** The chain context of a generated answer, logged as `chain.context turns= chars=`. */
    private fun chainContext(relation: ChainRelation): ChainContext? {
        val context = chain.contextFor(relation)
        val block = PromptBuilder.chainBlock(context)
        logger.smoke("chain.context turns=${block?.turns ?: 0} chars=${block?.chars ?: 0}")
        return context.takeIf { block != null }
    }

    /** What a passage-backed answer calls its thread: the chapter title, or nothing. */
    private fun labelOf(passages: List<Passage>): String? = passages.firstOrNull()?.chapterTitle?.trim()?.ifEmpty { null }

    private fun setSourceKind(kind: SourceKind) {
        if (_state.value.sourceKind != kind) _state.update { it.copy(sourceKind = kind) }
    }

    private fun setVerdict(correct: Boolean) {
        _state.update { it.copy(lastVerdict = if (correct) Verdict.SAHI else Verdict.GALAT) }
    }

    private fun emit(event: LearningEvent) {
        _learningEvents.tryEmit(event)
        logger.d(TAG, "learning.event ${event::class.simpleName}")
    }

    private fun topicKeyOf(passages: List<Passage>): String? =
        passages.firstOrNull()?.let { "${it.book}:${it.chapter}" }

    private fun dropPendingQuestion() {
        pending = null
        dropFinishedViva()
    }

    private fun logIntent(intent: VoiceIntent, topicId: String?) {
        logger.smoke("intent=${intent.name} topic=${topicId ?: "none"}")
    }

    /**
     * Student doubt on a curated topic: stream the explanation. A real model answers from the
     * curated explanation plus the best NCERT passages; without one the engine speaks the curated
     * explanation, as in version 1. Nothing is asked back (docs/REVAMP_SPEC.md §00.3): the curated
     * Socratic question stays in the seed data, unused.
     */
    private suspend fun explain(topic: Topic, transcript: String) {
        activeTopic = topic
        activeKnowledge = null
        val relation = settleRelation(chain.refine(chain.relate(transcript), topic.id))
        val language = _state.value.language
        val spoken = if (generativeNow()) {
            val passages = retrieve(transcript)
            streamGenerated(
                prompt = PromptBuilder.groundedAnswerParts(
                    question = transcript,
                    language = language,
                    groundedText = topic.hinglishExplanation,
                    passages = passages,
                    topic = topic,
                    chain = chainContext(relation),
                ),
                curatedText = topic.hinglishExplanation,
                sources = citations(passages),
                sourceTagged = passages.isNotEmpty(),
                passageTexts = passages.map { it.text },
                question = transcript,
                kind = "grounded",
                dropTrailingQuestion = true,
            ).text
        } else {
            // No model: the offline engine reads the curated explanation, which is reviewed
            // content, not model output, so nothing is held back.
            streamGenerated(
                prompt = PromptParts("", PromptBuilder.doubt(topic, transcript, language)),
                curatedText = topic.hinglishExplanation,
                kind = "grounded",
            ).text
        }
        chain.record(
            transcript, spoken, SourceKind.CURATED, relation, label = topic.title, chapterKey = topic.id,
            grade = gradesOf(topic)?.last, subject = topic.subject,
        )
        setSourceKind(SourceKind.CURATED)
        finishResponse()
    }

    /**
     * Teacher mode on a curated topic. A real model writes the classroom analogy the teacher
     * asked for, grounded on the curated one; without a model the curated analogy with its
     * classroom questions is spoken verbatim.
     */
    private suspend fun teach(topic: Topic, transcript: String) {
        activeTopic = topic
        activeKnowledge = null
        val relation = settleRelation(chain.refine(chain.relate(transcript), topic.id))
        val spoken = if (generativeNow()) {
            val passages = retrieve(transcript)
            streamGenerated(
                prompt = PromptBuilder.teacherAnalogyParts(
                    request = transcript,
                    language = _state.value.language,
                    groundedText = topic.teacherAnalogy,
                    passages = passages,
                    topic = topic,
                    chain = chainContext(relation),
                ),
                curatedText = topic.teacherAnalogy,
                maxTokens = PromptBuilder.MAX_LONG_TOKENS,
                sources = citations(passages),
                onSpeaking = { logger.smoke("teacher.analogy topic=${topic.id}") },
                kind = "teacher",
            ).text
        } else {
            beginResponse()
            speakCurated(topic.teacherAnalogy)
            logger.smoke("teacher.analogy topic=${topic.id}")
            topic.teacherAnalogy
        }
        chain.record(
            transcript, spoken, SourceKind.CURATED, relation, label = topic.title, chapterKey = topic.id,
            grade = gradesOf(topic)?.last, subject = topic.subject,
        )
        setSourceKind(SourceKind.CURATED)
        finishResponse()
    }

    // ---------------------------------------------------------------------------------------
    // Questions beyond the curated topics (docs/KRD.md §10.3)
    // ---------------------------------------------------------------------------------------

    /**
     * The utterance names none of the curated topics. In order: a request that names nothing at
     * all gets the clarifying question; otherwise the NCERT pack is searched, with one keyword
     * rewrite by the model when a non-English question finds nothing; then the question is
     * answered from the passages, or by the model from its own knowledge, or declined.
     */
    private suspend fun answerUncurated(transcript: String) {
        if (IntentRouter.isVagueRequest(transcript)) {
            logIntent(VoiceIntent.VAGUE, null)
            speakFallback(FallbackKind.VAGUE)
            return
        }
        // A plain sum is answered exactly; a 2B model gets them wrong (docs/KRD.md §11.2).
        val sum = Arithmetic.parse(transcript)
        val exact = sum?.let { Arithmetic.answer(it, _state.value.language) }
        if (sum != null && exact != null) {
            logIntent(VoiceIntent.GENERAL, null)
            logger.smoke("calc a=${sum.a} op=${sum.op.name} b=${sum.b} result=${sum.result}")
            beginResponse()
            speakCurated(exact)
            // A chain turn, but the calculator never starts or changes a thread (§0.6.2).
            chain.record(transcript, exact, SourceKind.NONE, ChainRelation.NONE, joinsThread = false)
            finishResponse()
            return
        }
        // Live information is said plainly to be unavailable, never guessed by the model.
        // Without a model the version 1 out-of-syllabus line below still answers it.
        if (IntentRouter.asksLiveInformation(transcript) && generativeNow()) {
            logIntent(VoiceIntent.GENERAL, null)
            speakFallback(FallbackKind.LIVE)
            return
        }
        // Small talk goes straight to the model: a textbook search would find a stray chapter.
        if (IntentRouter.isSmallTalk(transcript) && generativeNow()) {
            logIntent(VoiceIntent.GENERAL, null)
            answerGeneral(transcript, ChainRelation.NONE, chainTurn = false)
            return
        }
        // Today's score or the weather is in no textbook: do not let a stray match answer it.
        // A follow-up ("aur iski unit?") is searched with the thread it continues (§0.6.2).
        val related = chain.relate(transcript)
        val searchText = if (related == ChainRelation.FOLLOW_UP) chain.searchTextFor(transcript) else transcript
        val searchable = _state.value.knowledgeReady &&
            IntentRouter.mentionsSubject(searchText) &&
            !IntentRouter.asksLiveInformation(transcript)
        var passages: List<Passage> = if (searchable) retrieve(searchText, gradeFrom = searchText) else emptyList()
        var generative = generativeNow()
        if (searchable && generative && passages.isEmpty() && IntentRouter.needsKeywordRewrite(transcript)) {
            val keywords = rewriteAsKeywords(transcript)
            if (keywords.isNotEmpty()) passages = retrieve(keywords, gradeFrom = transcript)
            generative = isGenerative()
        }

        val context = if (passages.isEmpty()) null else KnowledgeContext(passages)
        // Landing on the thread's chapter makes it the same thread (decided before the prompt).
        val relation = chain.refine(related, topicKeyOf(passages))
        // A5 (PM ruling V-4): a precomputed NCERT answer, when the question matches one exactly
        // enough and the retrieval agrees on the chapter. Teacher mode keeps its own path.
        if (context != null && _state.value.mode == AppMode.STUDENT && answerCacheOn()) {
            if (speakCachedAnswer(transcript, context, settleRelation(relation))) return
        }
        val intent = IntentRouter.routeUncurated(
            transcript = transcript,
            mode = _state.value.mode,
            hasPassages = context != null,
            generative = generative,
        )
        when {
            intent == VoiceIntent.TEACHER_PREP && context != null -> {
                logIntent(intent, NCERT_TOPIC_ID)
                teachFromPassages(transcript, context, settleRelation(relation))
            }

            intent == VoiceIntent.DOUBT && context != null && generative -> {
                logIntent(intent, NCERT_TOPIC_ID)
                answerFromPassages(transcript, context, settleRelation(relation))
            }

            intent == VoiceIntent.DOUBT && context != null && context.extract.isNotEmpty() -> {
                logIntent(intent, NCERT_TOPIC_ID)
                speakExtract(transcript, context, settleRelation(relation))
            }

            intent == VoiceIntent.GENERAL -> {
                logIntent(intent, null)
                answerGeneral(transcript, settleRelation(related))
            }

            intent == VoiceIntent.VAGUE || IntentRouter.isExplainRequest(transcript) -> {
                logIntent(VoiceIntent.VAGUE, null)
                speakFallback(FallbackKind.VAGUE)
            }

            else -> {
                logIntent(VoiceIntent.OUT_OF_SYLLABUS, null)
                speakFallback(FallbackKind.OUT_OF_SYLLABUS)
            }
        }
    }

    /**
     * Search the NCERT pack. Skipped, marker and all, when no pack is installed.
     *
     * @param gradeFrom the learner's own words, for the class number, when [query] is a rewrite.
     */
    private suspend fun retrieve(query: String, gradeFrom: String = query): List<Passage> {
        if (!_state.value.knowledgeReady) return emptyList()
        // Only a class the learner named is used, whichever detector finds it: nothing about the
        // learner is kept between questions any more (docs/REVAMP_SPEC.md §0.3).
        val named = IntentRouter.gradeHint(gradeFrom) ?: GradeParser.parse(gradeFrom)
        // Inside a guided lesson a doubt is searched in the lesson's class (LESSON_SPEC §6.1).
        val grade = named ?: lesson?.plan?.ref?.grade
        val gradeSource = if (named != null) "question" else if (grade != null) "lesson" else "none"
        if (grade != null) sessionGrade = grade
        val startedAt = clock()
        val passages: List<Passage> = try {
            knowledge.search(query, grade, PromptBuilder.MAX_PASSAGES)
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            logger.w(TAG, "The knowledge search failed", t)
            emptyList()
        }
        val top = passages.firstOrNull()?.citation?.replace('"', '\'') ?: "none"
        // Fields go after top="…", so the smoke and eval regexes still match.
        logger.smoke(
            "rag.search hits=${passages.size} top=\"$top\" grade=${grade ?: "none"} gradeSource=$gradeSource " +
                "ms=${clock() - startedAt}",
        )
        return passages
    }

    /**
     * One short model call that turns a Hindi, Tamil or Hinglish question into English textbook
     * keywords for a second search. Returns the keywords, or an empty string.
     */
    private suspend fun rewriteAsKeywords(question: String): String {
        val startedAt = clock()
        val reply = generateSilently(PromptBuilder.keywordRewrite(question), PromptBuilder.MAX_KEYWORD_TOKENS, kind = "keywords")
        // A model retired in the middle of this call answers with a fallback line, not keywords.
        if (!isGenerative()) return ""
        val terms = reply.lowercase(Locale.ROOT)
            .split(NON_KEYWORD_CHARS)
            .filter { it.length >= MIN_REWRITE_TERM_LENGTH && it !in REWRITE_LABEL_WORDS }
            .distinct()
            .take(MAX_REWRITE_TERMS)
            .joinToString(" ")
        logger.smoke("keywords.rewrite terms=\"$terms\" ms=${clock() - startedAt}")
        return terms
    }

    /**
     * A real model answers from the passages, and asks nothing back (docs/REVAMP_SPEC.md §00.3):
     * the mic returns to IDLE and the next question is answered at full speed, with no judge.
     */
    private suspend fun answerFromPassages(transcript: String, context: KnowledgeContext, relation: ChainRelation) {
        activeTopic = null
        activeKnowledge = context
        val language = _state.value.language
        val answer = streamGenerated(
            prompt = PromptBuilder.groundedAnswerParts(
                question = transcript,
                language = language,
                groundedText = context.extract,
                passages = context.passages,
                chain = chainContext(relation),
            ),
            curatedText = context.extract.ifEmpty { Phrases.outOfSyllabus(language) },
            sources = context.sources,
            sourceTagged = true,
            passageTexts = context.passages.map { it.text },
            question = transcript,
            kind = "grounded",
            dropTrailingQuestion = true,
        )
        // Passages the model judged unrelated must not steer a viva or a follow-up either.
        if (answer.fromModel && !answer.usedContext) activeKnowledge = null
        // A curated stand-in for the model is the passage extract, which is the book too.
        val usedBook = !answer.fromModel || answer.usedContext
        setSourceKind(if (usedBook) SourceKind.NCERT else SourceKind.KHUD)
        chain.record(
            question = transcript,
            answer = answer.text,
            sourceKind = if (usedBook) SourceKind.NCERT else SourceKind.KHUD,
            relation = relation,
            label = if (usedBook) labelOf(context.passages) else null,
            chapterKey = if (usedBook) topicKeyOf(context.passages) else null,
            grade = if (usedBook) context.passages.first().grade else null,
            subject = if (usedBook) context.passages.first().subject else null,
        )
        finishResponse()
    }

    /** A5 is on for this language: English after its gate (V-4); others only with the debug flag. */
    private fun answerCacheOn(): Boolean =
        VoiceFlags.answerCache || (VoiceFlags.answerCacheEnglish && _state.value.language == AppLanguage.ENGLISH)

    /** Speaks a matching cached answer with its NCERT source chip; false when there is none. */
    private suspend fun speakCachedAnswer(transcript: String, context: KnowledgeContext, relation: ChainRelation): Boolean {
        val startedAt = clock()
        val key = AnswerCacheMatcher.keyOf(transcript)
        val candidates = try {
            chapters.cachedAnswers(key)
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            emptyList()
        }
        val match = AnswerCacheMatcher.match(transcript, candidates, context.passages.first())
        if (match == null) {
            logger.smoke("answer.cache hit=0 candidates=${candidates.size} ms=${clock() - startedAt}")
            return false
        }
        val cached = match.answer
        logger.smoke(
            "answer.cache hit=1 id=${cached.id} kind=${cached.kind} score=${String.format(Locale.ROOT, "%.2f", match.score)} " +
                "ms=${clock() - startedAt}",
        )
        logIntent(VoiceIntent.DOUBT, NCERT_TOPIC_ID)
        activeTopic = null
        activeKnowledge = context
        beginResponse(listOf(cached.citation))
        speakCurated(cached.answer)
        setSourceKind(SourceKind.NCERT)
        chain.record(
            transcript, cached.answer, SourceKind.NCERT, relation, labelOf(context.passages), topicKeyOf(context.passages),
            grade = cached.grade, subject = cached.subject,
        )
        finishResponse()
        return true
    }

    /** No model: the opening sentences of the best passage, spoken as they stand. */
    private suspend fun speakExtract(transcript: String, context: KnowledgeContext, relation: ChainRelation) {
        activeTopic = null
        activeKnowledge = context
        beginResponse(context.sources)
        speakCurated(context.extract)
        logger.smoke("rag.extract chars=${context.extract.length}")
        setSourceKind(SourceKind.NCERT)
        chain.record(
            transcript, context.extract, SourceKind.NCERT, relation, labelOf(context.passages), topicKeyOf(context.passages),
            grade = context.passages.first().grade, subject = context.passages.first().subject,
        )
        finishResponse()
    }

    /**
     * Nothing in the pack: a real model answers briefly from what it knows, and asks nothing.
     * Small talk passes [chainTurn] = false: it is answered but is not part of the chain.
     */
    private suspend fun answerGeneral(transcript: String, relation: ChainRelation, chainTurn: Boolean = true) {
        val language = _state.value.language
        val answer = streamGenerated(
            prompt = PromptBuilder.generalAnswerParts(transcript, language, chainContext(relation)),
            curatedText = Phrases.outOfSyllabus(language),
            kind = "general",
            dropTrailingQuestion = true,
        )
        if (answer.fromModel) {
            if (chainTurn) chain.record(transcript, answer.text, SourceKind.KHUD, relation)
            setSourceKind(SourceKind.KHUD)
        }
        finishResponse()
    }

    /** Teacher mode on a topic that is in the NCERT pack but not among the curated ones. */
    private suspend fun teachFromPassages(transcript: String, context: KnowledgeContext, relation: ChainRelation) {
        activeTopic = null
        activeKnowledge = context
        val language = _state.value.language
        val answer = streamGenerated(
            prompt = PromptBuilder.teacherAnalogyParts(
                request = transcript,
                language = language,
                groundedText = context.extract,
                passages = context.passages,
                chain = chainContext(relation),
            ),
            curatedText = context.extract.ifEmpty { Phrases.outOfSyllabus(language) },
            maxTokens = PromptBuilder.MAX_LONG_TOKENS,
            sources = context.sources,
            onSpeaking = { logger.smoke("teacher.analogy topic=$NCERT_TOPIC_ID") },
            kind = "teacher",
        )
        chain.record(
            transcript, answer.text, SourceKind.NCERT, relation, labelOf(context.passages), topicKeyOf(context.passages),
            grade = context.passages.first().grade, subject = context.passages.first().subject,
        )
        setSourceKind(SourceKind.NCERT)
        finishResponse()
    }

    // ---------------------------------------------------------------------------------------
    // Viva (docs/REVAMP_SPEC.md §00.4)
    // ---------------------------------------------------------------------------------------

    /** The pack's chapters, read once per process (§00.4.4). Empty without a pack. */
    private suspend fun chapterList(): List<ChapterRef> {
        chapterList?.let { return it }
        val list = try {
            chapters.chapters()
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            logger.w(TAG, "The chapter list could not be read", t)
            emptyList()
        }
        if (list.isNotEmpty()) chapterList = list
        return list
    }

    /**
     * "Viva lo", the Viva chip or the Viva button (§00.4.1). With the NCERT pack the intake runs:
     * name, class, subject, chapter, each skipped when already known. Without a pack there is
     * nothing to list, and the curated viva of version 1 runs on [requested], the active topic or
     * a random one.
     *
     * @param request the learner's words, when a spoken request may name a chapter.
     */
    private suspend fun beginIntake(requested: Topic?, request: String?) {
        val list = chapterList()
        if (list.isEmpty()) {
            beginViva(requested)
            return
        }
        val requestedChapter = chapterOfRequest(requested, request, list)
        val offer = if (requestedChapter == null) knownChapterOffer(list) else null
        val last = lastVivaChapter
        val intake = VivaIntake(
            chapters = list,
            language = _state.value.language,
            teacher = _state.value.mode == AppMode.TEACHER,
            micAvailable = !_state.value.micPermissionDenied,
            knownName = vivaName,
            offerChapter = offer?.takeUnless { it == last },
            knownGrade = last?.grade ?: sessionGrade,
            knownSubject = last?.subject,
            nameAnswered = vivaNameAsked,
        )
        if (requestedChapter != null) intake.fillFromRequest(requestedChapter)
        val source = if (requestedChapter != null) "request" else null
        continueIntake(intake, intake.start(), source)
    }

    /**
     * Acts on what one answer did to the intake: ask the next step, say why the answer did not
     * fit, leave, or run the viva on the chosen chapter.
     */
    private suspend fun continueIntake(intake: VivaIntake, outcome: VivaIntake.Outcome, source: String? = null) {
        val language = _state.value.language
        intake.name?.let { vivaName = it }
        if (intake.nameDone) vivaNameAsked = true
        when (outcome) {
            is VivaIntake.Outcome.Next -> askIntakeStep(intake, outcome.step, source ?: outcome.source, prefix = null)
            is VivaIntake.Outcome.Retry -> {
                val message = outcome.message
                askIntakeStep(intake, intake.step, "ask", prefix = message, repeatPrompt = message == null)
            }
            is VivaIntake.Outcome.Cancel -> leaveViva(outcome.reason, speak = true)
            VivaIntake.Outcome.NewQuestion -> {
                // Handled by respondToQuestion; a tap never gets here.
                pending = null
                settle()
            }
            is VivaIntake.Outcome.Done -> {
                if (source == "request") logger.smoke("viva.intake step=${IntakeStep.CHAPTER.marker} source=request")
                pending = null
                if (intakeForLesson) {
                    intakeForLesson = false
                    runLesson(outcome.chapter, source = "intake")
                } else {
                    runChapterViva(outcome.chapter, language)
                }
            }
        }
    }

    /** Speak a step's prompt (or [prefix] first), show its card, and wait for a tap or an answer. */
    private suspend fun askIntakeStep(
        intake: VivaIntake,
        step: IntakeStep,
        source: String,
        prefix: String?,
        repeatPrompt: Boolean = true,
    ) {
        pending = PendingQuestion.Intake(intake)
        // The card changes with the step even when the pending value is the same object.
        publishIntake()
        logger.smoke("viva.intake step=${step.marker} source=$source")
        beginResponse()
        val prompt = intake.promptFor(step)
        when {
            prefix != null && prefix != prompt -> speakCurated(prefix)
            else -> if (repeatPrompt) speakCurated(prompt)
        }
        finishResponse(remember = false)
    }

    private fun publishIntake() {
        val ui = (pending as? PendingQuestion.Intake)?.intake?.ui()
        if (_state.value.vivaIntake != ui) _state.update { it.copy(vivaIntake = ui) }
    }

    /** Leave the intake or the viva: `viva.cancel`, a short line, IDLE. */
    private suspend fun leaveViva(reason: VivaCancel, speak: Boolean) {
        logger.smoke("viva.cancel reason=${reason.marker}")
        pending = null
        _state.update { it.copy(viva = null) }
        if (speak) {
            beginResponse()
            speakCurated(Phrases.vivaCancelled(_state.value.language))
            finishResponse(remember = false)
        } else {
            settle()
        }
    }

    /**
     * A viva request that names something ("Ohm's law ka viva lo", "Class 10 Electricity ka
     * quiz", §00.4.1): its chapter, found through the curated topic or a pack search, or null.
     */
    private suspend fun chapterOfRequest(requested: Topic?, request: String?, list: List<ChapterRef>): ChapterRef? {
        if (requested != null) return chapterOfTopic(requested, list)
        val words = request?.let { IntentRouter.normalize(it) }.orEmpty()
        val rest = words.split(' ').filter { it.isNotEmpty() && it !in VIVA_REQUEST_WORDS }
        if (rest.isEmpty() || !IntentRouter.mentionsSubject(rest.joinToString(" "))) return null
        if (!_state.value.knowledgeReady) return null
        val passages = searchQuietly(rest.joinToString(" "), IntentRouter.gradeHint(words) ?: GradeParser.parse(words))
        return passages.firstOrNull()?.let { refOf(it, list) }
    }

    /** The chapter of the session thread, for the offer after the name (§00.4.2). */
    private suspend fun knownChapterOffer(list: List<ChapterRef>): ChapterRef? {
        val hint = chain.knownChapter() ?: return null
        if (hint.book != null && hint.chapter != null) {
            return list.firstOrNull {
                it.book == hint.book && it.chapter == hint.chapter &&
                    (hint.grade == null || it.grade == hint.grade) && (hint.subject == null || it.subject == hint.subject)
            }
        }
        val topic = hint.curatedTopicId?.let { id ->
            try {
                curriculum.getTopic(id)
            } catch (t: Throwable) {
                currentCoroutineContext().ensureActive()
                null
            }
        } ?: return null
        return chapterOfTopic(topic, list)
    }

    /**
     * A curated topic's chapter (§00.4.2): the chapter of its classes and subject whose title its
     * keywords cover best ("Ohm's Law" → Class 10 Science, Electricity), else the best search hit
     * within its classes. A keyword search alone ranks Class 12 Physics first for "Ohm's Law".
     */
    private suspend fun chapterOfTopic(topic: Topic, list: List<ChapterRef>): ChapterRef? {
        val range = gradesOf(topic)
        val subjectWord = topic.subject.lowercase(Locale.ROOT)
        val inScope = list.filter { ref ->
            (range == null || ref.grade in range) && ref.subject.lowercase(Locale.ROOT).startsWith(subjectWord)
        }
        val keys = SessionChain.keysOf("${topic.title} ${topic.keywords}")
        val best = inScope.map { ref ->
            val title = SessionChain.keysOf(ref.realTitle.orEmpty())
            val hits = title.count { word -> keys.any { it == word || (minOf(it.length, word.length) >= 5 && (it.startsWith(word) || word.startsWith(it))) } }
            ref to if (title.isEmpty()) 0.0 else hits.toDouble() / title.size
            // At least half of the chapter title's words: "current" alone is not "Magnetic
            // Effects of Electric Current".
        }.filter { it.second >= MIN_TITLE_SHARE }.maxWithOrNull(compareBy({ it.second }, { it.first.grade }))
        if (best != null) return best.first
        if (!_state.value.knowledgeReady) return null
        val passages = searchQuietly(topic.title, range?.last)
        // Outside the topic's classes it is not the topic's chapter: then no offer at all.
        val inRange = passages.firstOrNull { range == null || it.grade in range }
        return inRange?.let { refOf(it, list) }
    }

    private suspend fun searchQuietly(query: String, grade: Int?): List<Passage> = try {
        knowledge.search(query, grade, PromptBuilder.MAX_PASSAGES)
    } catch (t: Throwable) {
        currentCoroutineContext().ensureActive()
        logger.w(TAG, "The knowledge search failed", t)
        emptyList()
    }

    /** A curated topic's classes: "9-10", "9/10" or "8" (the seed's formats). */
    private fun gradesOf(topic: Topic): IntRange? {
        val numbers = Regex("\\d+").findAll(topic.grade).mapNotNull { it.value.toIntOrNull() }.toList()
        if (numbers.isEmpty()) return null
        return numbers.min()..numbers.max()
    }

    private fun refOf(passage: Passage, list: List<ChapterRef>): ChapterRef? = list.firstOrNull {
        it.grade == passage.grade && it.subject == passage.subject && it.book == passage.book && it.chapter == passage.chapter
    }

    /**
     * The viva on a chosen chapter (§00.4.5): 5 questions written by the model from one
     * chapter-digest passage, question 1 asked as soon as its line is written. Fewer than 3: one
     * retry from other parts of the chapter, then a curated topic of the same class and subject,
     * else the chapter list again. Without a model only a matching curated topic can run.
     * Teachers get the questions and answers as a list, and are not examined.
     */
    private suspend fun runChapterViva(ref: ChapterRef, language: AppLanguage) {
        logger.smoke(
            "viva.chapter grade=${ref.grade} subject=\"${ref.subject.replace('"', '\'')}\" " +
                "book=\"${ref.book.replace('"', '\'')}\" chapter=${ref.chapter} chunks=${ref.chunks}",
        )
        lastVivaChapter = ref
        activeTopic = null
        activeKnowledge = null
        val teacher = _state.value.mode == AppMode.TEACHER
        // docs/VIVA_SPEC.md §4.2: precomputed NCERT items, no model call before question 1.
        val packItems = hasPackItems()
        if (packItems) {
            val startedAt = clock()
            val items = try {
                chapters.vivaItems(ref)
            } catch (t: Throwable) {
                currentCoroutineContext().ensureActive()
                logger.w(TAG, "The viva items could not be read", t)
                emptyList()
            }
            val usable = items.filter(VivaItem::usable)
            logger.smoke(
                "viva.items chapter=${ref.grade}|${ref.subject}|${ref.book}|${ref.chapter} n=${items.size} " +
                    "usable=${usable.size} ms=${clock() - startedAt}",
            )
            if (usable.isNotEmpty()) {
                if (teacher) teacherItemList(ref, usable, language) else runItemViva(ref, usable, language)
                return
            }
            // No items in this chapter: said honestly, then the chapter list again (§5.4).
            logger.smoke("viva.fallback reason=no_items n=0")
            val list = chapterList()
            val intake = VivaIntake(
                list, language, teacher, !_state.value.micPermissionDenied, vivaName, null, ref.grade, ref.subject,
                nameAnswered = true,
            )
            intake.start()
            askIntakeStep(intake, IntakeStep.CHAPTER, "ask", prefix = VivaLines.noItems(language))
            return
        }
        if (!generativeNow()) {
            val curated = curatedTopicFor(ref)
            if (curated != null && !teacher) {
                beginViva(curated)
            } else {
                beginResponse()
                speakCurated(Phrases.vivaNeedsModel(language))
                logger.smoke("viva.generated n=0 ms=0 first_ms=0")
                finishResponse(remember = false)
            }
            return
        }
        val chunks = try {
            chapters.chapterPassages(ref)
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            logger.w(TAG, "The chapter text could not be read", t)
            emptyList()
        }
        val sources = listOf(ref.citation)
        val session = VivaSession(
            topicId = NCERT_TOPIC_ID,
            title = ref.realTitle ?: ref.spokenName,
            questions = ArrayList(),
            generated = true,
            sources = sources,
            topicKey = "${ref.book}:${ref.chapter}",
        )
        val name = if (teacher) null else vivaName
        beginResponse(sources)
        speakCurated(Phrases.vivaGenerating(language, name, ref.spokenName, PromptBuilder.VIVA_QUESTIONS))
        logger.smoke("viva.start topic=$NCERT_TOPIC_ID")
        val startedAt = clock()
        var firstAt = 0L
        val pairs = ArrayList<VivaPair>()
        for (attempt in 0..1) {
            val digest = ChapterDigest.build(ref, chunks, attempt) ?: break
            val written = streamVivaQuestions(digest, language, PromptBuilder.VIVA_QUESTIONS - pairs.size) { pair ->
                if (pairs.none { it.question.equals(pair.question, ignoreCase = true) }) {
                    pairs += pair
                    if (firstAt == 0L) firstAt = clock() - startedAt
                    if (!teacher && session.questions.isEmpty()) {
                        // Question 1 is asked while the rest are still being written (§00.4.5).
                        (session.questions as MutableList).add(vivaQuestionOf(pair))
                        askVivaQuestion(session, provisionalTotal = PromptBuilder.VIVA_QUESTIONS)
                    }
                }
            }
            if (!written || pairs.size >= MIN_VIVA_QUESTIONS) break
        }
        logger.smoke("viva.generated n=${pairs.size} ms=${clock() - startedAt} first_ms=$firstAt")
        // Debug builds only, like answer.text: tools/eval/run_viva_eval.py checks the grounding.
        if (logAnswers && pairs.isNotEmpty()) {
            val text = pairs.joinToString(" ## ") { "${it.question} || ${it.answer}" }.replace('"', '\'').replace('\n', ' ')
            logger.smoke("viva.pairs text=\"$text\"")
        }
        if (pairs.size < MIN_VIVA_QUESTIONS) {
            pending = null
            _state.update { it.copy(viva = null) }
            val curated = curatedTopicFor(ref)
            if (curated != null && !teacher) {
                beginViva(curated)
                return
            }
            // Back to the chapter list of the same class and subject.
            val list = chapterList()
            val intake = VivaIntake(
                list, language, teacher, !_state.value.micPermissionDenied, vivaName, null, ref.grade, ref.subject,
                nameAnswered = true,
            )
            intake.start()
            askIntakeStep(intake, IntakeStep.CHAPTER, "ask", prefix = Phrases.vivaNoQuestions(language))
            return
        }
        val chosen = pairs.take(PromptBuilder.VIVA_QUESTIONS)
        if (teacher) {
            // A teacher preparing a viva wants the questions, not to be examined (§00.4.5).
            speakCurated(Phrases.teacherList(language, chosen))
            logger.smoke("viva.teacher_list n=${chosen.size}")
            setSourceKind(SourceKind.NCERT)
            emit(LearningEvent.VivaReview(session.title, chosen))
            finishResponse()
            return
        }
        val questions = session.questions as MutableList
        questions.clear()
        questions.addAll(chosen.map(::vivaQuestionOf))
        publishVivaProgress(session)
        pending = PendingQuestion.Viva(session)
        finishResponse()
    }

    // ---------------------------------------------------------------------------------------
    // Guided lessons (docs/LESSON_SPEC.md, PM ruling V-1)
    // ---------------------------------------------------------------------------------------

    /** Resolves the chapter of a lesson request, else runs the intake (no name step). */
    private suspend fun beginLesson(request: String?, source: String) {
        val list = chapterList()
        if (list.isEmpty()) {
            beginResponse()
            speakCurated(LessonCues.notInPack(_state.value.language))
            finishResponse(remember = false)
            return
        }
        val ref = request?.let { lessonChapterOf(it, list) }
        if (ref != null) {
            logger.smoke("lesson.request source=$source resolved=full start=1")
            runLesson(ref, source)
            return
        }
        logger.smoke("lesson.request source=$source resolved=intake start=1")
        intakeForLesson = true
        val last = lastVivaChapter
        val intake = VivaIntake(
            chapters = list,
            language = _state.value.language,
            teacher = false,
            micAvailable = !_state.value.micPermissionDenied,
            knownName = vivaName,
            offerChapter = knownChapterOffer(list),
            knownGrade = last?.grade ?: sessionGrade,
            knownSubject = last?.subject,
            nameAnswered = true,
        )
        continueIntake(intake, intake.start(), null)
    }

    /**
     * The chapter a lesson request names (LESSON_SPEC §3.2): an option id, a chapter title in the
     * words (in the named class when there is one), or the chapter of the best passage.
     */
    private suspend fun lessonChapterOf(request: String, list: List<ChapterRef>): ChapterRef? {
        if (request.startsWith("chapter:")) return list.firstOrNull { it.optionId == request.trim() }
        val words = IntentRouter.normalize(request)
        val said = words.split(' ').filter { it.isNotEmpty() }.toSet()
        val grade = IntentRouter.gradeHint(request) ?: GradeParser.parse(request)
        val byTitle = list.filter { grade == null || it.grade == grade }.mapNotNull { ref ->
            val title = IntentRouter.normalize(ref.realTitle ?: return@mapNotNull null)
                .split(' ').filter { it.length >= 3 && it !in TITLE_STOP }
            if (title.isEmpty() || !title.all { it in said }) null else ref to title.size
        }
        if (byTitle.isNotEmpty()) {
            val best = byTitle.maxOf { it.second }
            val top = byTitle.filter { it.second == best }.map { it.first }
            // Prefer the session's class, then the lower class (Class 10 before Class 12 Physics).
            return top.firstOrNull { it.grade == sessionGrade } ?: top.minByOrNull { it.grade }
        }
        val rest = said.filter { it !in VIVA_REQUEST_WORDS && it !in LESSON_REQUEST_WORDS }
        if (rest.isEmpty() || !_state.value.knowledgeReady) return null
        val passages = searchQuietly(rest.joinToString(" "), grade)
        return passages.firstOrNull()?.let { refOf(it, list) }
    }

    /** Loads the plan, speaks the outline and teaches part 1 straight away (§4, §5). */
    private suspend fun runLesson(ref: ChapterRef, source: String) {
        val language = _state.value.language
        val startedAt = clock()
        val plan = try {
            chapters.lessonPlan(ref)
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            logger.w(TAG, "The lesson plan could not be read", t)
            null
        }
        if (plan == null || plan.parts.isEmpty()) {
            beginResponse()
            speakCurated(LessonCues.notInPack(language))
            finishResponse(remember = false)
            return
        }
        val parts = plan.parts.take(MAX_LESSON_PARTS)
        val trimmed = if (parts.size == plan.parts.size) plan else plan.copy(parts = parts)
        val model = lessonModelUsable()
        val scripts = parts.map { LessonScripts.choose(it, language, model) }
        val script = when {
            scripts.all { it == ScriptSource.AUTHORED } -> "pre"
            scripts.any { it == ScriptSource.GENERATED } -> "gen"
            else -> "ext"
        }
        logger.smoke(
            "lesson.plan chapter=${ref.grade}|${ref.subject}|${ref.book}|${ref.chapter} n=${parts.size} " +
                "groups=${trimmed.groups} source=pack script=$script engine=${if (model) "model" else "offline"} ms=${clock() - startedAt}",
        )
        endLessonQuietly("new_lesson")
        val run = LessonRun(trimmed, language)
        lesson = run
        activeTopic = null
        activeKnowledge = null
        lastVivaChapter = ref
        beginResponse(listOf(ref.citation))
        val outline = LessonCues.outline(language, ref.realTitle ?: ref.spokenName, parts.size, parts.first().title)
        run.phase = LessonPhase.PART
        run.chunksHeard = 0
        speakCurated(outline)
        setSourceKind(SourceKind.NCERT)
        playPart(run, fromChunk = 0, lead = false, outlineChunks = chunksOf(outline).size)
    }

    /** A GPU model: lesson parts without an authored script are generated (PM ruling V-1). */
    private suspend fun lessonModelUsable(): Boolean = generativeNow() && try {
        llm.acceleratedGeneration
    } catch (e: Exception) {
        false
    }

    /**
     * Teaches the current part from [fromChunk], then speaks the checkpoint and waits. A barge-in
     * cancels this turn; [LessonRun.resumeChunk] then says where to start again.
     */
    private suspend fun playPart(run: LessonRun, fromChunk: Int, lead: Boolean = true, outlineChunks: Int = 0) {
        val language = run.language
        val part = run.plan.parts[run.index]
        val k = run.index + 1
        val n = run.plan.parts.size
        run.phase = LessonPhase.PART
        // After the outline the count already runs (runLesson reset it before the outline).
        if (lead) run.chunksHeard = 0
        run.resumeBase = fromChunk
        run.resumePending = false
        lessonGapK = k
        pending = null
        publishLesson()
        val sources = listOf("${run.plan.ref.citation} · ${part.headingNo?.let { "$it " } ?: ""}${part.title}")
        if (lead) beginResponse(sources) else _state.update { it.copy(sources = sources) }
        val model = lessonModelUsable()
        val src = LessonScripts.choose(part, language, model)
        val leadText = if (lead && fromChunk == 0) LessonCues.partLead(language, k, part.title) else null
        run.leadChunks = (if (leadText != null) 1 else 0) + outlineChunks
        leadText?.let { speakCurated(it) }
        var text: String? = when (src) {
            ScriptSource.AUTHORED -> LessonScripts.stored(part, language)
            ScriptSource.EXTRACTIVE -> LessonScripts.extractive(part, language)
            ScriptSource.GENERATED -> run.texts[run.index]
        }
        if (src == ScriptSource.GENERATED) {
            logger.smoke("lesson.prefetch k=$k ready=${if (text != null) 1 else 0}")
        }
        val words: Int
        if (text != null) {
            val chunks = chunksOf(text)
            chunks.drop(fromChunk).forEach { speakCurated(it) }
            words = text.split(WHITESPACE).size
        } else {
            // Generated now, streamed behind the outline or the part title (§5.3).
            if (leadText == null && lead) speakCurated(LessonCues.bridge(language, part.title))
            val answer = streamGenerated(
                prompt = PromptBuilder.lessonSegment(part.title, sources.first(), part.digest, language, k, n),
                curatedText = LessonScripts.extractive(part, language),
                maxTokens = PromptBuilder.MAX_LESSON_TOKENS,
                sources = sources,
                kind = "lesson_segment",
                dropTrailingQuestion = true,
                metaFilter = true,
            )
            text = answer.text
            if (answer.fromModel) run.texts[run.index] = answer.text
            words = answer.text.split(WHITESPACE).size
        }
        logger.smoke("lesson.segment k=$k n=$n src=${src.marker} words=$words from=$fromChunk")
        prefetchNext(run)
        tts.awaitIdle()
        // Spoken to the end.
        run.done += k
        run.resumeChunk = 0
        if (k >= n) {
            finishLesson(run, reason = "done")
            return
        }
        run.phase = LessonPhase.CHECKPOINT
        publishLesson()
        speakCurated(LessonCues.checkpoint(language))
        pending = PendingQuestion.Lesson(run)
        lastResponse = text.orEmpty()
        finishResponse(remember = false)
    }

    /** The TTS chunks of [text], as the TTS chunker would cut them, so a resume can count them. */
    private fun chunksOf(text: String): List<String> = SentenceChunker().let { it.append(text) + it.flush() }

    /** Words heard at a checkpoint, after a part was interrupted, or while paused. */
    private suspend fun onLessonWords(run: LessonRun, transcript: String) {
        val choice = LessonCues.choiceOf(transcript)
        applyLessonChoice(run, choice, transcript, tappedAt = heardAt)
    }

    private suspend fun applyLessonChoice(run: LessonRun, choice: LessonCues.Choice, transcript: String, tappedAt: Long) {
        val language = run.language
        val k = run.index + 1
        val n = run.plan.parts.size
        val interrupted = run.resumePending
        logger.smoke("lesson.checkpoint k=$k choice=${choice.name.lowercase(Locale.ROOT)}")
        when (choice) {
            LessonCues.Choice.CONTINUE -> {
                lessonGapAt = tappedAt.takeIf { it > 0L } ?: clock()
                if (interrupted) {
                    logger.smoke("lesson.resume k=$k sentence=${run.resumeChunk}")
                    playPart(run, fromChunk = run.resumeChunk)
                } else if (run.index + 1 < n) {
                    run.index++
                    playPart(run, fromChunk = 0)
                } else {
                    finishLesson(run, reason = "done")
                }
            }
            LessonCues.Choice.DOUBT_INTENT -> {
                run.phase = LessonPhase.DOUBT
                publishLesson()
                beginResponse()
                speakCurated(LessonCues.askDoubt(language))
                pending = PendingQuestion.Lesson(run)
                finishResponse(remember = false)
            }
            LessonCues.Choice.STOP -> pauseLesson(run, speak = true)
            LessonCues.Choice.END -> finishLesson(run, reason = "user")
            LessonCues.Choice.REPEAT -> {
                logger.smoke("lesson.nav action=repeat to=$k")
                lessonGapAt = clock()
                playPart(run, fromChunk = 0)
            }
            LessonCues.Choice.SKIP -> {
                if (k !in run.done) run.skipped += k
                logger.smoke("lesson.nav action=skip to=${minOf(k + 1, n)}")
                if (run.index + 1 < n) {
                    run.index++
                    lessonGapAt = clock()
                    playPart(run, fromChunk = 0)
                } else {
                    finishLesson(run, reason = "done")
                }
            }
            LessonCues.Choice.BACK -> {
                run.index = (run.index - 1).coerceAtLeast(0)
                logger.smoke("lesson.nav action=back to=${run.index + 1}")
                lessonGapAt = clock()
                playPart(run, fromChunk = 0)
            }
            LessonCues.Choice.PROGRESS -> {
                logger.smoke("lesson.nav action=progress to=$k")
                beginResponse()
                speakCurated(LessonCues.progress(language, run.done.size, n))
                if (!interrupted) {
                    speakCurated(LessonCues.checkpoint(language))
                    run.phase = LessonPhase.CHECKPOINT
                    pending = PendingQuestion.Lesson(run)
                }
                finishResponse(remember = false)
            }
            LessonCues.Choice.QUESTION -> {
                // A doubt, answered from the book in the lesson's class, then the checkpoint (§6.1).
                cancelPrefetch()
                run.phase = LessonPhase.DOUBT
                publishLesson()
                lessonAfterAnswer = run
                val startedAt = clock()
                answerUncurated(transcript)
                val topRef = activeKnowledge?.passages?.firstOrNull()
                val ref = run.plan.ref
                val scope = when {
                    topRef == null -> "none"
                    topRef.grade == ref.grade && topRef.book == ref.book && topRef.chapter == ref.chapter -> "chapter"
                    else -> "other"
                }
                logger.smoke("lesson.doubt k=$k scope=$scope ms=${clock() - startedAt}")
            }
        }
    }

    private suspend fun pauseLesson(run: LessonRun, speak: Boolean) {
        run.phase = LessonPhase.PAUSED
        publishLesson()
        logger.smoke("lesson.pause k=${run.index + 1}")
        pending = null
        if (speak) {
            beginResponse()
            speakCurated(LessonCues.paused(run.language))
            finishResponse(remember = false)
        } else {
            clearInputLevel()
            settle()
        }
    }

    private suspend fun finishLesson(run: LessonRun, reason: String) {
        val language = run.language
        val n = run.plan.parts.size
        cancelPrefetch()
        logger.smoke("lesson.end reason=$reason covered=${run.done.size}/$n skipped=${run.skipped.size} checks=0/0")
        run.phase = LessonPhase.DONE
        publishLesson()
        lesson = null
        pending = null
        beginResponse(listOf(run.plan.ref.citation))
        if (reason == "done") {
            speakCurated(
                LessonCues.end(language, run.plan.ref.realTitle ?: run.plan.ref.spokenName, run.done.size, n, vivaName, run.plan.summaryLine),
            )
        } else {
            speakCurated(LessonCues.stopped(language))
        }
        finishResponse(remember = false)
        _state.update { it.copy(lesson = null) }
    }

    /** A lesson left without a word: a viva starts, the session ends, another lesson begins. */
    private fun endLessonQuietly(reason: String) {
        val run = lesson ?: return
        cancelPrefetch()
        logger.smoke("lesson.end reason=$reason covered=${run.done.size}/${run.plan.parts.size} skipped=${run.skipped.size} checks=0/0")
        lesson = null
        lessonAfterAnswer = null
        if (pending is PendingQuestion.Lesson) pending = null
        _state.update { it.copy(lesson = null) }
    }

    /**
     * Writes the next part while the current one is spoken (LESSON_SPEC §5.3), when it is
     * generated and not written yet. One model call at a time: any turn generation cancels it.
     */
    private fun prefetchNext(run: LessonRun) {
        val next = run.index + 1
        if (next >= run.plan.parts.size || run.texts.containsKey(next)) return
        val part = run.plan.parts[next]
        if (!isGenerative()) return
        val accelerated = try { llm.acceleratedGeneration } catch (e: Exception) { false }
        if (LessonScripts.choose(part, run.language, accelerated) != ScriptSource.GENERATED) return
        cancelPrefetch()
        val epoch = ++prefetchEpoch
        val startedAt = clock()
        val prompt = PromptBuilder.lessonSegment(
            part.title, "${run.plan.ref.citation} · ${part.title}", part.digest, run.language, next + 1, run.plan.parts.size,
        )
        prefetchJob = scope.launch {
            val raw = try {
                generateSilently(prompt, PromptBuilder.MAX_LESSON_TOKENS, kind = PREFETCH_KIND)
            } catch (t: Throwable) {
                currentCoroutineContext().ensureActive()
                ""
            }
            if (epoch != prefetchEpoch || lesson !== run || !isGenerative()) return@launch
            val meta = MetaSentenceFilter()
            val trailing = TrailingQuestionFilter()
            val cleaned = buildString {
                append(trailing.accept(meta.accept(raw)))
                append(trailing.accept(meta.finish()))
                append(trailing.finish())
            }.trim()
            if (cleaned.length >= MIN_PREFETCH_CHARS) {
                run.texts[next] = cleaned
                logger.smoke("lesson.prefetch k=${next + 1} written=1 ms=${clock() - startedAt}")
            }
        }
    }

    private fun cancelPrefetch() {
        val job = prefetchJob ?: return
        prefetchJob = null
        prefetchEpoch++
        if (job.isActive) {
            job.cancel()
            quietly("llm.cancelCurrentGeneration") { llm.cancelCurrentGeneration() }
        }
    }

    private fun publishLesson() {
        val run = lesson ?: return
        val ref = run.plan.ref
        _state.update {
            it.copy(
                lesson = LessonUi(
                    chapter = ref.realTitle ?: ref.spokenName,
                    citation = ref.citation,
                    titles = run.plan.parts.map { part -> part.title },
                    k = run.index + 1,
                    n = run.plan.parts.size,
                    phase = run.phase,
                    done = run.done.toSet(),
                    skipped = run.skipped.toSet(),
                ),
            )
        }
    }

    /** One guided lesson (LESSON_SPEC §6.4). Main thread only, RAM only. */
    private class LessonRun(val plan: LessonPlan, val language: AppLanguage) {
        var index = 0
        var phase = LessonPhase.OUTLINE
        val done = LinkedHashSet<Int>()
        val skipped = LinkedHashSet<Int>()

        /** Generated part texts by index, kept for repeat and resume. */
        val texts = HashMap<Int, String>()

        /** TTS chunks of the current part heard so far, its lead line included. */
        var chunksHeard = 0
        var leadChunks = 0

        /** The chunk this playback started from, and where a resume starts. */
        var resumeBase = 0
        var resumeChunk = 0

        /** The current part was interrupted: "aage" resumes it instead of moving on. */
        var resumePending = false
    }

    /** The pack has a `viva_items` table with rows (read once). */
    private suspend fun hasPackItems(): Boolean {
        packHasItems?.let { return it }
        val has = try {
            chapters.hasVivaItems()
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            false
        }
        packHasItems = has
        return has
    }

    /**
     * The NCERT item viva (docs/VIVA_SPEC.md §4.2, §5): a set of up to six printed items, asked
     * one by one, graded by [AnswerGrader]. Items asked earlier this session are skipped while
     * enough others remain. The name is said, never logged.
     */
    private suspend fun runItemViva(ref: ChapterRef, usable: List<VivaItem>, language: AppLanguage) {
        val fresh = VivaSetBuilder.build(usable, askedItems)
        val set = if (fresh.size >= MIN_VIVA_QUESTIONS || fresh.size == usable.size) fresh else VivaSetBuilder.build(usable)
        logger.smoke("viva.set n=${set.size} types=${VivaSetBuilder.typesOf(set)} converted=0")
        val sources = listOf(ref.citation)
        val session = VivaSession(
            topicId = NCERT_TOPIC_ID,
            title = ref.realTitle ?: ref.spokenName,
            questions = set.map { VivaQuestion(question = it.stem, expectedKeywords = emptyList(), answer = it.shownAnswer) },
            generated = false,
            sources = sources,
            topicKey = "${ref.book}:${ref.chapter}",
            items = set,
        )
        val name = vivaName
        beginResponse(sources)
        if (set.size < MIN_VIVA_QUESTIONS) {
            logger.smoke("viva.fallback reason=few_items n=${set.size}")
            speakCurated(VivaLines.fewItems(language, set.size))
        }
        speakCurated(VivaLines.intro(language, name, ref.spokenName, set.size))
        logger.smoke("viva.start topic=$NCERT_TOPIC_ID")
        askVivaItem(session)
        finishResponse()
    }

    /** A teacher gets the chapter's items with their answers, not an examination (VIVA_SPEC §8). */
    private suspend fun teacherItemList(ref: ChapterRef, usable: List<VivaItem>, language: AppLanguage) {
        val set = VivaSetBuilder.build(usable, size = usable.size.coerceAtMost(TEACHER_ITEMS))
        val pairs = set.map { VivaPair(it.stem, it.shownAnswer) }
        beginResponse(listOf(ref.citation))
        speakCurated(Phrases.teacherList(language, set.map { VivaPair(it.spokenStem, it.spokenAnswer) }))
        logger.smoke("viva.teacher_set n=${set.size} types=${VivaSetBuilder.typesOf(set)}")
        setSourceKind(SourceKind.NCERT)
        emit(LearningEvent.VivaReview(ref.realTitle ?: ref.spokenName, pairs))
        finishResponse()
    }

    /** Speaks the current item (stem, then options for an MCQ) and waits for its answer. */
    private fun askVivaItem(session: VivaSession) {
        val items = session.items ?: return
        val item = items[session.index]
        val language = _state.value.language
        val k = session.index + 1
        session.reasked = false
        publishVivaProgress(session)
        _state.update {
            it.copy(
                vivaItem = VivaItemUi(
                    k = k, total = items.size, type = item.type.marker, stem = item.stem,
                    options = item.options, citation = item.citation,
                ),
            )
        }
        val spoken = buildString {
            val lead = VivaLines.questionLead(language, k, items.size)
            if (lead.isNotEmpty()) append(lead).append(' ')
            append(item.spokenStem.trimEnd())
            if (!item.spokenStem.trimEnd().endsWith("?") && !item.spokenStem.trimEnd().endsWith(".")) append('.')
            when (item.type) {
                VivaItemType.MCQ -> append(' ').append(VivaLines.options(language, item.options.indices.map { item.spokenOption(it) }))
                VivaItemType.TF -> append(' ').append(VivaLines.trueFalse(language))
                VivaItemType.LONG -> append(' ').append(VivaLines.longHint(language))
                else -> Unit
            }
        }
        speakCurated(spoken)
        pending = PendingQuestion.Viva(session)
        logger.smoke("viva.item k=$k/${items.size} type=${item.type.marker} id=${item.id} src=${item.source}")
        logger.smoke("viva.question n=$k")
    }

    /**
     * Grades the learner's answer to the current item: a tap ([tapIndex]) or speech ([answer]).
     * An MCQ answer that names no option gets one re-ask; "pata nahi" or silence counts as wrong
     * and gives the answer.
     */
    private suspend fun answerVivaItem(session: VivaSession, answer: String, tapIndex: Int? = null, dontKnowTap: Boolean = false) {
        val items = session.items ?: return
        val item = items[session.index]
        val language = _state.value.language
        val k = session.index + 1
        val startedAt = clock()
        val dontKnow = dontKnowTap || (tapIndex == null && AnswerGrader.isEmptyAnswer(answer))
        var parsed = "none"
        var chosen: Int? = null
        val grade: Grade = when {
            dontKnow -> Grade.of(0.0, missed = item.keyPoints)
            item.type == VivaItemType.MCQ -> {
                chosen = tapIndex ?: AnswerGrader.parseOption(answer, item.options, item.optionsSpoken)
                if (chosen == null && !session.reasked) {
                    // One re-ask (VIVA_SPEC §5.2): the item stays.
                    session.reasked = true
                    logger.smoke("viva.answer k=$k via=voice parsed=none reask=1")
                    beginResponse(session.sources)
                    speakCurated(VivaLines.sayOption(language))
                    pending = PendingQuestion.Viva(session)
                    finishResponse()
                    return
                }
                parsed = if (tapIndex != null) "option" else if (chosen != null) "letter" else "none"
                AnswerGrader.gradeOption(item, chosen)
            }
            item.type == VivaItemType.TF || item.type == VivaItemType.FILL -> {
                parsed = "text"
                AnswerGrader.gradeShortText(item, answer)
            }
            else -> {
                parsed = "text"
                gradeOpenItem(item, answer)
            }
        }
        val via = if (tapIndex != null || dontKnowTap) "tap" else "voice"
        logger.smoke("viva.answer k=$k via=$via parsed=$parsed")
        if (logAnswers && answer.isNotBlank()) {
            logger.smoke("viva.answer.text k=$k text=\"${answer.replace('"', '\'')}\"")
        }
        logger.smoke(
            "viva.grade k=$k type=${item.type.marker} score=${String.format(Locale.ROOT, "%.2f", grade.score)} " +
                "pass=${grade.pass} band=${grade.band} model=${grade.usedModel} ms=${clock() - startedAt}",
        )
        logger.smoke("viva.eval n=$k correct=${grade.pass}")
        askedItems += item.id
        if (grade.pass) session.score++
        if (!dontKnow || answer.isNotBlank() || dontKnowTap) setVerdict(grade.pass)
        val feedback = VivaLines.feedback(language, item, grade, dontKnow)
        _state.update {
            it.copy(
                vivaItem = it.vivaItem?.copy(
                    chosenIndex = chosen, correctIndex = item.answerIndex, band = grade.band, feedback = feedback,
                ),
            )
        }
        beginResponse(listOf(item.citation))
        speakCurated(feedback)
        if (k < items.size) {
            session.index++
            askVivaItem(session)
        } else {
            pending = null
            publishVivaProgress(session)
            speakCurated(VivaLines.score(language, session.score, items.size, vivaName))
            logger.smoke("viva.score score=${session.score} total=${items.size} named=${vivaName != null}")
            onCompletion.add(LearningEvent.VivaFinished(session.topicKey ?: session.topicId, session.score, items.size))
            onCompletion.add(LearningEvent.VivaReview(session.title, items.map { VivaPair(it.stem, it.shownAnswer) }))
        }
        finishResponse()
    }

    /**
     * The 60% rule (VIVA_SPEC §6.3): lexical first; the model judge only when lexical coverage
     * is short of a pass and the answer has two content words (§6.4), with the PM's output cap
     * (V-5) and a 4 s limit, after which the lexical grade stands.
     */
    private suspend fun gradeOpenItem(item: VivaItem, answer: String): Grade {
        val lexical = AnswerGrader.gradeOpen(item, answer)
        if (lexical.pass || item.keyPoints.isEmpty() || AnswerGrader.contentWords(answer) < 2 || !generativeNow()) return lexical
        val points = item.keyPoints.take(PromptBuilder.MAX_JUDGE_POINTS)
        val prompt = PromptBuilder.judgeKeyPoints(item.stem, points.map { it.text }, answer)
        val reply = withTimeoutOrNull(JUDGE_TIMEOUT_MS) {
            generateSilently(prompt, PromptBuilder.judgeTokens(points.size), kind = "viva_judge")
        } ?: run {
            quietly("llm.cancelCurrentGeneration") { llm.cancelCurrentGeneration() }
            logger.smoke("viva.judge timeout=1")
            return lexical
        }
        val verdicts = AnswerGrader.parseJudge(reply, points.size) ?: return lexical
        return AnswerGrader.gradeOpen(item, answer, verdicts)
    }

    /**
     * Streams one viva generation, handing each pair to [onPair] as soon as its line is complete.
     * @return false when no model answered (the caller stops trying).
     */
    private suspend fun streamVivaQuestions(
        digest: Passage,
        language: AppLanguage,
        count: Int,
        onPair: (VivaPair) -> Unit,
    ): Boolean {
        if (count <= 0 || !awaitLlm()) return false
        val stream = VivaLineStream(limit = count)
        val fragments = generate(PromptBuilder.vivaQuestions(listOf(digest), language, count), PromptBuilder.MAX_LONG_TOKENS, kind = "viva_gen") { fragment ->
            stream.accept(fragment).forEach(onPair)
            true
        }
        stream.finish().forEach(onPair)
        return fragments > 0 && isGenerative()
    }

    private fun vivaQuestionOf(pair: VivaPair) = VivaQuestion(
        question = pair.question,
        // Only used if the model is gone by the time the learner answers.
        expectedKeywords = IntentRouter.answerKeywords(pair.answer),
        answer = pair.answer,
    )

    /** A curated topic of the chapter's class and subject whose title shares a word with it. */
    private suspend fun curatedTopicFor(ref: ChapterRef): Topic? {
        val title = ref.realTitle ?: return null
        val words = SessionChain.keysOf(title).toSet()
        if (words.isEmpty()) return null
        val topic = try {
            curriculum.findTopic(title)
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            null
        } ?: return null
        val sameClass = gradesOf(topic)?.contains(ref.grade) == true &&
            ref.subject.lowercase(Locale.ROOT).startsWith(topic.subject.lowercase(Locale.ROOT))
        val overlap = SessionChain.keysOf(topic.title).any { it in words }
        return topic.takeIf { sameClass && overlap && it.vivaQuestions.isNotEmpty() }
    }

    /**
     * The curated viva of version 1: on [requested], the active topic or a random one, three
     * curated questions graded by keyword (or by the model when it is there).
     */
    private suspend fun beginViva(requested: Topic?) {
        val curated = requested ?: activeTopic
        val context = activeKnowledge
        if (curated == null && context != null && generativeNow()) {
            val questions = generateVivaQuestions(context)
            if (questions != null) {
                beginGeneratedViva(context, questions)
                return
            }
            // Fewer than three usable questions: a curated topic takes over.
        }
        val topic = curated ?: curriculum.randomTopic()
        val questions = topic.vivaQuestions.take(CURATED_VIVA_QUESTIONS)
        if (questions.isEmpty()) {
            logger.w(TAG, "Topic ${topic.id} has no viva questions")
            speakFallback(FallbackKind.OUT_OF_SYLLABUS)
            return
        }
        activeTopic = topic
        activeKnowledge = null
        val session = VivaSession(topic.id, topic.title, questions)
        logger.smoke("viva.start topic=${topic.id}")
        beginResponse()
        speakCurated(Phrases.vivaIntro(_state.value.language, topic.title, questions.size))
        askVivaQuestion(session)
        finishResponse()
    }

    /**
     * Ask the model for viva lines about the active passages (no pack chapter list).
     *
     * @return at least three questions, or null when fewer could be read.
     */
    private suspend fun generateVivaQuestions(context: KnowledgeContext): List<VivaQuestion>? {
        val reply = generateSilently(
            PromptBuilder.vivaQuestions(context.passages, _state.value.language),
            PromptBuilder.MAX_LONG_TOKENS,
            kind = "viva_gen",
        )
        val pairs = VivaLineParser.parse(reply, limit = PromptBuilder.VIVA_QUESTIONS)
        logger.smoke("viva.generated n=${pairs.size}")
        if (pairs.size < MIN_VIVA_QUESTIONS) return null
        return pairs.map(::vivaQuestionOf)
    }

    private suspend fun beginGeneratedViva(context: KnowledgeContext, questions: List<VivaQuestion>) {
        val session = VivaSession(
            topicId = NCERT_TOPIC_ID,
            title = context.title,
            questions = questions,
            generated = true,
            sources = context.sources,
            topicKey = topicKeyOf(context.passages),
        )
        logger.smoke("viva.start topic=$NCERT_TOPIC_ID")
        beginResponse(session.sources)
        speakCurated(Phrases.vivaIntro(_state.value.language, session.title, questions.size))
        askVivaQuestion(session)
        finishResponse()
    }

    /** Speak the current question; [provisionalTotal] while the rest are still being written. */
    private fun askVivaQuestion(session: VivaSession, provisionalTotal: Int? = null) {
        val number = session.index + 1
        publishVivaProgress(session, provisionalTotal)
        speakCurated(
            Phrases.vivaQuestion(_state.value.language, number, session.questions[session.index].question),
        )
        pending = PendingQuestion.Viva(session)
        logger.smoke("viva.question n=$number")
    }

    private suspend fun answerViva(session: VivaSession, answer: String) {
        if (session.items != null) {
            answerVivaItem(session, answer)
            return
        }
        val language = _state.value.language
        val number = session.index + 1
        val total = session.questions.size
        val question = session.questions[session.index]

        // Model-written questions are judged by the model. Curated ones, an empty answer and a
        // model that has gone or says nothing are graded by keyword, as in version 1.
        val judged = session.generated && answer.isNotBlank() && generativeNow() &&
            judgeVivaAnswer(session, question, number, answer, language)
        if (!judged) {
            val correct = IntentRouter.matchesAnyKeyword(answer, question.expectedKeywords)
            if (correct) session.score++
            logger.smoke("viva.eval n=$number correct=$correct")
            // A question missed by silence is scored as today but not recorded (R14).
            if (answer.isNotBlank()) setVerdict(correct)
            beginResponse(session.sources)
            speakCurated(vivaFeedback(language, correct, question))
        }

        if (number < total) {
            session.index++
            askVivaQuestion(session)
        } else {
            pending = null
            publishVivaProgress(session)
            speakCurated(Phrases.vivaScore(language, session.score, total, vivaName))
            logger.smoke("viva.score score=${session.score} total=$total named=${vivaName != null}")
            onCompletion.add(LearningEvent.VivaFinished(session.topicKey ?: session.topicId, session.score, total))
            onCompletion.add(
                LearningEvent.VivaReview(session.title, session.questions.map { VivaPair(it.question, it.answer) }),
            )
        }
        finishResponse()
    }

    /**
     * One model call judges a spoken viva answer and words the feedback.
     *
     * @return false when the model gave no verdict at all, so the caller grades by keyword.
     */
    private suspend fun judgeVivaAnswer(
        session: VivaSession,
        question: VivaQuestion,
        number: Int,
        answer: String,
        language: AppLanguage,
    ): Boolean {
        var correct = false
        val judgement = streamJudged(
            prompt = PromptBuilder.judgeVivaAnswer(question.question, question.answer, answer, language),
            sources = session.sources,
        ) { verdict ->
            // During a viva every reply is an answer: anything but [SAHI] is not correct.
            correct = verdict == Verdict.SAHI
            if (correct) session.score++
            logger.smoke("viva.eval n=$number correct=$correct")
            setVerdict(correct)
            true
        } ?: return false
        if (judgement.text.isBlank()) {
            beginResponse(session.sources)
            speakCurated(vivaFeedback(language, correct, question))
        }
        return true
    }

    private fun vivaFeedback(language: AppLanguage, correct: Boolean, question: VivaQuestion): String =
        if (correct) Phrases.vivaCorrect(language) else Phrases.vivaIncorrect(language, question.answer)

    private fun publishVivaProgress(session: VivaSession, provisionalTotal: Int? = null) {
        val progress = VivaProgress(
            topicTitle = session.title,
            questionNumber = session.index + 1,
            total = provisionalTotal ?: session.questions.size,
            score = session.score,
        )
        _state.update { it.copy(viva = progress) }
    }

    /** The viva card stays up through the spoken score and goes when that turn ends. */
    private fun dropFinishedViva() {
        if (pending !is PendingQuestion.Viva) _state.update { it.copy(viva = null, vivaItem = null) }
    }

    private suspend fun speakFallback(kind: FallbackKind) {
        beginResponse()
        speakCurated(Phrases.fallback(kind, _state.value.language))
        logger.smoke("fallback kind=${kind.name}")
        emit(LearningEvent.Fallback(kind))
        // "Say it again" is not a response worth replaying, and it keeps a pending question alive.
        finishResponse(remember = kind != FallbackKind.NOISE)
    }

    // ---------------------------------------------------------------------------------------
    // Speech output
    // ---------------------------------------------------------------------------------------

    /**
     * A new response starts: its subtitle is empty and [sources] are the citations of the
     * passages it was written from (none for curated and fixed text).
     */
    private fun beginResponse(sources: List<String> = emptyList()) {
        _state.update { it.copy(spokenText = "", sources = sources, answerDone = false) }
        setVoiceState(VoiceState.SPEAKING)
    }

    /** A new turn is being handled: the citations of the previous answer no longer apply. */
    private fun clearSources() {
        if (_state.value.sources.isNotEmpty()) _state.update { it.copy(sources = emptyList()) }
    }

    /** Curated text goes to TTS whole; it is appended to the subtitle of the current response. */
    private fun speakCurated(text: String) {
        _state.update {
            val soFar = it.spokenText.trimEnd()
            it.copy(spokenText = if (soFar.isEmpty()) text else "$soFar $text")
        }
        tts.speak(text)
    }

    /** One generated fragment: it grows the subtitle and feeds sentence-chunked TTS. */
    private fun speakFragment(fragment: String) {
        _state.update {
            it.copy(spokenText = if (it.spokenText.isEmpty()) fragment.trimStart() else it.spokenText + fragment)
        }
        tts.appendToken(fragment)
    }

    /**
     * Generated text: every fragment grows the subtitle and feeds sentence-chunked TTS, so audio
     * starts on the first sentence. SPEAKING begins with the first fragment. If the engine
     * produces nothing, or is still loading its model, [curatedText] is spoken instead.
     *
     * @param sources citations shown with this response.
     * @param onSpeaking called once, right after the response has started to reach TTS.
     */
    private suspend fun streamGenerated(
        prompt: PromptParts,
        curatedText: String,
        maxTokens: Int = PromptBuilder.generatedTokens(),
        sources: List<String> = emptyList(),
        onSpeaking: () -> Unit = {},
        sourceTagged: Boolean = false,
        /** With [sourceTagged]: the passage texts, to judge an untagged answer ([Attribution]). */
        passageTexts: List<String> = emptyList(),
        /** With [sourceTagged]: the learner's words, which [Attribution] must not count. */
        question: String = "",
        /** `llm.prompt kind=` (§00.9). */
        kind: String = "grounded",
        /** Drop a question the model adds at the end (§00.3); never for teacher material. */
        dropTrailingQuestion: Boolean = false,
        /** Drop sentences that talk about the prompt (defaults to [sourceTagged]). */
        metaFilter: Boolean = sourceTagged,
    ): StreamedAnswer {
        if (!awaitLlm()) {
            logger.w(TAG, "The LLM is still initialising; speaking the curated answer")
            beginResponse(sources)
            speakCurated(curatedText)
            onSpeaking()
            return StreamedAnswer(curatedText, fromModel = false)
        }
        val text = StringBuilder()
        // With passages in the prompt the model opens with a hidden [NCERT] or [KHUD] tag
        // (docs/KRD.md §11.2): sources are shown only when it really answered from them.
        val tags = if (sourceTagged) SourceTagParser() else null
        // docs/VOICE_PLAN.md A1: the first chunk may end at a clause or the 8-word cap.
        val early = VoiceFlags.firstChunk
        // With passages in the prompt the model may talk about them; those sentences are dropped.
        val meta = if (metaFilter) MetaSentenceFilter(earlyFirstChunk = early) else null
        // No answer ends with a question (§00.3): a trailing one is held back and dropped.
        val trailing = if (dropTrailingQuestion) {
            TrailingQuestionFilter(earlyFirstChunk = early, upstreamCut = early && meta != null)
        } else {
            null
        }
        val gate = FirstChunkGate(enabled = early, upstreamCut = early && (meta != null || trailing != null))
        val llmStartAt = clock()
        fun speak(visible: String) {
            val fragment = if (text.isEmpty()) visible.trimStart() else visible
            if (fragment.isEmpty()) return
            if (text.isEmpty()) {
                logger.smoke("gen.first_sentence ms=${clock() - llmStartAt}")
                // Tagged answers show their sources only once it is known they were used.
                beginResponse(if (tags == null || tags.source == SourceTagParser.Source.NCERT) sources else emptyList())
                onSpeaking()
            }
            text.append(fragment)
            speakFragment(fragment)
        }
        fun open(release: FirstChunkGate.Release) {
            speak(release.text)
            release.first?.let {
                logger.smoke("tts.first_chunk words=${it.words} reason=${it.reason} ms=${clock() - llmStartAt}")
                // Debug builds only, like answer.text: the V-3 check reads what was cut.
                if (logAnswers) logger.smoke("tts.first_chunk.text text=\"${text.toString().replace('"', '\'').replace('\n', ' ')}\"")
            }
            if (release.flush) tts.flush()
            speak(release.tail)
        }
        // Debug builds: when each stage first let text through (diagnoses a late first chunk).
        val stageAt = if (logAnswers) LongArray(4) { -1L } else null
        fun stamp(stage: Int, text: String): String {
            if (stageAt != null && stageAt[stage] < 0 && text.isNotBlank()) stageAt[stage] = clock() - llmStartAt
            return text
        }
        fun deliver(visible: String) = open(gate.accept(stamp(2, visible)))
        fun release(visible: String) = deliver(trailing?.accept(stamp(1, visible)) ?: visible)
        fun pass(visible: String) = release(meta?.accept(stamp(0, visible)) ?: visible)
        val raw = if (logAnswers) StringBuilder() else null
        val fragments = generate(prompt, maxTokens, kind) { fragment ->
            if (raw != null && raw.length < RAW_LOG_CHARS) raw.append(fragment)
            pass(tags?.accept(fragment) ?: fragment)
            true
        }
        stageAt?.let { logger.smoke("gen.stages tags_out=${it[0]} meta_out=${it[1]} trailing_out=${it[2]}") }
        // Debug builds only: what the model wrote before the filters, to explain a late first chunk.
        raw?.let { logger.smoke("answer.raw text=\"${it.toString().replace('"', '\'').replace('\n', ' ')}\"") }
        tags?.let { pass(it.finish()) }
        meta?.let { release(it.finish()) }
        trailing?.let {
            deliver(it.finish())
            logger.smoke("answer.trailing_question dropped=${if (it.dropped) 1 else 0}")
        }
        open(gate.finish())
        var usedContext = true
        if (tags != null) {
            val tag = tags.source ?: SourceTagParser.Source.UNTAGGED
            usedContext = when (tag) {
                SourceTagParser.Source.NCERT -> true
                SourceTagParser.Source.KHUD -> false
                SourceTagParser.Source.UNTAGGED -> Attribution.usesPassages(text.toString(), question, passageTexts)
            }
            logger.smoke("rag.used source=${tag.name} used=$usedContext")
            if (text.isNotEmpty()) _state.update { it.copy(sources = if (usedContext) sources else emptyList()) }
        }
        if (fragments == 0 || (tags != null && text.isEmpty())) {
            logger.w(TAG, "The LLM produced no text; speaking the curated answer")
            beginResponse(sources)
            speakCurated(curatedText)
            onSpeaking()
            return StreamedAnswer(curatedText, fromModel = false)
        }
        tts.flush()
        return StreamedAnswer(
            text.toString(),
            fromModel = true,
            usedContext = usedContext,
        )
    }

    /**
     * A judge reply: the verdict tag at its front is read and removed before anything is shown
     * or spoken, then the feedback streams like any other generated text.
     *
     * @param onVerdict called once, as soon as the verdict is known and before any feedback is
     *   spoken. Returning false stops the generation and discards the rest of the reply.
     * @return the verdict and the feedback that was spoken (empty when the reply was only a tag
     *   or was stopped), or null when the model produced nothing to judge by.
     */
    private suspend fun streamJudged(
        prompt: String,
        sources: List<String>,
        onVerdict: (Verdict) -> Boolean,
    ): Judgement? {
        if (!awaitLlm()) return null
        val parser = VerdictStreamParser()
        val text = StringBuilder()
        var announced = false
        var wanted = true

        fun deliver(visible: String) {
            if (!announced) {
                announced = true
                wanted = onVerdict(parser.verdict ?: Verdict.GALAT)
            }
            if (!wanted) return
            // The feedback opens the response, so it starts without the space after the tag.
            val fragment = if (text.isEmpty()) visible.trimStart() else visible
            if (fragment.isEmpty()) return
            if (text.isEmpty()) beginResponse(sources)
            text.append(fragment)
            speakFragment(fragment)
        }

        generate(prompt, PromptBuilder.MAX_GENERATED_TOKENS, kind = "viva_judge") { fragment ->
            val visible = parser.accept(fragment)
            if (parser.verdict != null) deliver(visible)
            wanted
        }
        if (wanted) {
            val rest = parser.finish()
            if (!announced && !parser.tagged && rest.isBlank()) return null
            deliver(rest)
        }
        if (text.isNotEmpty()) tts.flush()
        return Judgement(parser.verdict ?: Verdict.GALAT, text.toString())
    }

    private suspend fun generateSilently(prompt: PromptParts, maxTokens: Int, kind: String): String {
        if (!awaitLlm()) return ""
        val text = StringBuilder()
        generate(prompt, maxTokens, kind) { fragment ->
            text.append(fragment)
            true
        }
        return text.toString()
    }

    /** A generation whose text is read by the app, not spoken: viva questions, keywords. */
    private suspend fun generateSilently(prompt: String, maxTokens: Int, kind: String): String {
        if (!awaitLlm()) return ""
        val text = StringBuilder()
        generate(prompt, maxTokens, kind) { fragment ->
            text.append(fragment)
            true
        }
        return text.toString()
    }

    /**
     * Collect one generation, fragment by fragment, between the `llm.start` and `llm.end`
     * markers. Empty fragments are skipped and not counted.
     *
     * @param onFragment return false to stop the generation early.
     * @return the number of fragments received.
     */
    private suspend fun generate(
        prompt: String,
        maxTokens: Int,
        kind: String,
        onFragment: suspend (String) -> Boolean,
    ): Int = generate(PromptParts("", prompt), maxTokens, kind, onFragment)

    /**
     * [generate] with the fixed instruction apart (docs/VOICE_PLAN.md A2): the engine keeps the
     * preface prefilled and reads only the turn. With the flag off, the joined prompt is sent.
     */
    private suspend fun generate(
        prompt: PromptParts,
        maxTokens: Int,
        kind: String,
        onFragment: suspend (String) -> Boolean,
    ): Int {
        val turn = currentCoroutineContext()[Job]
        // One model call at a time: a turn's own generation goes before a lesson prefetch.
        if (kind != PREFETCH_KIND) cancelPrefetch()
        var fragments = 0
        generatingJob = turn
        logPrompt(kind, prompt.joined, prompt.turn.length.takeIf { prompt.preface.isNotEmpty() })
        logger.smoke("llm.start")
        try {
            val stream = if (VoiceFlags.prefaceClone && prompt.preface.isNotEmpty()) {
                llm.generateStream(prompt.preface, prompt.turn, maxTokens)
            } else {
                llm.generateStream(prompt.joined, maxTokens)
            }
            val startedAt = clock()
            val arrivals = if (logAnswers) ArrayList<Long>() else null
            stream
                .takeWhile { fragment ->
                    if (fragment.isEmpty()) {
                        true
                    } else {
                        fragments++
                        if (arrivals != null && arrivals.size < 12) arrivals += clock() - startedAt
                        onFragment(fragment)
                    }
                }
                .collect()
            // Debug builds: when the fragments reached the orchestrator (compare gen.raw steps).
            arrivals?.let { logger.smoke("gen.recv kind=$kind steps=${it.joinToString(",")}") }
        } finally {
            if (generatingJob === turn) generatingJob = null
            logger.smoke("llm.end tokens=$fragments")
            refreshEngineLabel()
        }
        return fragments
    }

    /**
     * `llm.prompt kind= chars= instr= passage= grounded= chain= lang=` (docs/REVAMP_SPEC.md §00.9):
     * where the characters of a prompt go, measured, never assumed.
     */
    private fun logPrompt(kind: String, prompt: String, turnChars: Int? = null) {
        val passage = LlmPromptProtocol.extractContext(prompt)?.length ?: 0
        val grounded = LlmPromptProtocol.extractGrounded(prompt)?.length ?: 0
        val chainAt = prompt.indexOf(CHAIN_HEADER)
        val chainChars = if (chainAt < 0) 0 else prompt.indexOf('\n', prompt.indexOf(LINK_BACK_START, chainAt).coerceAtLeast(chainAt))
            .let { end -> if (end < 0) prompt.length - chainAt else end - chainAt }
        val instr = (prompt.length - passage - grounded - chainChars).coerceAtLeast(0)
        logger.smoke(
            "llm.prompt kind=$kind chars=${prompt.length} instr=$instr passage=$passage grounded=$grounded " +
                "chain=$chainChars lang=${_state.value.language.name}" +
                // A2: what is prefilled per request when the preface is reused.
                (if (turnChars != null && VoiceFlags.prefaceClone) " turn=$turnChars turn_tok=${PromptBuilder.estimateTokens(prompt.takeLast(turnChars))}" else ""),
        )
    }

    /**
     * The LLM engine may retire LiteRT-LM in the middle of an answer and carry on from the offline
     * pack; the pill in the top bar must not keep claiming LiteRT-LM after that.
     */
    private fun refreshEngineLabel() {
        val label = try {
            llm.engineLabel
        } catch (e: Exception) {
            logger.w(TAG, "llm.engineLabel failed", e)
            return
        }
        if (label != _state.value.engineLabel) _state.update { it.copy(engineLabel = label) }
    }

    /** Everything for this response is queued: remember it, wait for the audio, then settle. */
    private suspend fun finishResponse(remember: Boolean = true) {
        if (remember) {
            lastResponse = _state.value.spokenText
            lastSources = _state.value.sources
            lastSourceKind = _state.value.sourceKind
        }
        if (logAnswers) {
            // The viva name is spoken, never logged (PM ruling V-11), not even in debug builds.
            val name = vivaName
            val spoken = _state.value.spokenText.let { if (name.isNullOrBlank()) it else it.replace(name, "<name>") }
            val answer = spoken.replace('\n', ' ').replace('"', '\'')
            val sources = _state.value.sources.joinToString(" | ").replace('"', '\'')
            logger.smoke("answer.text text=\"$answer\" sources=\"$sources\"")
        }
        tts.awaitIdle()
        // A doubt answered inside a lesson: back to the checkpoint (LESSON_SPEC §6.1).
        lessonAfterAnswer?.let { run ->
            lessonAfterAnswer = null
            if (lesson === run) {
                speakCurated(LessonCues.afterDoubt(_state.value.language))
                run.phase = LessonPhase.CHECKPOINT
                pending = PendingQuestion.Lesson(run)
                publishLesson()
                tts.awaitIdle()
            }
        }
        // Spoken to the end: nothing interrupted the turn while the audio drained.
        if (!_state.value.answerDone) _state.update { it.copy(answerDone = true) }
        val completed = onCompletion.toList()
        onCompletion.clear()
        completed.forEach(::emit)
        settle()
        maybeAutoListen()
    }

    // ---------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------

    /** For non-suspending engine calls that must never take the app down. */
    private inline fun quietly(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            logger.w(TAG, "$what failed", e)
        }
    }

    /** For suspending start-up steps: log a failure and carry on, but honour cancellation. */
    private suspend inline fun attempt(what: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            logger.e(TAG, "$what failed", t)
        }
    }

    private fun cleanTranscript(text: String): String = text.trim().replace(WHITESPACE, " ")

    private fun citations(passages: List<Passage>): List<String> = passages.map { it.citation }.distinct()

    private fun describe(event: SttEvent): String = when (event) {
        is SttEvent.Error -> event.reason.name
        is SttEvent.Final -> "low confidence ${event.confidence}"
        is SttEvent.Partial -> "partial"
    }

    private sealed class PendingQuestion {
        /** Listening turns that ended without a usable transcript while this question waited. */
        var missedTurns = 0

        class Viva(val session: VivaSession) : PendingQuestion()

        /** A viva intake step waits for its answer (docs/REVAMP_SPEC.md §00.4.2). */
        class Intake(val intake: VivaIntake) : PendingQuestion()

        /** A lesson checkpoint waits for "aage", a doubt or "ruko" (docs/LESSON_SPEC.md §6.1). */
        class Lesson(val run: LessonRun) : PendingQuestion()
    }

    /**
     * @param topicId a curated topic id, or [NCERT_TOPIC_ID] for model-written questions.
     * @param generated the questions were written by the model, which also judges the answers.
     * @param sources citations shown while a model-written viva is on screen.
     */
    private class VivaSession(
        val topicId: String,
        val title: String,
        val questions: List<VivaQuestion>,
        val generated: Boolean = false,
        val sources: List<String> = emptyList(),
        /** The topic key: the curated id, or `"<book>:<chapter>"` of the passages. */
        val topicKey: String? = topicId,
        /** The NCERT items of an item viva (VIVA_SPEC §5); null for curated or generated vivas. */
        val items: List<VivaItem>? = null,
    ) {
        /** 0-based index of the question being asked. */
        var index = 0
        var score = 0

        /** The current MCQ was re-asked once already. */
        var reasked = false
    }

    /** The passages behind an NCERT-grounded answer, best first. Never empty. */
    private class KnowledgeContext(val passages: List<Passage>) {
        val sources: List<String> = passages.map { it.citation }.distinct()

        /** What a viva on these passages is called: the chapter, or failing that the book. */
        val title: String = passages.first().let { best ->
            best.chapterTitle.trim().ifEmpty { "NCERT Class ${best.grade} ${best.subject}" }
        }

        /**
         * The short speakable answer the offline fallback gives: the opening sentences of the
         * best passage that has any. Empty only if no passage holds readable text.
         */
        val extract: String =
            passages.firstNotNullOfOrNull { TextShaping.extract(it.text).ifEmpty { null } }.orEmpty()
    }

    /** What [streamGenerated] put on screen, and whether the model or the curated text said it. */
    private class StreamedAnswer(val text: String, val fromModel: Boolean, val usedContext: Boolean = true)

    private class Judgement(val verdict: Verdict, val text: String)

    private companion object {
        const val TAG = "VoiceOrchestrator"
        const val MIN_CONFIDENCE = 0.35f
        const val NOISE_WARNING_DB = 72f
        const val SLOW_RATE = 0.85f
        const val NORMAL_RATE = 1.0f
        /** How much of the raw model text the debug `answer.raw` marker keeps. */
        const val RAW_LOG_CHARS = 200

        /** Owner decision 4: at most 12 parts. */
        const val MAX_LESSON_PARTS = 12

        /** A prefetched part shorter than this is not worth keeping. */
        const val MIN_PREFETCH_CHARS = 200

        const val PREFETCH_KIND = "lesson_prefetch"

        /** Chapter-title words that say nothing about which chapter. */
        val TITLE_STOP = setOf("and", "the", "of", "in", "for", "its", "our", "with", "from")

        /** Words of a lesson request that name nothing. */
        val LESSON_REQUEST_WORDS = setOf(
            "padhao", "padhaiye", "padha", "sikhao", "sikhaiye", "lesson", "teach", "revise", "revision", "poora",
            "pura", "whole", "samjhao", "shuru", "se", "start", "begin", "through", "go", "take",
        )

        /** A teacher's item list holds at most this many items (VIVA_SPEC §8). */
        const val TEACHER_ITEMS = 10

        /** The key-point judge's limit; after it the lexical grade stands (VIVA_SPEC §6.4). */
        const val JUDGE_TIMEOUT_MS = 4_000L

        /** A curated topic's viva asks its three curated questions (§00.4.5). */
        const val CURATED_VIVA_QUESTIONS = 3

        /** The share of a chapter title a curated topic's words must cover to name that chapter. */
        const val MIN_TITLE_SHARE = 0.5

        /** Fewer model-written questions than this and the viva is retried or falls back (§00.4.5). */
        const val MIN_VIVA_QUESTIONS = 3

        /** Words of a viva request that name nothing (§00.4.1). */
        val VIVA_REQUEST_WORDS = setOf(
            "viva", "vaiva", "quiz", "test", "lo", "le", "lijiye", "karo", "ka", "ki", "ke", "par", "pe", "on",
            "a", "take", "my", "me", "mera", "chapter", "class", "please", "ek", "do", "वाइवा", "लो", "का", "की", "पर",
        )

        /** How [logPrompt] finds the chain block (written by [PromptBuilder.chainBlock]). */
        const val CHAIN_HEADER = "Earlier in this session, for reference only"
        const val LINK_BACK_START = "The learner's new question may continue"

        /** The `topic=` value of the markers when no curated topic applies (docs/KRD.md §10.6). */
        const val NCERT_TOPIC_ID = "ncert"

        /** Noise prompts a pending question gets before it is treated as not answered. */
        const val MAX_MISSED_TURNS = 1

        /** How long a generation waits for a model that is still loading. */
        const val LLM_READY_WAIT_MS = 6_000L

        /** UI events held for a slow collector before the oldest is dropped (R29). */
        const val LEARNING_EVENT_BUFFER = 64

        /**
         * A silence timeout sooner than this after listening began cannot be the engine's own
         * 4 s timer running out, so it does not earn the longer Follow-up wait (§5.7).
         */
        const val MIN_ENGINE_SILENCE_MS = 3_000L

        /** "Three to six" keywords, with a little slack for a model that cannot count. */
        const val MAX_REWRITE_TERMS = 8
        const val MIN_REWRITE_TERM_LENGTH = 2

        /** Words a model puts in front of its keywords despite being told not to. */
        val REWRITE_LABEL_WORDS = setOf("keywords", "keyword")
        val NON_KEYWORD_CHARS = Regex("[^a-z0-9]+")
        val WHITESPACE = Regex("\\s+")
    }
}
