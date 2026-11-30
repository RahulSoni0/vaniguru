package com.vaniguru.app.engine.tts

import java.util.Locale

/**
 * Streaming sentence splitter for text-to-speech (docs/KRD.md §4.3). Pure Kotlin.
 *
 * Feed LLM tokens to [append]; it returns every sentence completed so far, so speech can start
 * on the first sentence while the rest is still being generated. [flush] returns the remainder.
 *
 * A sentence ends at `.` `?` `!` or a danda (`।`, `॥`), including any run of them and closing
 * quotes or brackets, but only once whitespace follows (or the input ends, at [flush]). That one
 * rule keeps decimals (`3.5`) and unspaced formula dots (`I.R`) intact even when the dot and the
 * digits arrive in different tokens. A full stop is additionally not a boundary when it
 *  - closes a common abbreviation (`Dr.`, `e.g.`, `Rs.`),
 *  - follows a list marker or initial that opens the sentence (`1. Pehle`, `A. P. J. Abdul Kalam`),
 *  - stands alone between formula operands (`F = m . a`).
 *
 * Chunks are trimmed, have their whitespace collapsed, always contain at least one letter or
 * digit, and are never longer than [maxChunkLength]: longer text is cut at a clause break or,
 * failing that, at a space.
 *
 * Not thread-safe: the owner serialises calls.
 */
class SentenceChunker(private val maxChunkLength: Int = DEFAULT_MAX_CHUNK_LENGTH) {

    private val buffer = StringBuilder()

    init {
        require(maxChunkLength >= MIN_CHUNK_LENGTH) {
            "maxChunkLength must be at least $MIN_CHUNK_LENGTH but was $maxChunkLength"
        }
    }

    /** Buffers [token] and returns the sentences it completed, in order. Usually empty. */
    fun append(token: String): List<String> {
        if (token.isEmpty()) return emptyList()
        buffer.append(token)
        val chunks = ArrayList<String>()
        while (true) {
            dropLeadingWhitespace()
            val boundary = findBoundary()
            val end = when {
                boundary >= 0 -> boundary
                buffer.length > maxChunkLength -> cutIndex(buffer, maxChunkLength)
                else -> break
            }
            emit(buffer.substring(0, end), chunks)
            buffer.delete(0, end)
        }
        return chunks
    }

    /** Returns whatever is still buffered (nothing, or one unfinished sentence) and empties the buffer. */
    fun flush(): List<String> {
        val chunks = ArrayList<String>()
        emit(buffer, chunks)
        buffer.setLength(0)
        return chunks
    }

    /** Discards buffered text without emitting it (barge-in). */
    fun clear() {
        buffer.setLength(0)
    }

    private fun dropLeadingWhitespace() {
        var count = 0
        while (count < buffer.length && buffer[count].isWhitespace()) count++
        if (count > 0) buffer.delete(0, count)
    }

    /**
     * Index just past the first complete sentence in the buffer, or -1 when there is none yet.
     * The buffer always starts at the beginning of a sentence.
     */
    private fun findBoundary(): Int {
        val length = buffer.length
        var index = 0
        while (index < length) {
            if (!isTerminator(buffer[index])) {
                index++
                continue
            }
            var end = index + 1
            while (end < length && (isTerminator(buffer[end]) || buffer[end] in CLOSERS)) end++
            // Nothing after the punctuation yet: the next token decides ("3." then "5").
            if (end == length) return -1
            if (buffer[end].isWhitespace() && isSentenceEnd(index)) return end
            index = end
        }
        return -1
    }

    /** Whether the terminator at [index], already known to be followed by whitespace, ends a sentence. */
    private fun isSentenceEnd(index: Int): Boolean {
        if (buffer[index] != '.') return true
        if (index == 0) return false
        val word = wordBefore(index)
        if (buffer[index - 1].isWhitespace()) {
            // A dot standing alone: a product between operands, unless a real word precedes it.
            return !isOperand(word)
        }
        val bare = word.trimStart { !it.isLetterOrDigit() }.lowercase(Locale.ROOT)
        if (bare in ABBREVIATIONS) return false
        val previous = wordBefore(index - word.length)
        if (previous.isEmpty() && isListMarker(bare)) return false
        if (isInitial(previous) && bare.length == 1 && bare[0].isLetter()) return false
        return true
    }

    /** The whitespace-delimited word that ends before [end], skipping whitespace in between. */
    private fun wordBefore(end: Int): String {
        var stop = end
        while (stop > 0 && buffer[stop - 1].isWhitespace()) stop--
        var start = stop
        while (start > 0 && !buffer[start - 1].isWhitespace()) start--
        return buffer.substring(start, stop)
    }

    private fun emit(raw: CharSequence, out: MutableList<String>) {
        var rest = collapseWhitespace(raw)
        while (rest.length > maxChunkLength) {
            val cut = cutIndex(rest, maxChunkLength)
            addIfSpeakable(rest.substring(0, cut).trim(), out)
            rest = rest.substring(cut).trim()
        }
        addIfSpeakable(rest, out)
    }

    private fun addIfSpeakable(chunk: String, out: MutableList<String>) {
        if (chunk.any { it.isLetterOrDigit() }) out.add(chunk)
    }

    companion object {
        /**
         * Longest chunk emitted by default. Far below the platform limit of 4000 characters
         * (`TextToSpeech.getMaxSpeechInputLength()`), and short enough that a model which
         * forgets its punctuation still starts speaking within a couple of seconds.
         */
        const val DEFAULT_MAX_CHUNK_LENGTH = 300

        /** Smallest limit the constructor accepts. */
        const val MIN_CHUNK_LENGTH = 16

        private const val DANDA = '।'
        private const val DOUBLE_DANDA = '॥'

        /** Urdu ends sentences with `۔` and asks with `؟` (docs/REVAMP_SPEC.md §00.6.2). */
        private const val URDU_FULL_STOP = '۔'
        private const val ARABIC_QUESTION = '؟'

        /** Quotes and brackets that may trail the terminator and still belong to the sentence. */
        private const val CLOSERS = "\"')]}”’»"

        /** Punctuation after which an over-long sentence is best cut. */
        private const val CLAUSE_BREAKS = ",;:—–"

        /** Lower-case, without the final dot. Units (km, kg) are left out: they usually end a sentence. */
        private val ABBREVIATIONS = setOf(
            "dr", "mr", "mrs", "ms", "prof", "sr", "jr", "st", "shri", "smt",
            "vs", "etc", "eg", "e.g", "ie", "i.e", "viz", "approx",
            "fig", "eq", "ch", "std", "rs", "govt", "dept", "a.m", "p.m",
        )

        private fun isTerminator(c: Char): Boolean =
            c == '.' || c == '?' || c == '!' || c == DANDA || c == DOUBLE_DANDA ||
                c == URDU_FULL_STOP || c == ARABIC_QUESTION

        /** "1", "12", "a": something that numbers a point rather than ending one. */
        private fun isListMarker(word: String): Boolean =
            (word.length in 1..3 && word.all { it.isDigit() }) ||
                (word.length == 1 && word[0].isLetter())

        /** "A." as in "A. P. J. Abdul Kalam". */
        private fun isInitial(word: String): Boolean =
            word.length == 2 && word[0].isLetter() && word[1] == '.'

        /** A single symbol or a number: what stands on either side of a formula dot. */
        private fun isOperand(word: String): Boolean =
            (word.length == 1 && word[0].isLetterOrDigit()) ||
                (word.isNotEmpty() && word[0].isDigit() && word.all { it.isDigit() || it == '.' })

        private fun collapseWhitespace(raw: CharSequence): String {
            val out = StringBuilder(raw.length)
            var gap = false
            for (c in raw) {
                if (c.isWhitespace()) {
                    gap = out.isNotEmpty()
                } else {
                    if (gap) out.append(' ')
                    gap = false
                    out.append(c)
                }
            }
            return out.toString()
        }

        /**
         * Where to cut [text], which is longer than [limit] and does not start with whitespace:
         * after the last clause break in the second half of the window, else at the last space,
         * else at [limit] itself. Always in 1..[limit], so every cut makes progress.
         */
        private fun cutIndex(text: CharSequence, limit: Int): Int {
            val floor = limit / 2
            var lastSpace = -1
            for (i in limit downTo floor) {
                if (!text[i].isWhitespace()) continue
                if (lastSpace < 0) lastSpace = i
                if (text[i - 1] in CLAUSE_BREAKS) return i
            }
            if (lastSpace > 0) return lastSpace
            for (i in floor - 1 downTo 1) {
                if (text[i].isWhitespace()) return i
            }
            return if (text[limit - 1].isHighSurrogate()) limit - 1 else limit
        }
    }
}
