package com.vaniguru.app.engine.llm

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** Model-file discovery (docs/KRD.md §4.1) against a real temporary directory. */
class LlmEngineFactoryTest {

    private lateinit var modelsDir: File

    @Before
    fun createModelsDir() {
        modelsDir = Files.createTempDirectory("vaniguru-models").toFile()
    }

    @After
    fun deleteModelsDir() {
        modelsDir.deleteRecursively()
    }

    private fun modelFile(name: String, bytes: Int): File =
        File(modelsDir, name).apply { writeBytes(ByteArray(bytes)) }

    @Test
    fun `finds nothing when the models directory does not exist`() {
        assertNull(LlmEngineFactory.findModelFile(File(modelsDir, "missing")))
    }

    @Test
    fun `finds nothing in an empty directory`() {
        assertNull(LlmEngineFactory.findModelFile(modelsDir))
    }

    @Test
    fun `finds nothing when given a file instead of a directory`() {
        val notADirectory = modelFile("gemma-3n-E2B-it.litertlm", bytes = 8)

        assertNull(LlmEngineFactory.findModelFile(notADirectory))
    }

    @Test
    fun `prefers the Gemma 3n E2B model over a larger one`() {
        modelFile("zzz-huge-model.litertlm", bytes = 4096)
        val preferred = modelFile("gemma-3n-E2B-it.litertlm", bytes = 16)

        assertEquals(preferred, LlmEngineFactory.findModelFile(modelsDir))
    }

    @Test
    fun `falls back to any other litertlm model`() {
        val light = modelFile("gemma-3-270m-it.litertlm", bytes = 32)

        assertEquals(light, LlmEngineFactory.findModelFile(modelsDir))
    }

    @Test
    fun `picks the largest model when the preferred one is absent`() {
        modelFile("gemma-3-270m-it.litertlm", bytes = 32)
        val largest = modelFile("gemma-3-1b-it.litertlm", bytes = 512)
        modelFile("tiny.litertlm", bytes = 1)

        assertEquals(largest, LlmEngineFactory.findModelFile(modelsDir))
    }

    @Test
    fun `breaks a size tie by file name`() {
        modelFile("b-model.litertlm", bytes = 64)
        val first = modelFile("a-model.litertlm", bytes = 64)

        assertEquals(first, LlmEngineFactory.findModelFile(modelsDir))
    }

    @Test
    fun `ignores other files empty files and directories`() {
        modelFile("gemma-3n-E2B-it.task", bytes = 2048)
        modelFile("README.txt", bytes = 2048)
        modelFile("gemma-3n-E2B-it.litertlm.part", bytes = 2048)
        modelFile("gemma-3n-E2B-it.litertlm", bytes = 0)
        File(modelsDir, "folder.litertlm").mkdir()
        File(modelsDir, "sherpa-stt").mkdir()

        assertNull(LlmEngineFactory.findModelFile(modelsDir))

        val usable = modelFile("usable.litertlm", bytes = 4)
        assertEquals(usable, LlmEngineFactory.findModelFile(modelsDir))
    }
}
