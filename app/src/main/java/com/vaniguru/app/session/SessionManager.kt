package com.vaniguru.app.session

import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.AppMode
import com.vaniguru.app.domain.GreetingArgs
import com.vaniguru.app.domain.GreetingKind
import com.vaniguru.app.domain.VoiceController
import com.vaniguru.app.ui.main.MainCopy
import com.vaniguru.app.ui.main.Starters
import com.vaniguru.app.util.VgLogger
import com.vaniguru.app.util.smoke
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

/** How the start flow's mic step ended, for `session.start mic=` (docs/REVAMP_SPEC.md §0.8.4). */
enum class MicOutcome { GRANTED, DENIED, SKIPPED }

/** The live session: what the top bar shows. RAM only, never written anywhere (§0.5). */
data class SessionInfo(
    val language: AppLanguage,
    val role: AppMode,
    /** [SessionManager]'s clock when the session started. */
    val startedAt: Long,
)

/** Why a session ended: the value of `session.clear reason=` (docs/REVAMP_SPEC.md §0.4). */
enum class ClearReason {
    BACK, SWIPE, BACKGROUND, RELAUNCH, NEW_SESSION, COLD_START, DEBUG;

    val marker: String get() = name.lowercase(Locale.ROOT)
}

/**
 * Guest sessions (docs/REVAMP_SPEC.md §0.3, §0.4): every launch is a fresh, anonymous session,
 * and leaving clears all of it. The single place that decides when a conversation ends.
 *
 * - [start] runs when the start flow completes: the language, role and mic reach the controller
 *   and the entry greeting is spoken.
 * - [newSession] ("Naya session") clears the conversation and keeps language, role, slow speech
 *   and answer mode.
 * - [end] clears everything (the conversation, the cards, language, role, slow speech, answer
 *   mode, the per-session notices) and puts the controller back to its defaults. Idempotent.
 * - [onBackground]/[onForeground] apply the 5-minute rule; a shorter switch keeps the session.
 *
 * Application-scoped. Not thread-safe: call it from the main thread, like the controller.
 *
 * @param answeredTurns answered turns of the session's chain, for `session.clear turns=`.
 * @param clock elapsed real time in ms (`SystemClock.elapsedRealtime()` in the app).
 * @param isDebugBuild only debug builds may shorten the background timeout ([setDebugTimeout]).
 */
class SessionManager(
    private val controller: VoiceController,
    private val logger: VgLogger,
    private val scope: CoroutineScope,
    private val micGranted: () -> Boolean,
    private val output: OutputModes? = null,
    private val answeredTurns: () -> Int = { 0 },
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val isDebugBuild: Boolean = false,
    /** `tts=<tag|none> stt=<sherpa|android|gemma>` for `lang.selected` (docs/REVAMP_SPEC.md §00.10.3). */
    private val describeLanguage: (AppLanguage) -> String = { "tts=none stt=none" },
) {
    /** What changed, for the route and the visible history. */
    sealed interface Change {
        /** A session started ([kind] `start`) or "Naya session" began a new one (`new`). */
        data class Started(val kind: String) : Change

        /** The session ended: the route goes back to the start flow (or the app closes). */
        data class Ended(val reason: ClearReason) : Change
    }

    private val _changes = MutableSharedFlow<Change>(extraBufferCapacity = 8)
    val changes: SharedFlow<Change> = _changes.asSharedFlow()

    private val _current = MutableStateFlow<SessionInfo?>(null)
    val current: StateFlow<SessionInfo?> = _current.asStateFlow()

    private var stoppedAt: Long? = null
    private var timer: Job? = null
    private var debugTimeoutMs: Long? = null

    /** [BACKGROUND_TIMEOUT_MS], or the debug override while one is set. */
    val backgroundTimeoutMs: Long get() = debugTimeoutMs ?: BACKGROUND_TIMEOUT_MS

    /**
     * The start flow is done (L → R → P): a fresh session in [language] as [role]. [source] is
     * `ui` or `debug` (the `dbg session` command). Works from any state: a live session is
     * replaced, without its own `session.clear` (the caller ended it first if it wanted one).
     */
    fun start(language: AppLanguage, role: AppMode, mic: MicOutcome, source: String = "ui") {
        cancelTimer()
        controller.resetSession()
        output?.endSession()
        controller.setLanguage(language)
        // Before the greeting, so a language with no voice is never greeted aloud.
        output?.enter(textOnlyChosen = false, language = language, ttsReady = controller.state.value.ready)
        controller.setMode(role)
        if (controller.state.value.slowSpeech) controller.toggleSlowSpeech()
        _current.value = SessionInfo(language = language, role = role, startedAt = clock())
        reportMicBeforeGreeting()
        controller.greet(GreetingKind.FIRST, GreetingArgs(exampleQuestion = Starters.first(role, null, language)))
        logger.smoke(
            "session.start lang=${language.name} role=${role.name} mic=${mic.name.lowercase(Locale.ROOT)} " +
                "kind=start source=$source",
        )
        logLanguage(language, if (source == "ui") "onboarding" else source)
        _changes.tryEmit(Change.Started(KIND_START))
    }

    /**
     * "Naya session" (§0.4): the conversation, the cards and the notices go; language, role, slow
     * speech and answer mode stay. Interrupts speech in progress. No-op without a live session.
     */
    fun newSession(source: String = "ui") {
        val now = _current.value ?: return
        val turns = answeredTurns()
        controller.resetSession()
        output?.newSession()
        logger.smoke("session.clear reason=${ClearReason.NEW_SESSION.marker} turns=$turns")
        _current.value = now.copy(startedAt = clock())
        reportMicBeforeGreeting()
        controller.greet(GreetingKind.PLAIN, GreetingArgs())
        val mic = if (micGranted()) MicOutcome.GRANTED else MicOutcome.DENIED
        logger.smoke(
            "session.start lang=${now.language.name} role=${now.role.name} mic=${mic.name.lowercase(Locale.ROOT)} " +
                "kind=new source=$source",
        )
        _changes.tryEmit(Change.Started(KIND_NEW))
    }

    /**
     * The session ends for [reason] (§0.4): everything in it is cleared and the controller goes
     * back to its defaults (Student, Hinglish, normal speed, voice plus text). Logs
     * `session.clear` once: a second call with no live session does nothing, except that a back
     * from the start flow's first step still logs (`reason=back turns=0`).
     */
    fun end(reason: ClearReason, awaySeconds: Long? = null) {
        val live = _current.value != null
        if (!live && reason != ClearReason.BACK) return
        cancelTimer()
        stoppedAt = null
        val turns = if (live) answeredTurns() else 0
        controller.resetSession()
        output?.endSession()
        if (controller.state.value.mode != AppMode.STUDENT) controller.setMode(AppMode.STUDENT)
        if (controller.state.value.slowSpeech) controller.toggleSlowSpeech()
        if (controller.state.value.language != AppLanguage.HINGLISH) controller.setLanguage(AppLanguage.HINGLISH)
        _current.value = null
        val away = awaySeconds?.let { " away_s=$it" }.orEmpty()
        logger.smoke("session.clear reason=${reason.marker} turns=$turns$away")
        _changes.tryEmit(Change.Ended(reason))
    }

    /** The app left the foreground at [at] (`MainActivity.onStop`): the 5-minute timer starts. */
    fun onBackground(at: Long) {
        if (_current.value == null) return
        stoppedAt = at
        cancelTimer()
        val timeout = backgroundTimeoutMs
        timer = scope.launch {
            delay(timeout)
            val since = stoppedAt ?: return@launch
            end(ClearReason.BACKGROUND, awaySeconds = (clock() - since).coerceAtLeast(timeout) / 1_000)
        }
    }

    /**
     * Back in the foreground at [at] (`MainActivity.onStart`). The timer is cancelled; and if it
     * should have fired but did not (Doze delays timers), the session ends now. Returns true when
     * the session was cleared.
     */
    fun onForeground(at: Long): Boolean {
        cancelTimer()
        val since = stoppedAt ?: return false
        stoppedAt = null
        if (_current.value != null && at - since >= backgroundTimeoutMs) {
            end(ClearReason.BACKGROUND, awaySeconds = (at - since) / 1_000)
            return true
        }
        return false
    }

    /** Debug builds only: shortens the background timeout in RAM; null restores 5 minutes. */
    fun setDebugTimeout(ms: Long?) {
        if (!isDebugBuild) return
        debugTimeoutMs = ms?.takeIf { it > 0 }
        logger.smoke("session.bg_timeout ms=$backgroundTimeoutMs")
    }

    // --- Settings (§0.7): applied to the controller, for this session only; nothing is written. ---

    /** Language: the controller, then the confirmation in that language. The chain is kept. */
    fun changeLanguage(language: AppLanguage) {
        val now = _current.value ?: return
        if (now.language == language && controller.state.value.language == language) return
        controller.setLanguage(language)
        output?.onLanguage(language)
        _current.value = now.copy(language = language)
        logLanguage(language, "settings")
        controller.speakPrompt(MainCopy.languageChanged(language))
    }

    private fun logLanguage(language: AppLanguage, source: String) {
        val fields = runCatching { describeLanguage(language) }.getOrDefault("tts=none stt=none")
        logger.smoke("lang.selected lang=${language.name} $fields source=$source")
    }

    /** Role: `setMode` (which drops a viva or its intake) and "Teacher mode" / "Student mode". */
    fun changeRole(role: AppMode) {
        val now = _current.value ?: return
        if (now.role == role && controller.state.value.mode == role) return
        controller.setMode(role)
        _current.value = now.copy(role = role)
        controller.speakPrompt(MainCopy.roleChanged(now.language, role))
    }

    fun changeSlowSpeech(on: Boolean) {
        if (controller.state.value.slowSpeech != on) controller.toggleSlowSpeech()
    }

    /** Dock or card "Dheere": the opposite of the current speed. */
    fun toggleSlowSpeech() = changeSlowSpeech(!controller.state.value.slowSpeech)

    /** "Jawab kaise": "Awaaz + Text" or "Sirf Text" (§5.7), for this session. */
    fun changeOutputMode(textOnly: Boolean) {
        output?.choose(textOnly)
    }

    private fun reportMicBeforeGreeting() {
        if (!micGranted() && !controller.state.value.micPermissionDenied) controller.onMicPermissionDenied()
    }

    private fun cancelTimer() {
        timer?.cancel()
        timer = null
    }

    companion object {
        /** §0.4: a switch shorter than this keeps the session. [U] tune from pilot logs (`away_s`). */
        const val BACKGROUND_TIMEOUT_MS = 5L * 60 * 1000

        const val KIND_START = "start"
        const val KIND_NEW = "new"
    }
}
