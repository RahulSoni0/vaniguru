package com.vaniguru.app.engine.stt

import com.vaniguru.app.domain.AppLanguage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * CONTRACT FILE — owned by the foundation. Do not change signatures.
 * Pure Kotlin: no Android imports allowed in this file.
 */

enum class SttError {
    /** Recogniser heard nothing it could transcribe. */
    NO_SPEECH,

    /** More than 4000 ms of sub-threshold audio. */
    SILENCE_TIMEOUT,

    /** A result came back but its confidence was too low to trust. */
    LOW_CONFIDENCE,

    /** No offline recogniser on this device (typical on a stock emulator). */
    UNAVAILABLE,

    PERMISSION_DENIED,
    OTHER,
}

sealed interface SttEvent {
    /** Live partial transcript. */
    data class Partial(val text: String) : SttEvent

    /** Terminal: the final transcript. [confidence] is 0..1, or 1f when the engine gives none. */
    data class Final(val text: String, val confidence: Float) : SttEvent

    /** Terminal: listening ended without a usable transcript. */
    data class Error(val reason: SttError) : SttEvent
}

interface SttEngine {
    /** For logs, e.g. "AndroidOfflineStt" or "SherpaOnnx". */
    val engineLabel: String

    /** Live input level in dB (roughly 0..90) while listening; 0f otherwise. Updated ~every 50 ms. */
    val levelDb: StateFlow<Float>

    /**
     * Cold flow. Collecting starts capture; the flow completes right after exactly one terminal
     * event ([SttEvent.Final] or [SttEvent.Error]). Cancelling the collector stops capture and
     * releases the microphone. Must be safe to collect from the main dispatcher.
     */
    fun listen(language: AppLanguage): Flow<SttEvent>

    /** User released the mic: end capture and deliver the terminal event. No-op when idle. */
    fun stopListening()

    /**
     * Added 28 Nov 2026 (docs/VOICE_PLAN.md A6), additive: load what [language] needs (its ASR
     * model) now, off the critical path, so the first question does not pay for it. Fire and
     * forget; a no-op for engines with nothing to load.
     */
    fun prepare(language: AppLanguage) {}

    /**
     * Added 28 Nov 2026 (docs/VOICE_PLAN.md A3), additive: true while the answer being listened
     * for is a viva or lesson answer, where children pause to think, so the end-of-speech wait
     * is longer (1.2 s instead of 0.8 s).
     */
    fun setPatientEndpoint(patient: Boolean) {}

    /**
     * Added 28 Nov 2026 (docs/VOICE_PLAN.md A3), additive: the monotonic time (ms) at which the
     * last capture was ended by end-of-speech detection or by the user, 0 when unknown. The
     * orchestrator measures `turn.eos_to_audio` from it.
     */
    val lastEndpointAtMs: Long get() = 0L

    fun close()
}
