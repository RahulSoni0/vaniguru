package com.vaniguru.app.domain

/**
 * Drops sentences in which the model talks about its own prompt ("Passage 2 mein mention kiya
 * gaya hai…", "The context does not say…") instead of to the learner (docs/KRD.md §11.2). A
 * small model does this despite being told not to; a spoken tutor must never say it.
 *
 * Streaming: fragments are held until a sentence ends (`.` `?` `!` `।` followed by a space, or
 * the end of the reply), then the sentence is released or dropped whole. TTS already speaks
 * sentence by sentence, so this adds no audio delay. Pure Kotlin, one instance per answer.
 */
class MetaSentenceFilter(
    /**
     * docs/VOICE_PLAN.md A1: release the opening clause of the first sentence early (see
     * [FirstChunk]) when that clause is not meta itself. Off: whole sentences only, as before.
     */
    private val earlyFirstChunk: Boolean = false,
) {

    private val pending = StringBuilder()

    /** Something has been released (or dropped): the early path is for the opening only. */
    private var started = false

    /** @return complete, non-meta sentences, possibly empty. */
    fun accept(fragment: String): String {
        pending.append(fragment)
        val out = StringBuilder()
        while (true) {
            val end = boundary(pending) ?: break
            val sentence = pending.substring(0, end)
            pending.delete(0, end)
            started = true
            if (!isMeta(sentence)) out.append(sentence)
        }
        if (earlyFirstChunk && !started && pending.isNotEmpty()) {
            val split = FirstChunk.find(pending)
            if (split != null) {
                val prefix = pending.substring(0, split.end)
                if (!isMeta(prefix)) {
                    pending.delete(0, split.end)
                    started = true
                    out.append(prefix)
                }
            }
        }
        return out.toString()
    }

    /** @return the last sentence, unless it is meta. */
    fun finish(): String {
        val rest = pending.toString()
        pending.setLength(0)
        return if (isMeta(rest)) "" else rest
    }

    /** Index just past the first sentence end that is followed by whitespace, or null. */
    private fun boundary(text: CharSequence): Int? {
        for (i in 0 until text.length - 1) {
            if (text[i] in ENDS && text[i + 1].isWhitespace()) {
                // Keep the whitespace with the sentence so released text keeps its spacing.
                var j = i + 1
                while (j < text.length && text[j].isWhitespace()) j++
                if (j == text.length) return null // more whitespace may follow; wait
                return j
            }
        }
        return null
    }

    companion object {
        private val ENDS = setOf('.', '?', '!', '।', '۔', '؟')

        private val META = Regex(
            "(?i)\\bpassages?\\b|पैसेज|पैसेज़|\\bcontext block\\b|\\bgrounded block\\b|\\bkeyword search\\b|" +
                "\\bthe context\\b|\\bcontext mein\\b|\\bcontext ke\\b|\\bNCERT\\b|एनसीईआरटी",
        )

        fun isMeta(sentence: String): Boolean = META.containsMatchIn(sentence)
    }
}
