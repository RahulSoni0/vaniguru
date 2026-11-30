package com.vaniguru.app.engine.tts

import com.vaniguru.app.domain.AppLanguage
import kotlinx.coroutines.flow.StateFlow

/**
 * Text-only output ("Sirf Text", docs/REVAMP_SPEC.md §5.7, R10) as a decorator, so the
 * [TtsEngine] contract stays unchanged. Pure Kotlin.
 *
 * While [muted], [speak] and [appendToken] are dropped and [awaitIdle] returns at once, so the
 * voice state machine still settles exactly as it does with audio. [speakNextOnce] lets one
 * [speak] call through while muted: "Dobara" sets it before `repeatLast()`.
 *
 * Unmuted, every call goes straight to the delegate. Progress is forwarded when the delegate
 * reports it ([TtsProgress]).
 */
class SwitchableTtsEngine(private val delegate: TtsEngine) : TtsEngine, TtsProgress {

    private val progress: TtsProgress = delegate as? TtsProgress ?: NoTtsProgress

    @Volatile
    private var speakOnce = false

    /** Text-only mode. Turning it on silences whatever is playing. */
    @Volatile
    var muted: Boolean = false
        set(value) {
            val silence = value && !field
            field = value
            if (silence) delegate.stop()
        }

    /** The next [speak] call is spoken even while [muted]. */
    fun speakNextOnce() {
        speakOnce = true
    }

    override val isSpeaking: StateFlow<Boolean> get() = delegate.isSpeaking

    override val spokenChunk get() = progress.spokenChunk

    override fun hasVoice(language: AppLanguage): Boolean = progress.hasVoice(language)

    override suspend fun initialize(): Result<Unit> = delegate.initialize()

    override fun setLanguage(language: AppLanguage) = delegate.setLanguage(language)

    override fun setSpeed(rate: Float) = delegate.setSpeed(rate)

    override fun speak(text: String) {
        if (!muted) {
            delegate.speak(text)
        } else if (speakOnce) {
            speakOnce = false
            delegate.speak(text)
        }
    }

    override fun appendToken(token: String) {
        if (!muted) delegate.appendToken(token)
    }

    override fun flush() {
        if (!muted) delegate.flush()
    }

    override suspend fun awaitIdle() {
        // Muted, nothing reaches the delegate except a one-off replay, which is waited for.
        if (muted && !delegate.isSpeaking.value) return
        delegate.awaitIdle()
    }

    override fun stop() = delegate.stop()

    override fun playListenChime() = delegate.playListenChime()

    override fun close() = delegate.close()
}
