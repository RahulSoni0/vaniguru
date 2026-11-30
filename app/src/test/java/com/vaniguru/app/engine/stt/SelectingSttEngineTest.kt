package com.vaniguru.app.engine.stt

import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.util.RecordingVgLogger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class NamedStt(override val engineLabel: String) : SttEngine {
    val level = MutableStateFlow(0f)
    override val levelDb: StateFlow<Float> = level
    var listenCount = 0
    var stopCount = 0
    var closeCount = 0
    var closeFailure: RuntimeException? = null
    private val stop = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.UNLIMITED)

    /** When true a session waits for [stopListening] instead of ending at once. */
    var holdOpen = false

    override fun listen(language: AppLanguage): Flow<SttEvent> = flow {
        listenCount++
        if (holdOpen) stop.receive()
        emit(SttEvent.Final("heard by $engineLabel", 1f))
    }

    override fun stopListening() {
        stopCount++
        stop.trySend(Unit)
    }

    override fun close() {
        closeCount++
        closeFailure?.let { throw it }
    }
}

/** The factory's choice per listen() call (docs/KRD.md §10.4, §10.8). */
@OptIn(ExperimentalCoroutinesApi::class)
class SelectingSttEngineTest {
    private val android = NamedStt("AndroidOfflineStt")
    private val model = NamedStt("GemmaAudioStt")
    private val sherpa = NamedStt("SherpaOnnx")
    private val logger = RecordingVgLogger()
    private var modelHearsAudio = false
    private var sherpaFolder = false
    private var sherpaCreated = 0
    private var sherpaFailure: RuntimeException? = null

    private val engine = SelectingSttEngine(
        android = android,
        model = model,
        modelHearsAudio = { modelHearsAudio },
        sherpaUsable = { _ -> sherpaFolder },
        createSherpa = {
            sherpaCreated++
            sherpaFailure?.let { throw it }
            sherpa
        },
        logger = logger,
    )

    private suspend fun heardBy(): String =
        (engine.listen(AppLanguage.HINGLISH).toList().single() as SttEvent.Final).text.removePrefix("heard by ")

    @Test
    fun `the Android recogniser is used when there is no model audio and no Sherpa folder`() = runTest {
        assertEquals("AndroidOfflineStt", engine.engineLabel)
        assertEquals("AndroidOfflineStt", heardBy())
        assertEquals(0, model.listenCount)
        assertEquals(0, sherpaCreated)
    }

    @Test
    fun `the model is used once it reports audio and dropped again when it is retired`() = runTest {
        assertEquals("AndroidOfflineStt", heardBy())

        modelHearsAudio = true // the model finished loading
        assertEquals("GemmaAudioStt", heardBy())
        assertEquals("GemmaAudioStt", engine.engineLabel)

        modelHearsAudio = false // retired after a failure
        assertEquals("AndroidOfflineStt", heardBy())
        assertEquals(1, model.listenCount)
        assertEquals(2, android.listenCount)
        assertEquals(
            listOf("stt.engine AndroidOfflineStt", "stt.engine GemmaAudioStt", "stt.engine AndroidOfflineStt"),
            logger.lines.map { it.substringAfter(": ") },
        )
    }

    @Test
    fun `the Sherpa hook wins over the model when its folder exists and is built once`() = runTest {
        modelHearsAudio = true
        sherpaFolder = true

        assertEquals("SherpaOnnx", heardBy())
        assertEquals("SherpaOnnx", heardBy())
        assertEquals(1, sherpaCreated)
        assertEquals(0, model.listenCount)

        sherpaFolder = false // the folder was removed while the app runs
        assertEquals("GemmaAudioStt", heardBy())
    }

    @Test
    fun `a choice that cannot be evaluated counts as no`() = runTest {
        sherpaFolder = true
        sherpaFailure = IllegalStateException("bad model")
        modelHearsAudio = true
        assertEquals("GemmaAudioStt", heardBy())

        val broken = SelectingSttEngine(
            android = android,
            model = model,
            modelHearsAudio = { throw IllegalStateException("engine gone") },
            sherpaUsable = { _ -> throw SecurityException("unreadable") },
            createSherpa = { sherpa },
            logger = logger,
        )
        assertEquals(
            "AndroidOfflineStt",
            (broken.listen(AppLanguage.HINDI).toList().single() as SttEvent.Final).text.removePrefix("heard by "),
        )
    }

    @Test
    fun `the level and stopListening follow the engine that is listening`() = runTest {
        modelHearsAudio = true
        model.holdOpen = true
        val events = async { engine.listen(AppLanguage.HINGLISH).toList() }
        runCurrent()

        model.level.value = 61f
        android.level.value = 33f
        runCurrent()
        assertEquals(61f, engine.levelDb.value)

        engine.stopListening()
        runCurrent()

        assertEquals(1, model.stopCount)
        assertEquals(0, android.stopCount)
        assertTrue(events.await().single() is SttEvent.Final)
        assertEquals(0f, engine.levelDb.value)

        // Idle: nobody to stop, and a stray level from an idle engine is not shown.
        engine.stopListening()
        model.level.value = 70f
        runCurrent()
        assertEquals(1, model.stopCount)
        assertEquals(0f, engine.levelDb.value)
    }

    @Test
    fun `close closes every engine that exists even if one throws`() = runTest {
        sherpaFolder = true
        heardBy()
        model.closeFailure = IllegalStateException("already closed")

        engine.close()

        assertEquals(1, android.closeCount)
        assertEquals(1, model.closeCount)
        assertEquals(1, sherpa.closeCount)
    }
}
