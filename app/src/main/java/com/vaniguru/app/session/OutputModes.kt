package com.vaniguru.app.session

import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.OrchestratorState
import com.vaniguru.app.util.NoopVgLogger
import com.vaniguru.app.util.VgLogger
import com.vaniguru.app.util.smoke
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * How answers come out right now (docs/REVAMP_SPEC.md §5.7).
 *
 * @param textOnly no speech: the text-to-speech decorator is muted.
 * @param chosen the learner picked "Sirf Text" in Settings (for this session only).
 * @param noVoice the language whose voice is missing, when that is why output is text-only (O-9).
 * @param noVoiceNotice the one-time "no voice" notice to show on Main in this session, or null.
 */
data class OutputStatus(
    val textOnly: Boolean = false,
    val chosen: Boolean = false,
    val noVoice: AppLanguage? = null,
    val noVoiceNotice: AppLanguage? = null,
)

/**
 * The output-mode policy (docs/REVAMP_SPEC.md §5.7): voice plus text by default, text-only when
 * the profile chose "Sirf Text", and text-only automatically when the phone has no TTS voice for
 * the language (O-9). The "no voice" notice appears once per language per session: the record of
 * which notices were shown lives in RAM and is forgotten when the session ends (§0.4 item 4).
 *
 * It only drives the [com.vaniguru.app.engine.tts.SwitchableTtsEngine] decorator through
 * [setMuted]; the `TtsEngine` contract is untouched (R10). A missing voice is only judged once the
 * controller is `ready` (TTS initialised), because before that every language reads as voiceless.
 *
 * Pure Kotlin; call it from the main thread, like the controller.
 */
class OutputModes(
    private val setMuted: (Boolean) -> Unit,
    private val speakOnce: () -> Unit,
    private val hasVoice: (AppLanguage) -> Boolean,
    private val noticeShown: (AppLanguage) -> Boolean = { false },
    private val markNoticeShown: (AppLanguage) -> Unit = {},
    private val logger: VgLogger = NoopVgLogger,
    /** Forgets which notices were shown, so the next session shows them again. */
    private val forgetNotices: () -> Unit = {},
) {
    private val _status = MutableStateFlow(OutputStatus())
    val status: StateFlow<OutputStatus> = _status.asStateFlow()

    private var chosenTextOnly = false
    private var language: AppLanguage? = null
    private var ttsReady = false

    /** Debug builds: languages treated as having no voice, to show O-9 on an emulator. */
    var debugVoiceless: Set<AppLanguage> = emptySet()
        set(value) {
            field = value
            recompute(force = true)
        }

    /** Follows the controller's language and readiness, so a late TTS init is still judged. */
    fun start(state: Flow<OrchestratorState>, scope: CoroutineScope) {
        scope.launch {
            state.map { it.language to it.ready }.distinctUntilChanged().collect { (lang, ready) ->
                language = lang
                ttsReady = ready
                recompute()
            }
        }
    }

    /** A session starts: voice plus text unless [textOnlyChosen], in [language]; the notice starts over. */
    fun enter(textOnlyChosen: Boolean, language: AppLanguage, ttsReady: Boolean) {
        chosenTextOnly = textOnlyChosen
        this.language = language
        this.ttsReady = this.ttsReady || ttsReady
        _status.value = _status.value.copy(noVoiceNotice = null)
        recompute(force = true)
    }

    /**
     * The session ends (docs/REVAMP_SPEC.md §0.4): back to voice plus text, and the "no voice"
     * notices will show again next session.
     */
    fun endSession() {
        forgetNotices()
        chosenTextOnly = false
        // No session, no language: the next session's language is judged when it starts.
        language = null
        _status.value = _status.value.copy(noVoiceNotice = null)
        recompute(force = true)
    }

    /** "Naya session": the choice stays, the notices are forgotten (§0.4). */
    fun newSession() {
        forgetNotices()
        _status.value = _status.value.copy(noVoiceNotice = null)
        recompute(force = true)
    }

    /** Settings "Awaaz + Text" / "Sirf Text". */
    fun choose(textOnly: Boolean) {
        if (chosenTextOnly == textOnly) return
        chosenTextOnly = textOnly
        recompute(force = true)
    }

    /** The language changed (Settings): a language with no voice turns text-only at once. */
    fun onLanguage(language: AppLanguage) {
        if (this.language == language) return
        this.language = language
        recompute(force = true)
    }

    /** "Dobara" / card "Dheere" in text-only mode: the replay is spoken anyway (§5.7). */
    fun replayOnce() {
        if (_status.value.textOnly) speakOnce()
    }

    private fun recompute(force: Boolean = false) {
        val lang = language
        val voiceless = lang != null && ttsReady && (lang in debugVoiceless || !hasVoice(lang))
        val textOnly = chosenTextOnly || voiceless
        val before = _status.value
        var notice = before.noVoiceNotice?.takeIf { it == lang && voiceless }
        if (voiceless && notice == null && lang != null && !noticeShown(lang)) {
            markNoticeShown(lang)
            notice = lang
            logger.smoke("output.notice no_voice lang=${lang.name}")
        }
        val next = OutputStatus(
            textOnly = textOnly,
            chosen = chosenTextOnly,
            noVoice = lang.takeIf { voiceless },
            noVoiceNotice = notice,
        )
        if (next == before && !force) return
        if (next.textOnly != before.textOnly || force) setMuted(next.textOnly)
        if (next.textOnly != before.textOnly || next.noVoice != before.noVoice || next.chosen != before.chosen) {
            val reason = when {
                !next.textOnly -> "voice"
                voiceless -> "no_voice"
                else -> "chosen"
            }
            logger.smoke("output.mode text=${next.textOnly} reason=$reason lang=${lang?.name ?: "none"}")
        }
        _status.value = next
    }
}
