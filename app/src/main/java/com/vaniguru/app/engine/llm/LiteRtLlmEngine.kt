package com.vaniguru.app.engine.llm

import android.os.Build
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.ModelInfo
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.vaniguru.app.util.VgLogger
import com.vaniguru.app.util.smoke
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * On-device generation and speech recognition with LiteRT-LM 0.19.1 (Gemma 4 E2B-IT, Gemma 3n
 * E2B-IT or any other `.litertlm` model). docs/KRD.md §4.1 and §10.1.
 *
 * **Threading.** The native [Engine] and [Conversation] are created, used and closed on one
 * single-thread executor and nowhere else, for text and for audio alike. Every public method
 * either switches to that thread or posts to it, so callers may use any thread, including main.
 * LiteRT-LM decodes on its own worker and reports through [MessageCallback], which leaves the
 * owner thread free to take a cancel request while tokens are streaming.
 *
 * **One request at a time.** A generation and a transcription never run together: a new request
 * first cancels whichever one is still decoding and waits for the runtime to confirm.
 *
 * **Stateless.** Every request gets a conversation that has never seen a message; the one
 * before it is closed first. Nothing said in one call can reach the next, and the model itself
 * is loaded once.
 *
 * **Audio.** The model file is asked what it accepts before it is loaded. When it has an audio
 * encoder the engine is created with a CPU audio backend, and [supportsAudio] is true once that
 * load has succeeded; if it fails the same model is loaded text-only. A model without an audio
 * encoder is loaded exactly as in version 1.
 *
 * **Clean output.** Thinking is switched off where the model supports it, the runtime delivers
 * any thought channel apart from the text this class reads, and [LlmMarkupStripper] removes
 * what is left of markup before a fragment is emitted.
 *
 * **Failure contract.** Nothing here throws to the caller except cancellation. [initialize] and
 * [transcribe] return a failed [Result] and [generateStream] fails its flow with
 * [LlmGenerationException]; LlmEngineFactory turns the first and the last into the offline
 * fallback.
 *
 * No LiteRT type appears in a public signature, so another runtime can replace this file.
 *
 * @param modelFile the `.litertlm` file chosen by LlmEngineFactory.findModelFile.
 * @param cacheDir where LiteRT-LM may keep compiled-model caches; created on demand.
 * @param preferGpu try the GPU backend before CPU. False on emulators, which have no usable GPU
 *   delegate.
 * @param clock monotonic milliseconds, for the timing log lines.
 */
class LiteRtLlmEngine(
    private val modelFile: File,
    private val cacheDir: File,
    private val logger: VgLogger,
    private val preferGpu: Boolean = !isEmulator(),
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /** False loads the text model only (docs/REVAMP_SPEC.md §00.9 experiment E3). */
    private val allowAudio: Boolean = true,
    /** VOICE_PLAN B3 low-RAM profile: a fixed context size (1,024) instead of the model's. */
    private val contextOverride: Int? = null,
) : LlmEngine {

    private val dispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, OWNER_THREAD_NAME)
    }.asCoroutineDispatcher()

    /** Runs fire-and-forget work (cancel, trim, close) on the owner thread. */
    private val ownerScope = CoroutineScope(SupervisorJob() + dispatcher)

    /** Serialises owner-thread work that suspends, so two requests can never interleave. */
    private val ownerMutex = Mutex()

    private val closed = AtomicBoolean(false)

    /** The model is loaded. Written on the owner thread and by [close]. */
    @Volatile
    private var ready = false

    /** The model was loaded with its audio encoder and that path has not been given up on. */
    @Volatile
    private var audioReady = false

    /** Audio requests that failed in a row; reset by one that works. */
    private val audioFailures = AtomicInteger(0)

    /** The request most recently handed to LiteRT-LM. Written on the owner thread only. */
    @Volatile
    private var current: Generation? = null

    // Everything below is read and written on the owner thread only.
    private var engine: Engine? = null
    private var conversation: Conversation? = null

    /** docs/VOICE_PLAN.md A2: prefilled base conversations by preface text, oldest first. */
    private val bases = LinkedHashMap<String, Conversation>()

    /** A clone or base failed once: every later request uses a fresh conversation. */
    @Volatile
    private var cloneRetired = false

    /** [conversation] has not been sent a message yet, so it may serve the next text request. */
    private var conversationUnused = false
    private var contextTokens = LiteRtLoadPlan.CONTEXT_TOKENS

    /** The model file says it has an audio encoder (as opposed to: we could not ask). */
    private var audioVerified = false

    /** Ask for thinking to be off when opening a conversation. */
    private var disableThinking = false
    private var seedCounter = 0

    override val engineLabel: String = ENGINE_LABEL

    override val isGenerative: Boolean
        get() = ready && !closed.get()

    override val supportsAudio: Boolean
        get() = audioReady && ready && !closed.get()

    /** The backend that loaded (`GPU` or `CPU`); empty before a load. */
    @Volatile
    private var loadedBackend = ""

    override val acceleratedGeneration: Boolean
        get() = isGenerative && loadedBackend == LiteRtLoadPlan.BACKEND_GPU

    override suspend fun initialize(): Result<Unit> {
        if (closed.get()) return Result.failure(IllegalStateException(CLOSED_MESSAGE))
        return try {
            withContext(dispatcher) { ownerMutex.withLock { initializeOnOwnerThread() } }
        } catch (e: CancellationException) {
            // Either the caller was cancelled (rethrow) or close() shut the owner thread down
            // while this call was queued, which coroutines also report as a cancellation.
            currentCoroutineContext().ensureActive()
            Result.failure(IllegalStateException(CLOSED_MESSAGE, e))
        } catch (t: Throwable) {
            logger.w(TAG, "init.failed ${describe(t)}", t)
            Result.failure(t)
        }
    }

    override fun generateStream(prompt: String, maxTokens: Int): Flow<String> = channelFlow {
        val sink = channel
        val generation = Generation(Kind.TEXT, clock()) { sink.trySend(it) }
        try {
            startGeneration(generation, Request.Text(prompt, maxTokens))
            generation.finished.await()
        } finally {
            // Collector cancelled, start failed, or already finished: the last two are no-ops.
            requestStop(generation)
        }
    }.buffer(Channel.UNLIMITED)

    /**
     * docs/VOICE_PLAN.md A2: [preface] lives in a base conversation that was prefilled once (as
     * its system instruction); each request clones it and sends only [turn]. Any clone failure
     * retires the clone path for this process and the request runs on a fresh conversation with
     * the joined prompt, exactly as before.
     */
    override fun generateStream(preface: String, turn: String, maxTokens: Int): Flow<String> {
        if (preface.isBlank() || cloneRetired) return generateStream(LlmPromptProtocol.join(preface, turn), maxTokens)
        return channelFlow {
            val sink = channel
            val generation = Generation(Kind.TEXT, clock()) { sink.trySend(it) }
            try {
                startGeneration(generation, Request.Text(turn, maxTokens, preface))
                generation.finished.await()
            } finally {
                requestStop(generation)
            }
        }.buffer(Channel.UNLIMITED)
    }

    override fun warmPreface(preface: String) {
        if (preface.isBlank() || cloneRetired || closed.get()) return
        launchOnOwner("warm") {
            ownerMutex.withLock {
                if (!ready || engine == null) return@withLock
                if (current?.finished?.isCompleted == false) return@withLock
                val startedAt = clock()
                val built = baseFor(preface) != null
                logger.d(TAG, "gen.warm ok=$built ms=${clock() - startedAt} bases=${bases.size}")
            }
        }
    }

    override suspend fun transcribe(wav: ByteArray, languageHint: String): Result<String> {
        val startedAt = clock()
        val result: Result<String> = try {
            Result.success(transcribeOrThrow(wav, languageHint))
        } catch (e: CancellationException) {
            // The caller's own cancellation is rethrown; a closed owner thread is a failure.
            currentCoroutineContext().ensureActive()
            Result.failure(LlmGenerationException(CLOSED_MESSAGE, e))
        } catch (t: Throwable) {
            Result.failure(t)
        }
        val failure = result.exceptionOrNull()
        if (failure == null) {
            val chars = result.getOrNull().orEmpty().length
            logger.d(TAG, "audio.ok ms=${clock() - startedAt} chars=$chars")
        } else {
            logger.w(TAG, "audio.failed ${describe(failure)}")
        }
        return result
    }

    override fun cancelCurrentGeneration() {
        // Captured now: by the time the owner thread runs this, a newer request may be current.
        val target = current ?: return
        if (target.finished.isCompleted) return
        launchOnOwner("cancel") { stopNative(target) }
    }

    override fun onTrimMemory() {
        launchOnOwner("trim") {
            ownerMutex.withLock {
                if (stopInFlight(STOP_TIMEOUT_MS)) {
                    // Frees the session and its KV cache; the next request opens a fresh one.
                    closeConversation()
                    // A2 (VOICE_PLAN C3): the prefilled bases go too; rebuilt lazily.
                    closeBases()
                } else {
                    logger.w(TAG, "trim skipped: request did not stop in ${STOP_TIMEOUT_MS}ms")
                }
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        ready = false
        audioReady = false
        ownerScope.launch {
            try {
                ownerMutex.withLock { releaseOnOwnerThread() }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                logger.w(TAG, "close failed: ${describe(t)}", t)
            } finally {
                dispatcher.close()
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Owner thread: loading
    // ---------------------------------------------------------------------------------------

    private fun initializeOnOwnerThread(): Result<Unit> {
        if (engine != null) return Result.success(Unit)
        if (!modelFile.isFile) {
            val error = IllegalStateException("model file missing: ${modelFile.absolutePath}")
            logger.w(TAG, "init.failed ${describe(error)}")
            return Result.failure(error)
        }
        val cachePath = cacheDir.takeIf { it.isDirectory || it.mkdirs() }?.absolutePath
        val traits = readModelTraits()
        val attempts = LiteRtLoadPlan.ladder(
            preferGpu = preferGpu,
            tryAudio = allowAudio && traits.audio != false,
            contextTokens = contextOverride ?: LiteRtLoadPlan.contextTokens(traits.maxContextTokens),
        )
        val deadBackends = HashSet<String>()
        var lastError: Throwable = IllegalStateException(CLOSED_MESSAGE)
        for ((index, attempt) in attempts.withIndex()) {
            if (closed.get()) break
            if (attempt.backend in deadBackends) continue
            val failure = load(attempt, cachePath, traits) ?: return Result.success(Unit)
            lastError = failure
            val backendHasMoreToTry = attempts.drop(index + 1).any { it.backend == attempt.backend }
            if (failure is LinkageError || !backendHasMoreToTry) {
                // A missing native library fails every configuration the same way.
                deadBackends += attempt.backend
                logger.w(
                    TAG,
                    "backend.failed backend=${attempt.backend} reason=${describe(failure)}",
                    failure,
                )
            } else {
                logger.w(
                    TAG,
                    "load.retry backend=${attempt.backend} audio=${attempt.audio} " +
                        "ctx=${attempt.contextTokens} reason=${describe(failure)}",
                    failure,
                )
            }
        }
        logger.w(TAG, "init.failed ${describe(lastError)}")
        return Result.failure(lastError)
    }

    /**
     * What the model file says about itself, read without loading the weights. Every field is
     * null when it could not be read; that never fails initialisation.
     */
    private fun readModelTraits(): ModelTraits {
        val traits = try {
            val info = ModelInfo.from(modelFile.absolutePath)
            try {
                ModelTraits(
                    audio = quietly { info.inputModalities().audio },
                    thinking = quietly { (info as? ModelInfo.Llm)?.supportsThinking() },
                    maxContextTokens = quietly { info.maxContextTokens() }?.takeIf { it > 0 },
                )
            } finally {
                quietly { info.close() }
            }
        } catch (t: Throwable) {
            // LinkageError included: without the native library the load below reports it.
            logger.d(TAG, "model.info unavailable reason=${describe(t)}")
            return ModelTraits.UNKNOWN
        }
        logger.d(
            TAG,
            "model.info audio=${traits.audio ?: "unknown"} thinking=${traits.thinking ?: "unknown"} " +
                "maxTokens=${traits.maxContextTokens ?: "unknown"}",
        )
        return traits
    }

    /** Loads the model as [attempt] describes. Null on success, the reason on failure. */
    private fun load(attempt: LiteRtLoadAttempt, cachePath: String?, traits: ModelTraits): Throwable? {
        var candidate: Engine? = null
        try {
            val created = Engine(engineConfig(attempt, cachePath))
            candidate = created
            created.initialize()
            // A backend can load the model and still fail to open a session (typical for an
            // unsupported GPU delegate), so the first conversation is part of the probe.
            // Ask for thinking off unless the model says it cannot think. "false" is not reliable:
            // Qwen3 .litertlm files report no thinking support yet route their whole reply into a
            // "thought" channel, leaving the answer empty. A runtime that rejects the setting is
            // handled in openConversation (it retries without it).
            disableThinking = traits.thinking != false || modelFile.name.contains("qwen3", ignoreCase = true)
            conversation = openConversation(created, textSampler())
            conversationUnused = true
            engine = created
            contextTokens = attempt.contextTokens
            loadedBackend = attempt.backend
            audioVerified = traits.audio == true
            audioFailures.set(0)
            audioReady = attempt.audio
            ready = true
            logger.d(
                TAG,
                "init.ok backend=${attempt.backend} audio=${attempt.audio} " +
                    "ctx=${attempt.contextTokens} thinkingOff=$disableThinking",
            )
            logger.smoke("llm.loaded backend=${attempt.backend} audio=${attempt.audio} ctx=${attempt.contextTokens}")
            return null
        } catch (e: CancellationException) {
            closeEngineQuietly(candidate)
            throw e
        } catch (t: Throwable) {
            closeEngineQuietly(candidate)
            return t
        }
    }

    private fun engineConfig(attempt: LiteRtLoadAttempt, cachePath: String?): EngineConfig =
        EngineConfig(
            modelPath = modelFile.absolutePath,
            backend = if (attempt.backend == LiteRtLoadPlan.BACKEND_GPU) Backend.GPU() else Backend.CPU(),
            // No vision backend: the app never sends images, and the encoder would cost memory.
            // The audio encoder is small and runs on the CPU whatever the text backend is.
            audioBackend = if (attempt.audio) Backend.CPU() else null,
            maxNumTokens = attempt.contextTokens,
            cacheDir = cachePath,
        )

    /**
     * A conversation with no history. Thinking is switched off explicitly for models that can
     * think, because a 128-token answer has no budget for it; a runtime that refuses the setting
     * gets the plain configuration version 1 used.
     */
    private fun openConversation(target: Engine, sampler: SamplerConfig): Conversation {
        if (disableThinking) {
            try {
                return target.createConversation(
                    ConversationConfig(
                        samplerConfig = sampler,
                        thinkingConfig = ThinkingConfig(enableThinking = false),
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (first: Throwable) {
                val plain = target.createConversation(ConversationConfig(samplerConfig = sampler))
                // Only reached when the plain configuration works, so thinking was the problem.
                disableThinking = false
                logger.w(TAG, "thinking.config rejected reason=${describe(first)}")
                return plain
            }
        }
        return target.createConversation(ConversationConfig(samplerConfig = sampler))
    }

    /** A new seed per conversation, so the same prompt is not answered word for word again. */
    private fun textSampler(): SamplerConfig = SamplerConfig(
        topK = TOP_K,
        topP = TOP_P,
        temperature = TEMPERATURE,
        seed = nextSeed(),
    )

    /** Greedy: a transcript should be the likeliest words, not a sample of them. */
    private fun transcriptionSampler(): SamplerConfig = SamplerConfig(
        topK = 1,
        topP = 1.0,
        temperature = 1.0,
        seed = nextSeed(),
    )

    private fun nextSeed(): Int {
        seedCounter++
        return ((clock() + seedCounter * SEED_STRIDE) and SEED_MASK).toInt() + 1
    }

    // ---------------------------------------------------------------------------------------
    // Owner thread: requests
    // ---------------------------------------------------------------------------------------

    /** Hands [request] to LiteRT-LM on the owner thread. Throws [LlmGenerationException]. */
    private suspend fun startGeneration(generation: Generation, request: Request) {
        if (closed.get()) throw LlmGenerationException(CLOSED_MESSAGE)
        try {
            withContext(dispatcher) {
                ownerMutex.withLock { sendOnOwnerThread(generation, request) }
            }
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            throw LlmGenerationException(CLOSED_MESSAGE, e)
        } catch (e: LlmGenerationException) {
            throw e
        } catch (t: Throwable) {
            throw LlmGenerationException("LiteRT-LM could not start the request", t)
        }
    }

    private suspend fun sendOnOwnerThread(generation: Generation, request: Request) {
        // close() may have been queued ahead of this request.
        if (closed.get()) throw LlmGenerationException(CLOSED_MESSAGE)
        val liveEngine = engine ?: throw LlmGenerationException("LiteRT-LM is not initialised")
        if (request is Request.Audio && !audioReady) {
            throw LlmGenerationException("the loaded model has no usable audio input")
        }
        // One request at a time: whatever is still decoding is pre-empted by the new one. The
        // wait is long because a cancel is only honoured between two decode steps, and the
        // prefill of a long prompt or of an audio clip is a single step.
        if (!stopInFlight(PREEMPT_TIMEOUT_MS)) {
            throw LlmGenerationException(
                "previous request did not stop in ${PREEMPT_TIMEOUT_MS}ms",
                transient = true,
            )
        }
        if (closed.get()) throw LlmGenerationException(CLOSED_MESSAGE)
        val cloned = (request as? Request.Text)?.let { cloneFor(it) }
        val target = cloned ?: freshConversation(liveEngine, request)
        // gen.prep (docs/REVAMP_SPEC.md §00.9): the mutex wait, the stop of the previous request
        // and the conversation close/open; prefill is roughly gen.first minus this.
        if (request is Request.Text) logger.d(TAG, "gen.prep ms=${clock() - generation.startedAtMs}")
        val callback = callbackFor(generation)
        generation.conversation = target
        current = generation
        try {
            when (request) {
                is Request.Text -> {
                    val outputTokens = request.maxTokens.coerceIn(1, contextTokens / 2)
                    val budget = LlmPromptBudget.promptTokens(contextTokens, outputTokens)
                    // On a fresh conversation (no clone) the preface travels in the message.
                    val text = if (cloned == null && request.preface != null) {
                        LlmPromptProtocol.join(request.preface, request.prompt)
                    } else {
                        request.prompt
                    }
                    val prompt = LlmPromptBudget.fit(text, budget)
                    if (prompt.length != text.length) {
                        logger.w(
                            TAG,
                            "prompt.trimmed chars=${text.length}->${prompt.length} " +
                                "ctx=$contextTokens",
                        )
                    }
                    target.sendMessageAsync(prompt, callback, maxOutputToken = outputTokens)
                }
                is Request.Audio -> target.sendMessageAsync(
                    Contents.of(Content.AudioBytes(request.wav), Content.Text(request.instruction)),
                    callback,
                    maxOutputToken = AudioTranscription.MAX_OUTPUT_TOKENS,
                )
            }
        } catch (t: Throwable) {
            // Nothing is running natively, so nobody will ever complete this request for us.
            generation.finished.complete(Unit)
            throw t
        }
    }

    /**
     * The conversation for one request. Only the conversation opened while loading, which has
     * never been sent anything, is reused; every other request closes the previous conversation
     * and opens its own, so no history can carry over.
     */
    private fun freshConversation(liveEngine: Engine, request: Request): Conversation {
        val spare = conversation
        if (request is Request.Text && spare != null && conversationUnused && spare.isAlive) {
            conversationUnused = false
            return spare
        }
        closeConversation()
        val sampler = if (request is Request.Audio) transcriptionSampler() else textSampler()
        val opened = openConversation(liveEngine, sampler)
        conversation = opened
        conversationUnused = false
        return opened
    }

    // ---------------------------------------------------------------------------------------
    // Owner thread: prefilled prefaces (docs/VOICE_PLAN.md A2)
    // ---------------------------------------------------------------------------------------

    /**
     * A clone of the base conversation for [request]'s preface, closing the previous request's
     * conversation first; null when the request has no preface or cloning is not possible (the
     * caller then opens a fresh conversation and sends the joined prompt).
     */
    private fun cloneFor(request: Request.Text): Conversation? {
        val preface = request.preface ?: return null
        if (cloneRetired) return null
        closeConversation()
        val startedAt = clock()
        val existed = bases.containsKey(preface)
        val base = baseFor(preface) ?: return null
        return try {
            val copy = base.clone()
            conversation = copy
            conversationUnused = false
            logger.d(
                TAG,
                "gen.clone ms=${clock() - startedAt} base=${preface.length}c fresh=${if (existed) 0 else 1} bases=${bases.size}",
            )
            copy
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            retireClones("clone", t)
            null
        }
    }

    /** The prefilled base for [preface], built now when missing; null when building fails. */
    private fun baseFor(preface: String): Conversation? {
        bases[preface]?.let { existing ->
            if (existing.isAlive) {
                // Most recently used last.
                bases.remove(preface)
                bases[preface] = existing
                return existing
            }
            bases.remove(preface)
        }
        val liveEngine = engine ?: return null
        val startedAt = clock()
        return try {
            val base = openBase(liveEngine, preface)
            while (bases.size >= maxBases()) {
                val oldest = bases.keys.first()
                bases.remove(oldest)?.let { closeQuietly(it) }
            }
            bases[preface] = base
            logger.d(TAG, "gen.base chars=${preface.length} ms=${clock() - startedAt} bases=${bases.size}")
            base
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            retireClones("base", t)
            null
        }
    }

    private fun openBase(target: Engine, preface: String): Conversation {
        val system = Contents.of(Content.Text(preface))
        val sampler = textSampler()
        if (disableThinking) {
            try {
                return target.createConversation(
                    ConversationConfig(
                        systemInstruction = system,
                        samplerConfig = sampler,
                        prefillPrefaceOnInit = true,
                        thinkingConfig = ThinkingConfig(enableThinking = false),
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (first: Throwable) {
                logger.w(TAG, "base thinking.config rejected reason=${describe(first)}")
            }
        }
        return target.createConversation(
            ConversationConfig(systemInstruction = system, samplerConfig = sampler, prefillPrefaceOnInit = true),
        )
    }

    /** Three bases normally; one in the low-RAM profile (VOICE_PLAN B3). */
    private fun maxBases(): Int = if (com.vaniguru.app.domain.VoiceFlags.lowRam) 1 else MAX_BASES

    private fun retireClones(stage: String, t: Throwable) {
        cloneRetired = true
        closeBases()
        logger.w(TAG, "gen.clone failed stage=$stage fresh=1 reason=${describe(t)}", t)
    }

    private fun closeBases() {
        val open = bases.values.toList()
        bases.clear()
        open.forEach { closeQuietly(it) }
    }

    private fun closeQuietly(target: Conversation) {
        try {
            if (target.isAlive) target.close()
        } catch (t: Throwable) {
            logger.w(TAG, "base close failed: ${describe(t)}", t)
        }
    }

    /** Runs on LiteRT-LM's worker thread, one call at a time. Must never throw into JNI. */
    private fun callbackFor(generation: Generation): MessageCallback =
        object : MessageCallback {
            override fun onMessage(message: Message) {
                try {
                    val text = message.text()
                    if (text.isEmpty()) {
                        // Some models (Qwen3) put text on a side channel such as their thinking;
                        // it is never spoken, but log its size once so an empty answer is explainable.
                        val side = message.channels
                        if (side.isNotEmpty() && generation.sideLogged.compareAndSet(false, true)) {
                            logger.d(TAG, "gen.channel ${side.entries.joinToString { "${it.key}=${it.value.length}c" }}")
                        }
                        return
                    }
                    if (generation.fragments++ == 0) {
                        logger.d(TAG, "${generation.kind.firstMarker} ms=${clock() - generation.startedAtMs}")
                    }
                    generation.noteRaw(text)
                    if (generation.fragments <= STEP_LOG_FRAGMENTS) generation.steps += (clock() - generation.startedAtMs)
                    val speakable = generation.stripper.feed(text)
                    if (speakable.isNotEmpty()) {
                        generation.spoke = true
                        generation.emit(speakable)
                    }
                } catch (t: Throwable) {
                    logger.w(TAG, "fragment dropped: ${describe(t)}", t)
                }
            }

            override fun onDone() {
                try {
                    val tail = generation.stripper.flush()
                    if (tail.isNotEmpty()) {
                        generation.spoke = true
                        generation.emit(tail)
                    }
                } catch (t: Throwable) {
                    logger.w(TAG, "fragment dropped: ${describe(t)}", t)
                }
                if (!generation.spoke) {
                    // Nothing speakable: say what the model did write, so the cause can be read
                    // from the log (an immediate end of turn, or markup the stripper removed).
                    logger.w(
                        TAG,
                        "${generation.kind.emptyMarker} fragments=${generation.fragments} " +
                            "raw=\"${generation.rawHead()}\"",
                    )
                }
                generation.endedCleanly = true
                logEnd(generation, cancelled = false)
                generation.finished.complete(Unit)
            }

            override fun onError(throwable: Throwable) {
                // LiteRT-LM reports a cancelProcess() as CancellationException: a normal end.
                if (throwable is CancellationException) {
                    logEnd(generation, cancelled = true)
                    generation.finished.complete(Unit)
                } else {
                    if (generation.kind == Kind.TEXT) {
                        logger.w(TAG, "gen.failed ${describe(throwable)}")
                    }
                    generation.finished.completeExceptionally(
                        LlmGenerationException("LiteRT-LM generation failed", throwable),
                    )
                }
            }
        }

    private fun logEnd(generation: Generation, cancelled: Boolean) {
        if (generation.kind != Kind.TEXT) return
        val suffix = if (cancelled) " cancelled=true" else ""
        logger.d(
            TAG,
            "gen.done tokens=${generation.fragments} ms=${clock() - generation.startedAtMs}$suffix",
        )
        // Debug builds only: the raw opening, markup included, to explain a slow first sentence.
        if (com.vaniguru.app.BuildConfig.DEBUG) {
            logger.d(TAG, "gen.raw steps=${generation.steps.joinToString(",")} head=\"${generation.rawHead()}\"")
        }
    }

    /**
     * Cancels the request that is still decoding, if any, and waits for LiteRT-LM to confirm.
     * Returns false when it did not stop in time; the conversation must not be touched then.
     */
    private suspend fun stopInFlight(timeoutMs: Long): Boolean {
        val running = current?.takeUnless { it.finished.isCompleted } ?: return true
        stopNative(running)
        return withTimeoutOrNull(timeoutMs) { running.finished.join() } != null
    }

    private fun stopNative(generation: Generation) {
        val target = generation.conversation ?: return
        if (generation.finished.isCompleted || !target.isAlive) return
        generation.stopRequested = true
        try {
            target.cancelProcess()
        } catch (t: Throwable) {
            logger.w(TAG, "cancel failed: ${describe(t)}", t)
        }
    }

    private suspend fun releaseOnOwnerThread() {
        if (!stopInFlight(STOP_TIMEOUT_MS)) {
            // Freeing native objects under a running decode would take the process down;
            // leaving them allocated is the lesser harm.
            logger.w(TAG, "close: request still running, native engine left open")
            return
        }
        closeConversation()
        closeBases()
        closeEngineQuietly(engine)
        engine = null
    }

    private fun closeConversation() {
        val open = conversation ?: return
        conversation = null
        conversationUnused = false
        try {
            if (open.isAlive) open.close()
        } catch (t: Throwable) {
            logger.w(TAG, "conversation close failed: ${describe(t)}", t)
        }
    }

    /** Engine.close() throws on an engine that never initialised, hence the guard. */
    private fun closeEngineQuietly(target: Engine?) {
        if (target == null) return
        try {
            if (target.isInitialized()) target.close()
        } catch (t: Throwable) {
            logger.w(TAG, "engine close failed: ${describe(t)}", t)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Any thread
    // ---------------------------------------------------------------------------------------

    private suspend fun transcribeOrThrow(wav: ByteArray, languageHint: String): String {
        if (closed.get()) throw LlmGenerationException(CLOSED_MESSAGE)
        if (!supportsAudio) {
            throw UnsupportedOperationException("the loaded model has no usable audio input")
        }
        val info = AudioTranscription.inspect(wav).getOrThrow()
        if (info.sampleRateHz != EXPECTED_SAMPLE_RATE_HZ || info.bitsPerSample != EXPECTED_BITS) {
            logger.d(
                TAG,
                "audio.format rate=${info.sampleRateHz} bits=${info.bitsPerSample} " +
                    "(expected ${EXPECTED_SAMPLE_RATE_HZ}/${EXPECTED_BITS}, left to the runtime)",
            )
        }
        val heard = StringBuffer()
        val generation = Generation(Kind.AUDIO, clock()) { heard.append(it) }
        val request = Request.Audio(wav, AudioTranscription.instruction(languageHint))
        val finishedInTime = try {
            startGeneration(generation, request)
            withTimeoutOrNull(TRANSCRIBE_TIMEOUT_MS) { generation.finished.await() } != null
        } catch (e: LlmGenerationException) {
            if (!e.transient && !closed.get()) noteAudioFailure()
            throw e
        } finally {
            // Caller cancelled, timed out, failed, or already finished: the last is a no-op.
            requestStop(generation)
        }
        if (!finishedInTime) {
            throw LlmGenerationException(
                "transcription did not finish in ${TRANSCRIBE_TIMEOUT_MS}ms",
                transient = true,
            )
        }
        if (!generation.endedCleanly) {
            // Pre-empted by a newer request, a trim or cancelCurrentGeneration(): half a
            // transcript must not be acted on as if it were the whole question.
            throw LlmGenerationException("transcription was cancelled", transient = true)
        }
        audioFailures.set(0)
        return AudioTranscription.cleanTranscript(heard.toString())
    }

    /**
     * Stops promising audio once it has shown not to work, so the next utterance goes to the
     * Android recogniser instead of failing the same way. One failure is enough when the model
     * file could not confirm it has an audio encoder.
     */
    private fun noteAudioFailure() {
        val failures = audioFailures.incrementAndGet()
        val limit = if (audioVerified) MAX_AUDIO_FAILURES else 1
        if (failures >= limit && audioReady) {
            audioReady = false
            logger.w(TAG, "audio.disabled failures=$failures")
        }
    }

    private fun requestStop(generation: Generation) {
        if (generation.finished.isCompleted) return
        launchOnOwner("stop") { stopNative(generation) }
    }

    private fun launchOnOwner(what: String, block: suspend () -> Unit) {
        if (closed.get()) return
        ownerScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                logger.w(TAG, "$what failed: ${describe(t)}", t)
            }
        }
    }

    private inline fun <T> quietly(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        null
    }

    private enum class Kind(val firstMarker: String, val emptyMarker: String) {
        TEXT("gen.first", "gen.empty"),
        AUDIO("audio.first", "audio.empty"),
    }

    private sealed interface Request {
        /** [preface]: sent on a clone of its prefilled base (A2); null for a plain prompt. */
        class Text(val prompt: String, val maxTokens: Int, val preface: String? = null) : Request
        class Audio(val wav: ByteArray, val instruction: String) : Request
    }

    /** What the model file reports; null means it could not be asked. */
    private class ModelTraits(
        val audio: Boolean?,
        val thinking: Boolean?,
        val maxContextTokens: Int?,
    ) {
        companion object {
            val UNKNOWN = ModelTraits(audio = null, thinking = null, maxContextTokens = null)
        }
    }

    /**
     * One request to the model: a call to [generateStream] or to [transcribe].
     *
     * @param emit receives each speakable fragment on LiteRT-LM's worker thread.
     */
    private class Generation(
        val kind: Kind,
        val startedAtMs: Long,
        val emit: (String) -> Unit,
    ) {
        /** True once a side-channel fragment was logged for this generation. */
        val sideLogged = java.util.concurrent.atomic.AtomicBoolean(false)

        /**
         * Completed by LiteRT-LM's terminal callback: normally when the answer is done or was
         * cancelled, exceptionally when generation failed.
         */
        val finished = CompletableDeferred<Unit>()

        /** Worker thread only. */
        val stripper = LlmMarkupStripper()

        /** Worker thread only: fragments the model has produced, the closest thing to tokens. */
        var fragments = 0

        /** Worker thread only: at least one speakable fragment has been emitted. */
        var spoke = false

        /** Worker thread only: the opening of the raw reply, kept for the `gen.empty` log line. */
        private val rawHead = StringBuilder()

        fun noteRaw(text: String) {
            val room = RAW_HEAD_CHARS - rawHead.length
            if (room > 0) rawHead.append(text, 0, minOf(room, text.length))
        }

        fun rawHead(): String = rawHead.toString().replace('\n', '⏎')

        /** Worker thread only: ms from the request to each of the first fragments. */
        val steps = ArrayList<Long>()

        /** True only when the model reached its own end. */
        @Volatile
        var endedCleanly = false

        /** Set on the owner thread once the request has been handed to LiteRT-LM. */
        @Volatile
        var conversation: Conversation? = null

        /** Owner thread only. True once cancelProcess() was called for this request. */
        var stopRequested = false
    }

    companion object {
        const val ENGINE_LABEL = "LiteRT-LM"

        /** Log tag of the `model.*`, `init.*`, `gen.*` and `audio.*` lines in docs/KRD.md. */
        const val TAG = "LiteRtLlmEngine"

        private const val OWNER_THREAD_NAME = "vaniguru-llm"
        private const val CLOSED_MESSAGE = "LiteRT-LM engine is closed"

        /** How long trim and close wait for a cancelled request before leaving it alone. */
        private const val STOP_TIMEOUT_MS = 2_000L

        /** How long a new request waits for the one before it to stop. */
        private const val PREEMPT_TIMEOUT_MS = 30_000L

        /** A 20 s clip takes a few seconds on the emulator; this is the "something hung" limit. */
        private const val TRANSCRIBE_TIMEOUT_MS = 60_000L

        private const val MAX_AUDIO_FAILURES = 2

        /** Prefilled bases kept at once (A2): NCERT-grounded, curated-grounded and general. */
        private const val MAX_BASES = 3

        /** How much of an unspeakable reply the `gen.empty` log line quotes. */
        private const val RAW_HEAD_CHARS = 160

        /** How many fragment arrival times the debug `gen.raw` line lists. */
        private const val STEP_LOG_FRAGMENTS = 12
        private const val EXPECTED_SAMPLE_RATE_HZ = 16_000
        private const val EXPECTED_BITS = 16

        // Low temperature: the model explains from the passages it is given, it should not
        // improvise.
        private const val TOP_K = 20
        private const val TOP_P = 0.9
        // Low temperature: a tutor should give the same correct answer every time (docs/KRD.md §11.5).
        private const val TEMPERATURE = 0.2

        private const val SEED_STRIDE = 7_919L
        private const val SEED_MASK = 0x3FFFFFFFL

        /** docs/KRD.md §4.1, plus the hardware names of current emulator images. */
        fun isEmulator(): Boolean {
            val fingerprint = Build.FINGERPRINT.orEmpty()
            val model = Build.MODEL.orEmpty()
            val hardware = Build.HARDWARE.orEmpty()
            return fingerprint.contains("generic") ||
                model.contains("Emulator") ||
                model.contains("sdk_gphone") ||
                hardware.contains("ranchu") ||
                hardware.contains("goldfish")
        }

        private fun describe(t: Throwable): String = "${t.javaClass.simpleName}: ${t.message}"

        /** The answer text only: a thought channel travels in `channels`, not in `contents`. */
        private fun Message.text(): String = contents.contents
            .filterIsInstance<Content.Text>()
            .joinToString(separator = "") { it.text }
    }
}

/**
 * How [LiteRtLlmEngine] fails a request. Carries no LiteRT type, only its cause.
 *
 * @param transient the model itself is fine and the next request can be expected to work (the
 *   previous one was slow to stop, or this one timed out); the caller should not give up on the
 *   engine because of it.
 */
class LlmGenerationException(
    message: String,
    cause: Throwable? = null,
    val transient: Boolean = false,
) : Exception(message, cause)
