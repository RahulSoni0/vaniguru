package com.vaniguru.app.session

import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.AppMode
import com.vaniguru.app.domain.GreetingArgs
import com.vaniguru.app.domain.GreetingKind
import com.vaniguru.app.domain.OrchestratorState
import com.vaniguru.app.domain.VoiceController
import com.vaniguru.app.util.RecordingVgLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.TestScope

/** Records every call of the start flow in order and keeps the state fields the flow reads. */
class RecordingStartController : VoiceController {
    val mutableState = MutableStateFlow(OrchestratorState())
    override val state: StateFlow<OrchestratorState> = mutableState
    val calls = mutableListOf<String>()
    val greetings = mutableListOf<Pair<GreetingKind, GreetingArgs>>()
    val prompts = mutableListOf<String>()

    override fun start() { calls += "start" }
    override fun onMicPressed() { calls += "mic" }
    override fun onMicReleased() { calls += "micRelease" }
    override fun injectTranscript(text: String) { calls += "inject($text)" }
    override fun simulateNoiseError() { calls += "noise" }
    override fun setMode(mode: AppMode) {
        calls += "setMode($mode)"
        mutableState.update { it.copy(mode = mode) }
    }
    override fun setLanguage(language: AppLanguage) {
        calls += "setLanguage($language)"
        mutableState.update { it.copy(language = language) }
    }
    override fun toggleSlowSpeech() {
        calls += "toggleSlow"
        mutableState.update { it.copy(slowSpeech = !it.slowSpeech) }
    }
    override fun repeatLast() { calls += "repeat" }
    override fun startViva() { calls += "viva" }
    override fun onMicPermissionDenied() {
        calls += "micDenied"
        mutableState.update { it.copy(micPermissionDenied = true) }
    }
    override fun onMicPermissionGranted() {
        calls += "micGranted"
        mutableState.update { it.copy(micPermissionDenied = false) }
    }
    override fun onTrimMemory() { calls += "trim" }
    override fun close() { calls += "close" }
    override fun prepare() { calls += "prepare" }
    override fun greet(kind: GreetingKind, args: GreetingArgs) {
        calls += "greet($kind)"
        greetings += kind to args
    }
    override fun speakPrompt(text: String) {
        calls += "speakPrompt"
        prompts += text
    }
    override fun resetSession() { calls += "resetSession" }
}

/**
 * The session manager wired as in AppContainer, on fakes, in [scope]'s virtual time: the clock is
 * the scheduler's current time, so the 5-minute timer and the elapsed-time check agree.
 */
class StartFlowHarness(
    scope: TestScope,
    micGranted: Boolean = true,
    output: OutputModes? = null,
    isDebugBuild: Boolean = true,
) {
    val logger = RecordingVgLogger()
    val controller = RecordingStartController()
    var mic = micGranted
    var turns = 0
    val session = SessionManager(
        controller = controller,
        logger = logger,
        scope = scope.backgroundScope,
        micGranted = { mic },
        output = output,
        answeredTurns = { turns },
        clock = { scope.testScheduler.currentTime },
        isDebugBuild = isDebugBuild,
    )

    fun smoke(): List<String> =
        logger.lines.filter { it.startsWith(SMOKE) }.map { it.removePrefix(SMOKE) }

    companion object {
        const val SMOKE = "D/VaniGuru: SMOKE "
    }
}
