package com.vaniguru.app.engine.llm

import android.content.Context
import com.vaniguru.app.util.VgLogger
import java.io.File
import java.io.FileFilter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Builds the one [LlmEngine] the app talks to (docs/KRD.md §4.1, §10.1).
 *
 * The engine it returns looks for a model in `files/models/` during `initialize()`, runs
 * LiteRT-LM when one is there and loads, and otherwise speaks the curated text through
 * [OfflineRagFallbackEngine]. Nothing is read from disk before `initialize()`.
 */
object LlmEngineFactory {
    const val MODELS_DIR_NAME = "models"

    /** The model version 2 was measured with: text and audio input (docs/KRD.md §10). */
    const val GEMMA_4_MODEL_FILE = "gemma-4-E2B-it.litertlm"

    /** Version 1's preferred model, still preferred over any other file but Gemma 4. */
    const val PREFERRED_MODEL_FILE = "gemma-3n-E2B-it.litertlm"
    const val MODEL_FILE_EXTENSION = ".litertlm"

    /** Looked for by name, in this order, before falling back to the largest model file. */
    val PREFERRED_MODEL_FILES: List<String> = listOf(GEMMA_4_MODEL_FILE, PREFERRED_MODEL_FILE)

    private const val LITERT_CACHE_DIR_NAME = "litertlm"

    fun create(context: Context, logger: VgLogger): LlmEngine {
        val appContext = context.applicationContext
        return AutoFallbackLlmEngine(
            modelsDir = { File(appContext.filesDir, MODELS_DIR_NAME) },
            logger = logger,
            fallback = OfflineRagFallbackEngine(),
            createPrimary = { modelFile ->
                val lowRam = lowRamProfile(modelFile.parentFile, logger)
                LiteRtLlmEngine(
                    modelFile = modelFile,
                    cacheDir = File(appContext.cacheDir, LITERT_CACHE_DIR_NAME),
                    logger = logger,
                    preferGpu = backendPreference(modelFile.parentFile, logger) ?: !LiteRtLlmEngine.isEmulator(),
                    // B3 low-RAM profile: the audio encoder stays off (owner decision F-e to make it default).
                    allowAudio = !lowRam && audioPreference(modelFile.parentFile, logger),
                    contextOverride = if (lowRam) LiteRtLoadPlan.LEGACY_CONTEXT_TOKENS else null,
                )
            },
        )
    }

    /**
     * The model to load from [modelsDir]: the first of [PREFERRED_MODEL_FILES] that is present,
     * otherwise the largest `*.litertlm` file (ties broken by name so the choice is stable).
     * Null when the directory is missing or holds no non-empty model file.
     */
    /**
     * Optional per-device override, side-loaded next to the model as `models/backend` containing
     * `cpu` or `gpu` (scripts/vaniguru.sh up --backend …). Some older phone GPUs are slower than
     * their CPU for this model (Galaxy S9+: first word 10.5 s on GPU). Null when absent or unreadable.
     */
    fun backendPreference(modelsDir: File?, logger: VgLogger): Boolean? {
        val file = modelsDir?.let { File(it, BACKEND_FILE) } ?: return null
        val value = try { file.takeIf { it.isFile }?.readText()?.trim()?.lowercase() } catch (e: java.io.IOException) { null }
        return when (value) {
            "gpu" -> true
            "cpu" -> false
            null -> null
            else -> { logger.w("LlmEngineFactory", "ignoring models/$BACKEND_FILE=\"$value\" (expected cpu or gpu)"); null }
        }?.also { logger.d("LlmEngineFactory", "backend.override ${if (it) "gpu" else "cpu"}") }
    }

    private const val BACKEND_FILE = "backend"

    /**
     * Speed experiment E3 (docs/REVAMP_SPEC.md §00.9): `models/audio` containing `off` loads the
     * model without its audio encoder (written by the debug command `llm_reload audio=false`).
     * English speech then goes through the Android recogniser. Absent: the audio encoder loads.
     */
    fun audioPreference(modelsDir: File?, logger: VgLogger): Boolean {
        val file = modelsDir?.let { File(it, AUDIO_FILE) } ?: return true
        val off = try { file.takeIf { it.isFile }?.readText()?.trim()?.lowercase() == "off" } catch (e: java.io.IOException) { false }
        if (off) logger.d("LlmEngineFactory", "audio.override off")
        return !off
    }

    const val AUDIO_FILE = "audio"

    /**
     * docs/VOICE_PLAN.md B3 / PM ruling V-7: `models/profile` containing `lowram` (written only by
     * `dbg profile lowram`) loads the model with a 1,024-token context and no audio encoder, keeps
     * one prefilled preface and caps answers at 96 tokens. Not a default: that is the owner's call.
     */
    fun lowRamProfile(modelsDir: File?, logger: VgLogger): Boolean {
        val file = modelsDir?.let { File(it, PROFILE_FILE) } ?: return false
        val low = try { file.takeIf { it.isFile }?.readText()?.trim()?.lowercase() == "lowram" } catch (e: java.io.IOException) { false }
        com.vaniguru.app.domain.VoiceFlags.lowRam = low
        if (low) logger.d("LlmEngineFactory", "profile.lowram ctx=${LiteRtLoadPlan.LEGACY_CONTEXT_TOKENS} audio=false bases=1 tokens=96")
        return low
    }

    const val PROFILE_FILE = "profile"

    fun findModelFile(modelsDir: File): File? {
        val candidates = modelsDir.listFiles(
            FileFilter { file ->
                file.isFile &&
                    file.length() > 0L &&
                    file.name.endsWith(MODEL_FILE_EXTENSION, ignoreCase = true)
            },
        ) ?: return null
        return PREFERRED_MODEL_FILES.firstNotNullOfOrNull { preferred ->
            candidates.firstOrNull { it.name == preferred }
        } ?: candidates.sortedWith(compareByDescending<File> { it.length() }.thenBy { it.name })
            .firstOrNull()
    }
}

/**
 * Delegates to LiteRT-LM while it works and to the offline fallback from the moment it does not.
 *
 * - No model, or the model fails to load: the fallback serves every turn.
 * - LiteRT-LM fails in the middle of an answer: the same flow carries on with the fallback's
 *   text, and LiteRT-LM is closed for the rest of the session so the next answer is not broken
 *   the same way.
 * - LiteRT-LM returns an empty answer: the fallback answers that turn; LiteRT-LM stays active.
 * - LiteRT-LM reports a transient failure ([LlmGenerationException.transient], for example the
 *   previous answer was slow to stop): the fallback finishes that turn; LiteRT-LM stays active.
 *
 * [initialize] therefore always succeeds, and [generateStream] only ever fails with the
 * collector's own cancellation.
 *
 * [isGenerative], [supportsAudio] and [transcribe] belong to the model (docs/KRD.md §10.1):
 * they are forwarded while it is active and turn false, or fail, from the moment it is retired.
 * A failed transcription never retires the model; it only fails that one utterance.
 *
 * @param modelsDir resolved lazily on [ioDispatcher], because `Context.getFilesDir()` hits disk.
 * @param createPrimary builds the LiteRT-LM engine for a discovered model file; also called on
 *   [ioDispatcher].
 */
internal class AutoFallbackLlmEngine(
    private val modelsDir: () -> File,
    private val logger: VgLogger,
    private val fallback: LlmEngine,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val createPrimary: (File) -> LlmEngine,
) : LlmEngine {

    private val primary = AtomicReference<LlmEngine?>(null)
    private val initMutex = Mutex()
    private val closed = AtomicBoolean(false)

    /** Bumped by [cancelCurrentGeneration], so an answer cut short is not mistaken for empty. */
    private val cancelEpoch = AtomicInteger(0)

    /** Guarded by [initMutex]. */
    private var initialized = false

    override val engineLabel: String
        get() = (primary.get() ?: fallback).engineLabel

    override val isGenerative: Boolean
        get() = (primary.get() ?: fallback).isGenerative

    override val supportsAudio: Boolean
        get() = (primary.get() ?: fallback).supportsAudio

    override val acceleratedGeneration: Boolean
        get() = (primary.get() ?: fallback).acceleratedGeneration

    override suspend fun initialize(): Result<Unit> = initMutex.withLock {
        if (!initialized) {
            fallback.initialize()
            val modelFile = discoverModel()
            if (modelFile != null) {
                val candidate = startPrimary(modelFile)
                if (candidate != null) {
                    primary.set(candidate)
                    // close() may have run while the model was loading.
                    if (closed.get()) release(primary.getAndSet(null))
                }
            }
            initialized = true
        }
        Result.success(Unit)
    }

    override fun generateStream(prompt: String, maxTokens: Int): Flow<String> = flow {
        val active = primary.get()
        if (active == null) {
            emitAll(fallback.generateStream(prompt, maxTokens))
            return@flow
        }
        val epoch = cancelEpoch.get()
        val said = SaidSoFar()
        var usedFallback = false
        emitAll(
            // Built inside a flow so a throw from generateStream() itself is caught below too.
            flow { emitAll(active.generateStream(prompt, maxTokens)) }
                .onEach { said.append(it) }
                .catch { cause ->
                    usedFallback = true
                    degrade(active, cause)
                    val bridge = said.bridgeToNextSentence()
                    if (bridge.isNotEmpty()) emit(bridge)
                    emitAll(fallback.generateStream(prompt, maxTokens))
                },
        )
        if (!usedFallback && !said.hasText && cancelEpoch.get() == epoch) {
            logger.w(
                FACTORY_TAG,
                "${active.engineLabel} returned no text, answering from ${fallback.engineLabel}",
            )
            emitAll(fallback.generateStream(prompt, maxTokens))
        }
    }

    override fun generateStream(preface: String, turn: String, maxTokens: Int): Flow<String> = flow {
        val active = primary.get()
        val joined = LlmPromptProtocol.join(preface, turn)
        if (active == null) {
            emitAll(fallback.generateStream(joined, maxTokens))
            return@flow
        }
        val epoch = cancelEpoch.get()
        val said = SaidSoFar()
        var usedFallback = false
        emitAll(
            flow { emitAll(active.generateStream(preface, turn, maxTokens)) }
                .onEach { said.append(it) }
                .catch { cause ->
                    usedFallback = true
                    degrade(active, cause)
                    val bridge = said.bridgeToNextSentence()
                    if (bridge.isNotEmpty()) emit(bridge)
                    emitAll(fallback.generateStream(joined, maxTokens))
                },
        )
        if (!usedFallback && !said.hasText && cancelEpoch.get() == epoch) {
            logger.w(
                FACTORY_TAG,
                "${active.engineLabel} returned no text, answering from ${fallback.engineLabel}",
            )
            emitAll(fallback.generateStream(joined, maxTokens))
        }
    }

    override fun warmPreface(preface: String) {
        primary.get()?.warmPreface(preface)
    }

    override suspend fun transcribe(wav: ByteArray, languageHint: String): Result<String> {
        val active = primary.get() ?: fallback
        return try {
            active.transcribe(wav, languageHint)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            // The contract says engines do not throw here; one that does must not crash a turn.
            logger.w(FACTORY_TAG, "${active.engineLabel} threw from transcribe: ${describe(t)}", t)
            Result.failure(t)
        }
    }

    override fun cancelCurrentGeneration() {
        cancelEpoch.incrementAndGet()
        primary.get()?.cancelCurrentGeneration()
        fallback.cancelCurrentGeneration()
    }

    override fun onTrimMemory() {
        primary.get()?.onTrimMemory()
        fallback.onTrimMemory()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        release(primary.getAndSet(null))
        release(fallback)
    }

    private suspend fun discoverModel(): File? {
        val modelFile = try {
            withContext(ioDispatcher) { LlmEngineFactory.findModelFile(modelsDir()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.w(FACTORY_TAG, "model discovery failed: ${describe(e)}", e)
            null
        }
        if (modelFile == null) {
            logger.d(LiteRtLlmEngine.TAG, "model.absent")
        } else {
            logger.d(
                LiteRtLlmEngine.TAG,
                "model.found path=${modelFile.absolutePath} bytes=${modelFile.length()}",
            )
        }
        return modelFile
    }

    /** The initialised LiteRT-LM engine, or null when it could not be brought up. */
    private suspend fun startPrimary(modelFile: File): LlmEngine? {
        var candidate: LlmEngine? = null
        val failure: Throwable? = try {
            val created = withContext(ioDispatcher) { createPrimary(modelFile) }
            candidate = created
            created.initialize().exceptionOrNull()
        } catch (e: CancellationException) {
            release(candidate)
            throw e
        } catch (t: Throwable) {
            // LinkageError included: a missing native library must not take the app down.
            t
        }
        if (failure == null) return candidate
        logger.w(
            FACTORY_TAG,
            "LiteRT-LM unavailable (${describe(failure)}), using ${fallback.engineLabel}",
        )
        release(candidate)
        return null
    }

    private fun degrade(failed: LlmEngine, cause: Throwable) {
        if (cause is LlmGenerationException && cause.transient) {
            logger.w(
                FACTORY_TAG,
                "${failed.engineLabel} could not answer this turn (${describe(cause)}), " +
                    "finishing from ${fallback.engineLabel} and keeping the model",
            )
            return
        }
        logger.w(
            FACTORY_TAG,
            "${failed.engineLabel} failed mid-answer (${describe(cause)}), " +
                "finishing from ${fallback.engineLabel}",
            cause,
        )
        if (primary.compareAndSet(failed, null)) release(failed)
    }

    private fun release(engine: LlmEngine?) {
        if (engine == null) return
        try {
            engine.close()
        } catch (e: Exception) {
            logger.w(FACTORY_TAG, "closing ${engine.engineLabel} failed: ${describe(e)}", e)
        }
    }

    /**
     * What one answer has emitted so far, reduced to the two facts the hand-over needs.
     * Used by a single collector at a time.
     */
    private class SaidSoFar {
        private var lastChar: Char? = null
        private var lastVisibleChar: Char? = null

        val hasText: Boolean get() = lastVisibleChar != null

        fun append(piece: String) {
            if (piece.isEmpty()) return
            lastChar = piece.last()
            piece.lastOrNull { !it.isWhitespace() }?.let { lastVisibleChar = it }
        }

        /**
         * Text to emit before the fallback takes over, so that sentence-chunked TTS speaks the
         * interrupted fragment and the curated text as two sentences instead of one run-on.
         */
        fun bridgeToNextSentence(): String {
            val visible = lastVisibleChar ?: return ""
            val endsWithSpace = lastChar?.isWhitespace() == true
            return when {
                visible !in SENTENCE_ENDS -> ". "
                endsWithSpace -> ""
                else -> " "
            }
        }
    }

    private companion object {
        const val FACTORY_TAG = "LlmEngineFactory"
        const val SENTENCE_ENDS = ".?!।"

        fun describe(t: Throwable): String = "${t.javaClass.simpleName}: ${t.message}"
    }
}
