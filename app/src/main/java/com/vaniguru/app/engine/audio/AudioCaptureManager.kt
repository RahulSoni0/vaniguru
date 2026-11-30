package com.vaniguru.app.engine.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import com.vaniguru.app.util.VgLogger

/** Why a capture ended on its own. Reported once through [AudioCaptureManager.Listener.onFailure]. */
enum class AudioCaptureFailure {
    /** RECORD_AUDIO is not granted. */
    PERMISSION_DENIED,

    /** The microphone could not be opened or started (busy, unsupported format, no input device). */
    INIT_FAILED,

    /** The microphone was opened but stopped delivering audio. */
    READ_FAILED,
}

/**
 * Owns the microphone whenever no platform recogniser does (docs/KRD.md §4.2, review item R4):
 * 16 kHz, 16-bit, mono PCM from [AudioRecord] on a dedicated thread, with [NoiseSuppressor] and
 * [AcousticEchoCanceler] attached when the device has them, and one level per 50 ms frame on the
 * scale documented in [AudioLevelMeter].
 *
 * [start], [stop] and [release] may be called from any thread and never throw. A missing
 * RECORD_AUDIO permission, a busy microphone or a dead input stream all arrive as
 * [Listener.onFailure]; nothing here can crash the app.
 */
class AudioCaptureManager(context: Context, private val logger: VgLogger) {

    /** Callbacks run on the capture thread. Keep them short and hop threads if you touch UI state. */
    interface Listener {
        /** Level of the latest frame in dB (0..90, see [AudioLevelMeter]), once every 50 ms. */
        fun onLevel(levelDb: Float)

        /**
         * The latest frame of 16 kHz mono PCM, delivered just before its [onLevel]. [pcm] is
         * reused for the next frame: copy the first [sampleCount] samples if you keep them.
         */
        fun onPcm(pcm: ShortArray, sampleCount: Int) = Unit

        /** Capture ended on its own. Terminal: no further callbacks follow. */
        fun onFailure(failure: AudioCaptureFailure)
    }

    private val appContext: Context = context.applicationContext ?: context

    private val lock = Any()
    private var activeRun: CaptureRun? = null
    private var lastThread: Thread? = null

    /**
     * Start capturing for [listener], replacing any capture already running. Returns at once:
     * the microphone is opened on the capture thread, so failures arrive through
     * [Listener.onFailure] rather than as a return value.
     */
    fun start(listener: Listener) {
        synchronized(lock) {
            activeRun?.cancel()
            val run = CaptureRun(listener, lastThread)
            val thread = Thread(run, THREAD_NAME).apply { isDaemon = true }
            activeRun = run
            lastThread = thread
            thread.start()
        }
    }

    /**
     * Stop capturing. Returns at once; the capture thread frees the microphone within one frame
     * (about 50 ms). The listener may still receive the frame that was in flight. No-op when idle.
     */
    fun stop() {
        synchronized(lock) {
            activeRun?.cancel()
            activeRun = null
        }
    }

    /**
     * Stop capturing and wait (at most [JOIN_TIMEOUT_MS]) until the microphone has actually been
     * freed. The manager stays usable: a later [start] opens the microphone again.
     */
    fun release() {
        val thread = synchronized(lock) {
            activeRun?.cancel()
            activeRun = null
            lastThread.also { lastThread = null }
        }
        if (thread != null && thread !== Thread.currentThread()) {
            joinQuietly(thread)
        }
    }

    private fun hasRecordPermission(): Boolean =
        appContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun joinQuietly(thread: Thread) {
        try {
            thread.join(JOIN_TIMEOUT_MS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    /** One start-to-stop capture. Runs on its own thread and owns every native audio object. */
    private inner class CaptureRun(
        private val listener: Listener,
        /** The capture this one replaces; it must let go of the microphone before we open it. */
        private var previous: Thread?,
    ) : Runnable {

        @Volatile
        private var cancelled = false

        fun cancel() {
            cancelled = true
        }

        override fun run() {
            previous?.let { joinQuietly(it) }
            previous = null

            var record: AudioRecord? = null
            var effects: List<AudioEffect> = emptyList()
            try {
                if (cancelled) return
                if (!hasRecordPermission()) {
                    fail(AudioCaptureFailure.PERMISSION_DENIED, "RECORD_AUDIO not granted")
                    return
                }
                val opened = openRecord()
                if (opened == null) {
                    fail(AudioCaptureFailure.INIT_FAILED, "AudioRecord did not initialise")
                    return
                }
                record = opened
                effects = attachEffects(opened.audioSessionId)
                opened.startRecording()
                if (opened.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    fail(AudioCaptureFailure.INIT_FAILED, "microphone is busy")
                    return
                }
                logger.d(
                    TAG,
                    "capture.start rate=${AudioLevelMeter.SAMPLE_RATE_HZ} " +
                        "frameMs=${AudioLevelMeter.FRAME_MS} effects=${effects.size}",
                )
                pump(opened)
            } catch (e: SecurityException) {
                fail(AudioCaptureFailure.PERMISSION_DENIED, "RECORD_AUDIO rejected", e)
            } catch (e: RuntimeException) {
                fail(AudioCaptureFailure.INIT_FAILED, "capture aborted", e)
            } finally {
                effects.forEach { releaseEffect(it) }
                record?.let { releaseRecord(it) }
                synchronized(lock) {
                    if (activeRun === this) activeRun = null
                }
            }
        }

        // The permission is checked in run() before this is reached, and a SecurityException is
        // handled there as well.
        @SuppressLint("MissingPermission")
        private fun openRecord(): AudioRecord? {
            val minBytes = AudioRecord.getMinBufferSize(
                AudioLevelMeter.SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBytes <= 0) return null
            val frameBytes = AudioLevelMeter.FRAME_SAMPLES * BYTES_PER_SAMPLE
            val record = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                AudioLevelMeter.SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBytes, frameBytes * BUFFER_FRAMES),
            )
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                return null
            }
            return record
        }

        private fun attachEffects(audioSessionId: Int): List<AudioEffect> {
            val attached = ArrayList<AudioEffect>(2)
            if (NoiseSuppressor.isAvailable()) {
                enable("NoiseSuppressor") { NoiseSuppressor.create(audioSessionId) }
                    ?.let { attached.add(it) }
            }
            if (AcousticEchoCanceler.isAvailable()) {
                enable("AcousticEchoCanceler") { AcousticEchoCanceler.create(audioSessionId) }
                    ?.let { attached.add(it) }
            }
            return attached
        }

        /** Effects are a bonus: a device that refuses one still captures, just unprocessed. */
        private fun enable(name: String, create: () -> AudioEffect?): AudioEffect? {
            var effect: AudioEffect? = null
            return try {
                effect = create()
                effect?.setEnabled(true)
                effect
            } catch (e: RuntimeException) {
                logger.w(TAG, "capture.effect $name unavailable", e)
                effect?.let { releaseEffect(it) }
                null
            }
        }

        private fun pump(record: AudioRecord) {
            val frame = ShortArray(AudioLevelMeter.FRAME_SAMPLES)
            while (!cancelled) {
                // Blocks until a whole frame is available, which paces the loop at one level per 50 ms.
                val read = record.read(frame, 0, frame.size)
                if (cancelled) return
                if (read <= 0) {
                    fail(AudioCaptureFailure.READ_FAILED, "AudioRecord.read returned $read")
                    return
                }
                listener.onPcm(frame, read)
                listener.onLevel(AudioLevelMeter.levelDb(frame, read))
            }
        }

        private fun fail(failure: AudioCaptureFailure, detail: String, cause: Throwable? = null) {
            if (cancelled) return
            cancelled = true
            logger.w(TAG, "capture.failed $failure $detail", cause)
            try {
                listener.onFailure(failure)
            } catch (e: RuntimeException) {
                logger.e(TAG, "capture listener threw from onFailure", e)
            }
        }

        private fun releaseEffect(effect: AudioEffect) {
            try {
                effect.release()
            } catch (e: RuntimeException) {
                logger.w(TAG, "capture.effect release failed", e)
            }
        }

        private fun releaseRecord(record: AudioRecord) {
            try {
                if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    record.stop()
                }
            } catch (e: RuntimeException) {
                logger.w(TAG, "capture stop failed", e)
            }
            try {
                record.release()
            } catch (e: RuntimeException) {
                logger.w(TAG, "capture release failed", e)
            }
            logger.d(TAG, "capture.stop")
        }
    }

    private companion object {
        const val TAG = "AudioCaptureManager"
        const val THREAD_NAME = "VaniGuru-AudioCapture"
        const val BYTES_PER_SAMPLE = 2

        /** AudioRecord buffer depth, so a briefly descheduled capture thread drops nothing. */
        const val BUFFER_FRAMES = 4

        const val JOIN_TIMEOUT_MS = 500L
    }
}
