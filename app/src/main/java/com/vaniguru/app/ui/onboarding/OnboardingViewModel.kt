package com.vaniguru.app.ui.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.AppMode
import com.vaniguru.app.domain.Languages
import com.vaniguru.app.domain.VoiceController
import com.vaniguru.app.engine.stt.SttEngine
import com.vaniguru.app.engine.stt.SttEvent
import com.vaniguru.app.engine.tts.TtsEngine
import com.vaniguru.app.engine.tts.TtsProgress
import com.vaniguru.app.session.MicOutcome
import com.vaniguru.app.util.VgLogger
import com.vaniguru.app.util.smoke
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The start flow's steps (docs/REVAMP_SPEC.md §0.3): L, R, and P only when the mic is not granted.
 * [number] is the "step n" the progress bar shows.
 */
enum class OnbStep(val code: Int, val number: Int, val marker: String) {
    LANGUAGE(1, 1, "language"),
    ROLE(2, 2, "role"),
    MIC(3, 3, "mic"),
}

/** What the start flow hands over: the session's language, role and how the mic step ended. */
data class OnboardingResult(val language: AppLanguage, val role: AppMode, val mic: MicOutcome)

data class OnboardingUiState(
    val step: OnbStep,
    /** The language chosen on L; null until a tile is tapped. */
    val language: AppLanguage? = null,
    /** The language the screen is shown and spoken in. */
    val labelLanguage: AppLanguage = AppLanguage.HINGLISH,
    val languageOrder: List<AppLanguage> = Languages.ORDER,
    /** The phone's own language, if offered: the L title is written in it (§00.5). Read, never stored. */
    val systemLanguage: AppLanguage? = null,
    /** How long a tapped tile counts down before advancing (§00.6.1: 1.0 s). */
    val advanceMs: Long = 1_000,
    /** Languages with no installed offline TTS voice: their tile shows "No voice yet" (§00.6.1). */
    val voiceless: Set<AppLanguage> = emptySet(),
    /** The tile the guided tour is speaking for. */
    val tourHighlight: AppLanguage? = null,
    /** The tile counting down to auto-advance after a tap. */
    val countdown: AppLanguage? = null,
    val role: AppMode? = null,
    /** R: the mic row is shown only when the mic is already allowed (§3.2, R5). */
    val micRowVisible: Boolean = false,
    val listening: Boolean = false,
    /** P: the system dialog was answered with a denial; the body swaps (§3.2 P). */
    val micDenied: Boolean = false,
    /** P: the dialog can no longer appear; the main button opens Settings instead. */
    val micPermanentlyDenied: Boolean = false,
    /** How many steps this run has: 2 with the mic granted, 3 with P (§0.3). */
    val totalSteps: Int = 2,
) {
    val showBack: Boolean get() = step != OnbStep.LANGUAGE
}

/** Timings of §3.2, injectable so the tests run in virtual time with the real values. */
data class OnboardingTiming(
    val advanceMs: Long = 1_000,
    val replayGapMs: Long = 8_000,
    val maxReplays: Int = 2,
)

/**
 * Drives the start flow L → R (→ P) on every launch (docs/REVAMP_SPEC.md §0.3).
 *
 * It speaks its own prompts through [tts] as one sequential coroutine, cancelled by any tap (R7):
 * the controller is not speaking yet, because nothing greets before Main. Nothing is kept: not in
 * storage and not across process death (no `SavedStateHandle` draft), because leaving clears the
 * whole thing. The result is handed to the root view model through [completed].
 *
 * @param micGranted true while RECORD_AUDIO is granted: then P is never shown.
 * @param canAskMic true while the system mic dialog can still appear; when it cannot (permanently
 *   denied), P is skipped too and Main opens with the mic-off mic.
 * @param localeLanguage the phone locale's language, listed first on L unless it is English
 *   (read, never stored, §00.6.1).
 * @param offered the languages this build offers (debug: all 14; release: [Languages.RELEASED]).
 * @param stt speech input for the R mic row, created only when first used.
 */
class OnboardingViewModel(
    private val tts: TtsEngine,
    private val progress: TtsProgress,
    private val controller: VoiceController,
    private val logger: VgLogger,
    private val micGranted: () -> Boolean,
    private val canAskMic: () -> Boolean = { true },
    private val localeLanguage: AppLanguage? = null,
    private val stt: () -> SttEngine? = { null },
    private val timing: OnboardingTiming = OnboardingTiming(),
    private val offered: List<AppLanguage> = Languages.ORDER,
) : ViewModel() {

    private val _state = MutableStateFlow(
        OnboardingUiState(
            step = OnbStep.LANGUAGE,
            languageOrder = Languages.order(localeLanguage, offered),
            systemLanguage = localeLanguage?.takeIf { it in offered },
            advanceMs = timing.advanceMs,
            totalSteps = if (needsMicStep()) 3 else 2,
        ),
    )
    val state: StateFlow<OnboardingUiState> = _state.asStateFlow()

    private val _completed = MutableStateFlow<OnboardingResult?>(null)

    /** Set once, when the session should start. */
    val completed: StateFlow<OnboardingResult?> = _completed.asStateFlow()

    private val _exit = MutableStateFlow(false)

    /** Back on L: the app closes (`session.clear reason=back turns=0`). */
    val exit: StateFlow<Boolean> = _exit.asStateFlow()

    /** The prompt, tour or countdown in progress; cancelled by any tap. */
    private var speechJob: Job? = null
    private var listenJob: Job? = null
    private var voiceMisses = 0
    private var finished = false

    init {
        enter(OnbStep.LANGUAGE)
    }

    // --- Taps -----------------------------------------------------------------------------

    /** L: one tap selects, speaks the confirmation and advances after 1.0 s (§00.6.1). */
    fun onLanguageTapped(language: AppLanguage) {
        if (finished || _state.value.step != OnbStep.LANGUAGE) return
        stopSpeech()
        _state.update { it.copy(language = language, labelLanguage = language, tourHighlight = null, countdown = language) }
        // The Sherpa model for this language starts loading during the next step.
        controller.setLanguage(language)
        tts.setLanguage(language)
        markStep(OnbStep.LANGUAGE, language.name)
        speechJob = viewModelScope.launch {
            tts.speak(StartCopy.languageConfirm(language))
            delay(timing.advanceMs)
            _state.update { it.copy(countdown = null) }
            goTo(OnbStep.ROLE, interrupt = false)
        }
    }

    /** R: select and advance at once: P when the mic still has to be asked, else Main. */
    fun onRoleTapped(role: AppMode) {
        if (finished || _state.value.step != OnbStep.ROLE) return
        stopSpeech()
        _state.update { it.copy(role = role) }
        markStep(OnbStep.ROLE, role.name)
        when {
            micGranted() -> complete(MicOutcome.GRANTED)
            canAskMic() -> goTo(OnbStep.MIC)
            // The dialog can no longer appear: Main opens with the mic-off mic (§0.3 P).
            else -> complete(MicOutcome.DENIED)
        }
    }

    /** P: "Mic chalu karein" was tapped; the screen launches the system dialog. */
    fun onMicAllowTapped() {
        stopSpeech()
    }

    /** P: the system dialog answered (or Settings granted it). */
    fun onMicResult(granted: Boolean, permanentlyDenied: Boolean) {
        if (finished || _state.value.step != OnbStep.MIC) return
        if (granted) {
            complete(MicOutcome.GRANTED)
        } else {
            _state.update { it.copy(micDenied = true, micPermanentlyDenied = permanentlyDenied) }
        }
    }

    /** P: "Abhi nahi" (before asking) or "Aage badhein" (after a denial). */
    fun onMicNotNow() {
        if (finished || _state.value.step != OnbStep.MIC) return
        complete(if (_state.value.micDenied) MicOutcome.DENIED else MicOutcome.SKIPPED)
    }

    /** The replay button: speak this step's prompt again. */
    fun onReplay() {
        if (finished) return
        stopSpeech()
        val step = _state.value.step
        speechJob = viewModelScope.launch {
            if (step == OnbStep.LANGUAGE) tour() else speakPrompt(step, replays = 0)
        }
    }

    /** Long-press on any labelled control: speak just that label. */
    fun onSpeakLabel(text: String) {
        if (finished) return
        stopSpeech()
        speechJob = viewModelScope.launch {
            tts.speak(text)
            tts.awaitIdle()
        }
    }

    /** Back (§0.3): R → L (role cleared), P → R, and on L the app closes. */
    fun onBack() {
        if (finished) return
        when (_state.value.step) {
            OnbStep.LANGUAGE -> {
                stopSpeech()
                _exit.value = true
            }
            OnbStep.ROLE -> {
                _state.update { it.copy(role = null) }
                goTo(OnbStep.LANGUAGE)
            }
            OnbStep.MIC -> goTo(OnbStep.ROLE)
        }
    }

    /** R mic row: listen once and match a keyword (§3.2, S-5). A miss never blocks. */
    fun onVoiceTapped() {
        val engine = stt() ?: return
        if (finished) return
        if (_state.value.listening) {
            runCatching { engine.stopListening() }
            return
        }
        stopSpeech()
        val step = _state.value.step
        val language = _state.value.labelLanguage
        listenJob = viewModelScope.launch {
            _state.update { it.copy(listening = true) }
            tts.playListenChime()
            val heard = try {
                engine.listen(language).filterIsInstance<SttEvent.Final>().firstOrNull()?.text
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.w(TAG, "onboarding listen failed", e)
                null
            } finally {
                _state.update { it.copy(listening = false) }
            }
            onHeard(step, heard.orEmpty())
        }
    }

    /**
     * The screen left composition (the route moved on, for example a debug command started a
     * session): stop talking at once, so the tour never speaks over Main's greeting.
     */
    fun onHidden() {
        stopSpeech()
    }

    override fun onCleared() {
        stopSpeech()
        super.onCleared()
    }

    // --- Flow -----------------------------------------------------------------------------

    private fun needsMicStep(): Boolean = !micGranted() && canAskMic()

    private fun onHeard(step: OnbStep, text: String) {
        if (_state.value.step != step) return
        val matched = when (step) {
            OnbStep.ROLE -> VoiceKeywords.role(text)?.let { onRoleTapped(it); true } ?: false
            else -> false
        }
        logger.smoke("onb.voice step=${step.marker} matched=$matched")
        if (!matched) {
            voiceMisses++
            // A miss re-speaks the prompt once, then waits for a tap.
            if (voiceMisses == 1) speechJob = viewModelScope.launch { speakPrompt(step, replays = timing.maxReplays) }
        }
    }

    /** [interrupt] = false when the step's own countdown advances, so its last line is not cut. */
    private fun goTo(step: OnbStep, interrupt: Boolean = true) {
        if (finished) return
        stopSpeech(interrupt)
        _state.update {
            it.copy(
                step = step,
                countdown = null,
                tourHighlight = null,
                micRowVisible = step == OnbStep.ROLE && micGranted() && stt() != null,
                totalSteps = if (step == OnbStep.MIC || needsMicStep()) 3 else 2,
            )
        }
        enter(step)
    }

    private fun enter(step: OnbStep) {
        voiceMisses = 0
        speechJob = viewModelScope.launch {
            when (step) {
                OnbStep.LANGUAGE -> {
                    // Voices are known only once the engine is bound (R7); tiles are tappable meanwhile.
                    runCatching { tts.initialize() }
                    val voiced = offered.associateWith { progress.hasVoice(it) }
                    voiced.forEach { (language, has) -> logger.smoke("lang.voice lang=${language.name} installed=$has") }
                    _state.update { s -> s.copy(voiceless = voiced.filterValues { !it }.keys) }
                    tour()
                }
                else -> {
                    // Let the previous step's confirmation finish before the next prompt.
                    tts.awaitIdle()
                    speakPrompt(step, replays = 0)
                }
            }
        }
    }

    /**
     * The guided tour on L (§00.6.1, R7): the first [TOUR_TILES] voiced tiles only, each line in
     * its own language while its tile is highlighted, then "More languages below" in the first
     * tile's language (a 14-line tour would take about 40 s). Any tap stops it. Loops after 8 s,
     * at most twice.
     */
    private suspend fun tour() {
        try {
            repeat(1 + timing.maxReplays) { round ->
                if (round > 0) delay(timing.replayGapMs)
                val toured = _state.value.languageOrder.take(TOUR_TILES).filter { progress.hasVoice(it) }
                for (language in toured) {
                    _state.update { it.copy(tourHighlight = language) }
                    tts.setLanguage(language)
                    tts.speak(StartCopy.languageTour(language))
                    logger.smoke("onb.prompt lang=${language.name}")
                    tts.awaitIdle()
                }
                toured.firstOrNull()?.let { first ->
                    if (_state.value.languageOrder.size > TOUR_TILES) {
                        _state.update { it.copy(tourHighlight = null) }
                        tts.setLanguage(first)
                        tts.speak(StartCopy.moreLanguages(first))
                        tts.awaitIdle()
                    }
                }
                _state.update { it.copy(tourHighlight = null) }
            }
        } finally {
            _state.update { it.copy(tourHighlight = null) }
        }
    }

    /** Speaks [step]'s prompt, then replays it after 8 s with no input, at most twice (§3.2). */
    private suspend fun speakPrompt(step: OnbStep, replays: Int) {
        val text = promptFor(step) ?: return
        var round = replays
        while (true) {
            tts.setLanguage(_state.value.labelLanguage)
            tts.speak(text)
            tts.awaitIdle()
            if (round >= timing.maxReplays) return
            round++
            delay(timing.replayGapMs)
        }
    }

    private fun promptFor(step: OnbStep): String? {
        val l = _state.value.labelLanguage
        return when (step) {
            OnbStep.ROLE -> StartCopy.rolePrompt(l)
            OnbStep.MIC -> StartCopy.micPrompt(l)
            OnbStep.LANGUAGE -> null
        }
    }

    private fun complete(mic: MicOutcome) {
        if (finished) return
        finished = true
        stopSpeech()
        val state = _state.value
        _completed.value = OnboardingResult(
            language = state.language ?: AppLanguage.HINGLISH,
            role = state.role ?: AppMode.STUDENT,
            mic = mic,
        )
    }

    private fun stopSpeech(interrupt: Boolean = true) {
        val wasSpeaking = interrupt && speechJob?.isActive == true
        speechJob?.cancel()
        speechJob = null
        listenJob?.cancel()
        listenJob = null
        if (wasSpeaking) runCatching { tts.stop() }
    }

    private fun markStep(step: OnbStep, value: String?) {
        logger.smoke("onb.step name=${step.marker} value=${value ?: "-"}")
    }

    companion object {
        private const val TAG = "VaniGuru"

        /** How many tiles the guided tour reads (§00.6.1). */
        const val TOUR_TILES = 4

        /** The fixed order of §00.6.1; the locale's language moves first unless it is English. */
        val DEFAULT_ORDER: List<AppLanguage> = Languages.ORDER

        fun languageOrder(locale: AppLanguage?): List<AppLanguage> = Languages.order(locale)

        /** The phone locale's language, if VaniGuru offers it ("hi" → हिंदी, "bn" → বাংলা, …). */
        fun languageOfLocale(locale: Locale): AppLanguage? = Languages.ofLocale(locale)
    }
}

/**
 * Keyword matching for the R mic row (§3.2 R). A plain keyword match on the
 * transcript; [U] the Tamil words need native review and STT clips before voice is relied on.
 */
object VoiceKeywords {
    // Voice still accepts the old words (docs/REVAMP_SPEC.md §00.5 P4): plain labels are about
    // what is shown, not what is understood. The newer languages' words are [MT].
    private val studentWords = setOf(
        "student", "vidyarthi", "vidyarthee", "chhatra", "chatra", "bachcha", "bacha",
        "विद्यार्थी", "स्टूडेंट", "छात्र", "बच्चा", "maanavar", "manavar", "மாணவர்",
        "ছাত্র", "স্টুডেন্ট", "स्टुडंट", "విద్యార్థి", "విద్యార్ధి", "વિદ્યાર્થી", "طالب", "ವಿದ್ಯಾರ್ಥಿ", "ଛାତ୍ର",
        "വിദ്യാർത്ഥി", "ਵਿਦਿਆਰਥੀ", "ছাত্ৰ",
    )
    private val teacherWords = setOf(
        "teacher", "shikshak", "adhyapak", "sir", "madam", "mam", "ma'am",
        "शिक्षक", "टीचर", "अध्यापक", "aasiriyar", "asiriyar", "ஆசிரியர்",
        "শিক্ষক", "টিচার", "టీచర్", "ઉપાધ્યાય", "શિક્ષક", "استاد", "ಶಿಕ್ಷಕ", "ଶିକ୍ଷକ", "അധ്യാപകൻ", "ਅਧਿਆਪਕ",
    )
    private val separators = Regex("[\\s,.!?।]+")

    private fun words(text: String) = text.lowercase(Locale.ROOT).split(separators).filter { it.isNotEmpty() }

    fun role(text: String): AppMode? {
        val words = words(text)
        val student = words.any { it in studentWords }
        val teacher = words.any { it in teacherWords }
        return when {
            student && !teacher -> AppMode.STUDENT
            teacher && !student -> AppMode.TEACHER
            else -> null
        }
    }
}
