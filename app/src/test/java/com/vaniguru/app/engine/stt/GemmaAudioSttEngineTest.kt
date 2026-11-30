package com.vaniguru.app.engine.stt

import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.engine.audio.AudioCaptureFailure
import com.vaniguru.app.engine.audio.AudioCaptureManager
import com.vaniguru.app.engine.audio.AudioLevelMeter
import com.vaniguru.app.engine.llm.LlmEngine
import com.vaniguru.app.util.RecordingVgLogger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val FRAME = AudioLevelMeter.FRAME_SAMPLES
private const val FRAME_MS = AudioLevelMeter.FRAME_MS.toLong()

/** A scripted microphone: the test plays frames into whichever listener holds it. */
private class FakeMic : MicCapture {
    var listener: AudioCaptureManager.Listener? = null
    var startCount = 0
    var stopCount = 0
    var releaseCount = 0
    val open: Boolean get() = listener != null

    override fun start(listener: AudioCaptureManager.Listener) {
        startCount++
        this.listener = listener
    }

    override fun stop() {
        stopCount++
        listener = null
    }

    override fun release() {
        releaseCount++
        listener = null
    }
}

/** An LLM that only transcribes. */
private class TranscribingLlm(private val mic: FakeMic) : LlmEngine {
    override val engineLabel = "LiteRT-LM"
    override val isGenerative = true
    override val supportsAudio = true

    var result: Result<String> = Result.success("Bharat ki rajdhani kya hai")
    var thrown: Throwable? = null

    /** When set, [transcribe] suspends until it completes. */
    var gate: CompletableDeferred<Unit>? = null
    val wavs = ArrayList<ByteArray>()
    val hints = ArrayList<String>()
    var micOpenWhenAsked: Boolean? = null
    var cancelled = false

    override suspend fun initialize(): Result<Unit> = Result.success(Unit)
    override fun generateStream(prompt: String, maxTokens: Int): Flow<String> = emptyFlow()

    override suspend fun transcribe(wav: ByteArray, languageHint: String): Result<String> {
        wavs += wav
        hints += languageHint
        micOpenWhenAsked = mic.open
        try {
            gate?.await()
        } catch (e: kotlinx.coroutines.CancellationException) {
            cancelled = true
            throw e
        }
        thrown?.let { throw it }
        return result
    }

    override fun cancelCurrentGeneration() = Unit
    override fun onTrimMemory() = Unit
    override fun close() = Unit
}

/**
 * Speech recognition through the model with a fake microphone and a fake model
 * (docs/KRD.md §10.4, §10.8): transcript, silence, blank transcript, failure, and that the
 * microphone is always given back.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GemmaAudioSttEngineTest {

    private class Rig(scope: TestScope) {
        val mic = FakeMic()
        val llm = TranscribingLlm(mic)
        val logger = RecordingVgLogger()
        var now = 10_000L
        val engine = GemmaAudioSttEngine(mic, llm, logger, clock = { now })
        private val test = scope

        fun listen(language: AppLanguage = AppLanguage.HINGLISH): Deferred<List<SttEvent>> {
            val events = (test as CoroutineScope).async { engine.listen(language).toList() }
            test.runCurrent()
            return events
        }

        /** Plays [ms] of audio at [amplitude] in 50 ms frames, the way the capture thread does. */
        fun play(ms: Long, amplitude: Int) {
            val frame = ShortArray(FRAME) { if (it % 2 == 0) amplitude.toShort() else (-amplitude).toShort() }
            repeat((ms / FRAME_MS).toInt()) {
                val listener = mic.listener ?: return
                now += FRAME_MS
                listener.onPcm(frame, FRAME)
                listener.onLevel(AudioLevelMeter.levelDb(frame, FRAME))
            }
        }

        fun speak(ms: Long) = play(ms, amplitude = 8_000)
        fun quiet(ms: Long) = play(ms, amplitude = 10)

        fun lines(prefix: String): List<String> =
            logger.lines.filter { it.contains("GemmaAudioSttEngine: $prefix") }.map { it.substringAfter(": ") }
    }

    private fun sttTest(block: suspend Rig.(TestScope) -> Unit) = runTest { Rig(this).block(this) }

    @Test
    fun `speech then release is transcribed by the model and ends with Final at confidence 1`() = sttTest { scope ->
        val events = listen()
        assertEquals(1, mic.startCount)
        speak(1_000)
        assertTrue(engine.levelDb.value > AudioLevelMeter.SILENCE_THRESHOLD_DB)

        engine.stopListening()
        scope.runCurrent()

        assertEquals(listOf<SttEvent>(SttEvent.Final("Bharat ki rajdhani kya hai", 1f)), events.await())
        // The microphone was free before the model was asked anything.
        assertEquals(false, llm.micOpenWhenAsked)
        assertEquals(1, mic.stopCount)
        assertEquals(0f, engine.levelDb.value)
        assertEquals(listOf("Hindi or Hinglish"), llm.hints)

        // One second of 16 kHz mono 16-bit audio in a WAV file.
        val wav = llm.wavs.single()
        assertEquals(PcmWav.HEADER_BYTES + 16_000 * 2, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals(0x80.toByte(), wav[24]) // 16000 = 0x3E80, little-endian
        assertEquals(0x3E.toByte(), wav[25])
        assertEquals(listOf("stt.audio ms=1000 bytes=${wav.size}"), lines("stt.audio"))
        assertEquals(listOf("stt.transcript chars=26 ms=0"), lines("stt.transcript"))
        assertTrue(lines("stt.error").isEmpty())
    }

    @Test
    fun `the utterance ends by itself two seconds after the speaker goes quiet`() = sttTest { scope ->
        val events = listen()
        quiet(500)
        speak(600)
        quiet(GemmaAudioSttEngine.END_OF_SPEECH_SILENCE_MS - FRAME_MS)
        scope.runCurrent()
        assertFalse(events.isCompleted)

        quiet(FRAME_MS)
        scope.runCurrent()

        assertEquals(listOf<SttEvent>(SttEvent.Final("Bharat ki rajdhani kya hai", 1f)), events.await())
        // The clip is the speech with 300 ms of padding on each side, not the whole recording.
        val samples = (llm.wavs.single().size - PcmWav.HEADER_BYTES) / 2
        assertEquals((300 + 600 + 300) * 16, samples)
        assertEquals(1, mic.stopCount)
    }

    @Test
    fun `four seconds in which nobody speaks end with SILENCE_TIMEOUT and no model call`() = sttTest { scope ->
        val events = listen()
        quiet(AudioLevelMeter.SILENCE_TIMEOUT_MS - FRAME_MS)
        scope.runCurrent()
        assertFalse(events.isCompleted)

        quiet(FRAME_MS)
        scope.runCurrent()

        assertEquals(listOf<SttEvent>(SttEvent.Error(SttError.SILENCE_TIMEOUT)), events.await())
        assertTrue(llm.wavs.isEmpty())
        assertEquals(1, mic.stopCount)
        assertEquals(1, lines("stt.error").size)
    }

    @Test
    fun `a microphone that delivers nothing at all still times out`() = sttTest { scope ->
        val events = listen()
        now += AudioLevelMeter.SILENCE_TIMEOUT_MS
        scope.advanceTimeBy(300)
        scope.runCurrent()

        assertEquals(listOf<SttEvent>(SttEvent.Error(SttError.SILENCE_TIMEOUT)), events.await())
        assertEquals(1, mic.stopCount)
    }

    @Test
    fun `less than 300 ms of speech before release is NO_SPEECH`() = sttTest { scope ->
        val events = listen()
        quiet(400)
        speak(250)
        quiet(200)

        engine.stopListening()
        scope.runCurrent()

        assertEquals(listOf<SttEvent>(SttEvent.Error(SttError.NO_SPEECH)), events.await())
        assertTrue(llm.wavs.isEmpty())
        assertEquals(1, mic.stopCount)
    }

    @Test
    fun `exactly 300 ms of speech is enough to transcribe`() = sttTest { scope ->
        val events = listen()
        speak(GemmaAudioSttEngine.MIN_SPEECH_MS)
        engine.stopListening()
        scope.runCurrent()

        assertTrue(events.await().single() is SttEvent.Final)
    }

    @Test
    fun `a blank transcript is LOW_CONFIDENCE`() = sttTest { scope ->
        llm.result = Result.success("   \n ")
        val events = listen()
        speak(800)
        engine.stopListening()
        scope.runCurrent()

        assertEquals(listOf<SttEvent>(SttEvent.Error(SttError.LOW_CONFIDENCE)), events.await())
        assertEquals(1, llm.wavs.size)
        assertTrue(lines("stt.transcript").isEmpty())
        assertEquals(1, lines("stt.error").size)
    }

    @Test
    fun `the transcript is trimmed`() = sttTest { scope ->
        llm.result = Result.success("  Sound kya hai?\n")
        val events = listen()
        speak(800)
        engine.stopListening()
        scope.runCurrent()

        assertEquals(listOf<SttEvent>(SttEvent.Final("Sound kya hai?", 1f)), events.await())
    }

    @Test
    fun `a failed transcription is LOW_CONFIDENCE`() = sttTest { scope ->
        llm.result = Result.failure(IllegalStateException("no audio encoder"))
        val events = listen()
        speak(800)
        engine.stopListening()
        scope.runCurrent()

        assertEquals(listOf<SttEvent>(SttEvent.Error(SttError.LOW_CONFIDENCE)), events.await())
        assertEquals(1, mic.stopCount)
    }

    @Test
    fun `a model that throws from transcribe is LOW_CONFIDENCE too`() = sttTest { scope ->
        llm.thrown = IllegalStateException("native crash")
        val events = listen()
        speak(800)
        engine.stopListening()
        scope.runCurrent()

        assertEquals(listOf<SttEvent>(SttEvent.Error(SttError.LOW_CONFIDENCE)), events.await())
    }

    @Test
    fun `cancelling the collector while recording releases the microphone`() = sttTest { scope ->
        val events = listen()
        speak(500)
        assertTrue(mic.open)

        events.cancel()
        scope.runCurrent()

        assertFalse(mic.open)
        assertEquals(1, mic.stopCount)
        assertEquals(0f, engine.levelDb.value)
        assertTrue(llm.wavs.isEmpty())
        // A late frame from the capture thread no longer moves the level meter.
        engine.stopListening()
        assertEquals(0f, engine.levelDb.value)
    }

    @Test
    fun `cancelling the collector while the model transcribes cancels the transcription`() = sttTest { scope ->
        llm.gate = CompletableDeferred()
        val events = listen()
        speak(800)
        engine.stopListening()
        scope.runCurrent()
        assertEquals(1, llm.wavs.size)
        assertFalse(mic.open)
        assertFalse(events.isCompleted)

        events.cancel()
        scope.runCurrent()

        assertTrue(llm.cancelled)
        assertTrue(events.isCancelled)
        assertEquals(1, mic.stopCount)
    }

    @Test
    fun `recording stops at the 20 second cap`() = sttTest { scope ->
        val events = listen()
        speak(GemmaAudioSttEngine.MAX_CAPTURE_MS - FRAME_MS)
        scope.runCurrent()
        assertFalse(events.isCompleted)

        speak(FRAME_MS)
        scope.runCurrent()

        assertTrue(events.await().single() is SttEvent.Final)
        assertEquals(PcmWav.HEADER_BYTES + 20 * 16_000 * 2, llm.wavs.single().size)
        assertEquals(listOf("stt.audio ms=20000 bytes=${llm.wavs.single().size}"), lines("stt.audio"))
    }

    @Test
    fun `a refused microphone is PERMISSION_DENIED and a broken one UNAVAILABLE`() = sttTest { scope ->
        var events = listen()
        mic.listener!!.onFailure(AudioCaptureFailure.PERMISSION_DENIED)
        scope.runCurrent()
        assertEquals(listOf<SttEvent>(SttEvent.Error(SttError.PERMISSION_DENIED)), events.await())

        events = listen()
        mic.listener!!.onFailure(AudioCaptureFailure.INIT_FAILED)
        scope.runCurrent()
        assertEquals(listOf<SttEvent>(SttEvent.Error(SttError.UNAVAILABLE)), events.await())
        assertTrue(llm.wavs.isEmpty())
    }

    @Test
    fun `each language gets its own hint`() = sttTest { scope ->
        for (language in AppLanguage.values()) {
            val events = listen(language)
            speak(500)
            engine.stopListening()
            scope.runCurrent()
            assertNotNull(events.await().single() as? SttEvent.Final)
        }
        assertEquals(
            listOf(
                "Hindi or Hinglish", "Hindi", "Tamil or Tamil mixed with English", "English", "Bengali", "Marathi",
                "Telugu", "Gujarati", "Urdu", "Kannada", "Odia", "Malayalam", "Punjabi", "Assamese",
            ),
            llm.hints,
        )
    }

    @Test
    fun `a second listen takes the microphone over and the first ends with OTHER`() = sttTest { scope ->
        val first = listen()
        speak(500)
        val second = listen()
        scope.runCurrent()

        assertEquals(listOf<SttEvent>(SttEvent.Error(SttError.OTHER)), first.await())
        assertEquals(2, mic.startCount)
        // The first session must not stop the capture that now belongs to the second.
        assertEquals(0, mic.stopCount)
        assertTrue(mic.open)

        speak(500)
        engine.stopListening()
        scope.runCurrent()
        assertTrue(second.await().single() is SttEvent.Final)
        assertEquals(1, mic.stopCount)
    }

    @Test
    fun `close ends a session in progress and refuses new ones`() = sttTest { scope ->
        val events = listen()
        speak(500)

        engine.close()
        scope.runCurrent()

        assertEquals(listOf<SttEvent>(SttEvent.Error(SttError.OTHER)), events.await())
        assertEquals(1, mic.releaseCount)
        assertTrue(llm.wavs.isEmpty())

        val after = listen()
        scope.runCurrent()
        assertEquals(listOf<SttEvent>(SttEvent.Error(SttError.OTHER)), after.await())
        assertEquals(1, mic.startCount)
    }

    @Test
    fun `stopListening with nothing in progress does nothing`() = sttTest {
        engine.stopListening()
        assertEquals(0, mic.stopCount)
        assertNull(mic.listener)
        assertEquals("GemmaAudioStt", engine.engineLabel)
    }
}
