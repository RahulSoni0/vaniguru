package com.vaniguru.app.engine.stt

import android.content.Context
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.engine.audio.AudioCaptureManager
import com.vaniguru.app.engine.llm.LlmEngine
import com.vaniguru.app.util.VgLogger
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Offline Indian-language speech recognition with Sherpa-ONNX (docs/KRD.md §12):
 * Silero VAD keeps only the speech in a captured utterance, then an AI4Bharat IndicConformer
 * CTC model (int8, one model per language) transcribes it. Nothing is bundled in the APK; the
 * models are side-loaded by scripts/flash_demo.sh into `files/sherpa/`:
 *
 * ```
 * files/sherpa/vad/silero_vad.onnx
 * files/sherpa/asr/<model>-hi-…/model.int8.onnx + tokens.txt   Hindi and Hinglish
 * files/sherpa/asr/<model>-ta-…/model.int8.onnx + tokens.txt   Tamil
 * ```
 *
 * Capture, end-pointing and the terminal-event contract are [GemmaAudioSttEngine]'s; this file
 * only supplies the [ClipTranscriber]. A language with no model on disk is not handled here:
 * [SelectingSttEngine] asks [SherpaModels.supports] first and falls through to the model's audio
 * encoder or the Android recogniser.
 */
object SherpaOnnxSttEngine {

    /** Relative to `Context.filesDir`. */
    const val ROOT_DIR = "sherpa"

    fun root(context: Context): File = File(context.filesDir, ROOT_DIR)

    fun create(context: Context, audioCapture: AudioCaptureManager, llm: LlmEngine, logger: VgLogger): SttEngine =
        GemmaAudioSttEngine(audioCapture, SherpaTranscriber(SherpaModels(root(context)), logger), llm, logger)
}

/** What is on disk under `files/sherpa/`. Re-read on every call, so a push needs no restart. */
class SherpaModels(private val root: File) {

    val vad: File get() = File(root, "vad/silero_vad.onnx")

    /** The model folder for [language], or null when none is installed. */
    fun asrDir(language: AppLanguage): File? {
        val code = when (language) {
            AppLanguage.HINGLISH, AppLanguage.HINDI -> "hi"
            AppLanguage.TAMIL -> "ta"
            AppLanguage.ENGLISH -> return null
            // No model ships for these yet (docs/REVAMP_SPEC.md §00.13 P1); a side-loaded
            // IndicConformer folder named after the language code is picked up as it is.
            else -> language.sttTag.substringBefore('-')
        }
        return File(root, "asr").listFiles()
            ?.filter { it.isDirectory && Regex("(^|[-_])$code([-_]|$)").containsMatchIn(it.name) }
            ?.firstOrNull { File(it, "model.int8.onnx").isFile && File(it, "tokens.txt").isFile }
    }

    fun supports(language: AppLanguage): Boolean = vad.isFile && asrDir(language) != null
}

/**
 * One native thread owns the VAD and recognisers (they are not thread-safe). A recogniser is
 * loaded on first use for its language and kept; switching language loads the other model and
 * releases the first, so at most one ASR model sits in memory next to the language model.
 */
internal class SherpaTranscriber(
    private val models: SherpaModels,
    private val logger: VgLogger,
) : ClipTranscriber {

    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "vaniguru-sherpa") }
    private val dispatcher = executor.asCoroutineDispatcher()

    // Owner thread only.
    private var vad: Vad? = null
    private var recognizer: OfflineRecognizer? = null
    private var recognizerDir: File? = null

    @Volatile private var lastLabel = "SherpaOnnx"

    override val label: String get() = lastLabel

    override suspend fun transcribe(pcm16k: ShortArray, language: AppLanguage): Result<String> =
        withContext(dispatcher) {
            runCatching {
                val dir = models.asrDir(language) ?: error("no Sherpa ASR model for $language")
                val started = System.nanoTime()
                val speech = speechOnly(toFloat(pcm16k))
                val vadDone = System.nanoTime()
                if (speech.isEmpty()) return@runCatching ""
                val asr = recognizerFor(dir)
                val loaded = System.nanoTime()
                val stream = asr.createStream()
                try {
                    stream.acceptWaveform(speech, SAMPLE_RATE)
                    asr.decode(stream)
                    val text = asr.getResult(stream).text.trim()
                    val end = System.nanoTime()
                    // VOICE_PLAN D1: the decode alone, apart from the trim and a first-use load.
                    logger.d(
                        TAG,
                        "sherpa.transcript model=${dir.name} audioMs=${speech.size * 1000L / SAMPLE_RATE} " +
                            "chars=${text.length} ms=${(end - started) / 1_000_000} vad_ms=${(vadDone - started) / 1_000_000} " +
                            "load_ms=${(loaded - vadDone) / 1_000_000} decode_ms=${(end - loaded) / 1_000_000}",
                    )
                    text
                } finally {
                    stream.release()
                }
            }.onFailure { logger.w(TAG, "sherpa.failed ${it.javaClass.simpleName}: ${it.message}") }
        }

    /** A6: loads [language]'s recogniser (and the VAD) on the Sherpa thread, now. */
    override fun prepare(language: AppLanguage) {
        val dir = models.asrDir(language) ?: return
        try {
            executor.execute {
                try {
                    vadOrNull()
                    if (recognizerDir != dir) {
                        recognizerFor(dir)
                        logger.d(TAG, "sherpa.preload model=${dir.name}")
                    }
                } catch (t: Throwable) {
                    logger.w(TAG, "sherpa.preload failed ${t.javaClass.simpleName}: ${t.message}")
                }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            // Closed.
        }
    }

    /**
     * A3: a second Silero instance for end-pointing during capture. It is used only by the
     * capture thread (under [endpointLock]), never by the Sherpa thread, so the transcription's
     * own VAD is untouched. About 2 MB.
     */
    private val endpointLock = Any()
    private var endpointVad: Vad? = null

    override fun vadProbe(): VadProbe? {
        if (!models.vad.isFile) return null
        return object : VadProbe {
            override fun probability(window: FloatArray): Float = synchronized(endpointLock) {
                val detector = endpointVad ?: createVad(minSilence = 0.25f)?.also { endpointVad = it } ?: return 0f
                detector.compute(window)
            }

            override fun reset() {
                synchronized(endpointLock) { endpointVad?.reset() }
            }
        }
    }

    override fun close() {
        synchronized(endpointLock) {
            endpointVad?.release()
            endpointVad = null
        }
        executor.execute {
            vad?.release(); vad = null
            recognizer?.release(); recognizer = null; recognizerDir = null
        }
        executor.shutdown()
    }

    /**
     * The stretch of [samples] from the first to the last segment Silero VAD calls speech, padded
     * by [PAD_SAMPLES] on each side; empty when it finds no speech; the whole clip when the VAD is
     * unavailable. The original samples are decoded, not the VAD's own segments: those start a
     * little after the speech does and cut off the first syllable ("ध्वनि" heard as "वन").
     */
    private fun speechOnly(samples: FloatArray): FloatArray {
        val detector = vadOrNull() ?: return samples
        detector.reset()
        var first = -1L
        var last = -1L
        fun drain() {
            while (!detector.empty()) {
                val segment = detector.front()
                if (first < 0) first = segment.start.toLong()
                last = segment.start.toLong() + segment.samples.size
                detector.pop()
            }
        }
        var offset = 0
        while (offset + VAD_WINDOW <= samples.size) {
            detector.acceptWaveform(samples.copyOfRange(offset, offset + VAD_WINDOW))
            drain()
            offset += VAD_WINDOW
        }
        detector.flush()
        drain()
        if (first < 0) return FloatArray(0)
        val from = (first - PAD_SAMPLES).coerceAtLeast(0L).toInt()
        val to = (last + PAD_SAMPLES).coerceAtMost(samples.size.toLong()).toInt()
        return samples.copyOfRange(from, to)
    }

    private fun vadOrNull(): Vad? {
        vad?.let { return it }
        return createVad(minSilence = 0.5f)?.also { vad = it }
    }

    private fun createVad(minSilence: Float): Vad? {
        if (!models.vad.isFile) return null
        return try {
            Vad(
                assetManager = null,
                config = VadModelConfig(
                    sileroVadModelConfig = SileroVadModelConfig(
                        model = models.vad.absolutePath,
                        threshold = 0.5f,
                        minSilenceDuration = minSilence,
                        minSpeechDuration = 0.2f,
                        windowSize = VAD_WINDOW,
                        maxSpeechDuration = 20.0f,
                    ),
                    sampleRate = SAMPLE_RATE,
                    numThreads = 1,
                    provider = "cpu",
                ),
            )
        } catch (e: IllegalArgumentException) {
            logger.w(TAG, "sherpa.vad.failed ${e.message}")
            null
        }
    }

    private fun recognizerFor(dir: File): OfflineRecognizer {
        if (recognizerDir == dir) recognizer?.let { return it }
        recognizer?.release()
        recognizer = null
        val started = System.nanoTime()
        val created = OfflineRecognizer(
            assetManager = null,
            config = OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = OfflineModelConfig(
                    nemo = OfflineNemoEncDecCtcModelConfig(model = File(dir, "model.int8.onnx").absolutePath),
                    tokens = File(dir, "tokens.txt").absolutePath,
                    numThreads = 2,
                    provider = "cpu",
                    debug = false,
                ),
                decodingMethod = "greedy_search",
            ),
        )
        recognizer = created
        recognizerDir = dir
        lastLabel = "SherpaOnnx(${dir.name})"
        logger.d(TAG, "sherpa.ready model=${dir.name} ms=${(System.nanoTime() - started) / 1_000_000}")
        return created
    }

    private fun toFloat(pcm: ShortArray): FloatArray = FloatArray(pcm.size) { pcm[it] / 32768f }

    private companion object {
        const val TAG = "SherpaOnnxSttEngine"
        const val SAMPLE_RATE = 16_000
        const val VAD_WINDOW = 512
        const val PAD_SAMPLES = SAMPLE_RATE * 3 / 10
    }
}
