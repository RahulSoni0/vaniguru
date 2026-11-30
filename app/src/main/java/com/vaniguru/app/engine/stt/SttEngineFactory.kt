package com.vaniguru.app.engine.stt

import android.content.Context
import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.Languages
import com.vaniguru.app.engine.audio.AudioCaptureManager
import com.vaniguru.app.engine.llm.LlmEngine
import com.vaniguru.app.util.VgLogger
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch

/**
 * Builds the one [SttEngine] the app talks to (docs/KRD.md §4.2, §10.4).
 *
 * Which recogniser hears an utterance is decided when the utterance starts, not here, because
 * the answer changes while the app runs: the model's audio encoder only becomes available once
 * the model has loaded, and it is withdrawn again if the model is retired. See
 * [SelectingSttEngine] for the order. Creating the engine opens no microphone, binds no service
 * and reads nothing from disk.
 */
object SttEngineFactory {

    fun create(
        context: Context,
        audioCapture: AudioCaptureManager,
        llm: LlmEngine,
        logger: VgLogger,
    ): SttEngine {
        val appContext: Context = context.applicationContext ?: context
        val androidEngine = AndroidOfflineSttEngine(appContext, audioCapture, logger)
        return SelectingSttEngine(
            android = androidEngine,
            model = GemmaAudioSttEngine(audioCapture, llm, logger),
            modelHearsAudio = { llm.supportsAudio },
            sherpaUsable = { language -> SherpaModels(SherpaOnnxSttEngine.root(appContext)).supports(language) },
            createSherpa = { SherpaOnnxSttEngine.create(appContext, audioCapture, llm, logger) },
            logger = logger,
        )
    }
}

/**
 * One [SttEngine] in front of the three recognisers, choosing per [listen] call
 * (docs/KRD.md §10.4):
 *
 * 1. Sherpa-ONNX (Silero VAD + IndicConformer), when a model for the language is installed;
 * 2. otherwise the language model's audio encoder, when the model reports that it has one;
 * 3. otherwise the Android recogniser, which is also what version 1 always used.
 *
 * For the ten languages added in docs/REVAMP_SPEC.md §00.6 steps 2 and 3 swap: the Android
 * recogniser comes first, and an `UNAVAILABLE` from it falls through to the model's audio.
 *
 * [levelDb] follows whichever engine is listening, and [stopListening] goes to that engine.
 * A choice that cannot be evaluated (an unreadable folder, a hook that fails to construct)
 * counts as "no" and falls through to the next one; nothing here throws.
 *
 * @param sherpaUsable asked on every call, so side-loading the folder needs no restart.
 * @param createSherpa builds the hook the first time it is chosen.
 */
internal class SelectingSttEngine(
    private val android: SttEngine,
    private val model: SttEngine,
    private val modelHearsAudio: () -> Boolean,
    private val sherpaUsable: (AppLanguage) -> Boolean,
    private val createSherpa: () -> SttEngine,
    private val logger: VgLogger,
) : SttEngine {

    private val _levelDb = MutableStateFlow(0f)

    /** Guards everything below. */
    private val lock = Any()
    private var sherpa: SttEngine? = null
    private var active: SttEngine? = null

    /** Identifies the [listen] call that currently owns [active] and [levelDb]. */
    private var activeCall = 0L
    private var calls = 0L
    private var lastLabel: String? = null

    /** The engine that heard the latest utterance; the Android recogniser before the first one. */
    override val engineLabel: String
        get() = synchronized(lock) { lastLabel } ?: android.engineLabel

    override val levelDb: StateFlow<Float> = _levelDb.asStateFlow()

    override fun listen(language: AppLanguage): Flow<SttEvent> = channelFlow {
        val chosen = choose(language)
        val call = begin(chosen)
        val meter = launch {
            chosen.levelDb.collect { level -> publishLevel(call, level) }
        }
        var fellThrough = false
        try {
            chosen.listen(language).collect { event ->
                // docs/REVAMP_SPEC.md §00.6.2: a language the platform recogniser cannot do on this
                // phone falls through to the model's audio encoder for this utterance.
                if (chosen === android && event is SttEvent.Error && event.reason == SttError.UNAVAILABLE &&
                    Languages.prefersAndroidStt(language) && answers("model audio", modelHearsAudio)
                ) {
                    fellThrough = true
                } else {
                    send(event)
                }
            }
        } finally {
            meter.cancel()
            end(call)
        }
        if (fellThrough) {
            logger.d(TAG, "stt.fallthrough lang=${language.name} to=${model.engineLabel}")
            val again = begin(model)
            val modelMeter = launch { model.levelDb.collect { level -> publishLevel(again, level) } }
            try {
                model.listen(language).collect { event -> send(event) }
            } finally {
                modelMeter.cancel()
                end(again)
            }
        }
    }.buffer(Channel.UNLIMITED) // The terminal event must never be dropped by a slow collector.

    override fun stopListening() {
        synchronized(lock) { active }?.stopListening()
    }

    /** A6: only the Sherpa path has a model to load; the others load nothing ahead. */
    override fun prepare(language: AppLanguage) {
        sherpaIfUsable(language)?.prepare(language)
    }

    @Volatile private var patient = false

    override fun setPatientEndpoint(patient: Boolean) {
        this.patient = patient
        synchronized(lock) { listOfNotNull(sherpa, model) }.forEach { it.setPatientEndpoint(patient) }
    }

    override val lastEndpointAtMs: Long
        get() = synchronized(lock) { listOfNotNull(sherpa, model, android) }.maxOfOrNull { it.lastEndpointAtMs } ?: 0L

    override fun close() {
        val created = synchronized(lock) {
            active = null
            activeCall = 0L
            listOfNotNull(sherpa, model, android)
        }
        _levelDb.value = 0f
        for (engine in created) {
            try {
                engine.close()
            } catch (e: RuntimeException) {
                logger.w(TAG, "closing ${engine.engineLabel} failed", e)
            }
        }
    }

    /** The engine for an utterance that starts now. */
    private fun choose(language: AppLanguage): SttEngine {
        // The ten newer languages try the platform recogniser before Gemma audio, which is
        // untested on them and costs seconds per utterance on a phone (§00.6.2).
        val chosen = sherpaIfUsable(language) ?: when {
            Languages.prefersAndroidStt(language) -> android
            answers("model audio", modelHearsAudio) -> model
            else -> android
        }
        val label = chosen.engineLabel
        val changed = synchronized(lock) {
            val previous = lastLabel
            lastLabel = label
            previous != label
        }
        if (changed) logger.d(TAG, "stt.engine $label")
        return chosen
    }

    private fun sherpaIfUsable(language: AppLanguage): SttEngine? {
        if (!answers("the Sherpa model directory") { sherpaUsable(language) }) return null
        synchronized(lock) { sherpa }?.let { return it }
        val created = try {
            createSherpa()
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            logger.w(TAG, "could not create the Sherpa engine", e)
            return null
        }
        return synchronized(lock) { sherpa ?: created.also { sherpa = it } }.also { it.setPatientEndpoint(patient) }
    }

    private fun answers(what: String, question: () -> Boolean): Boolean = try {
        question()
    } catch (e: CancellationException) {
        throw e
    } catch (e: RuntimeException) {
        logger.w(TAG, "could not inspect $what", e)
        false
    }

    private fun begin(chosen: SttEngine): Long = synchronized(lock) {
        calls++
        activeCall = calls
        active = chosen
        calls
    }

    private fun publishLevel(call: Long, level: Float) {
        synchronized(lock) {
            if (activeCall == call) _levelDb.value = level
        }
    }

    private fun end(call: Long) {
        synchronized(lock) {
            if (activeCall == call) {
                activeCall = 0L
                active = null
                _levelDb.value = 0f
            }
        }
    }

    private companion object {
        const val TAG = "SttEngineFactory"
    }
}
