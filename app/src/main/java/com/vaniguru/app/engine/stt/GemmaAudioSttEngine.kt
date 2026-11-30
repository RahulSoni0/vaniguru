package com.vaniguru.app.engine.stt

import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.engine.audio.AudioCaptureFailure
import com.vaniguru.app.engine.audio.AudioCaptureManager
import com.vaniguru.app.engine.audio.AudioLevelMeter
import com.vaniguru.app.engine.llm.LlmEngine
import com.vaniguru.app.util.VgLogger
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The microphone as [GemmaAudioSttEngine] needs it. [AudioCaptureManager] in the app; a scripted
 * fake in unit tests, where no Android audio stack exists.
 */
internal interface MicCapture {
    /** Start delivering 16 kHz mono frames to [listener], replacing any capture in progress. */
    fun start(listener: AudioCaptureManager.Listener)

    /** Stop capturing and free the microphone. No-op when idle. */
    fun stop()

    /** Stop and wait until the microphone has really been freed. */
    fun release()
}

private class AudioCaptureManagerMic(private val manager: AudioCaptureManager) : MicCapture {
    override fun start(listener: AudioCaptureManager.Listener) = manager.start(listener)
    override fun stop() = manager.stop()
    override fun release() = manager.release()
}

/**
 * Speech recognition through the language model's own audio encoder (docs/KRD.md §10.4), for
 * devices where the model hears better than the platform recogniser, or where there is no
 * recogniser at all.
 *
 * One [listen] call is two phases:
 *
 * 1. **Capture.** [AudioCaptureManager] owns the microphone and delivers 16 kHz mono PCM in
 *    50 ms frames. Each frame is measured on the [AudioLevelMeter] scale, published through
 *    [levelDb] and kept. Capture ends when the caller calls [stopListening], after
 *    [AudioLevelMeter.SILENCE_TIMEOUT_MS] in which nobody spoke, [END_OF_SPEECH_SILENCE_MS]
 *    after the speaker went quiet, or at the [MAX_CAPTURE_MS] hard cap. The microphone is
 *    released the moment capture ends, before the model is asked anything.
 * 2. **Transcription.** The speech, with the silence around it trimmed off, is wrapped as a WAV
 *    file ([PcmWav]) and handed to [LlmEngine.transcribe].
 *
 * Terminal events:
 *
 * | Outcome                                                        | Event                       |
 * | :------------------------------------------------------------- | :-------------------------- |
 * | The model returned words                                       | `Final(text, 1f)`           |
 * | The silence timer ran out and nobody had spoken                | `Error(SILENCE_TIMEOUT)`    |
 * | Capture ended otherwise with under [MIN_SPEECH_MS] of speech   | `Error(NO_SPEECH)`          |
 * | The model returned nothing, or transcription failed            | `Error(LOW_CONFIDENCE)`     |
 * | RECORD_AUDIO is not granted                                    | `Error(PERMISSION_DENIED)`  |
 * | The microphone could not be opened or stopped delivering       | `Error(UNAVAILABLE)`        |
 * | A newer [listen] took over, or the engine was closed           | `Error(OTHER)`              |
 *
 * "Speech" is audio at or above [AudioLevelMeter.SILENCE_THRESHOLD_DB], the same noise floor
 * the rest of the app uses.
 *
 * Threading: frames arrive on the capture thread and are folded into the session under its own
 * lock; everything else runs in the collector's coroutine and never blocks, so the flow is safe
 * to collect on the main dispatcher. Cancelling the collector releases the microphone before
 * the cancellation returns, and cancels a transcription in progress. Nothing here throws.
 */
class GemmaAudioSttEngine internal constructor(
    private val mic: MicCapture,
    private val llm: LlmEngine,
    private val logger: VgLogger,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /**
     * Turns the captured speech into text. Null means the language model's audio encoder
     * ([LlmEngine.transcribe]); the Sherpa-ONNX path passes a [ClipTranscriber] and reuses this
     * class's capture, end-pointing and event contract unchanged (docs/KRD.md §12).
     */
    private val transcriber: ClipTranscriber? = null,
) : SttEngine {

    constructor(audioCapture: AudioCaptureManager, llm: LlmEngine, logger: VgLogger) :
        this(AudioCaptureManagerMic(audioCapture), llm, logger)

    /** Capture as above, transcription by [transcriber] instead of the language model. */
    constructor(audioCapture: AudioCaptureManager, transcriber: ClipTranscriber, llm: LlmEngine, logger: VgLogger) :
        this(AudioCaptureManagerMic(audioCapture), llm, logger, transcriber = transcriber)

    private val _levelDb = MutableStateFlow(0f)

    /** Guards [activeSession] and every call that starts or stops the microphone. */
    private val micLock = Any()
    private var activeSession: Session? = null

    @Volatile
    private var closed = false

    override val engineLabel: String = transcriber?.label ?: ENGINE_LABEL

    override val levelDb: StateFlow<Float> = _levelDb.asStateFlow()

    override fun listen(language: AppLanguage): Flow<SttEvent> = flow {
        val session = Session(language)
        val event = try {
            val end = record(session)
            val clip = session.clip()
            if (mayHoldSpeech(end) && clip.voicedMs >= MIN_SPEECH_MS) {
                transcribe(clip, language)
            } else {
                verdict(end, clip.voicedMs)
            }
        } finally {
            // Normal end, failure or a cancelled collector: the microphone is free after this.
            leave(session)
        }
        emit(event)
    }

    override fun stopListening() {
        synchronized(micLock) { activeSession }?.finish(End.Stopped)
    }

    override fun prepare(language: AppLanguage) {
        transcriber?.prepare(language)
    }

    @Volatile private var patient = false

    override fun setPatientEndpoint(patient: Boolean) {
        this.patient = patient
    }

    @Volatile private var endpointAt = 0L

    override val lastEndpointAtMs: Long get() = endpointAt

    /** A3: the VAD endpointer for one capture, or null (energy timer only). */
    private fun newEndpointer(): VadEndpointer? {
        if (!com.vaniguru.app.domain.VoiceFlags.vadEndpoint) return null
        val probe = try {
            transcriber?.vadProbe()
        } catch (e: RuntimeException) {
            logger.w(TAG, "stt.vad unavailable", e)
            null
        } ?: return null
        val wait = if (patient) VadEndpointer.PATIENT_END_SILENCE_MS else VadEndpointer.END_SILENCE_MS
        return VadEndpointer(probe, wait).also { it.reset() }
    }

    override fun close() {
        closed = true
        synchronized(micLock) { activeSession }?.finish(End.Closed)
        mic.release()
        transcriber?.close()
    }

    // ---------------------------------------------------------------------------------------
    // Collector's coroutine
    // ---------------------------------------------------------------------------------------

    /** Records until something ends the capture, frees the microphone, and says what ended it. */
    private suspend fun record(session: Session): End {
        if (!enter(session)) return End.Closed
        logger.d(TAG, "stt.start lang=${session.language.sttTag} vad=${session.hasVad}")
        return try {
            awaitEnd(session).also { end ->
                if (end == End.EndOfSpeech || end == End.Stopped) {
                    endpointAt = clock()
                    logger.d(TAG, "stt.endpoint ${session.endpointSummary(end)}")
                }
            }
        } finally {
            // Mark the session done first, so a frame still in flight cannot move the level
            // meter after it has been reset. A no-op when the capture ended by itself.
            session.finish(End.Abandoned)
            stopMic(session)
        }
    }

    private suspend fun awaitEnd(session: Session): End {
        while (true) {
            val signalled = withTimeoutOrNull(WATCHDOG_INTERVAL_MS) { session.ended.await() }
            if (signalled != null) return signalled
            // Covers a microphone that goes quiet without delivering any frame at all.
            session.overdue()?.let { session.finish(it) }
        }
    }

    private suspend fun transcribe(clip: Clip, language: AppLanguage): SttEvent {
        val wav = PcmWav.encode(clip.samples, sampleRateHz = AudioLevelMeter.SAMPLE_RATE_HZ)
        logger.d(TAG, "stt.audio ms=${clip.durationMs} bytes=${wav.size}")
        val startedAt = clock()
        val result = try {
            transcriber?.transcribe(clip.samples, language) ?: llm.transcribe(wav, languageHint(language))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The contract says transcribe never throws; an engine that does must not crash us.
            Result.failure<String>(e)
        }
        val failure = result.exceptionOrNull()
        if (failure != null) {
            return errorEvent(
                SttError.LOW_CONFIDENCE,
                "transcribe failed: ${failure.javaClass.simpleName}: ${failure.message}",
            )
        }
        val text = result.getOrNull().orEmpty().trim()
        if (text.isEmpty()) return errorEvent(SttError.LOW_CONFIDENCE, "blank transcript")
        logger.d(TAG, "stt.transcript chars=${text.length} ms=${clock() - startedAt}")
        return SttEvent.Final(text, CONFIDENCE_UNKNOWN)
    }

    /** The terminal event of a capture that produced nothing to transcribe. */
    private fun verdict(end: End, voicedMs: Long): SttEvent = when (end) {
        is End.Failed -> errorEvent(failureReason(end.failure), "capture=${end.failure}")
        End.Superseded -> errorEvent(SttError.OTHER, "superseded by a newer listen()")
        End.Closed, End.Abandoned -> errorEvent(SttError.OTHER, "engine closed")
        End.Silence -> errorEvent(
            SttError.SILENCE_TIMEOUT,
            "quietMs=${AudioLevelMeter.SILENCE_TIMEOUT_MS} voicedMs=$voicedMs",
        )
        End.Stopped, End.EndOfSpeech, End.HardCap ->
            errorEvent(SttError.NO_SPEECH, "voicedMs=$voicedMs")
    }

    private fun mayHoldSpeech(end: End): Boolean =
        end == End.Stopped || end == End.EndOfSpeech || end == End.HardCap

    private fun errorEvent(reason: SttError, detail: String): SttEvent {
        logger.d(TAG, "stt.error $reason $detail")
        return SttEvent.Error(reason)
    }

    // ---------------------------------------------------------------------------------------
    // Microphone ownership
    // ---------------------------------------------------------------------------------------

    /** Makes [session] the one that owns the microphone. False when the engine is closed. */
    private fun enter(session: Session): Boolean = synchronized(micLock) {
        if (closed) return false
        // The capture manager hands the microphone over by itself; the older session only has
        // to be told, so that it does not stop a capture that is no longer its own.
        activeSession?.finish(End.Superseded)
        activeSession = session
        session.begin()
        mic.start(session)
        true
    }

    /** Capture is over for [session]: free the microphone unless a newer session has it. */
    private fun stopMic(session: Session) {
        synchronized(micLock) {
            if (activeSession === session && session.holdsMic) {
                session.holdsMic = false
                mic.stop()
                _levelDb.value = 0f
            }
        }
    }

    private fun leave(session: Session) {
        session.finish(End.Abandoned)
        stopMic(session)
        synchronized(micLock) {
            if (activeSession === session) activeSession = null
        }
    }

    // ---------------------------------------------------------------------------------------
    // One listen() collection
    // ---------------------------------------------------------------------------------------

    /** Why a capture ended. */
    private sealed interface End {
        /** The caller released the mic button. */
        data object Stopped : End

        /** The speaker went quiet after having spoken. */
        data object EndOfSpeech : End

        /** Nobody spoke for the whole silence timeout. */
        data object Silence : End

        /** The recording reached its maximum length. */
        data object HardCap : End

        data object Superseded : End

        data object Closed : End

        /** The collector went away. */
        data object Abandoned : End

        class Failed(val failure: AudioCaptureFailure) : End
    }

    /** The speech of one capture, trimmed to what should be sent to the model. */
    private class Clip(val samples: ShortArray, val voicedMs: Long) {
        val durationMs: Long
            get() = PcmWav.durationMs(samples.size, AudioLevelMeter.SAMPLE_RATE_HZ)
    }

    private inner class Session(val language: AppLanguage) : AudioCaptureManager.Listener {

        /** Completed exactly once, by whichever reason comes first. */
        val ended = CompletableDeferred<End>()

        /** Guarded by [micLock]. True from [enter] until the microphone has been given back. */
        var holdsMic = false

        /** Guards everything below: frames arrive on the capture thread. */
        private val lock = Any()
        private val meter = AudioLevelMeter(clock = clock)

        /** A3: ends the utterance on VAD silence; null without a VAD (energy timer only). */
        private val endpointer: VadEndpointer? = newEndpointer()
        val hasVad: Boolean get() = endpointer != null
        private var endedByVad = false

        /** `by=<vad|energy|user> silence_ms= speech_ms=` for the `stt.endpoint` line. */
        fun endpointSummary(end: End): String = synchronized(lock) {
            val vad = endpointer
            when {
                end == End.Stopped -> "by=user silence_ms=${meter.silenceMs()} speech_ms=${voicedSamples * 1000L / AudioLevelMeter.SAMPLE_RATE_HZ}"
                endedByVad && vad != null -> "by=vad silence_ms=${vad.silenceMs} speech_ms=${vad.speechMs}"
                else -> "by=energy silence_ms=${meter.silenceMs()} speech_ms=${voicedSamples * 1000L / AudioLevelMeter.SAMPLE_RATE_HZ}"
            }
        }
        private var samples = ShortArray(INITIAL_BUFFER_SAMPLES)
        private var sampleCount = 0
        private var voicedSamples = 0
        private var firstVoicedAt = -1
        private var lastVoicedEnd = 0
        private var startedAtMs = 0L
        private var done = false

        /** Called under [micLock], just before the microphone is started. */
        fun begin() {
            holdsMic = true
            synchronized(lock) {
                startedAtMs = clock()
                meter.start()
            }
        }

        fun finish(reason: End) {
            synchronized(lock) { done = true }
            ended.complete(reason)
        }

        // region AudioCaptureManager.Listener (capture thread)

        override fun onPcm(pcm: ShortArray, sampleCount: Int) {
            val count = sampleCount.coerceIn(0, pcm.size)
            if (count == 0) return
            val reason: End? = synchronized(lock) {
                if (done) return
                val db = AudioLevelMeter.levelDb(pcm, count)
                val startsAt = this.sampleCount
                val kept = append(pcm, count)
                val quietTimedOut = meter.onLevel(db)
                if (kept > 0 && db >= AudioLevelMeter.SILENCE_THRESHOLD_DB) {
                    voicedSamples += kept
                    if (firstVoicedAt < 0) firstVoicedAt = startsAt
                    lastVoicedEnd = this.sampleCount
                }
                val vadEnded = try {
                    endpointer?.accept(pcm, count) == true
                } catch (e: RuntimeException) {
                    false
                }
                when {
                    this.sampleCount >= MAX_CAPTURE_SAMPLES -> End.HardCap
                    vadEnded && spoke() -> {
                        endedByVad = true
                        End.EndOfSpeech
                    }
                    spoke() -> End.EndOfSpeech.takeIf { meter.silenceMs() >= END_OF_SPEECH_SILENCE_MS }
                    quietTimedOut -> End.Silence
                    else -> null
                }
            }
            if (reason != null) finish(reason)
        }

        override fun onLevel(levelDb: Float) {
            // Same lock as finish(): once a session is done it can no longer move the meter.
            synchronized(lock) {
                if (!done) _levelDb.value = levelDb
            }
        }

        override fun onFailure(failure: AudioCaptureFailure) {
            finish(End.Failed(failure))
        }

        // endregion

        /** A reason to end the capture that no frame has delivered, or null. */
        fun overdue(): End? = synchronized(lock) {
            when {
                done -> null
                clock() - startedAtMs >= MAX_CAPTURE_MS + WATCHDOG_INTERVAL_MS -> End.HardCap
                spoke() -> End.EndOfSpeech.takeIf { meter.silenceMs() >= END_OF_SPEECH_SILENCE_MS }
                meter.checkSilenceTimeout() -> End.Silence
                else -> null
            }
        }

        /** The recording from just before the first speech to just after the last. */
        fun clip(): Clip = synchronized(lock) {
            if (firstVoicedAt < 0) return Clip(ShortArray(0), voicedMs = 0L)
            val from = (firstVoicedAt - CLIP_PADDING_SAMPLES).coerceAtLeast(0)
            val to = (lastVoicedEnd + CLIP_PADDING_SAMPLES).coerceAtMost(sampleCount)
            Clip(
                samples = samples.copyOfRange(from, to),
                voicedMs = PcmWav.durationMs(voicedSamples, AudioLevelMeter.SAMPLE_RATE_HZ),
            )
        }

        private fun spoke(): Boolean =
            voicedSamples >= MIN_SPEECH_MS * AudioLevelMeter.SAMPLE_RATE_HZ / 1000

        /** Adds up to [count] samples; returns how many fitted under the hard cap. */
        private fun append(pcm: ShortArray, count: Int): Int {
            val fits = minOf(count, MAX_CAPTURE_SAMPLES - sampleCount)
            if (fits <= 0) return 0
            if (sampleCount + fits > samples.size) {
                val grown = maxOf(samples.size * 2, sampleCount + fits)
                samples = samples.copyOf(minOf(grown, MAX_CAPTURE_SAMPLES))
            }
            System.arraycopy(pcm, 0, samples, sampleCount, fits)
            sampleCount += fits
            return fits
        }
    }

    companion object {
        const val ENGINE_LABEL = "GemmaAudioStt"

        /** Log tag of the `stt.audio`, `stt.transcript` and `stt.error` lines (docs/KRD.md §10.4). */
        const val TAG = "GemmaAudioSttEngine"

        /** Less speech than this is a cough or a click, not a question. */
        const val MIN_SPEECH_MS = 300L

        private const val MAX_CAPTURE_SECONDS = 20

        /** Hard cap on one recording. */
        const val MAX_CAPTURE_MS = MAX_CAPTURE_SECONDS * 1000L

        /**
         * Quiet after speech that ends the utterance, as the platform recogniser's endpointer
         * does on the other path. The 4 s silence timeout applies while nobody has spoken yet.
         */
        const val END_OF_SPEECH_SILENCE_MS = 2_000L

        private const val MAX_CAPTURE_SAMPLES = MAX_CAPTURE_SECONDS * AudioLevelMeter.SAMPLE_RATE_HZ

        /** Five seconds; grows by doubling up to the cap. */
        private const val INITIAL_BUFFER_SAMPLES = 5 * AudioLevelMeter.SAMPLE_RATE_HZ

        /** Quiet audio kept on each side of the speech, so words are not clipped. */
        private const val CLIP_PADDING_SAMPLES = 300 * AudioLevelMeter.SAMPLE_RATE_HZ / 1000

        private const val WATCHDOG_INTERVAL_MS = 250L

        /** Per the SttEvent.Final contract: 1f when the engine gives no confidence. */
        private const val CONFIDENCE_UNKNOWN = 1f

        /** The plain language name LlmEngine.transcribe puts in its instruction. */
        internal fun languageHint(language: AppLanguage): String = when (language) {
            AppLanguage.HINGLISH -> "Hindi or Hinglish"
            AppLanguage.HINDI -> "Hindi"
            AppLanguage.TAMIL -> "Tamil or Tamil mixed with English"
            AppLanguage.ENGLISH -> "English"
            // docs/REVAMP_SPEC.md §00.6.2: Gemma audio is the last resort for these languages.
            AppLanguage.URDU -> "Urdu"
            else -> language.label
        }

        private fun failureReason(failure: AudioCaptureFailure): SttError = when (failure) {
            AudioCaptureFailure.PERMISSION_DENIED -> SttError.PERMISSION_DENIED
            AudioCaptureFailure.INIT_FAILED,
            AudioCaptureFailure.READ_FAILED -> SttError.UNAVAILABLE
        }
    }
}

/**
 * Speech-to-text for one captured utterance: 16 kHz mono 16-bit PCM, silence already trimmed.
 * Returns failure (never throws, except cancellation) when it cannot transcribe.
 */
interface ClipTranscriber {
    /** For logs and [SttEngine.engineLabel], e.g. "SherpaOnnx(indicconformer-hi)". */
    val label: String

    /** docs/VOICE_PLAN.md A6: load the model for [language] ahead of the first utterance. */
    fun prepare(language: AppLanguage) {}

    /**
     * docs/VOICE_PLAN.md A3: a VAD the capture can run frame by frame to find the end of
     * speech, or null when none is available (the energy timer then ends the utterance).
     */
    fun vadProbe(): VadProbe? = null

    suspend fun transcribe(pcm16k: ShortArray, language: AppLanguage): Result<String>

    fun close()
}

