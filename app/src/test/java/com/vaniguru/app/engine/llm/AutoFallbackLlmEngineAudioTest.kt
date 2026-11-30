package com.vaniguru.app.engine.llm

import com.vaniguru.app.util.RecordingVgLogger
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The members version 2 added to LlmEngine (docs/KRD.md §10.1, §10.8): `isGenerative`,
 * `supportsAudio` and `transcribe` are forwarded to whichever engine is active.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AutoFallbackLlmEngineAudioTest {

    private class Model : LlmEngine {
        override val engineLabel = "LiteRT-LM"
        override var isGenerative = true
        override var supportsAudio = true
        var initResult: Result<Unit> = Result.success(Unit)
        var transcript: Result<String> = Result.success("Sound kya hai?")
        var transcribeThrows: Throwable? = null
        var gate: CompletableDeferred<Unit>? = null
        var streamFailure: Throwable? = null
        val wavs = ArrayList<ByteArray>()
        val hints = ArrayList<String>()
        var closeCount = 0

        override suspend fun initialize(): Result<Unit> = initResult

        override fun generateStream(prompt: String, maxTokens: Int): Flow<String> = flow {
            emit("Namaste ")
            streamFailure?.let { throw it }
            emit("bachcho. ")
        }

        override suspend fun transcribe(wav: ByteArray, languageHint: String): Result<String> {
            wavs += wav
            hints += languageHint
            gate?.await()
            transcribeThrows?.let { throw it }
            return transcript
        }

        override fun cancelCurrentGeneration() = Unit
        override fun onTrimMemory() = Unit
        override fun close() {
            closeCount++
        }
    }

    private val logger = RecordingVgLogger()
    private val wav = ByteArray(48) { it.toByte() }
    private lateinit var modelsDir: File

    @Before
    fun createModelsDir() {
        modelsDir = Files.createTempDirectory("vaniguru-models").toFile()
    }

    @After
    fun deleteModelsDir() {
        modelsDir.deleteRecursively()
    }

    private fun putModel() = File(modelsDir, LlmEngineFactory.PREFERRED_MODEL_FILE).writeBytes(ByteArray(4))

    private fun TestScope.engine(model: Model) = AutoFallbackLlmEngine(
        modelsDir = { modelsDir },
        logger = logger,
        fallback = OfflineRagFallbackEngine(wordDelayMs = 1L),
        ioDispatcher = StandardTestDispatcher(testScheduler),
        createPrimary = { model },
    )

    @Test
    fun `before initialize and without a model the engine is the offline fallback`() = runTest {
        val engine = engine(Model())
        assertFalse(engine.isGenerative)
        assertFalse(engine.supportsAudio)

        engine.initialize()

        assertEquals("Offline RAG", engine.engineLabel)
        assertFalse(engine.isGenerative)
        assertFalse(engine.supportsAudio)
        val result = engine.transcribe(wav, "Hindi or Hinglish")
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is UnsupportedOperationException)
    }

    @Test
    fun `with a loaded model the three members are the model's own`() = runTest {
        putModel()
        val model = Model()
        val engine = engine(model)
        engine.initialize()

        assertEquals("LiteRT-LM", engine.engineLabel)
        assertTrue(engine.isGenerative)
        assertTrue(engine.supportsAudio)
        assertEquals(Result.success("Sound kya hai?"), engine.transcribe(wav, "Tamil"))
        assertSame(wav, model.wavs.single())
        assertEquals(listOf("Tamil"), model.hints)

        // Read through every time, not cached: the model can drop audio on its own.
        model.supportsAudio = false
        assertFalse(engine.supportsAudio)
        assertTrue(engine.isGenerative)
    }

    @Test
    fun `a text-only model is generative without audio`() = runTest {
        putModel()
        val engine = engine(Model().apply { supportsAudio = false })
        engine.initialize()

        assertTrue(engine.isGenerative)
        assertFalse(engine.supportsAudio)
    }

    @Test
    fun `a model that fails to load leaves the fallback's answers`() = runTest {
        putModel()
        val model = Model().apply { initResult = Result.failure(IllegalStateException("no memory")) }
        val engine = engine(model)
        engine.initialize()

        assertFalse(engine.isGenerative)
        assertFalse(engine.supportsAudio)
        assertTrue(engine.transcribe(wav, "Hindi").isFailure)
        assertTrue(model.wavs.isEmpty())
    }

    @Test
    fun `a failed transcription fails that utterance and keeps the model`() = runTest {
        putModel()
        val model = Model().apply { transcript = Result.failure(IllegalStateException("decoder")) }
        val engine = engine(model)
        engine.initialize()

        assertTrue(engine.transcribe(wav, "Hindi").isFailure)

        assertTrue(engine.isGenerative)
        assertTrue(engine.supportsAudio)
        assertEquals("LiteRT-LM", engine.engineLabel)
        assertEquals(0, model.closeCount)
    }

    @Test
    fun `an engine that throws from transcribe is turned into a failure`() = runTest {
        putModel()
        val model = Model().apply { transcribeThrows = IllegalStateException("native") }
        val engine = engine(model)
        engine.initialize()

        val result = engine.transcribe(wav, "Hindi")

        assertEquals("native", result.exceptionOrNull()?.message)
        assertTrue(engine.isGenerative)
        assertEquals(0, model.closeCount)
    }

    @Test
    fun `cancelling a transcription is cancellation, not a failure`() = runTest {
        putModel()
        val model = Model().apply { gate = CompletableDeferred() }
        val engine = engine(model)
        engine.initialize()

        val pending = async { engine.transcribe(wav, "Hindi") }
        runCurrent()
        pending.cancel()
        runCurrent()

        assertTrue(pending.isCancelled)
        assertTrue(pending.getCompletionExceptionOrNull() is CancellationException)
        assertTrue(engine.isGenerative)
    }

    @Test
    fun `once the model is retired mid-answer the three members turn off`() = runTest {
        putModel()
        val model = Model().apply { streamFailure = IllegalStateException("gpu lost") }
        val engine = engine(model)
        engine.initialize()
        assertTrue(engine.isGenerative)

        val prompt = "x\n${LlmPromptProtocol.wrapGrounded("Dhoop se khana banta hai.")}\nLearner: y"
        engine.generateStream(prompt).toList()

        assertEquals("Offline RAG", engine.engineLabel)
        assertFalse(engine.isGenerative)
        assertFalse(engine.supportsAudio)
        assertTrue(engine.transcribe(wav, "Hindi").isFailure)
        assertEquals(1, model.closeCount)
        assertTrue(model.wavs.isEmpty())
    }

    @Test
    fun `a transient failure keeps the model and its audio`() = runTest {
        putModel()
        val model = Model().apply { streamFailure = LlmGenerationException("slow to stop", transient = true) }
        val engine = engine(model)
        engine.initialize()

        engine.generateStream("x\n${LlmPromptProtocol.wrapGrounded("Dhoop.")}").toList()

        assertTrue(engine.isGenerative)
        assertTrue(engine.supportsAudio)
        assertEquals(0, model.closeCount)
    }

    @Test
    fun `the offline fallback engine itself is not generative and cannot transcribe`() = runTest {
        val fallback = OfflineRagFallbackEngine()
        assertFalse(fallback.isGenerative)
        assertFalse(fallback.supportsAudio)
        assertTrue(fallback.transcribe(wav, "Hindi").exceptionOrNull() is UnsupportedOperationException)
    }
}
