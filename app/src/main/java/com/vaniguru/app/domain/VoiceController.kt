package com.vaniguru.app.domain

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * CONTRACT FILE — owned by the foundation. Do not change signatures.
 * Pure Kotlin: no Android imports allowed in this file.
 *
 * The single surface the UI (and the debug smoke-test receiver) talks to.
 * Implemented by domain/VoiceOrchestrator.
 */

data class VivaProgress(
    val topicTitle: String,
    /** 1-based number of the question currently being asked. */
    val questionNumber: Int,
    val total: Int,
    val score: Int,
)

data class OrchestratorState(
    val voiceState: VoiceState = VoiceState.IDLE,
    /** False until Room is seeded and TTS has finished initialising. */
    val ready: Boolean = false,
    /** LlmEngine.engineLabel of the active engine: "LiteRT-LM" or "Offline RAG". */
    val engineLabel: String = "Offline RAG",
    val mode: AppMode = AppMode.STUDENT,
    val language: AppLanguage = AppLanguage.HINGLISH,
    /** Last transcript heard ("Aapne kaha: ..."). Partial results update it live. */
    val heardText: String = "",
    /** Response being spoken ("VaniGuru: ..."). Grows token by token while streaming. */
    val spokenText: String = "",
    /** True when Dheere Bolo (0.85x) is active. */
    val slowSpeech: Boolean = false,
    /** Live mic level in dB, roughly 0..90. 0 when not listening. Drives the amplitude ring. */
    val inputLevelDb: Float = 0f,
    /** True while ambient level is above 72 dB — show the amber "Shor zyada hai" pill. */
    val noiseWarning: Boolean = false,
    /** True after RECORD_AUDIO was denied — UI auto-expands the demo chips. */
    val micPermissionDenied: Boolean = false,
    val viva: VivaProgress? = null,
    /** Citations of the NCERT passages behind the current answer, best first. Empty if none. */
    val sources: List<String> = emptyList(),
    /** True once the NCERT content pack has been opened and holds at least one chunk. */
    val knowledgeReady: Boolean = false,
    // --- Revamp additions (docs/REVAMP_SPEC.md §7.2, R10): all defaulted, so callers compile. ---
    /** Where the current answer came from; drives the source chip. NONE for fixed lines. */
    val sourceKind: SourceKind = SourceKind.NONE,
    /**
     * Always null since docs/REVAMP_SPEC.md §00.3: no answer ends with a check question any more.
     * Kept so the contract does not change.
     */
    val checkQuestion: String? = null,
    /** True once the current response has been spoken to the end (not interrupted). */
    val answerDone: Boolean = false,
    /** Verdict on the learner's last answer to a check or viva question, until the next turn. */
    val lastVerdict: Verdict? = null,
    // --- Owner revision 2 (docs/REVAMP_SPEC.md §00.10.1): defaulted, so callers compile. ---
    /** The viva intake step on screen (name, class, subject, chapter); null when none is running. */
    val vivaIntake: VivaIntakeUi? = null,
    // --- Viva revamp and guided lessons (docs/VIVA_SPEC.md §9.1, LESSON_SPEC §10.1): defaulted. ---
    /** The NCERT viva item on screen (type, stem, options, citation, feedback); null when none. */
    val vivaItem: com.vaniguru.app.domain.viva.VivaItemUi? = null,
    /** The guided lesson on screen (chapter, parts, current part, phase); null when none. */
    val lesson: com.vaniguru.app.domain.lesson.LessonUi? = null,
)

/** Where an answer came from (docs/REVAMP_SPEC.md §5.2). */
enum class SourceKind { NCERT, KHUD, CURATED, NONE }

/** Which greeting [VoiceController.greet] speaks (docs/REVAMP_SPEC.md §3.2, §3.3). */
enum class GreetingKind { FIRST, RETURN, PLAIN }

/**
 * What a greeting may mention. Every field is optional; the greeting templates use what is there.
 *
 * Since docs/REVAMP_SPEC.md §0.3 only [exampleQuestion] is used: [avatarName], [grade],
 * [reviewTopic], [recentTopic] and [sessionCount] stay with their defaults and are ignored.
 *
 * @param exampleQuestion the first starter chip, read aloud in the entry greeting.
 */
data class GreetingArgs(
    val avatarName: String? = null,
    val grade: Int? = null,
    val reviewTopic: String? = null,
    val recentTopic: String? = null,
    val exampleQuestion: String? = null,
    val sessionCount: Int = 0,
)

/** A flow that never emits: the default [VoiceController.learningEvents]. */
val NoLearningEvents: SharedFlow<LearningEvent> = MutableSharedFlow<LearningEvent>().asSharedFlow()

interface VoiceController {
    val state: StateFlow<OrchestratorState>

    /** Initialise engines and speak the cold-launch greeting. Idempotent. */
    fun start()

    /**
     * Mic pressed or tapped.
     * - IDLE / FOLLOW_UP → play the listen chime and start LISTENING.
     * - THINKING / SPEAKING → barge-in: stop TTS, cancel generation, chime, LISTENING.
     * - LISTENING → finish listening (tap-to-toggle stop).
     */
    fun onMicPressed()

    /** Hold-to-talk release. No-op unless LISTENING. */
    fun onMicReleased()

    /** Feed a transcript as if it had been spoken. Used by the demo chips and the smoke test. */
    fun injectTranscript(text: String)

    /** Demo chip: behave exactly as if listening ended in silence / low confidence. */
    fun simulateNoiseError()

    fun setMode(mode: AppMode)

    fun setLanguage(language: AppLanguage)

    /** Dheere Bolo: toggle TTS speed between 0.85x and 1.0x. */
    fun toggleSlowSpeech()

    /** Dobara Bolo: replay the last spoken response. */
    fun repeatLast()

    /** Starts the viva intake (docs/REVAMP_SPEC.md §00.4): name, class, subject, chapter, then the viva. */
    fun startViva()

    /** RECORD_AUDIO was denied: explain aloud and flag the state so the UI expands demo chips. */
    fun onMicPermissionDenied()

    /** RECORD_AUDIO was granted (possibly after an earlier denial). */
    fun onMicPermissionGranted()

    /** Low memory: cancel generation, drop conversation history, keep Room. */
    fun onTrimMemory()

    fun close()

    // ---------------------------------------------------------------------------------------
    // Revamp additions (docs/REVAMP_SPEC.md §7.2, R10). Additive only: every member has a
    // default body, so existing implementers and callers compile unchanged.
    // ---------------------------------------------------------------------------------------

    /** Warm the engines (curriculum, pack, TTS, model) without speaking anything. Idempotent. */
    fun prepare() {}

    /** Speak a greeting on Main entry, built from fixed templates. */
    fun greet(kind: GreetingKind, args: GreetingArgs) {}

    /** Speak a short label or summary; interrupts the current turn like barge-in, never listens. */
    fun speakPrompt(text: String) {}

    /** The active profile's class, used as a retrieval boost when a question names none. */
    fun setGrade(grade: Int?) {}

    /** Offer a topic (return greeting): a lone affirmative next answers it as [query]. */
    fun offerTopic(query: String) {}

    /**
     * Start a fresh session (profile switch): stop the turn in progress, drop the conversation
     * context and the displayed answer. The learning record is untouched.
     */
    fun resetSession() {
        onTrimMemory()
    }

    /** Learning events for the per-profile record. Never suspends the emitter. */
    val learningEvents: SharedFlow<LearningEvent> get() = NoLearningEvents

    // --- Owner revision 2 (docs/REVAMP_SPEC.md §00.10.1): additive, default bodies. ---

    /** A tap on a viva intake option ([IntakeOption.id]), the same as answering the step by voice. */
    fun chooseVivaOption(optionId: String) {}

    /** Leave the viva intake or the viva (the card's X, or back). */
    fun cancelViva() {}

    // --- Guided lessons (docs/LESSON_SPEC.md §10.1): additive, default bodies. ---

    /** Start a guided lesson: [request] is the learner's words or a chapter option id; null runs the intake. */
    fun startLesson(request: String? = null) {}

    /** Lesson controls (the lesson card's buttons). */
    fun lessonAction(action: com.vaniguru.app.domain.lesson.LessonAction) {}
}
