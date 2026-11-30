package com.vaniguru.app.engine.llm

import kotlinx.coroutines.flow.Flow

/**
 * CONTRACT FILE — owned by the foundation. Do not change signatures.
 * Pure Kotlin: no Android or LiteRT imports allowed in this file, so another runtime
 * (for example Sarvam-2B over llama.cpp JNI) can be swapped in behind the same interface.
 */
interface LlmEngine {
    /** "LiteRT-LM" or "Offline RAG". Only reliable after [initialize] returns. */
    val engineLabel: String

    /**
     * True when a real language model is generating text, false for the offline fallback that
     * only speaks the grounded block. Only reliable after [initialize] returns, and it can turn
     * false later if the model is retired after a failure.
     */
    val isGenerative: Boolean get() = false

    /** True when [transcribe] can work: a generative model with an audio encoder is loaded. */
    val supportsAudio: Boolean get() = false

    /**
     * Added 28 Nov 2026 (PM ruling V-1), additive: the model generates fast enough for long text
     * (a GPU backend). False for a CPU-only model, where a lesson part reads the book's sentences
     * instead of being generated. Defaults to [isGenerative].
     */
    val acceleratedGeneration: Boolean get() = isGenerative

    suspend fun initialize(): Result<Unit>

    /**
     * Cold flow of text fragments (tokens or words, including their own leading/trailing spaces
     * so that concatenating every emission yields the full response).
     * Cancelling the collector must stop generation promptly.
     *
     * Every call is independent: the prompt is self-contained and the engine must not carry
     * conversation history from one call into the next (docs/KRD.md §10.1).
     */
    fun generateStream(prompt: String, maxTokens: Int = 128): Flow<String>

    /**
     * Added 28 Nov 2026 (docs/VOICE_PLAN.md A2), additive: the same request with its fixed
     * instruction ([preface]) apart from the per-request part ([turn]). `preface + "\n" + turn`
     * is exactly the prompt [generateStream] would get. An engine that can keep the preface
     * prefilled (LiteRT-LM: a base conversation cloned per request) reads only [turn] per call;
     * every other engine gets the joined prompt. Still stateless: no turn reaches the next.
     */
    fun generateStream(preface: String, turn: String, maxTokens: Int): Flow<String> =
        generateStream(LlmPromptProtocol.join(preface, turn), maxTokens)

    /**
     * Added 28 Nov 2026 (docs/VOICE_PLAN.md A2), additive: prefill [preface] now, off the
     * critical path, so the next [generateStream] with it starts with the preface already read.
     * Fire and forget; a no-op for engines without prefix reuse.
     */
    fun warmPreface(preface: String) {}

    /**
     * Speech to text with the model's own audio encoder.
     *
     * @param wav a complete WAV file: 16 kHz, mono, 16-bit PCM.
     * @param languageHint plain language name for the instruction, e.g. "Hindi or Hinglish".
     * @return the transcript in the speaker's own words and script conventions (Hinglish stays
     *   in Roman letters), with no commentary; failure when audio is unsupported or the model
     *   errors. Never throws except for cancellation.
     */
    suspend fun transcribe(wav: ByteArray, languageHint: String): Result<String> =
        Result.failure(UnsupportedOperationException("This engine has no audio input"))

    fun cancelCurrentGeneration()

    /** Drop caches and conversation history. Must not close the engine. */
    fun onTrimMemory()

    fun close()
}

/**
 * How domain/PromptBuilder and the engines agree on prompt structure.
 *
 * - The **grounded** block is short, speakable, trusted text. OfflineRagFallbackEngine speaks it
 *   verbatim, word by word; a real model treats it as the preferred wording to rephrase.
 *   A prompt with no grounded block makes the fallback speak the out-of-syllabus line.
 * - The **context** block holds retrieved NCERT passages. Only a real model reads it; the
 *   fallback ignores it. It can be long and is never spoken verbatim.
 */
object LlmPromptProtocol {
    const val GROUNDED_OPEN = "<grounded>"
    const val GROUNDED_CLOSE = "</grounded>"
    const val CONTEXT_OPEN = "<context>"
    const val CONTEXT_CLOSE = "</context>"

    /** The single prompt a preface/turn pair stands for ([LlmEngine.generateStream]). */
    fun join(preface: String, turn: String): String = when {
        preface.isEmpty() -> turn
        turn.isEmpty() -> preface
        else -> "$preface\n$turn"
    }

    fun wrapGrounded(text: String): String = "$GROUNDED_OPEN\n${text.trim()}\n$GROUNDED_CLOSE"

    fun wrapContext(text: String): String = "$CONTEXT_OPEN\n${text.trim()}\n$CONTEXT_CLOSE"

    /** The grounded block of [prompt], trimmed, or null when the prompt has none. */
    fun extractGrounded(prompt: String): String? = extract(prompt, GROUNDED_OPEN, GROUNDED_CLOSE)

    /** The context block of [prompt], trimmed, or null when the prompt has none. */
    fun extractContext(prompt: String): String? = extract(prompt, CONTEXT_OPEN, CONTEXT_CLOSE)

    /** Text that will sit outside the blocks must never look like one of the tags. */
    fun sanitize(text: String): String = text.replace('<', ' ').replace('>', ' ')

    private fun extract(prompt: String, open: String, close: String): String? {
        val start = prompt.indexOf(open)
        if (start < 0) return null
        val from = start + open.length
        val end = prompt.indexOf(close, from)
        if (end < 0) return null
        return prompt.substring(from, end).trim().ifEmpty { null }
    }
}
