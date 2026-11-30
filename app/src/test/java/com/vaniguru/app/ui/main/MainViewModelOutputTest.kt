package com.vaniguru.app.ui.main

import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.FakeTtsEngine
import com.vaniguru.app.domain.OrchestratorState
import com.vaniguru.app.domain.VoiceState
import com.vaniguru.app.session.OutputStatus
import com.vaniguru.app.session.RecordingStartController
import com.vaniguru.app.util.RecordingVgLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The Main screen's output notices and replays (docs/REVAMP_SPEC.md §5.7, O-9). */
@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelOutputTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val controller = RecordingStartController()
    private val logger = RecordingVgLogger()
    private val output = MutableStateFlow(OutputStatus())
    private var volumeZero = true
    private val replays = mutableListOf<String>()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel() = MainViewModel(
        controller = controller,
        progress = FakeTtsEngine(),
        logger = logger,
        output = output,
        replayOnce = {
            replays += "once"
            controller.calls += "replayOnce"
        },
        mediaVolumeZero = { volumeZero },
    )

    private fun TestScope.subscribe(viewModel: MainViewModel) {
        backgroundScope.launch(dispatcher) { viewModel.uiState.collect { } }
    }

    private fun state(change: OrchestratorState.() -> OrchestratorState) = controller.mutableState.update { it.change() }

    private fun smoke() = logger.lines.filter { "SMOKE" in it }.map { it.substringAfter("SMOKE ") }

    @Test
    fun `volume at 0 when a turn starts shows the Awaaz band hai row`() = runTest(dispatcher) {
        val viewModel = viewModel()
        subscribe(viewModel)
        assertFalse(viewModel.uiState.value.volumeZero)

        state { copy(voiceState = VoiceState.THINKING) }
        assertTrue(viewModel.uiState.value.volumeZero)
        state { copy(voiceState = VoiceState.SPEAKING, spokenText = "V = I × R hota hai.") }
        assertTrue(viewModel.uiState.value.volumeZero)
        assertEquals("logged once per turn", 1, smoke().count { it == "output.volume_zero" })
        assertEquals("Awaaz band hai — volume badhaiye", MainCopy.volumeZero(AppLanguage.HINGLISH))
    }

    @Test
    fun `the row goes once the volume is up`() = runTest(dispatcher) {
        val viewModel = viewModel()
        subscribe(viewModel)
        state { copy(voiceState = VoiceState.THINKING) }
        assertTrue(viewModel.uiState.value.volumeZero)

        volumeZero = false
        state { copy(voiceState = VoiceState.SPEAKING) }
        assertFalse(viewModel.uiState.value.volumeZero)
    }

    @Test
    fun `with the volume up nothing is shown`() = runTest(dispatcher) {
        volumeZero = false
        val viewModel = viewModel()
        subscribe(viewModel)
        state { copy(voiceState = VoiceState.THINKING) }
        assertFalse(viewModel.uiState.value.volumeZero)
        assertTrue(smoke().none { it == "output.volume_zero" })
    }

    @Test
    fun `text-only mode never warns about the volume`() = runTest(dispatcher) {
        output.value = OutputStatus(textOnly = true, chosen = true)
        val viewModel = viewModel()
        subscribe(viewModel)
        state { copy(voiceState = VoiceState.THINKING) }
        assertFalse(viewModel.uiState.value.volumeZero)
        assertTrue(viewModel.uiState.value.textOnly)
    }

    @Test
    fun `the no-voice notice and text-only reach the screen`() = runTest(dispatcher) {
        val viewModel = viewModel()
        subscribe(viewModel)
        output.value = OutputStatus(textOnly = true, noVoice = AppLanguage.TAMIL, noVoiceNotice = AppLanguage.TAMIL)
        assertEquals(AppLanguage.TAMIL, viewModel.uiState.value.output.noVoiceNotice)
        assertTrue(viewModel.uiState.value.textOnly)
        assertEquals(
            "Is phone par Tamil awaaz nahi hai — jawab padhkar dekhiye",
            MainCopy.noVoice(AppLanguage.HINGLISH, AppLanguage.TAMIL),
        )
    }

    @Test
    fun `Dobara lets the replay through before repeating, Dheere replays the same way`() {
        val viewModel = viewModel()
        viewModel.onDobaraBolo()
        assertEquals(listOf("replayOnce", "repeat"), controller.calls)

        controller.calls.clear()
        viewModel.onSlowReplay()
        assertEquals(listOf("toggleSlow", "replayOnce", "repeat"), controller.calls)
    }
}
