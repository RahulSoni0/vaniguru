package com.vaniguru.app.engine.stt

import com.vaniguru.app.domain.AppLanguage
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SherpaModelsTest {
    private fun root(vararg asr: String, vad: Boolean = true): File {
        val dir = Files.createTempDirectory("sherpa").toFile()
        if (vad) File(dir, "vad").apply { mkdirs() }.resolve("silero_vad.onnx").writeText("x")
        for (name in asr) File(dir, "asr/$name").apply { mkdirs() }.also {
            it.resolve("model.int8.onnx").writeText("x"); it.resolve("tokens.txt").writeText("x")
        }
        return dir
    }

    @Test fun hindiModelServesHindiAndHinglish() {
        val models = SherpaModels(root("indicconformer-hi-ctc-int8"))
        assertEquals("indicconformer-hi-ctc-int8", models.asrDir(AppLanguage.HINDI)?.name)
        assertTrue(models.supports(AppLanguage.HINGLISH))
        assertFalse(models.supports(AppLanguage.TAMIL))
        assertFalse(models.supports(AppLanguage.ENGLISH))
    }

    @Test fun tamilNeedsItsOwnModel() {
        val models = SherpaModels(root("indicconformer-hi-ctc-int8", "indicconformer-ta-ctc-int8"))
        assertEquals("indicconformer-ta-ctc-int8", models.asrDir(AppLanguage.TAMIL)?.name)
    }

    @Test fun languageCodeMustBeAWholeToken() {
        // "chinese" contains "hi" but is not a Hindi model.
        assertNull(SherpaModels(root("chinese-ctc")).asrDir(AppLanguage.HINDI))
    }

    @Test fun noVadMeansNotSupported() {
        assertFalse(SherpaModels(root("indicconformer-hi-ctc-int8", vad = false)).supports(AppLanguage.HINDI))
    }

    @Test fun incompleteFolderIsIgnored() {
        val dir = root()
        File(dir, "asr/indicconformer-hi-ctc-int8").mkdirs()
        assertNull(SherpaModels(dir).asrDir(AppLanguage.HINDI))
    }
}
