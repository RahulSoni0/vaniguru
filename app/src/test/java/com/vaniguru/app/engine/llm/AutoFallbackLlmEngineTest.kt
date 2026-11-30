package com.vaniguru.app.engine.llm

import com.vaniguru.app.util.RecordingVgLogger
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The engine LlmEngineFactory.create() returns, with LiteRT-LM replaced by a scripted fake so the
 * discovery, delegation and degrade-to-fallback rules run on the JVM.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AutoFallbackLlmEngineTest {

    private val grounded = "Paudhe dhoop se apna khana banate hain. Ise photosynthesis kehte hain."
    private val groundedStream = grounded.split(" ").joinToString(separator = "") { "$it " }
    private val prompt =
        "Hinglish mein samjhao.\n${LlmPromptProtocol.wrapGrounded(grounded)}\nLearner: samjhao"

    private val logger = RecordingVgLogger()
    private val createdFor = mutableListOf<File>()
    private lateinit var modelsDir: File

    @Before
    fun createModelsDir() {
        modelsDir = Files.createTempDirectory("vaniguru-models").toFile()
    }

    @After
    fun deleteModelsDir() {
        modelsDir.deleteRecursively()
    }

    private fun putModel(name: String = LlmEngineFactory.PREFERRED_MODEL_FILE): File =
        File(modelsDir, name).apply { writeBytes(ByteArray(4)) }

    private fun TestScope.engineUnderTest(
        primary: FakeEngine,
        fallback: LlmEngine = OfflineRagFallbackEngine(wordDelayMs = 10L),
        createPrimary: (File) -> LlmEngine = { primary },
    ) = AutoFallbackLlmEngine(
        modelsDir = { modelsDir },
        logger = logger,
        fallback = fallback,
        ioDispatcher = StandardTestDispatcher(testScheduler),
        createPrimary = { modelFile ->
            createdFor += modelFile
            createPrimary(modelFile)
        },
    )

    private suspend fun LlmEngine.answer(): String =
        generateStream(prompt).toList().joinToString(separator = "")

    // ------------------------------------------------------------------ discovery and init

    @Test
    fun `runs on the offline fallback when no model file exists`() = runTest {
        val primary = FakeEngine()
        val engine = engineUnderTest(primary)

        assertTrue(engine.initialize().isSuccess)

        assertEquals("Offline RAG", engine.engineLabel)
        assertTrue(createdFor.isEmpty())
        assertTrue("D/LiteRtLlmEngine: model.absent" in logger.lines)
        assertEquals(groundedStream, engine.answer())
    }

    @Test
    fun `does not touch the models directory before initialize`() = runTest {
        var lookups = 0
        val engine = AutoFallbackLlmEngine(
            modelsDir = { lookups++; modelsDir },
            logger = logger,
            fallback = OfflineRagFallbackEngine(),
            ioDispatcher = StandardTestDispatcher(testScheduler),
            createPrimary = { FakeEngine() },
        )

        assertEquals(0, lookups)
        assertEquals("Offline RAG", engine.engineLabel)

        engine.initialize()
        assertEquals(1, lookups)
    }

    @Test
    fun `runs LiteRT-LM when a model is found and initialises`() = runTest {
        val modelFile = putModel()
        val primary = FakeEngine(stream = { flowOf("Paudhe ", "khana ", "banate ", "hain.") })
        val engine = engineUnderTest(primary)

        assertTrue(engine.initialize().isSuccess)

        assertEquals("LiteRT-LM", engine.engineLabel)
        assertEquals(listOf(modelFile), createdFor)
        assertTrue(
            "D/LiteRtLlmEngine: model.found path=${modelFile.absolutePath} bytes=4" in logger.lines,
        )
        assertEquals("Paudhe khana banate hain.", engine.answer())
        assertEquals(listOf(prompt), primary.prompts)
        assertEquals(0, primary.closeCalls)
    }

    @Test
    fun `hands the discovered lighter model to LiteRT-LM`() = runTest {
        val light = putModel("gemma-3-270m-it.litertlm")
        val engine = engineUnderTest(FakeEngine())

        engine.initialize()

        assertEquals(listOf(light), createdFor)
    }

    @Test
    fun `initialises only once`() = runTest {
        putModel()
        val primary = FakeEngine()
        val engine = engineUnderTest(primary)

        engine.initialize()
        engine.initialize()

        assertEquals(1, createdFor.size)
        assertEquals(1, primary.initCalls)
    }

    @Test
    fun `falls back and closes LiteRT-LM when it reports an init failure`() = runTest {
        putModel()
        val primary = FakeEngine(
            init = { Result.failure(IllegalStateException("gpu and cpu failed")) },
        )
        val engine = engineUnderTest(primary)

        assertTrue(engine.initialize().isSuccess)

        assertEquals("Offline RAG", engine.engineLabel)
        assertEquals(1, primary.closeCalls)
        assertEquals(groundedStream, engine.answer())
        assertTrue(primary.prompts.isEmpty())
    }

    @Test
    fun `falls back when the native library cannot be loaded`() = runTest {
        putModel()
        val primary = FakeEngine(
            init = { throw UnsatisfiedLinkError("liblitertlm_jni.so not found") },
        )
        val engine = engineUnderTest(primary)

        assertTrue(engine.initialize().isSuccess)

        assertEquals("Offline RAG", engine.engineLabel)
        assertEquals(1, primary.closeCalls)
        assertEquals(groundedStream, engine.answer())
    }

    @Test
    fun `falls back when LiteRT-LM cannot even be constructed`() = runTest {
        putModel()
        val engine = engineUnderTest(FakeEngine(), createPrimary = { error("no executor") })

        assertTrue(engine.initialize().isSuccess)

        assertEquals("Offline RAG", engine.engineLabel)
        assertEquals(groundedStream, engine.answer())
    }

    // ------------------------------------------------------------------ mid-stream failure

    @Test
    fun `finishes the answer from the fallback when LiteRT-LM fails mid sentence`() = runTest {
        putModel()
        val primary = FakeEngine(
            stream = {
                flow {
                    emit("Paudhe dhoop ")
                    emit("se apna kha")
                    throw LlmGenerationException("LiteRT-LM generation failed")
                }
            },
        )
        val engine = engineUnderTest(primary)
        engine.initialize()

        assertEquals("Paudhe dhoop se apna kha. $groundedStream", engine.answer())

        // LiteRT-LM is retired for the session; the next turn is pure fallback.
        assertEquals("Offline RAG", engine.engineLabel)
        assertEquals(1, primary.closeCalls)
        assertEquals(groundedStream, engine.answer())
        assertEquals(1, primary.prompts.size)
    }

    @Test
    fun `speaks only the fallback text when LiteRT-LM fails before its first token`() = runTest {
        putModel()
        val primary = FakeEngine(stream = { flow { throw IllegalStateException("native crash") } })
        val engine = engineUnderTest(primary)
        engine.initialize()

        assertEquals(groundedStream, engine.answer())
        assertEquals("Offline RAG", engine.engineLabel)
    }

    @Test
    fun `joins on a sentence boundary without adding punctuation`() = runTest {
        putModel()
        val afterSentence = FakeEngine(
            stream = { flow { emit("Pehla vakya."); throw IllegalStateException("boom") } },
        )
        val afterSpace = FakeEngine(
            stream = { flow { emit("Pehla vakya? "); throw IllegalStateException("boom") } },
        )

        val first = engineUnderTest(afterSentence).apply { initialize() }
        val second = engineUnderTest(afterSpace).apply { initialize() }

        assertEquals("Pehla vakya. $groundedStream", first.answer())
        assertEquals("Pehla vakya? $groundedStream", second.answer())
    }

    @Test
    fun `falls back when generateStream itself throws`() = runTest {
        putModel()
        val primary = FakeEngine(stream = { error("engine closed") })
        val engine = engineUnderTest(primary)
        engine.initialize()

        assertEquals(groundedStream, engine.answer())
        assertEquals(1, primary.closeCalls)
    }

    @Test
    fun `answers from the fallback when LiteRT-LM returns nothing but keeps it active`() = runTest {
        putModel()
        val primary = FakeEngine(stream = { flowOf(" ", "\n") })
        val engine = engineUnderTest(primary)
        engine.initialize()

        assertEquals(" \n$groundedStream", engine.answer())

        assertEquals("LiteRT-LM", engine.engineLabel)
        assertEquals(0, primary.closeCalls)
    }

    // ------------------------------------------------------------------ cancellation

    @Test
    fun `does not treat collector cancellation as an engine failure`() = runTest {
        putModel()
        val primary = FakeEngine(stream = { flow { emit("Paudhe "); awaitCancellation() } })
        val engine = engineUnderTest(primary)
        engine.initialize()
        val received = mutableListOf<String>()

        val job = launch { engine.generateStream(prompt).collect { received += it } }
        runCurrent()
        job.cancel()
        advanceUntilIdle()

        assertEquals(listOf("Paudhe "), received)
        assertTrue(job.isCancelled)
        assertEquals("LiteRT-LM", engine.engineLabel)
        assertEquals(0, primary.closeCalls)
    }

    @Test
    fun `lets an exception thrown by the collector pass through untouched`() = runTest {
        putModel()
        val primary = FakeEngine(stream = { flowOf("Paudhe ", "khana ") })
        val engine = engineUnderTest(primary)
        engine.initialize()
        val received = mutableListOf<String>()

        val thrown = runCatching {
            engine.generateStream(prompt).collect {
                received += it
                throw IllegalStateException("tts exploded")
            }
        }.exceptionOrNull()

        assertTrue(thrown is IllegalStateException)
        assertEquals("tts exploded", thrown?.message)
        assertEquals(listOf("Paudhe "), received)
        assertEquals("LiteRT-LM", engine.engineLabel)
        assertEquals(0, primary.closeCalls)
    }

    @Test
    fun `cancelCurrentGeneration reaches both engines and leaves the answer cut short`() = runTest {
        putModel()
        val nativeStopped = CompletableDeferred<Unit>()
        val primary = FakeEngine(stream = { flow { nativeStopped.await() } })
        val fallback = FakeEngine(label = "Offline RAG", stream = { flowOf("fallback ") })
        val engine = engineUnderTest(primary, fallback = fallback)
        engine.initialize()
        val received = mutableListOf<String>()

        val job = launch { engine.generateStream(prompt).collect { received += it } }
        runCurrent()
        engine.cancelCurrentGeneration()
        nativeStopped.complete(Unit) // LiteRT-LM ends a cancelled stream normally
        advanceUntilIdle()

        assertEquals(1, primary.cancelCalls)
        assertEquals(1, fallback.cancelCalls)
        assertTrue(job.isCompleted)
        assertFalse(job.isCancelled)
        assertTrue(received.isEmpty())
        assertTrue(fallback.prompts.isEmpty())
    }

    // ------------------------------------------------------------------ lifecycle

    @Test
    fun `forwards onTrimMemory without closing anything`() = runTest {
        putModel()
        val primary = FakeEngine()
        val fallback = FakeEngine(label = "Offline RAG")
        val engine = engineUnderTest(primary, fallback = fallback)
        engine.initialize()

        engine.onTrimMemory()

        assertEquals(1, primary.trimCalls)
        assertEquals(1, fallback.trimCalls)
        assertEquals(0, primary.closeCalls)
        assertEquals("LiteRT-LM", engine.engineLabel)
    }

    @Test
    fun `closes each engine exactly once`() = runTest {
        putModel()
        val primary = FakeEngine()
        val fallback = FakeEngine(label = "Offline RAG")
        val engine = engineUnderTest(primary, fallback = fallback)
        engine.initialize()

        engine.close()
        engine.close()

        assertEquals(1, primary.closeCalls)
        assertEquals(1, fallback.closeCalls)
    }

    @Test
    fun `survives an engine that throws from close`() = runTest {
        putModel()
        val primary = FakeEngine(onClose = { throw IllegalStateException("already closed") })
        val engine = engineUnderTest(primary)
        engine.initialize()

        engine.close()

        assertEquals(1, primary.closeCalls)
    }

    private class FakeEngine(
        label: String = "LiteRT-LM",
        private val init: () -> Result<Unit> = { Result.success(Unit) },
        private val stream: (String) -> Flow<String> = { emptyFlow() },
        private val onClose: () -> Unit = {},
    ) : LlmEngine {
        var initCalls = 0
        var cancelCalls = 0
        var trimCalls = 0
        var closeCalls = 0
        val prompts = mutableListOf<String>()

        override val engineLabel: String = label

        override suspend fun initialize(): Result<Unit> {
            initCalls++
            return init()
        }

        override fun generateStream(prompt: String, maxTokens: Int): Flow<String> {
            prompts += prompt
            return stream(prompt)
        }

        override fun cancelCurrentGeneration() {
            cancelCalls++
        }

        override fun onTrimMemory() {
            trimCalls++
        }

        override fun close() {
            closeCalls++
            onClose()
        }
    }
}
