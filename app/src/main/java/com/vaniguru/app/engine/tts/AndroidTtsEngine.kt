package com.vaniguru.app.engine.tts

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.util.VgLogger
import com.vaniguru.app.util.smoke
import java.util.Locale
import java.util.MissingResourceException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

/**
 * [TtsEngine] on the platform [TextToSpeech] service (docs/KRD.md §4.3).
 *
 * Text is cut into sentences by [SentenceChunker] and queued with `QUEUE_ADD`, one utterance per
 * sentence, so audio starts on the first sentence of a streamed answer and [stop] can cut in
 * between any two of them.
 *
 * **Silent mode.** While no platform engine is bound (before [initialize] finishes, or for good
 * when none answers within 5 s) every sentence is "played" by a timer instead, about 55 ms per
 * character scaled by the speed. [isSpeaking] and [awaitIdle] behave the same either way.
 *
 * **Threading.** Tokens arrive from a coroutine, progress callbacks on a binder thread, [stop]
 * from the main thread. Two locks, always taken in this order:
 *  - [engineLock] serialises chunking and every call into [TextToSpeech], so utterances reach the
 *    engine in text order and nothing queued before a [stop] can be spoken after it;
 *  - [stateLock] guards the pending-utterance bookkeeping and is the only lock a progress
 *    callback takes.
 *
 * Observers are never notified while a lock is held: on `Dispatchers.Main.immediate` a collector
 * of [isSpeaking] or a caller of [awaitIdle] may resume inline, inside the notifying call.
 */
class AndroidTtsEngine(
    context: Context,
    private val logger: VgLogger,
) : TtsEngine, TtsProgress {

    private val appContext: Context = context.applicationContext ?: context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val closed = AtomicBoolean(false)
    private val utteranceCounter = AtomicLong()

    private val _isSpeaking = MutableStateFlow(false)
    override val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val _spokenChunk = MutableStateFlow<SpokenChunk?>(null)

    /** Set when the engine starts an utterance (TtsProgress, docs/REVAMP_SPEC.md §7.1). */
    override val spokenChunk: StateFlow<SpokenChunk?> = _spokenChunk.asStateFlow()

    // ---- guarded by engineLock -------------------------------------------------------------
    private val engineLock = Any()
    private val chunker = SentenceChunker(
        (TextToSpeech.getMaxSpeechInputLength() - 1).coerceIn(
            SentenceChunker.MIN_CHUNK_LENGTH,
            SentenceChunker.DEFAULT_MAX_CHUNK_LENGTH,
        ),
    )

    /** Null means silent mode. */
    private var tts: TextToSpeech? = null
    private var language = AppLanguage.HINGLISH
    private var rate = NORMAL_RATE

    // ---- guarded by stateLock --------------------------------------------------------------
    private val stateLock = Any()

    /** Utterance id → how long it may go without a progress callback before it counts as lost. */
    private val pending = LinkedHashMap<String, Long>()

    /** Utterance id → its chunk, for [spokenChunk]. Same lifetime as [pending]. */
    private val chunks = HashMap<String, SpokenChunk>()

    /** Index the next queued chunk gets; restarts with every new batch (response). */
    private var nextChunkIndex = 0

    /** Set by [resetLocked]; [publishState] then clears [spokenChunk] outside the locks. */
    private var chunkCleared = false
    private val silentQueue = ArrayDeque<SilentUtterance>()
    private var silentJob: Job? = null

    /** Non-null exactly while [pending] is non-empty. Completes true when drained, false when stopped. */
    private var idleSignal: CompletableDeferred<Boolean>? = null
    private val releasedSignals = ArrayList<ReleasedSignal>()
    private var lastProgressAtMs = 0L

    // ---- initialisation and chime ----------------------------------------------------------
    private val initMutex = Mutex()
    private var initResult: Result<Unit>? = null

    private val chimeLock = Any()
    private var toneGenerator: ToneGenerator? = null

    private val progressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            noteProgress(utteranceId)
            noteChunkStarted(utteranceId)
        }

        override fun onDone(utteranceId: String?) {
            finishUtterance(utteranceId)
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            logger.w(TAG, "tts.error id=$utteranceId")
            finishUtterance(utteranceId)
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            logger.w(TAG, "tts.error id=$utteranceId code=$errorCode")
            finishUtterance(utteranceId)
        }

        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            finishUtterance(utteranceId)
        }
    }

    // ---- TtsEngine -------------------------------------------------------------------------

    override suspend fun initialize(): Result<Unit> = initMutex.withLock {
        initResult ?: bindEngine().also { initResult = it }
    }

    override fun setLanguage(language: AppLanguage) {
        synchronized(engineLock) {
            this.language = language
            val engine = tts ?: return
            logger.d(TAG, "tts.language locale=${applyLanguage(engine, language)}")
        }
    }

    /**
     * True only for an installed, offline voice (docs/REVAMP_SPEC.md §00.6.2): the engine reports
     * the first tag as available **and** a voice for that locale exists that needs no network and
     * is not marked "not installed". Availability alone can say yes for a voice that is only
     * downloadable. The first tag only (§3.2 L): a fallback voice would misread the script.
     */
    override fun hasVoice(language: AppLanguage): Boolean = synchronized(engineLock) {
        val engine = tts ?: return false
        try {
            val locale = Locale.forLanguageTag(language.ttsTags.first())
            if (engine.isLanguageAvailable(locale) < TextToSpeech.LANG_AVAILABLE) return false
            // An engine that does not describe its voices gets the benefit of the doubt.
            val voices = engine.voices ?: return true
            voices.any { speaks(it, locale) && isUsableOffline(it) }
        } catch (e: RuntimeException) {
            logger.w(TAG, "isLanguageAvailable failed", e)
            false
        }
    }

    override fun setSpeed(rate: Float) {
        val safeRate = if (rate.isNaN()) NORMAL_RATE else rate.coerceIn(MIN_RATE, MAX_RATE)
        synchronized(engineLock) {
            this.rate = safeRate
            // Read by the engine on each speak() call, so already queued sentences keep their rate.
            tts?.setSpeechRate(safeRate)
        }
    }

    /** Anything still in the streaming buffer is queued first, so speech keeps its text order. */
    override fun speak(text: String) {
        synchronized(engineLock) {
            enqueueLocked(chunker.flush() + chunker.append(text) + chunker.flush())
        }
        publishState()
    }

    override fun appendToken(token: String) {
        synchronized(engineLock) {
            enqueueLocked(chunker.append(token))
        }
        publishState()
    }

    override fun flush() {
        synchronized(engineLock) {
            enqueueLocked(chunker.flush())
        }
        publishState()
    }

    /**
     * Returns at once when nothing is queued. A waiter released by [stop] resumes on its next
     * dispatch rather than inside the [stop] call, so a caller that cancels the turn right after
     * stopping cancels the waiter before it can run on.
     *
     * If the platform engine stops reporting progress for far longer than the queued text could
     * take (service died mid-utterance), the batch is abandoned so the caller never hangs.
     */
    override suspend fun awaitIdle() {
        while (true) {
            val (signal, budgetMs) = synchronized(stateLock) {
                val current = idleSignal ?: return
                current to stallBudgetLocked()
            }
            when (withTimeoutOrNull(budgetMs) { signal.await() }) {
                true -> return
                false -> {
                    yield()
                    return
                }
                null -> if (isOverAfterTimeout(signal)) return
            }
        }
    }

    override fun stop() {
        synchronized(engineLock) {
            chunker.clear()
            // Forget the batch before telling the engine, so its onStop callbacks are no-ops.
            synchronized(stateLock) { resetLocked() }
            stopEngineLocked()
        }
        publishState()
        logger.d(TAG, "tts.stop")
    }

    override fun playListenChime() {
        if (closed.get()) return
        // ToneGenerator creation opens an audio track; keep that off the caller's thread.
        scope.launch { playChime() }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(engineLock) {
            chunker.clear()
            synchronized(stateLock) { resetLocked() }
            tts?.let { shutdownQuietly(it) }
            tts = null
        }
        publishState()
        synchronized(chimeLock) {
            try {
                toneGenerator?.release()
            } catch (e: RuntimeException) {
                logger.w(TAG, "chime release failed", e)
            }
            toneGenerator = null
        }
        scope.cancel()
    }

    // ---- initialisation --------------------------------------------------------------------

    /** True when [pkg] provides a TextToSpeech service (needs the TTS_SERVICE <queries> entry). */
    private fun hasEngine(pkg: String): Boolean = try {
        appContext.packageManager
            .queryIntentServices(android.content.Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE).setPackage(pkg), 0)
            .isNotEmpty()
    } catch (e: RuntimeException) {
        false
    }

    private suspend fun bindEngine(): Result<Unit> {
        if (closed.get()) return Result.failure(IllegalStateException("TTS engine is closed"))
        // An earlier attempt may have bound the engine and then been cancelled before recording it.
        val alreadyBound = synchronized(engineLock) { tts != null }
        if (alreadyBound) return Result.success(Unit)

        val initStatus = CompletableDeferred<Int>()
        val engine = try {
            // On failure the listener can fire before the constructor returns.
            val listener = TextToSpeech.OnInitListener { status -> initStatus.complete(status) }
            // Prefer Google's engine when it is installed: it has offline Hindi, Tamil and Indian
            // English voices, and phones often default to the maker's engine instead (Samsung's on
            // a Galaxy S9+), which sounds different and may lack those languages.
            val preferred = PREFERRED_ENGINE.takeIf { hasEngine(it) }
            logger.d(TAG, "tts.engine ${preferred ?: "system-default"}")
            if (preferred != null) TextToSpeech(appContext, listener, preferred) else TextToSpeech(appContext, listener)
        } catch (e: RuntimeException) {
            return silentMode("TextToSpeech could not be created", e)
        }
        val status = try {
            withTimeoutOrNull(INIT_TIMEOUT_MS) { initStatus.await() }
        } catch (e: CancellationException) {
            shutdownQuietly(engine)
            throw e
        }
        if (status != TextToSpeech.SUCCESS) {
            shutdownQuietly(engine)
            return silentMode(
                if (status == null) {
                    "no TTS engine bound within $INIT_TIMEOUT_MS ms"
                } else {
                    "TTS engine failed to initialise, status=$status"
                },
            )
        }
        // Voice selection is several binder round trips; keep them off the main thread.
        return withContext(Dispatchers.Default) { adoptEngine(engine) }
    }

    private fun adoptEngine(engine: TextToSpeech): Result<Unit> {
        val localeTag = synchronized(engineLock) {
            if (closed.get()) return@synchronized null
            try {
                engine.setOnUtteranceProgressListener(progressListener)
                engine.setSpeechRate(rate)
                applyLanguage(engine, language).also { tts = engine }
            } catch (e: RuntimeException) {
                logger.w(TAG, "TTS engine rejected its configuration", e)
                null
            }
        }
        if (localeTag == null) {
            shutdownQuietly(engine)
            return silentMode("TTS engine is unusable")
        }
        logger.d(TAG, "tts.ready locale=$localeTag silent=false")
        return Result.success(Unit)
    }

    private fun silentMode(reason: String, cause: Throwable? = null): Result<Unit> {
        logger.w(TAG, "$reason; speech will be simulated silently", cause)
        logger.d(TAG, "tts.ready locale=none silent=true")
        return Result.failure(IllegalStateException(reason, cause))
    }

    // ---- language --------------------------------------------------------------------------

    /**
     * Walks [AppLanguage.ttsTags] and finally [Locale.US], keeping the first locale the engine
     * accepts. Voices that are not downloaded or need the network are skipped on the first pass:
     * this app runs in airplane mode, where such a voice would fail on every sentence.
     * Caller holds [engineLock]. Returns the tag now active.
     */
    private fun applyLanguage(engine: TextToSpeech, language: AppLanguage): String {
        // The ten newer languages get no fallback voice at all (§00.6.2): an English or Hindi
        // voice cannot read Bengali or Tamil script, and text-only mode covers the gap.
        val fallback = if (com.vaniguru.app.domain.Languages.prefersAndroidStt(language)) emptyList() else listOf(Locale.US)
        val chain = (language.ttsTags.map { Locale.forLanguageTag(it) } + fallback).distinct()
        val chosen = chain.firstOrNull { selectLocale(engine, it, requireOfflineVoice = true) }
            ?: chain.firstOrNull { selectLocale(engine, it, requireOfflineVoice = false) }
        if (chosen == null) {
            logger.w(TAG, "no TTS voice for ${chain.map { it.toLanguageTag() }}; keeping the engine default")
            return DEFAULT_VOICE_LABEL
        }
        return chosen.toLanguageTag()
    }

    private fun selectLocale(engine: TextToSpeech, locale: Locale, requireOfflineVoice: Boolean): Boolean =
        try {
            when (engine.setLanguage(locale)) {
                TextToSpeech.LANG_MISSING_DATA, TextToSpeech.LANG_NOT_SUPPORTED -> false
                else -> !requireOfflineVoice || ensureOfflineVoice(engine, locale)
            }
        } catch (e: RuntimeException) {
            logger.w(TAG, "setLanguage(${locale.toLanguageTag()}) failed", e)
            false
        }

    /** True when the voice now selected for [locale] works offline, switching voices if it must. */
    private fun ensureOfflineVoice(engine: TextToSpeech, locale: Locale): Boolean {
        // An engine that does not describe its voices gets the benefit of the doubt.
        val current: Voice = engine.voice ?: return true
        if (isUsableOffline(current)) return true
        val candidates = engine.voices.orEmpty().filter { speaks(it, locale) }
        val replacement = candidates
            .filter { isUsableOffline(it) }
            .maxByOrNull { it.quality }
        if (replacement == null) {
            logger.d(
                TAG,
                "tts.no_offline_voice locale=${locale.toLanguageTag()} candidates=" +
                    candidates.joinToString { "${it.name}(net=${it.isNetworkConnectionRequired},f=${it.features})" },
            )
            return false
        }
        return engine.setVoice(replacement) == TextToSpeech.SUCCESS
    }

    private fun isUsableOffline(voice: Voice): Boolean {
        val features: Set<String>? = voice.features
        return !voice.isNetworkConnectionRequired &&
            features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true
    }

    private fun speaks(voice: Voice, target: Locale): Boolean {
        val voiceLocale: Locale = voice.locale ?: return false
        return iso3Language(voiceLocale) == iso3Language(target) &&
            (target.country.isEmpty() || iso3Country(voiceLocale) == iso3Country(target))
    }

    private fun iso3Language(locale: Locale): String =
        try {
            locale.getISO3Language()
        } catch (e: MissingResourceException) {
            locale.language
        }

    private fun iso3Country(locale: Locale): String =
        try {
            locale.getISO3Country()
        } catch (e: MissingResourceException) {
            locale.country
        }

    // ---- queueing --------------------------------------------------------------------------

    /** Hands [sentences] to the engine, or to the silent timer, in order. Caller holds [engineLock]. */
    private fun enqueueLocked(sentences: List<String>) {
        if (sentences.isEmpty() || closed.get()) return
        val engine = tts
        val currentRate = rate
        for (sentence in sentences) {
            val id = UTTERANCE_PREFIX + utteranceCounter.incrementAndGet()
            val spokenMs = (sentence.length * SILENT_MS_PER_CHAR / currentRate).roundToLong()
            // Registered before the engine sees it: its callbacks can beat speak() returning.
            synchronized(stateLock) {
                if (idleSignal == null) {
                    idleSignal = CompletableDeferred()
                    nextChunkIndex = 0
                }
                chunks[id] = SpokenChunk(nextChunkIndex++, sentence)
                pending[id] = STALL_GRACE_MS + spokenMs * STALL_FACTOR
                lastProgressAtMs = SystemClock.elapsedRealtime()
                if (engine == null) simulateLocked(id, spokenMs)
            }
            logger.d(TAG, "tts.enqueue chars=${sentence.length} rate=$currentRate")
            if (engine != null && !speakOnEngine(engine, sentence, id)) {
                // The engine dropped out; keep the timing so the voice flow carries on unchanged.
                synchronized(stateLock) {
                    if (id in pending) simulateLocked(id, spokenMs)
                }
            }
        }
    }

    private fun speakOnEngine(engine: TextToSpeech, sentence: String, id: String): Boolean {
        val queued = try {
            engine.speak(sentence, TextToSpeech.QUEUE_ADD, null, id) == TextToSpeech.SUCCESS
        } catch (e: RuntimeException) {
            logger.w(TAG, "tts.speak threw for id=$id", e)
            return false
        }
        if (!queued) logger.w(TAG, "tts.speak rejected id=$id")
        return queued
    }

    /** Caller holds [stateLock]. */
    private fun simulateLocked(id: String, durationMs: Long) {
        silentQueue.addLast(SilentUtterance(id, durationMs))
        if (silentJob == null) silentJob = scope.launch { playSilently() }
    }

    /** Plays the silent queue back one utterance at a time, like the real engine would. */
    private suspend fun playSilently() {
        val self = currentCoroutineContext().job
        while (true) {
            val next = synchronized(stateLock) {
                // stop() cancelled this worker; a newer one may already own the queue.
                if (silentJob !== self) return
                val head = silentQueue.removeFirstOrNull()
                if (head == null) silentJob = null
                head
            } ?: return
            noteChunkStarted(next.id)
            delay(next.durationMs)
            finishUtterance(next.id)
        }
    }

    // ---- pending-utterance bookkeeping -----------------------------------------------------

    /** An utterance started playing: publish it as the chunk being spoken. */
    private fun noteChunkStarted(id: String?) {
        if (id == null) return
        val chunk = synchronized(stateLock) { chunks[id]?.takeIf { id in pending } } ?: return
        _spokenChunk.value = chunk
        logger.smoke("tts.chunk index=${chunk.index}")
    }

    private fun noteProgress(id: String?) {
        synchronized(stateLock) {
            if (id != null && id in pending) lastProgressAtMs = SystemClock.elapsedRealtime()
        }
    }

    /** Called for onDone, onError and onStop alike: each of them ends the utterance. */
    private fun finishUtterance(id: String?) {
        if (id == null) return
        val wasPending = synchronized(stateLock) {
            // Ids are never reused, so a late callback from a stopped batch finds nothing here.
            val removed = pending.remove(id) != null
            chunks.remove(id)
            if (removed) {
                lastProgressAtMs = SystemClock.elapsedRealtime()
                if (pending.isEmpty()) releaseWaitersLocked(drained = true)
            }
            removed
        }
        if (wasPending) publishState()
    }

    /** Drops everything queued. Caller holds [stateLock] and publishes afterwards. */
    private fun resetLocked() {
        pending.clear()
        chunks.clear()
        chunkCleared = true
        silentQueue.clear()
        silentJob?.cancel()
        silentJob = null
        releaseWaitersLocked(drained = false)
    }

    /** Caller holds [stateLock]. The signal itself is completed later, by [publishState]. */
    private fun releaseWaitersLocked(drained: Boolean) {
        val signal = idleSignal ?: return
        idleSignal = null
        releasedSignals.add(ReleasedSignal(signal, drained))
    }

    /**
     * Brings [isSpeaking] and the [awaitIdle] waiters in line with the bookkeeping. Must be
     * called with no lock held, after every change to [pending].
     */
    private fun publishState() {
        // Several threads publish concurrently; re-check so the last write always matches reality.
        do {
            val speaking = synchronized(stateLock) { pending.isNotEmpty() }
            _isSpeaking.value = speaking
        } while (speaking != synchronized(stateLock) { pending.isNotEmpty() })

        val clearChunk = synchronized(stateLock) { chunkCleared.also { chunkCleared = false } }
        if (clearChunk) _spokenChunk.value = null

        val released = synchronized(stateLock) {
            releasedSignals.toList().also { releasedSignals.clear() }
        }
        for (entry in released) entry.signal.complete(entry.drained)
    }

    /** Milliseconds the current batch may still go without progress. Caller holds [stateLock]. */
    private fun stallBudgetLocked(): Long =
        lastProgressAtMs + (pending.values.maxOrNull() ?: 0L) - SystemClock.elapsedRealtime()

    /**
     * A wait on [signal] outlived its stall budget. Returns true when that batch is over, either
     * because it ended while the timeout fired or because it is abandoned here.
     */
    private fun isOverAfterTimeout(signal: CompletableDeferred<Boolean>): Boolean {
        val dropped = synchronized(engineLock) {
            val count = synchronized(stateLock) {
                if (idleSignal !== signal) return true
                // A callback arrived in the meantime: the engine is alive, keep waiting.
                if (stallBudgetLocked() > 0) return false
                pending.size.also { resetLocked() }
            }
            stopEngineLocked()
            count
        }
        logger.w(TAG, "tts.stalled dropped=$dropped")
        publishState()
        return true
    }

    /** Caller holds [engineLock]. */
    private fun stopEngineLocked() {
        try {
            tts?.stop()
        } catch (e: RuntimeException) {
            logger.w(TAG, "TextToSpeech.stop failed", e)
        }
    }

    private fun shutdownQuietly(engine: TextToSpeech) {
        try {
            engine.stop()
            engine.shutdown()
        } catch (e: RuntimeException) {
            logger.w(TAG, "TextToSpeech.shutdown failed", e)
        }
    }

    // ---- chime -----------------------------------------------------------------------------

    private fun playChime() {
        synchronized(chimeLock) {
            if (closed.get()) return
            try {
                val generator = toneGenerator
                    ?: ToneGenerator(AudioManager.STREAM_MUSIC, CHIME_VOLUME).also { toneGenerator = it }
                generator.startTone(ToneGenerator.TONE_PROP_BEEP, CHIME_DURATION_MS)
            } catch (e: RuntimeException) {
                // ToneGenerator throws "Init failed" when no audio track is free. An earcon is optional.
                logger.w(TAG, "listen chime unavailable", e)
            }
        }
    }

    private class SilentUtterance(val id: String, val durationMs: Long)

    private class ReleasedSignal(val signal: CompletableDeferred<Boolean>, val drained: Boolean)

    private companion object {
        /** Google Speech Services: the engine with offline hi-IN, ta-IN and en-IN voices. */
        private const val PREFERRED_ENGINE = "com.google.android.tts"

        const val TAG = "AndroidTtsEngine"
        const val UTTERANCE_PREFIX = "vg-"
        const val DEFAULT_VOICE_LABEL = "default"

        const val INIT_TIMEOUT_MS = 5_000L

        const val NORMAL_RATE = 1.0f
        const val MIN_RATE = 0.5f
        const val MAX_RATE = 2.0f

        /** Simulated speaking time per character at 1.0x. */
        const val SILENT_MS_PER_CHAR = 55f

        /** A sentence may take this long plus [STALL_FACTOR] times its nominal duration between callbacks. */
        const val STALL_GRACE_MS = 15_000L
        const val STALL_FACTOR = 3L

        const val CHIME_VOLUME = 70
        const val CHIME_DURATION_MS = 120
    }
}
