package com.vaniguru.app.engine.llm

/** One way of loading the model: which accelerator, with or without the audio encoder. */
internal data class LiteRtLoadAttempt(
    val backend: String,
    val audio: Boolean,
    val contextTokens: Int,
)

/**
 * The order in which [LiteRtLlmEngine] tries to bring a model up. Pure Kotlin, so the policy is
 * unit-tested without the native runtime.
 *
 * The most capable configuration comes first and every later step gives something up:
 * the audio encoder first (speech then goes through the Android recogniser), then the GPU, and
 * as the very last step the larger context window, which lands on exactly the configuration
 * version 1 was proven with on the emulator (CPU, text only, 1024 tokens).
 */
internal object LiteRtLoadPlan {
    const val BACKEND_CPU = "CPU"
    const val BACKEND_GPU = "GPU"

    /**
     * Context window (prompt + answer) asked of the runtime: the 2048 tokens docs/KRD.md §10.1
     * requires, and no more. A version 2 prompt carries an instruction, up to three NCERT
     * passages of 700-1000 characters, the earlier exchange and the learner's words, about
     * 1300-1500 tokens, plus an answer of at most 256. The KV cache grows linearly with the
     * window (roughly 100-150 KB per token for Gemma E2B), so 2048 costs on the order of
     * 150 MB more than version 1's 1024 on top of the measured 1.5 GB, and 4096 would cost
     * another 300 MB or so on a 4 GB phone. Prefill time on a low-end CPU is the second reason
     * to stop here: a prompt that fills 4096 tokens would keep a child waiting far too long.
     * Prompts that would overflow are shortened by [LlmPromptBudget] instead.
     */
    const val CONTEXT_TOKENS = 2048

    /** Version 1's window, kept as the last resort. */
    const val LEGACY_CONTEXT_TOKENS = 1024

    /** A model that reports less than this is reporting nonsense; ignore the figure. */
    private const val MIN_PLAUSIBLE_CONTEXT_TOKENS = 256

    /**
     * The window to ask for, given what the model file says it supports ([modelMaxTokens],
     * null or non-positive when unknown): never more than the model can do.
     */
    fun contextTokens(modelMaxTokens: Int?): Int =
        if (modelMaxTokens != null && modelMaxTokens in MIN_PLAUSIBLE_CONTEXT_TOKENS until CONTEXT_TOKENS) {
            modelMaxTokens
        } else {
            CONTEXT_TOKENS
        }

    /**
     * @param preferGpu try the GPU before the CPU (a real device); false on an emulator.
     * @param tryAudio false only when the model file is known to have no audio encoder.
     */
    fun ladder(preferGpu: Boolean, tryAudio: Boolean, contextTokens: Int): List<LiteRtLoadAttempt> {
        val attempts = ArrayList<LiteRtLoadAttempt>()
        val backends = if (preferGpu) listOf(BACKEND_GPU, BACKEND_CPU) else listOf(BACKEND_CPU)
        for (backend in backends) {
            if (tryAudio) attempts += LiteRtLoadAttempt(backend, audio = true, contextTokens)
            attempts += LiteRtLoadAttempt(backend, audio = false, contextTokens)
        }
        if (contextTokens > LEGACY_CONTEXT_TOKENS) {
            attempts += LiteRtLoadAttempt(BACKEND_CPU, audio = false, LEGACY_CONTEXT_TOKENS)
        }
        return attempts
    }
}
