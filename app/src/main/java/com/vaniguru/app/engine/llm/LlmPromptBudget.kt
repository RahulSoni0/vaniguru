package com.vaniguru.app.engine.llm

import kotlin.math.ceil

/**
 * Makes a prompt fit the model's context window before it reaches the runtime. Pure Kotlin.
 *
 * LiteRT-LM rejects a request whose prompt plus answer exceeds the window, and a rejected
 * request retires the model for the rest of the session. Losing the tail of the third NCERT
 * passage is a far smaller harm, so an over-long prompt is shortened here instead:
 *
 * 1. the `<context>` block (retrieved passages, best first) is cut from its end, at a sentence
 *    boundary when one is near;
 * 2. if the prompt is still too long with the block gone, the middle is dropped, keeping the
 *    instruction at the head and the learner's words at the tail.
 *
 * The runtime exposes no tokenizer, so sizes are estimated, deliberately on the high side.
 */
internal object LlmPromptBudget {

    /** Roman-script Hinglish and English average nearer four characters per token. */
    private const val ASCII_CHARS_PER_TOKEN = 3.0

    /** Devanagari and Tamil: about two to three code points per token with Gemma's vocabulary. */
    private const val OTHER_CHARS_PER_TOKEN = 2.0

    /** Turn markers and role names the chat template wraps around the prompt. */
    private const val TEMPLATE_TOKENS = 16

    /** Head-room for the error of the estimate. */
    private const val SAFETY_TOKENS = 32

    /** How far back from a cut to look for the end of a sentence. */
    private const val SENTENCE_LOOKBACK_CHARS = 240

    private const val SENTENCE_ENDS = ".?!।\n"
    private const val ELLIPSIS = "\n...\n"

    /** Share of a middle-out cut that goes to the head of the prompt. */
    private const val HEAD_SHARE = 0.6

    fun estimateTokens(text: CharSequence): Int {
        var ascii = 0
        var other = 0
        for (c in text) {
            if (c.code < 128) ascii++ else other++
        }
        return ceil(ascii / ASCII_CHARS_PER_TOKEN + other / OTHER_CHARS_PER_TOKEN).toInt()
    }

    /** Tokens left for the prompt in a window of [contextTokens] with [outputTokens] reserved. */
    fun promptTokens(contextTokens: Int, outputTokens: Int): Int =
        (contextTokens - outputTokens - TEMPLATE_TOKENS - SAFETY_TOKENS).coerceAtLeast(1)

    /** [prompt] itself when it fits [maxPromptTokens], otherwise a shortened copy that does. */
    fun fit(prompt: String, maxPromptTokens: Int): String {
        val total = estimateTokens(prompt)
        if (total <= maxPromptTokens) return prompt

        val open = prompt.indexOf(LlmPromptProtocol.CONTEXT_OPEN)
        val bodyStart = open + LlmPromptProtocol.CONTEXT_OPEN.length
        val close = if (open >= 0) prompt.indexOf(LlmPromptProtocol.CONTEXT_CLOSE, bodyStart) else -1
        if (open < 0 || close < 0) return middleOut(prompt, maxPromptTokens)

        val body = prompt.substring(bodyStart, close)
        val keep = truncate(body.trim(), estimateTokens(body) - (total - maxPromptTokens) - 2)
        val shortened = if (keep.isEmpty()) {
            prompt.substring(0, open) + prompt.substring(close + LlmPromptProtocol.CONTEXT_CLOSE.length)
        } else {
            prompt.substring(0, open) + LlmPromptProtocol.wrapContext(keep) +
                prompt.substring(close + LlmPromptProtocol.CONTEXT_CLOSE.length)
        }
        return if (estimateTokens(shortened) <= maxPromptTokens) {
            shortened
        } else {
            middleOut(shortened, maxPromptTokens)
        }
    }

    /** The longest prefix of [text] within [maxTokens], ended at a sentence when one is near. */
    private fun truncate(text: String, maxTokens: Int): String {
        if (maxTokens <= 0) return ""
        val cut = prefixLength(text, maxTokens)
        if (cut >= text.length) return text
        val earliest = (cut - SENTENCE_LOOKBACK_CHARS).coerceAtLeast(0)
        var end = cut
        while (end > earliest && text[end - 1] !in SENTENCE_ENDS) end--
        if (end <= earliest) {
            // No sentence end nearby: fall back to the last whole word.
            end = cut
            while (end > earliest && !text[end - 1].isWhitespace()) end--
            if (end <= earliest) end = cut
        }
        return text.substring(0, end).trim()
    }

    /** Keeps the head and the tail of [text] and drops the middle. */
    private fun middleOut(text: String, maxTokens: Int): String {
        val budget = maxTokens - estimateTokens(ELLIPSIS)
        if (budget <= 1) return text.substring(0, prefixLength(text, maxTokens.coerceAtLeast(1)))
        val headTokens = (budget * HEAD_SHARE).toInt().coerceAtLeast(1)
        val head = prefixLength(text, headTokens)
        val tail = suffixLength(text, budget - headTokens)
        if (head + tail >= text.length) return text
        return text.substring(0, head).trimEnd() + ELLIPSIS + text.substring(text.length - tail).trimStart()
    }

    /** Number of leading characters of [text] whose estimate stays within [maxTokens]. */
    private fun prefixLength(text: String, maxTokens: Int): Int {
        var cost = 0.0
        for (i in text.indices) {
            cost += charCost(text[i])
            if (cost > maxTokens) return i
        }
        return text.length
    }

    /** Number of trailing characters of [text] whose estimate stays within [maxTokens]. */
    private fun suffixLength(text: String, maxTokens: Int): Int {
        var cost = 0.0
        for (i in text.indices.reversed()) {
            cost += charCost(text[i])
            if (cost > maxTokens) return text.length - 1 - i
        }
        return text.length
    }

    private fun charCost(c: Char): Double =
        if (c.code < 128) 1 / ASCII_CHARS_PER_TOKEN else 1 / OTHER_CHARS_PER_TOKEN
}
