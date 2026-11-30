package com.vaniguru.app.engine.llm

/**
 * Keeps model markup away from the subtitles and the TTS engine (docs/KRD.md §10.1). Pure Kotlin.
 *
 * A model streams its answer in fragments, and a tag can be split across any two of them, so
 * this is a small state machine rather than a regex: text is released as soon as it is known to
 * be speakable, and at most one unfinished tag is held back between two calls.
 *
 * What is removed:
 * - **Hidden blocks**, opener through closer, content included: Gemma's thought channel
 *   (`<|channel>thought ... <channel|>`) and the `<think>`, `<thinking>`, `<thought>` and
 *   `<reasoning>` elements other models use. A block that never closes hides the rest of the
 *   answer: reasoning must not be spoken as if it were the answer.
 * - **Control tokens**: anything shaped like `<|name>`, `<name|>` or `<|name|>`, the turn and
 *   padding tokens (`<start_of_turn>`, `<end_of_turn>`, `<eos>`, ...), and the prompt-protocol
 *   tags of [LlmPromptProtocol] when the model echoes them.
 * - **Markdown emphasis characters** `*`, `#` and the backtick, which a TTS engine reads aloud.
 * - **Leading whitespace** of the whole answer, so the first emission starts with the first word.
 *
 * Everything else passes through untouched, including a literal `<` in "3 < 5" and square-bracket
 * tags such as `[SAHI]`, which belong to the domain layer.
 *
 * Not thread-safe: one instance per answer, fed from one thread.
 */
internal class LlmMarkupStripper {

    /** Text not yet released: an unfinished tag, or the tail of a hidden block. */
    private val held = StringBuilder()

    /** Closers of the hidden block we are inside, or null while text is visible. */
    private var hiddenClosers: List<String>? = null

    private var sawVisibleText = false

    /** The speakable part of [fragment], possibly empty, possibly including text held earlier. */
    fun feed(fragment: String): String {
        if (fragment.isEmpty()) return ""
        held.append(fragment)
        return drain(endOfStream = false)
    }

    /** Releases whatever was held back at the end of an answer and resets for the next one. */
    fun flush(): String {
        val tail = drain(endOfStream = true)
        held.setLength(0)
        hiddenClosers = null
        sawVisibleText = false
        return tail
    }

    private fun drain(endOfStream: Boolean): String {
        val out = StringBuilder()
        var index = 0
        while (index < held.length) {
            val closers = hiddenClosers
            if (closers != null) {
                val end = endOfFirstCloser(index, closers)
                if (end < 0) {
                    // Still hidden: keep only a tail that could be the start of a closer.
                    index = held.length - closerPrefixAtEnd(index, closers)
                    break
                }
                index = end
                hiddenClosers = null
                continue
            }
            val open = held.indexOf(TAG_OPEN, index)
            if (open < 0) {
                appendVisible(out, index, held.length)
                index = held.length
                break
            }
            appendVisible(out, index, open)
            index = open
            val close = tagEnd(open)
            if (close == TAG_INCOMPLETE) break
            if (close == TAG_NONE) {
                appendVisible(out, open, open + 1)
                index = open + 1
                continue
            }
            val tag = held.substring(open, close + 1).lowercase()
            val block = HIDDEN_BLOCKS[tag]
            when {
                block != null -> hiddenClosers = block
                isControlToken(tag) -> Unit
                else -> appendVisible(out, open, close + 1)
            }
            index = close + 1
        }
        held.delete(0, index)
        if (endOfStream && hiddenClosers == null && held.isNotEmpty() && !looksLikeCutOffToken()) {
            // An unfinished "<..." that is not markup after all, e.g. an answer ending in "a <".
            appendVisible(out, 0, held.length)
        }
        return out.toString()
    }

    /** Copies `held[from, to)` to [out] without emphasis characters and leading whitespace. */
    private fun appendVisible(out: StringBuilder, from: Int, to: Int) {
        for (i in from until to) {
            val c = held[i]
            if (c in EMPHASIS_CHARS) continue
            if (!sawVisibleText) {
                if (c.isWhitespace()) continue
                sawVisibleText = true
            }
            out.append(c)
        }
    }

    /**
     * Where the tag starting at [open] ends: the index of its `>`, [TAG_INCOMPLETE] when the
     * held text stops in the middle of something that can still become a tag, or [TAG_NONE]
     * when it is not a tag (`< 5`, `<>`, a name longer than any real token).
     */
    private fun tagEnd(open: Int): Int {
        var p = open + 1
        if (p < held.length && (held[p] == '/' || held[p] == '|')) p++
        val nameStart = p
        while (p < held.length && p - nameStart < MAX_TAG_NAME && isNameChar(held[p])) p++
        val nameLength = p - nameStart
        if (p < held.length && held[p] == '|' && nameLength > 0) p++
        if (p >= held.length) return TAG_INCOMPLETE
        return if (held[p] == '>' && nameLength > 0) p else TAG_NONE
    }

    /** Index just past the earliest closer at or after [from], or -1 when none is complete yet. */
    private fun endOfFirstCloser(from: Int, closers: List<String>): Int {
        var bestStart = -1
        var bestEnd = -1
        for (closer in closers) {
            val at = held.indexOf(closer, from)
            if (at >= 0 && (bestStart < 0 || at < bestStart)) {
                bestStart = at
                bestEnd = at + closer.length
            }
        }
        return bestEnd
    }

    /** Length of the longest proper prefix of a closer that the held text (from [from]) ends with. */
    private fun closerPrefixAtEnd(from: Int, closers: List<String>): Int {
        val available = held.length - from
        var longest = 0
        for (closer in closers) {
            var length = minOf(closer.length - 1, available)
            while (length > longest) {
                if (endsWithPrefixOf(closer, length)) {
                    longest = length
                    break
                }
                length--
            }
        }
        return longest
    }

    /** True when the last [length] held characters equal the first [length] of [closer]. */
    private fun endsWithPrefixOf(closer: String, length: Int): Boolean {
        val start = held.length - length
        for (i in 0 until length) {
            if (held[start + i] != closer[i]) return false
        }
        return true
    }

    /** At the end of a stream: is the held `<...` the beginning of markup that was cut off? */
    private fun looksLikeCutOffToken(): Boolean {
        if (held.length < 2) return false
        if (held.indexOf("|") >= 0) return true
        val partial = held.toString().lowercase()
        return KNOWN_TAGS.any { it.startsWith(partial) }
    }

    companion object {
        private const val TAG_OPEN = "<"
        private const val TAG_INCOMPLETE = -2
        private const val TAG_NONE = -1

        /** Longer than any special token; anything beyond this is ordinary text after a `<`. */
        private const val MAX_TAG_NAME = 32

        private const val EMPHASIS_CHARS = "*#`"

        /** Opening tag (lower case) to the closers that end the hidden block. */
        private val HIDDEN_BLOCKS: Map<String, List<String>> = mapOf(
            "<|channel>" to listOf("<channel|>"),
            "<think>" to listOf("</think>"),
            "<thinking>" to listOf("</thinking>"),
            "<thought>" to listOf("</thought>"),
            "<reasoning>" to listOf("</reasoning>"),
            "<start_of_thought>" to listOf("<end_of_thought>"),
        )

        /** Tag names (lower case, without `<`, `/`, `>`) that are dropped wherever they appear. */
        private val CONTROL_NAMES: Set<String> = setOf(
            "start_of_turn", "end_of_turn", "bos", "eos", "pad", "unk", "mask",
            "start_of_image", "end_of_image", "start_of_audio", "end_of_audio",
            "image_soft_token", "audio_soft_token", "end_of_thought",
            "think", "thinking", "thought", "reasoning",
            "grounded", "context",
        )

        private val UNUSED_TOKEN = Regex("unused\\d+")

        /** Every complete tag this class removes, for recognising one that was cut off. */
        private val KNOWN_TAGS: List<String> =
            HIDDEN_BLOCKS.keys.toList() + HIDDEN_BLOCKS.values.flatten() +
                CONTROL_NAMES.flatMap { listOf("<$it>", "</$it>") }

        private fun isNameChar(c: Char): Boolean =
            c == '_' || c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'

        /** [tag] is a complete, lower-case `<...>` that is not a hidden-block opener. */
        private fun isControlToken(tag: String): Boolean {
            if ('|' in tag) return true
            val name = tag.substring(1, tag.length - 1).removePrefix("/")
            return name in CONTROL_NAMES || UNUSED_TOKEN.matches(name)
        }

        /** One-shot form for a complete piece of text. */
        fun strip(text: String): String {
            val stripper = LlmMarkupStripper()
            return stripper.feed(text) + stripper.flush()
        }
    }
}
