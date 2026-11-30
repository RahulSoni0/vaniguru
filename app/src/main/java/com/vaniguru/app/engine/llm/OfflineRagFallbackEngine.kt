package com.vaniguru.app.engine.llm

import com.vaniguru.app.domain.TextShaping
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * The engine a fresh install runs on: no model file, no native code, no Android classes.
 *
 * It "generates" by speaking the curated NCERT text that domain/PromptBuilder placed in the
 * `<grounded>` block of the prompt, one word at a time, so subtitles grow, sentence-chunked TTS
 * starts on the first sentence and barge-in has something to interrupt.
 *
 * `maxTokens` is deliberately not applied: the grounded block is curated text that must be spoken
 * in full (docs/KRD.md R5), and the 128-token budget exists for generated text only.
 *
 * It is not a language model (docs/KRD.md §10.1): [isGenerative] and [supportsAudio] are false,
 * and [transcribe] fails. Only short text is read out word for word: the grounded block, or,
 * when a prompt has none (an NCERT-only answer since docs/REVAMP_SPEC.md §00.9 F-b), the
 * opening sentences of the first passage of the `<context>` block, which is the same text the
 * grounded block used to repeat.
 *
 * @param wordDelayMs pause between two words. Injected so tests can assert on virtual time.
 */
class OfflineRagFallbackEngine(
    private val wordDelayMs: Long = DEFAULT_WORD_DELAY_MS,
) : LlmEngine {

    /** Bumped by [cancelCurrentGeneration]; a stream stops when it no longer matches its own. */
    private val cancelEpoch = AtomicInteger(0)
    private val closed = AtomicBoolean(false)

    override val engineLabel: String = ENGINE_LABEL

    /** The orchestrator keeps to its version 1 behaviour while this is the active engine. */
    override val isGenerative: Boolean = false

    override val supportsAudio: Boolean = false

    override suspend fun initialize(): Result<Unit> = Result.success(Unit)

    override suspend fun transcribe(wav: ByteArray, languageHint: String): Result<String> =
        Result.failure(UnsupportedOperationException("$ENGINE_LABEL has no audio input"))

    override fun generateStream(prompt: String, maxTokens: Int): Flow<String> = flow {
        val epoch = cancelEpoch.get()
        val text = LlmPromptProtocol.extractGrounded(prompt) ?: contextOpening(prompt) ?: OUT_OF_SYLLABUS_LINE
        val words = text.split(WHITESPACE).filter { it.isNotEmpty() }
        for ((index, word) in words.withIndex()) {
            if (index > 0) delay(wordDelayMs)
            if (closed.get() || cancelEpoch.get() != epoch) return@flow
            emit("$word ")
        }
    }

    /** The opening of the first context passage, without its "Passage 1 (…): " label. */
    private fun contextOpening(prompt: String): String? {
        val context = LlmPromptProtocol.extractContext(prompt) ?: return null
        val first = context.lineSequence().firstOrNull { it.isNotBlank() } ?: return null
        val text = PASSAGE_LABEL.find(first)?.let { first.substring(it.range.last + 1) } ?: first
        return TextShaping.extract(text).ifEmpty { null }
    }

    /** Ends every stream that is currently emitting; they complete normally with what was said. */
    override fun cancelCurrentGeneration() {
        cancelEpoch.incrementAndGet()
    }

    /** Stateless between turns, so there is no history or cache to drop. */
    override fun onTrimMemory() = Unit

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            cancelEpoch.incrementAndGet()
        }
    }

    companion object {
        const val ENGINE_LABEL = "Offline RAG"
        const val DEFAULT_WORD_DELAY_MS = 25L

        /** Spoken when a prompt carries no grounded block (docs/KRD.md §5 failure matrix). */
        const val OUT_OF_SYLLABUS_LINE =
            "Yeh topic abhi offline pack mein nahi hai. " +
                "Class 6 se 10 ka Math ya Science sawal poochiye."

        private val WHITESPACE = Regex("\\s+")
        private val PASSAGE_LABEL = Regex("^Passage \\d+ \\(.*?\\): ")
    }
}
