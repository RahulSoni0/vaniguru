package com.vaniguru.app.engine.tts

import com.vaniguru.app.domain.AppLanguage
import kotlinx.coroutines.flow.StateFlow

/**
 * CONTRACT FILE — owned by the foundation. Do not change signatures.
 * Pure Kotlin: no Android imports allowed in this file.
 */
interface TtsEngine {
    /** True from the moment something is queued until the last queued sentence finishes. */
    val isSpeaking: StateFlow<Boolean>

    /**
     * Bind the platform engine and pick a voice. Must never throw. If no TTS engine exists the
     * implementation returns failure and switches to silent mode: every other method keeps
     * working and [awaitIdle] still suspends for a duration proportional to the queued text, so
     * the voice state machine behaves the same with or without audio.
     */
    suspend fun initialize(): Result<Unit>

    /** Try [AppLanguage.ttsTags] in order; keep the first the engine supports. */
    fun setLanguage(language: AppLanguage)

    /** 1.0f normal, 0.85f for Dheere Bolo. Applies to sentences queued after the call. */
    fun setSpeed(rate: Float)

    /** Split [text] into sentences and queue them all (QUEUE_ADD). */
    fun speak(text: String)

    /**
     * Streaming input: buffer [token] and queue each sentence the moment a boundary
     * (. ? ! ।) arrives, so audio starts on the first sentence.
     */
    fun appendToken(token: String)

    /** Queue whatever is left in the streaming buffer. */
    fun flush()

    /** Suspend until everything queued has been spoken, or [stop] is called. Cancellable. */
    suspend fun awaitIdle()

    /**
     * Barge-in: synchronously stop playback, clear the sentence queue and the streaming buffer,
     * and release anyone suspended in [awaitIdle]. Must return in well under 100 ms.
     */
    fun stop()

    /** Short earcon played when listening starts. Must not block. */
    fun playListenChime()

    fun close()
}
