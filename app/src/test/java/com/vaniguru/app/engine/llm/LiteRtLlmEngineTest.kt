package com.vaniguru.app.engine.llm

import com.vaniguru.app.util.RecordingVgLogger
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The LiteRT-LM native library does not exist on the JVM that runs unit tests, which makes this
 * the right place to pin down the failure contract: every path ends in a failed Result or a
 * failed flow, never in a throw or a hang. `preferGpu` is always passed, so android.os.Build is
 * never read. The engine owns a real thread, hence runBlocking with a timeout instead of runTest.
 */
class LiteRtLlmEngineTest {

    private val logger = RecordingVgLogger()
    private lateinit var workDir: File
    private var engine: LiteRtLlmEngine? = null

    @Before
    fun createWorkDir() {
        workDir = Files.createTempDirectory("vaniguru-litert").toFile()
    }

    @After
    fun cleanUp() {
        engine?.close()
        workDir.deleteRecursively()
    }

    private fun engineFor(modelFile: File, preferGpu: Boolean): LiteRtLlmEngine =
        LiteRtLlmEngine(
            modelFile = modelFile,
            cacheDir = File(workDir, "cache"),
            logger = logger,
            preferGpu = preferGpu,
        ).also { engine = it }

    private fun unloadableModel(): File =
        File(workDir, "gemma-3n-E2B-it.litertlm").apply { writeBytes(ByteArray(16)) }

    private fun <T> withinTimeout(block: suspend () -> T): T =
        runBlocking { withTimeout(TIMEOUT_MS) { block() } }

    private fun logged(fragment: String): Boolean = logger.lines.any { fragment in it }

    @Test
    fun `reports the LiteRT label`() {
        assertEquals("LiteRT-LM", engineFor(unloadableModel(), preferGpu = false).engineLabel)
    }

    @Test
    fun `fails initialisation when the model file is missing`() {
        val subject = engineFor(File(workDir, "absent.litertlm"), preferGpu = false)

        val result = withinTimeout { subject.initialize() }

        assertTrue(result.isFailure)
        assertTrue(logged("W/LiteRtLlmEngine: init.failed "))
        assertFalse(logged("init.ok"))
    }

    @Test
    fun `fails initialisation instead of throwing when the runtime cannot load`() {
        val subject = engineFor(unloadableModel(), preferGpu = false)

        val result = withinTimeout { subject.initialize() }

        assertTrue(result.isFailure)
        assertTrue(logged("backend.failed backend=CPU"))
        assertFalse(logged("backend.failed backend=GPU"))
        assertTrue(logged("W/LiteRtLlmEngine: init.failed "))
    }

    @Test
    fun `tries the GPU backend first and then CPU on a device`() {
        val subject = engineFor(unloadableModel(), preferGpu = true)

        val result = withinTimeout { subject.initialize() }

        assertTrue(result.isFailure)
        val attempts = logger.lines.filter { "backend.failed" in it }
        assertEquals(2, attempts.size)
        assertTrue("backend=GPU" in attempts[0])
        assertTrue("backend=CPU" in attempts[1])
    }

    @Test
    fun `fails the stream when the engine never initialised`() {
        val subject = engineFor(unloadableModel(), preferGpu = false)

        val failure = withinTimeout {
            runCatching { subject.generateStream("Ohm's law samjhao").toList() }.exceptionOrNull()
        }

        assertTrue(failure is LlmGenerationException)
    }

    @Test
    fun `tolerates cancel and trim with nothing running`() {
        val subject = engineFor(unloadableModel(), preferGpu = false)

        subject.cancelCurrentGeneration()
        subject.onTrimMemory()

        // Still answers afterwards: the owner thread survived both requests.
        assertTrue(withinTimeout { subject.initialize() }.isFailure)
    }

    @Test
    fun `closes once and stays inert afterwards`() {
        val subject = engineFor(unloadableModel(), preferGpu = false)

        subject.close()
        subject.close()
        subject.cancelCurrentGeneration()
        subject.onTrimMemory()

        assertTrue(withinTimeout { subject.initialize() }.isFailure)
        val failure = withinTimeout {
            runCatching { subject.generateStream("Ohm's law samjhao").toList() }.exceptionOrNull()
        }
        assertTrue(failure is LlmGenerationException)
        assertFalse(logged("init.ok"))
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
    }
}
