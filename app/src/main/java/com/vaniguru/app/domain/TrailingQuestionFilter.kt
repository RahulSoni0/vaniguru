package com.vaniguru.app.domain

/**
 * Drops a question at the end of an answer (docs/REVAMP_SPEC.md §00.3): the owner does not want
 * answers to end by asking the learner something, and a 2B model sometimes adds "Kya aap samjhe?"
 * despite being told not to.
 *
 * Streaming, after [MetaSentenceFilter]: text is released sentence by sentence. A sentence that
 * looks like a question (it ends in `?` or `؟`, or [TextShaping.endsWithQuestion] flags it) is
 * held until the next sentence arrives, which proves it was not the last; if the answer ends
 * there, it is dropped. Only question-shaped sentences are held, so ordinary answers lose no
 * time. An answer made of nothing but one question is kept: an empty answer helps nobody.
 * Pure Kotlin, one instance per answer.
 */
class TrailingQuestionFilter(
    /**
     * docs/VOICE_PLAN.md A1: release the opening clause of the first sentence early (see
     * [FirstChunk]) when nothing in it looks like a question. Off: whole sentences only.
     */
    private val earlyFirstChunk: Boolean = false,
    /** A [MetaSentenceFilter] with the early path runs before this one ([FirstChunk.find]). */
    private val upstreamCut: Boolean = false,
) {

    private val pending = StringBuilder()
    private var held: String? = null
    private var released = false

    /** True once [finish] dropped a trailing question. */
    var dropped: Boolean = false
        private set

    /** @return the text that is now safe to show and speak, possibly empty. */
    fun accept(fragment: String): String {
        pending.append(fragment)
        val out = StringBuilder()
        while (true) {
            val end = boundary(pending) ?: break
            val sentence = pending.substring(0, end)
            pending.delete(0, end)
            push(sentence, out)
        }
        if (earlyFirstChunk && !released && held == null && pending.isNotEmpty()) {
            val split = FirstChunk.find(pending, upstreamCut)
            if (split != null) {
                val prefix = pending.substring(0, split.end)
                if (!isQuestion(prefix) && !TextShaping.endsWithQuestion(prefix.trimEnd().trimEnd(',', ';', ':', '—', '–'))) {
                    pending.delete(0, split.end)
                    released = true
                    out.append(prefix)
                }
            }
        }
        return out.toString()
    }

    /** @return whatever is left, without a trailing question. */
    fun finish(): String {
        val out = StringBuilder()
        val rest = pending.toString()
        pending.setLength(0)
        if (rest.isNotBlank()) push(rest, out)
        val last = held
        held = null
        if (last != null) {
            if (released || out.isNotBlank()) dropped = true else out.append(last)
        }
        return out.toString()
    }

    private fun push(sentence: String, out: StringBuilder) {
        held?.let { out.append(it); released = true }
        held = null
        if (sentence.isBlank()) {
            out.append(sentence)
            return
        }
        if (isQuestion(sentence)) {
            held = sentence
        } else {
            out.append(sentence)
            released = true
        }
    }

    /**
     * Index just past the first sentence end followed by whitespace, or null.
     *
     * A sentence end followed only by whitespace is complete too: [MetaSentenceFilter] upstream
     * releases whole sentences with their trailing space, and waiting for more text here held
     * every first sentence back until the second one was finished (2-4 s on the Galaxy S9+,
     * measured 28 Nov 2026 with `gen.stages`).
     */
    private fun boundary(text: CharSequence): Int? {
        for (i in 0 until text.length - 1) {
            if (text[i] in ENDS && text[i + 1].isWhitespace()) {
                var j = i + 1
                while (j < text.length && text[j].isWhitespace()) j++
                return j
            }
        }
        return null
    }

    companion object {
        private val ENDS = setOf('.', '?', '!', '।', '۔', '؟')

        fun isQuestion(sentence: String): Boolean {
            val trimmed = sentence.trim().trimEnd('"', '\'', '”', '’', ')')
            if (trimmed.isEmpty()) return false
            if (trimmed.last() == '?' || trimmed.last() == '؟' || trimmed.last() == '？') return true
            // "X ko powerhouse kyun kehte hain kyunki ..." restates the question and answers it in
            // the same sentence: a statement, not a question (it held the first audio back on the S9+).
            if (BECAUSE.containsMatchIn(trimmed)) return false
            return TextShaping.endsWithQuestion(trimmed)
        }

        private val BECAUSE = Regex("(?i)\\b(kyunki|kyonki|kyuki|because|isliye|islie)\\b|क्योंकि|इसलिए")
    }
}
