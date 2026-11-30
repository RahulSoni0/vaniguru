package com.vaniguru.app.engine.audio

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Pure-Kotlin level maths and silence timer for 16-bit PCM (docs/KRD.md §4.2). No Android types,
 * so it runs in plain JVM unit tests.
 *
 * ## The dB scale
 *
 * `levelDb = 20 · log10(rms)`, where `rms` is the root-mean-square sample amplitude in 16-bit
 * LSBs, clamped to `0..90.31`. This is "dB above one LSB", which equals `dBFS + 90.31`:
 *
 * | Input                                             | rms (LSB) | levelDb |
 * | :------------------------------------------------ | --------: | ------: |
 * | digital silence                                   |         0 |     0.0 |
 * | quiet room, mic self-noise                        |     10-50 |   20-34 |
 * | silence threshold ([SILENCE_THRESHOLD_DB])        |       100 |    40.0 |
 * | normal speaking voice, phone held 15-30 cm away   |  200-1500 |   46-64 |
 * | noise threshold ([NOISE_THRESHOLD_DB])            |      3981 |    72.0 |
 * | full-scale square wave                            |     32768 |    90.3 |
 *
 * The Android CDD asks that a 90 dB SPL tone reads rms 2500 on the `VOICE_RECOGNITION` source,
 * so on a compliant phone `levelDb ≈ dB SPL − 22`: the 72 dB noise pill needs roughly 94 dB SPL at
 * the microphone (a shouting classroom, a pressure cooker whistle), while conversational speech
 * near the mic stays well below it.
 *
 * ## The silence timer
 *
 * Every level below [silenceThresholdDb] extends the current silence run; any level at or above
 * it restarts the run. [onLevel], [onFrame] and [checkSilenceTimeout] return `true` exactly once
 * per run, the first time the run has lasted [silenceTimeoutMs]. Time comes from the injected
 * [clock] (milliseconds, monotonic).
 *
 * Not thread-safe: confine an instance to one thread.
 */
class AudioLevelMeter(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val silenceThresholdDb: Float = SILENCE_THRESHOLD_DB,
    private val silenceTimeoutMs: Long = SILENCE_TIMEOUT_MS,
) {
    /** The most recent level, on the scale documented on the class. 0 until audio arrives. */
    var levelDb: Float = MIN_DB
        private set

    /** True while the most recent level is above [NOISE_THRESHOLD_DB]. */
    val isNoisy: Boolean
        get() = isNoisy(levelDb)

    private var silenceStartedAtMs: Long = clock()
    private var timeoutFired = false

    /** Begin a listening session: clear the level and start a fresh silence run from now. */
    fun start() {
        levelDb = MIN_DB
        silenceStartedAtMs = clock()
        timeoutFired = false
    }

    /**
     * Measure the first [sampleCount] samples of [pcm] and feed the result to [onLevel].
     * @return true exactly once, when the current silence run reaches the timeout.
     */
    fun onFrame(pcm: ShortArray, sampleCount: Int = pcm.size): Boolean =
        onLevel(levelDb(pcm, sampleCount))

    /**
     * Record a level that is already on this meter's scale (a measured frame, or a recogniser
     * RMS value converted with [recognizerRmsToDb]).
     * @return true exactly once, when the current silence run reaches the timeout.
     */
    fun onLevel(db: Float): Boolean {
        levelDb = clampDb(db)
        if (levelDb >= silenceThresholdDb) {
            silenceStartedAtMs = clock()
            timeoutFired = false
            return false
        }
        return checkSilenceTimeout()
    }

    /** How long the level has been below the silence threshold, in milliseconds. */
    fun silenceMs(): Long = (clock() - silenceStartedAtMs).coerceAtLeast(0L)

    /** Milliseconds until the current silence run times out; 0 once it has. */
    fun remainingSilenceMs(): Long = (silenceTimeoutMs - silenceMs()).coerceAtLeast(0L)

    /**
     * Check the timer without new audio, for callers whose audio source may stop delivering
     * levels altogether.
     * @return true exactly once, when the current silence run reaches the timeout.
     */
    fun checkSilenceTimeout(): Boolean {
        if (timeoutFired || silenceMs() < silenceTimeoutMs) return false
        timeoutFired = true
        return true
    }

    companion object {
        /** Bottom of the scale: digital silence. */
        const val MIN_DB = 0f

        /** Top of the scale: `20 · log10(32768)`, a full-scale 16-bit signal. */
        const val MAX_DB = 90.31f

        /** Ambient level above which the amber "Shor zyada hai" pill is shown. */
        const val NOISE_THRESHOLD_DB = 72f

        /** Levels below this count as silence (rms 100, about −50 dBFS). */
        const val SILENCE_THRESHOLD_DB = 40f

        /** Length of a sub-threshold run after which listening gives up. */
        const val SILENCE_TIMEOUT_MS = 4000L

        /** Capture format the level maths and [AudioCaptureManager] agree on. */
        const val SAMPLE_RATE_HZ = 16_000

        /** Levels are produced once per frame of this length. */
        const val FRAME_MS = 50

        /** Samples in one [FRAME_MS] frame at [SAMPLE_RATE_HZ]. */
        const val FRAME_SAMPLES = SAMPLE_RATE_HZ * FRAME_MS / 1000

        /**
         * `SpeechRecognizer.onRmsChanged` reports an uncalibrated value. Google's recogniser,
         * the one found on practically every phone, stays within about −2 (silence) to 10
         * (loud speech close to the mic).
         */
        const val RECOGNIZER_RMS_MIN = -2f
        const val RECOGNIZER_RMS_MAX = 10f

        /** Where the two ends of the recogniser range land on this meter's scale. */
        const val RECOGNIZER_DB_AT_MIN = 20f
        const val RECOGNIZER_DB_AT_MAX = 75f

        /** Root-mean-square amplitude, in LSBs, of the first [sampleCount] samples of [pcm]. */
        fun rms(pcm: ShortArray, sampleCount: Int = pcm.size): Double {
            val n = sampleCount.coerceIn(0, pcm.size)
            if (n == 0) return 0.0
            var sumOfSquares = 0.0
            for (i in 0 until n) {
                val sample = pcm[i].toDouble()
                sumOfSquares += sample * sample
            }
            return sqrt(sumOfSquares / n)
        }

        /** Convert an RMS amplitude in LSBs to the meter scale. Anything under one LSB is 0 dB. */
        fun rmsToDb(rms: Double): Float {
            if (rms.isNaN() || rms < 1.0) return MIN_DB
            return clampDb((20.0 * log10(rms)).toFloat())
        }

        /** Level of the first [sampleCount] samples of [pcm] on the meter scale. */
        fun levelDb(pcm: ShortArray, sampleCount: Int = pcm.size): Float =
            rmsToDb(rms(pcm, sampleCount))

        /** The 72 dB rule: strictly above [NOISE_THRESHOLD_DB]. */
        fun isNoisy(levelDb: Float): Boolean = levelDb > NOISE_THRESHOLD_DB

        /**
         * Map a `SpeechRecognizer.onRmsChanged` value onto the meter scale: linear from
         * [RECOGNIZER_RMS_MIN]..[RECOGNIZER_RMS_MAX] to [RECOGNIZER_DB_AT_MIN]..[RECOGNIZER_DB_AT_MAX],
         * clamped at both ends. Recogniser silence therefore reads about 20 dB (below the
         * silence threshold), ordinary speech 45–65 dB, and only a level pinned near the top of
         * the recogniser's range crosses the 72 dB noise threshold.
         */
        fun recognizerRmsToDb(rmsdB: Float): Float {
            if (rmsdB.isNaN()) return MIN_DB
            val clamped = rmsdB.coerceIn(RECOGNIZER_RMS_MIN, RECOGNIZER_RMS_MAX)
            val fraction = (clamped - RECOGNIZER_RMS_MIN) / (RECOGNIZER_RMS_MAX - RECOGNIZER_RMS_MIN)
            return RECOGNIZER_DB_AT_MIN + fraction * (RECOGNIZER_DB_AT_MAX - RECOGNIZER_DB_AT_MIN)
        }

        private fun clampDb(db: Float): Float =
            if (db.isNaN()) MIN_DB else db.coerceIn(MIN_DB, MAX_DB)
    }
}
