package com.vaniguru.app.ui.main

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.AppMode
import com.vaniguru.app.domain.OrchestratorState
import com.vaniguru.app.domain.VoiceController
import com.vaniguru.app.domain.VoiceState
import com.vaniguru.app.engine.tts.NoTtsProgress
import com.vaniguru.app.engine.tts.TtsProgress
import com.vaniguru.app.session.OutputStatus
import com.vaniguru.app.ui.OHMS_LAW_DEMO_QUERY
import com.vaniguru.app.ui.PHOTOSYNTHESIS_TEACHER_DEMO_QUERY
import com.vaniguru.app.ui.answer.AnswerParser
import com.vaniguru.app.ui.components.DemoChip
import com.vaniguru.app.util.NoopVgLogger
import com.vaniguru.app.util.VgLogger
import com.vaniguru.app.util.smoke
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The sentence being spoken: [index] into [TurnView.displayed] of turn [turnId] (R11). */
data class Highlight(val turnId: Long, val index: Int)

/**
 * Everything the Main screen draws (docs/REVAMP_SPEC.md §4, §5).
 *
 * @param turns the session history, oldest first; the last one is the latest card.
 * @param highlight the displayed sentence that contains the chunk being spoken, or null.
 * @param speakingChunk the text being spoken right now (the first-entry greeting highlights the
 *   starter chip it reads, R9); null when nothing is speaking.
 * @param demoAvailable the Settings "Demo" section exists (debug build or emulator only, §4.1).
 * @param output text-only or voice, and the one-time "no voice" notice (§5.7, O-9).
 * @param volumeZero media volume was 0 when the current turn started: "Awaaz band hai" (§5.7).
 */
data class MainUiState(
    val voice: OrchestratorState = OrchestratorState(),
    val turns: List<TurnView> = emptyList(),
    val highlight: Highlight? = null,
    val speakingChunk: String? = null,
    val demoAvailable: Boolean = false,
    val output: OutputStatus = OutputStatus(),
    val volumeZero: Boolean = false,
    /** "Session band karne ke liye phir se peeche dabaiye" is showing (§0.4). */
    val backHint: Boolean = false,
) {
    val textOnly: Boolean get() = output.textOnly

    val mic: MicState get() = MicState.of(voice)
    val language: AppLanguage get() = voice.language
    val micLabel: String get() = MainCopy.micLabel(language, mic)

    /** No exchange yet, only fixed lines (the greeting): the starters show (§4.4). */
    val emptyState: Boolean get() = turns.none { it.turn.kind != CardKind.SYSTEM }

    /** The newest fixed line (the greeting), shown above the starters on the empty state. */
    val greeting: String? get() = turns.lastOrNull { it.turn.kind == CardKind.SYSTEM }?.turn?.response

    /** "Naya session" works once the session has an answer on screen (§0.7). */
    val newSessionEnabled: Boolean get() = !emptyState

    /** Green when the model and the pack are there; amber in basic mode (§4.1). */
    val fullyReady: Boolean get() = voice.engineLabel == LITERT_ENGINE_LABEL && voice.knowledgeReady

    companion object {
        const val LITERT_ENGINE_LABEL = "LiteRT-LM"
    }
}

/**
 * The Main screen's ViewModel (docs/REVAMP_SPEC.md §7.2: `VaniGuruViewModel` becomes this). Thin
 * over the application-scoped [VoiceController]: it derives the mic state, keeps the visible
 * session history ([TurnTracker]), parses each turn into card sections, matches the spoken chunk
 * to a sentence, and forwards events. It never writes anything to disk.
 *
 * The controller outlives this ViewModel, so [onCleared] deliberately does not close it.
 *
 * @param progress which TTS chunk is playing (for the highlight, R11).
 * @param sessionStarts emits on every session start, "Naya session" and end: the history is cleared (§0.4).
 * @param startController true only for the legacy entry point: the app greets through the start
 *   flow (`prepare()` + `greet()`), never through `start()` (S-13, S-15).
 * @param output the output mode (§5.7); voice plus text when not wired.
 * @param replayOnce lets the next replay through while text-only ("Dobara still speaks", §5.7).
 * @param mediaVolumeZero true when media volume is 0, checked as each turn starts (§5.7).
 */
class MainViewModel(
    private val controller: VoiceController,
    private val progress: TtsProgress = NoTtsProgress,
    private val logger: VgLogger = NoopVgLogger,
    sessionStarts: Flow<Any?> = emptyFlow(),
    val demoAvailable: Boolean = false,
    startController: Boolean = false,
    private val output: StateFlow<OutputStatus> = MutableStateFlow(OutputStatus()),
    private val replayOnce: () -> Unit = {},
    private val mediaVolumeZero: () -> Boolean = { false },
    /** Stops the turn in progress without listening (back while thinking or speaking, §0.4). */
    private val stopTurn: () -> Unit = {},
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) : ViewModel() {

    /** What a back on Main did (docs/REVAMP_SPEC.md §0.4). */
    enum class BackResult {
        /** A transient state took it (a turn stopped, the hint shown). */
        CONSUMED,

        /** The session ends and the app closes. */
        LEAVE,
    }

    private val backHint = MutableStateFlow(false)
    private var backHintUntil = Long.MIN_VALUE
    private var backHintJob: kotlinx.coroutines.Job? = null

    private val tracker = TurnTracker()
    private val turns = MutableStateFlow<List<TurnView>>(emptyList())
    private val highlight = MutableStateFlow<Highlight?>(null)
    private var lastMissChunk: String? = null

    /** True once a grant has been forwarded, so repeated checks in onStart stay silent. */
    private var micGrantReported = false

    private val volumeZero = MutableStateFlow(false)
    private var lastVoiceState = controller.state.value.voiceState

    val uiState: StateFlow<MainUiState> =
        combine(
            combine(controller.state, turns, highlight, progress.spokenChunk) { v, t, h, c -> Quad(v, t, h, c) },
            output,
            combine(volumeZero, backHint) { quiet, hint -> quiet to hint },
        ) { (voice, history, lit, chunk), out, (quiet, hint) ->
            MainUiState(
                voice = voice,
                turns = history,
                highlight = lit.takeIf { voice.voiceState == VoiceState.SPEAKING },
                speakingChunk = chunk?.text?.takeIf { voice.voiceState == VoiceState.SPEAKING },
                demoAvailable = demoAvailable,
                output = out,
                volumeZero = quiet && !out.textOnly,
                backHint = hint,
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = MainUiState(voice = controller.state.value, demoAvailable = demoAvailable, output = output.value),
        )

    init {
        if (startController) controller.start()
        // The history is built from every state change, whether or not the screen is subscribed.
        viewModelScope.launch { controller.state.collect(::ingest) }
        viewModelScope.launch {
            controller.learningEvents.collect { event ->
                tracker.onEvent(event)
                publish()
            }
        }
        viewModelScope.launch {
            sessionStarts.collect {
                note(tracker.reset(controller.state.value))
                lastMissChunk = null
                clearBackHint()
                publish()
            }
        }
        viewModelScope.launch {
            progress.spokenChunk.collect { chunk ->
                ingest(controller.state.value)
                matchHighlight(chunk?.text)
            }
        }
    }

    private fun ingest(state: OrchestratorState) {
        checkVolume(state.voiceState)
        note(tracker.onState(state))
        publish()
    }

    /**
     * §5.7: when a turn starts (THINKING or SPEAKING after anything else) with media volume at 0,
     * the "Awaaz band hai — volume badhaiye" row shows, so a voice-first learner is not left
     * waiting for sound. Not in text-only mode, where silence is expected. Cleared as soon as
     * the volume is up again at a later state change, and at the next turn start.
     */
    private fun checkVolume(now: VoiceState) {
        val before = lastVoiceState
        lastVoiceState = now
        val inTurn = now == VoiceState.THINKING || now == VoiceState.SPEAKING
        val wasInTurn = before == VoiceState.THINKING || before == VoiceState.SPEAKING
        if (inTurn && !wasInTurn) {
            val zero = !output.value.textOnly && mediaVolumeZero()
            volumeZero.value = zero
            if (zero) logger.smoke("output.volume_zero")
        } else if (volumeZero.value && now != before && !mediaVolumeZero()) {
            volumeZero.value = false
        }
    }

    private fun publish() {
        val views = tracker.turns.map(TurnView::of)
        if (views != turns.value) turns.value = views
        matchHighlight(progress.spokenChunk.value?.text, logMiss = false)
    }

    private fun note(notes: List<TurnNote>) {
        for (n in notes) {
            when (n) {
                is TurnNote.Plain -> logger.smoke("answer.layout plain reason=${n.reason.name.lowercase()}")
                is TurnNote.Built -> logger.smoke("answer.layout keyFact=${n.keyFact} check=${n.check} source=${n.source.name}")
            }
        }
    }

    /**
     * R11: the latest card's sentence that contains the chunk's text, else nothing (and one
     * `answer.highlight miss` per chunk), never a wrong line. Fixed lines are not highlighted.
     */
    private fun matchHighlight(chunk: String?, logMiss: Boolean = true) {
        val latest = turns.value.lastOrNull()
        val speaking = controller.state.value.voiceState == VoiceState.SPEAKING
        if (chunk == null || latest == null || !speaking || latest.displayed.isEmpty()) {
            highlight.value = null
            return
        }
        val index = AnswerParser.highlightIndex(latest.displayed, chunk)
        highlight.value = index?.let { Highlight(latest.turn.id, it) }
        if (index == null && logMiss && chunk != lastMissChunk) {
            lastMissChunk = chunk
            logger.smoke("answer.highlight miss")
        }
    }

    // --- Back (docs/REVAMP_SPEC.md §0.4) -----------------------------------------------------

    /**
     * Back on Main. Within 4 s of the hint, the second back leaves. Otherwise a turn in progress is
     * stopped first; then, with an answer on screen, the first back speaks and shows the hint;
     * with none, one back leaves.
     */
    fun onBack(): BackResult {
        val now = clock()
        if (backHint.value && now < backHintUntil) {
            clearBackHint()
            return BackResult.LEAVE
        }
        val voice = controller.state.value.voiceState
        if (voice == VoiceState.THINKING || voice == VoiceState.SPEAKING || voice == VoiceState.TRANSCRIBING ||
            voice == VoiceState.LISTENING
        ) {
            stopTurn()
            return BackResult.CONSUMED
        }
        // Back leaves a viva intake or a viva first (docs/REVAMP_SPEC.md §00.4.2).
        if (controller.state.value.vivaIntake != null || controller.state.value.viva != null) {
            controller.cancelViva()
            return BackResult.CONSUMED
        }
        if (tracker.turns.none { it.kind != CardKind.SYSTEM }) return BackResult.LEAVE
        backHintUntil = now + BACK_HINT_MS
        backHint.value = true
        logger.smoke("session.back_hint")
        controller.speakPrompt(MainCopy.backAgainToEnd(controller.state.value.language))
        backHintJob?.cancel()
        backHintJob = viewModelScope.launch {
            kotlinx.coroutines.delay(BACK_HINT_MS)
            backHint.value = false
        }
        return BackResult.CONSUMED
    }

    private fun clearBackHint() {
        backHintJob?.cancel()
        backHintJob = null
        backHint.value = false
        backHintUntil = Long.MIN_VALUE
    }

    // --- Mic and dock ---------------------------------------------------------------------

    fun onMicPressed() = controller.onMicPressed()

    fun onMicReleased() = controller.onMicReleased()

    /** Dock "Dheere": slow speech on or off. */
    fun onDheereBolo() = controller.toggleSlowSpeech()

    /** Dock and card "Dobara": the last response again, spoken even in text-only mode (§5.7). */
    fun onDobaraBolo() {
        replayOnce()
        controller.repeatLast()
    }

    /** Card "Dheere" (§5.2): toggle slow speech and replay at the new speed. */
    fun onSlowReplay() {
        controller.toggleSlowSpeech()
        onDobaraBolo()
    }

    fun onVivaQuiz() = controller.startViva()

    /** A tap on a viva intake option (§00.4.2). */
    fun onVivaOption(id: String) = controller.chooseVivaOption(id)

    /** The intake card's X. */
    fun onCancelViva() = controller.cancelViva()

    /** A tap on the greeting card: the intro stops at once, nothing starts listening (§00.7). */
    fun onStopSpeech() = stopTurn()

    /** A starter chip or the "Sawal dekhiye" path: the existing demo-chip path (§4.4). */
    fun onStarter(text: String) = controller.injectTranscript(text)

    /** "Phir se" on the question bubble, "Phir se boliye" on the "I can't" card: listen again. */
    fun onSayAgain() {
        if (controller.state.value.voiceState != VoiceState.LISTENING) controller.onMicPressed()
    }

    /** Long-press on a label, or a tap on the source chip: speak it, never listen. */
    fun onSpeak(text: String) = controller.speakPrompt(text)

    // --- Settings (controller side; the session copy is kept by SessionManager) ---------------

    fun onModeSelected(mode: AppMode) {
        if (controller.state.value.mode != mode) controller.setMode(mode)
    }

    fun onLanguageSelected(language: AppLanguage) {
        if (controller.state.value.language != language) controller.setLanguage(language)
    }

    /**
     * The Settings "Demo" chips (KRD §6), shown only on debug builds and emulators. The Ohm's Law
     * chip leaves Teacher mode first: right after the Photosynthesis chip it would otherwise be
     * answered with the teacher analogy.
     */
    fun onDemoChip(chip: DemoChip) {
        when (chip) {
            DemoChip.OHMS_LAW -> {
                if (controller.state.value.mode != AppMode.STUDENT) controller.setMode(AppMode.STUDENT)
                controller.injectTranscript(OHMS_LAW_DEMO_QUERY)
            }
            DemoChip.PHOTOSYNTHESIS_TEACHER -> {
                controller.setMode(AppMode.TEACHER)
                controller.injectTranscript(PHOTOSYNTHESIS_TEACHER_DEMO_QUERY)
            }
            DemoChip.VIVA -> controller.startViva()
            DemoChip.NOISE -> controller.simulateNoiseError()
        }
    }

    // --- Mic permission -------------------------------------------------------------------

    /**
     * RECORD_AUDIO is granted. Safe to call on every start: it is forwarded once, and again only
     * if the controller has been told about a denial in between.
     */
    fun onMicPermissionGranted() {
        if (micGrantReported && !controller.state.value.micPermissionDenied) return
        micGrantReported = true
        controller.onMicPermissionGranted()
    }

    /** The user answered the permission request with a denial. */
    fun onMicPermissionDenied() {
        micGrantReported = false
        controller.onMicPermissionDenied()
    }

    /**
     * The permission is still missing (process restore, or a one-time grant expired). Forwarded
     * only when the controller does not know yet, so VaniGuru does not repeat the explanation.
     */
    fun onMicPermissionStillDenied() {
        if (!controller.state.value.micPermissionDenied) onMicPermissionDenied()
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    companion object {
        private const val STOP_TIMEOUT_MS = 5_000L

        /** How long the back hint waits for the second back (§0.4). */
        const val BACK_HINT_MS = 4_000L

        fun factory(
            controller: VoiceController,
            progress: TtsProgress,
            logger: VgLogger,
            sessionStarts: Flow<Any?>,
            demoAvailable: Boolean,
            output: StateFlow<OutputStatus> = MutableStateFlow(OutputStatus()),
            replayOnce: () -> Unit = {},
            mediaVolumeZero: () -> Boolean = { false },
            stopTurn: () -> Unit = {},
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    require(modelClass.isAssignableFrom(MainViewModel::class.java)) {
                        "Unknown ViewModel class: ${modelClass.name}"
                    }
                    @Suppress("UNCHECKED_CAST")
                    return MainViewModel(
                        controller, progress, logger, sessionStarts, demoAvailable,
                        startController = false,
                        output = output,
                        replayOnce = replayOnce,
                        mediaVolumeZero = mediaVolumeZero,
                        stopTurn = stopTurn,
                    ) as T
                }
            }
    }
}
