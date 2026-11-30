package com.vaniguru.app.engine.stt

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.engine.audio.AudioCaptureFailure
import com.vaniguru.app.engine.audio.AudioCaptureManager
import com.vaniguru.app.engine.audio.AudioLevelMeter
import com.vaniguru.app.util.VgLogger
import java.util.Locale
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow

/**
 * Default speech-to-text engine (docs/KRD.md §4.2): the platform [SpeechRecognizer] asked to
 * stay offline (`EXTRA_PREFER_OFFLINE`), with partial results.
 *
 * Two paths, chosen per [listen] call:
 *
 * - **Recogniser present.** The recogniser owns the microphone. [levelDb] follows
 *   `onRmsChanged`, converted with [AudioLevelMeter.recognizerRmsToDb]. If nothing is heard for
 *   4000 ms the turn ends with [SttError.SILENCE_TIMEOUT]; once speech has begun the
 *   recogniser's own endpointer decides when the utterance is over.
 * - **No recogniser** (a stock emulator). [AudioCaptureManager] owns the microphone so the
 *   amplitude ring still moves. The turn ends with [SttError.UNAVAILABLE] on [stopListening], or
 *   [SttError.SILENCE_TIMEOUT] after 4000 ms of quiet.
 *
 * Every [SpeechRecognizer] call and all session state live on the main thread. [listen] may be
 * collected from any dispatcher: on the main thread the work runs inline (so the microphone is
 * released synchronously on cancellation), otherwise it is posted to the main looper.
 *
 * Nothing here throws: every recogniser error code and every platform exception becomes an
 * [SttEvent.Error].
 */
class AndroidOfflineSttEngine(
    context: Context,
    private val audioCapture: AudioCaptureManager,
    private val logger: VgLogger,
) : SttEngine {

    private val appContext: Context = context.applicationContext ?: context
    private val mainHandler = Handler(Looper.getMainLooper())
    private val _levelDb = MutableStateFlow(0f)

    /** The session currently holding the microphone. Main thread only. */
    private var activeSession: Session? = null

    @Volatile
    private var closed = false

    override val engineLabel: String = "AndroidOfflineStt"

    override val levelDb: StateFlow<Float> = _levelDb.asStateFlow()

    override fun listen(language: AppLanguage): Flow<SttEvent> = callbackFlow<SttEvent> {
        val session = Session(language, channel)
        runOnMain { session.begin() }
        awaitClose { runOnMain { session.abandon() } }
    }.buffer(Channel.UNLIMITED) // The terminal event must never be dropped by a slow collector.

    override fun stopListening() {
        runOnMain { activeSession?.requestStop() }
    }

    override fun close() {
        closed = true
        runOnMain { activeSession?.finishWithError(SttError.OTHER, "engine closed") }
        audioCapture.release()
    }

    private fun runOnMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            mainHandler.post { action() }
        }
    }

    private fun hasRecordPermission(): Boolean =
        appContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun isRecognitionAvailable(): Boolean =
        try {
            SpeechRecognizer.isRecognitionAvailable(appContext)
        } catch (e: RuntimeException) {
            logger.w(TAG, "could not query the recognition service", e)
            false
        }

    /**
     * One [listen] collection. Created on the collector's thread, then used only on the main
     * thread. Sends exactly one terminal event, or none if the collector goes away first.
     */
    private inner class Session(
        private val language: AppLanguage,
        private val out: SendChannel<SttEvent>,
    ) : RecognitionListener, AudioCaptureManager.Listener {

        private val meter = AudioLevelMeter(clock = { SystemClock.elapsedRealtime() })
        private val silenceWatchdog = Runnable { onSilenceWatchdog() }
        private val finalizeWatchdog = Runnable { onFinalizeWatchdog() }

        /** Terminal event sent, or the collector left. Nothing may happen after this. */
        private var finished = false
        private var recognizer: SpeechRecognizer? = null

        /** True on the no-recogniser path, while [AudioCaptureManager] runs for this session. */
        private var capturing = false
        private var stopRequested = false

        /** The recogniser heard speech; from here its endpointer owns the turn. */
        private var speechStarted = false

        /** Capture is over and we are waiting for the recogniser's verdict. */
        private var finalizing = false
        private var lastPartial = ""

        fun begin() {
            if (finished) return
            activeSession?.finishWithError(SttError.OTHER, "superseded by a newer listen()")
            activeSession = this
            if (closed) {
                finishWithError(SttError.OTHER, "engine closed")
                return
            }
            val recognizerAvailable = isRecognitionAvailable()
            logger.d(TAG, "stt.start lang=${language.sttTag} recognizer=$recognizerAvailable")
            if (!hasRecordPermission()) {
                finishWithError(SttError.PERMISSION_DENIED, "RECORD_AUDIO not granted")
                return
            }
            meter.start()
            if (recognizerAvailable) startRecognizer() else startLevelOnlyCapture()
        }

        /** The collector is gone (cancelled, or done after the terminal event): free everything. */
        fun abandon() {
            if (finished) return
            finished = true
            releaseResources()
        }

        fun requestStop() {
            if (finished || stopRequested) return
            stopRequested = true
            if (capturing) {
                finishWithError(SttError.UNAVAILABLE, "no recogniser on this device")
                return
            }
            if (finalizing) return
            try {
                recognizer?.stopListening()
            } catch (e: RuntimeException) {
                logger.w(TAG, "SpeechRecognizer.stopListening failed", e)
                finishFromPartialOr(SttError.OTHER, "stopListening failed")
                return
            }
            awaitFinalResult()
        }

        fun finishWithError(reason: SttError, detail: String) {
            if (finished) return
            logger.d(TAG, "stt.error $reason $detail")
            finish(SttEvent.Error(reason))
        }

        // region start

        private fun startRecognizer() {
            try {
                val created = SpeechRecognizer.createSpeechRecognizer(appContext)
                recognizer = created
                created.setRecognitionListener(this)
                created.startListening(recognizerIntent())
            } catch (e: SecurityException) {
                logger.w(TAG, "recogniser refused the microphone", e)
                finishWithError(SttError.PERMISSION_DENIED, "recogniser refused the microphone")
                return
            } catch (e: RuntimeException) {
                logger.w(TAG, "recogniser failed to start", e)
                finishWithError(SttError.UNAVAILABLE, "recogniser failed to start")
                return
            }
            armSilenceWatchdog()
        }

        private fun recognizerIntent(): Intent =
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.sttTag)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
            }

        private fun startLevelOnlyCapture() {
            capturing = true
            audioCapture.start(this)
            armSilenceWatchdog()
        }

        // endregion

        // region RecognitionListener (main thread)

        override fun onReadyForSpeech(params: Bundle?) {
            if (finished || speechStarted || finalizing) return
            // Binding the recognition service takes a moment; the 4 s of silence only start
            // counting once the microphone is actually open.
            meter.start()
            armSilenceWatchdog()
        }

        override fun onBeginningOfSpeech() {
            if (finished) return
            markSpeechStarted()
        }

        override fun onRmsChanged(rmsdB: Float) {
            if (finished || finalizing) return
            val db = AudioLevelMeter.recognizerRmsToDb(rmsdB)
            _levelDb.value = db
            if (!speechStarted && meter.onLevel(db)) onSilenceTimeout()
        }

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            if (finished) return
            awaitFinalResult()
        }

        override fun onError(error: Int) {
            if (finished) return
            val reason = mapRecognizerError(error)
            val detail = "code=$error"
            if (reason == SttError.PERMISSION_DENIED) {
                finishWithError(reason, detail)
            } else {
                finishFromPartialOr(reason, detail)
            }
        }

        override fun onResults(results: Bundle?) {
            if (finished) return
            val text = firstTranscript(results).ifEmpty { lastPartial }
            if (text.isEmpty()) {
                finishWithError(SttError.NO_SPEECH, "empty result")
                return
            }
            val confidence = firstConfidence(results)
            if (confidence < MIN_CONFIDENCE) {
                finishWithError(SttError.LOW_CONFIDENCE, "conf=${formatConfidence(confidence)}")
                return
            }
            finishWithFinal(text, confidence)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (finished) return
            val text = firstTranscript(partialResults)
            if (text.isEmpty() || text == lastPartial) return
            lastPartial = text
            markSpeechStarted()
            out.trySend(SttEvent.Partial(text))
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit

        // endregion

        // region AudioCaptureManager.Listener (capture thread: hop to main before touching state)

        override fun onLevel(levelDb: Float) {
            mainHandler.post { onCaptureLevel(levelDb) }
        }

        override fun onFailure(failure: AudioCaptureFailure) {
            mainHandler.post { onCaptureFailure(failure) }
        }

        private fun onCaptureLevel(db: Float) {
            if (finished) return
            _levelDb.value = db
            if (meter.onLevel(db)) onSilenceTimeout()
        }

        private fun onCaptureFailure(failure: AudioCaptureFailure) {
            if (finished) return
            capturing = false
            val reason = when (failure) {
                AudioCaptureFailure.PERMISSION_DENIED -> SttError.PERMISSION_DENIED
                AudioCaptureFailure.INIT_FAILED,
                AudioCaptureFailure.READ_FAILED -> SttError.UNAVAILABLE
            }
            finishWithError(reason, "capture=$failure")
        }

        // endregion

        // region timers

        private fun armSilenceWatchdog() {
            mainHandler.removeCallbacks(silenceWatchdog)
            mainHandler.postDelayed(
                silenceWatchdog,
                meter.remainingSilenceMs().coerceAtLeast(WATCHDOG_MIN_DELAY_MS),
            )
        }

        /** Covers a microphone or recogniser that goes quiet without delivering any level at all. */
        private fun onSilenceWatchdog() {
            if (finished || speechStarted || finalizing) return
            if (meter.checkSilenceTimeout()) onSilenceTimeout() else armSilenceWatchdog()
        }

        private fun onSilenceTimeout() {
            finishWithError(
                SttError.SILENCE_TIMEOUT,
                "quietMs=${AudioLevelMeter.SILENCE_TIMEOUT_MS}",
            )
        }

        private fun markSpeechStarted() {
            speechStarted = true
            mainHandler.removeCallbacks(silenceWatchdog)
        }

        /** Capture has ended; give the recogniser a bounded time to deliver its result. */
        private fun awaitFinalResult() {
            if (finalizing) return
            finalizing = true
            _levelDb.value = 0f
            mainHandler.removeCallbacks(silenceWatchdog)
            mainHandler.postDelayed(finalizeWatchdog, FINALIZE_GRACE_MS)
        }

        private fun onFinalizeWatchdog() {
            if (finished) return
            finishFromPartialOr(SttError.NO_SPEECH, "no result within ${FINALIZE_GRACE_MS}ms")
        }

        // endregion

        // region finish

        /**
         * The recogniser gave up, but if it already showed the learner a partial transcript that
         * is better than asking them to repeat themselves.
         */
        private fun finishFromPartialOr(reason: SttError, detail: String) {
            if (lastPartial.isNotEmpty()) {
                finishWithFinal(lastPartial, CONFIDENCE_UNKNOWN)
            } else {
                finishWithError(reason, detail)
            }
        }

        private fun finishWithFinal(text: String, confidence: Float) {
            if (finished) return
            logger.d(TAG, "stt.final chars=${text.length} conf=${formatConfidence(confidence)}")
            finish(SttEvent.Final(text, confidence))
        }

        private fun finish(event: SttEvent) {
            finished = true
            releaseResources()
            out.trySend(event)
            out.close()
        }

        private fun releaseResources() {
            mainHandler.removeCallbacks(silenceWatchdog)
            mainHandler.removeCallbacks(finalizeWatchdog)
            recognizer?.let { active ->
                try {
                    active.cancel()
                    active.destroy()
                } catch (e: RuntimeException) {
                    logger.w(TAG, "SpeechRecognizer teardown failed", e)
                }
            }
            recognizer = null
            if (capturing) {
                capturing = false
                audioCapture.stop()
            }
            if (activeSession === this) {
                activeSession = null
                _levelDb.value = 0f
            }
        }

        // endregion

        private fun firstTranscript(bundle: Bundle?): String =
            try {
                bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
            } catch (e: RuntimeException) {
                logger.w(TAG, "unreadable recognition result", e)
                ""
            }

        /** 0..1 from CONFIDENCE_SCORES; [CONFIDENCE_UNKNOWN] when the recogniser reports none. */
        private fun firstConfidence(bundle: Bundle?): Float {
            val score = try {
                bundle?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)?.firstOrNull()
            } catch (e: RuntimeException) {
                logger.w(TAG, "unreadable confidence scores", e)
                null
            }
            // Recognisers without a score send -1, and offline models commonly send a flat 0.
            return if (score == null || score.isNaN() || score <= 0f) {
                CONFIDENCE_UNKNOWN
            } else {
                score.coerceAtMost(1f)
            }
        }
    }

    private companion object {
        const val TAG = "AndroidOfflineSttEngine"

        /** Per the SttEvent.Final contract: 1f when the engine gives no confidence. */
        const val CONFIDENCE_UNKNOWN = 1f

        /** A reported confidence below this ends the turn with LOW_CONFIDENCE. */
        const val MIN_CONFIDENCE = 0.3f

        /** How long the recogniser may take to deliver a result once capture has ended. */
        const val FINALIZE_GRACE_MS = 5000L

        const val WATCHDOG_MIN_DELAY_MS = 50L

        fun formatConfidence(confidence: Float): String =
            String.format(Locale.US, "%.2f", confidence)

        /**
         * Every `SpeechRecognizer.ERROR_*` code. This app is offline by design, so the network
         * and server codes mean the recogniser has no on-device model for the language.
         */
        fun mapRecognizerError(code: Int): SttError = when (code) {
            SpeechRecognizer.ERROR_NO_MATCH -> SttError.NO_SPEECH
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> SttError.SILENCE_TIMEOUT
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> SttError.PERMISSION_DENIED
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
            SpeechRecognizer.ERROR_SERVER,
            SpeechRecognizer.ERROR_SERVER_DISCONNECTED,
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> SttError.UNAVAILABLE
            SpeechRecognizer.ERROR_AUDIO,
            SpeechRecognizer.ERROR_CLIENT,
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
            SpeechRecognizer.ERROR_TOO_MANY_REQUESTS,
            SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT,
            SpeechRecognizer.ERROR_CANNOT_LISTEN_TO_DOWNLOAD_EVENTS -> SttError.OTHER
            else -> SttError.OTHER
        }
    }
}
