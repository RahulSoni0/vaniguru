package com.vaniguru.app.engine.stt

/**
 * A speech-probability model for 512-sample windows of 16 kHz audio (Silero VAD in the app, a
 * script in unit tests). Used from one capture thread at a time.
 */
interface VadProbe {
    /** Speech probability 0..1 of one [VadEndpointer.WINDOW]-sample window, in -1..1 floats. */
    fun probability(window: FloatArray): Float

    /** Forget the state of the previous utterance. */
    fun reset() {}
}

/**
 * End-of-speech detection during capture (docs/VOICE_PLAN.md A3): the utterance ends after
 * [endSilenceMs] of non-speech that follows at least [MIN_SPEECH_MS] of speech, as judged by
 * the VAD, instead of the 2 s energy timer. Pure Kotlin; not thread-safe (the capture session
 * calls it under its own lock).
 *
 * A window is speech at probability ≥ [SPEECH_PROB] and silence below [SILENCE_PROB]; in
 * between it neither adds speech nor resets the silence run (hysteresis, so a breathy word end
 * does not restart the count).
 */
class VadEndpointer(
    private val probe: VadProbe,
    private val endSilenceMs: Long,
) {
    private val window = FloatArray(WINDOW)
    private var filled = 0

    var speechMs: Long = 0
        private set

    /** Non-speech since the last speech window, in ms. */
    var silenceMs: Long = 0
        private set

    var ended = false
        private set

    fun reset() {
        filled = 0
        speechMs = 0
        silenceMs = 0
        ended = false
        probe.reset()
    }

    /** Feeds [count] samples; true once the endpoint has been reached (and from then on). */
    fun accept(pcm: ShortArray, count: Int): Boolean {
        if (ended) return true
        var i = 0
        while (i < count) {
            window[filled++] = pcm[i] / 32768f
            i++
            if (filled == WINDOW) {
                filled = 0
                val p = probe.probability(window)
                when {
                    p >= SPEECH_PROB -> {
                        speechMs += WINDOW_MS
                        silenceMs = 0
                    }
                    p < SILENCE_PROB -> if (speechMs > 0) silenceMs += WINDOW_MS
                }
                if (speechMs >= MIN_SPEECH_MS && silenceMs >= endSilenceMs) {
                    ended = true
                    return true
                }
            }
        }
        return false
    }

    companion object {
        const val WINDOW = 512
        const val WINDOW_MS = 32L
        const val SPEECH_PROB = 0.5f
        const val SILENCE_PROB = 0.35f
        const val MIN_SPEECH_MS = 300L

        /**
         * Questions (VOICE_PLAN A3). The plan's 0.8 s cut 5 of 8 slow-speaker clips
         * (tools/eval/run_endpoint_eval.py, 28 Nov); 1.0 s cut none, still 1 s sooner than the
         * 2 s energy timer.
         */
        const val END_SILENCE_MS = 1_000L

        /** Viva and lesson answers: children pause while thinking (1.2 s also cut none). */
        const val PATIENT_END_SILENCE_MS = 1_400L
    }
}
