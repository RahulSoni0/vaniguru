package com.vaniguru.app.domain

/**
 * The last streaming stage before TTS (docs/VOICE_PLAN.md A1). It decides where the first
 * spoken chunk of an answer ends and tells the caller to flush TTS there, because the TTS
 * chunker on its own only cuts at sentence ends.
 *
 * Until the first chunk is out, text is held. It is released:
 * - whole, as soon as it holds a sentence end followed by whitespace (`reason=sentence`; the TTS
 *   chunker cuts it as before, so no flush);
 * - up to the [FirstChunk] split otherwise (`reason=clause|cap`, flush = true).
 *
 * After that every fragment passes straight through. Disabled, it passes everything through and
 * never asks for a flush. Pure Kotlin, one instance per answer.
 */
class FirstChunkGate(
    private val enabled: Boolean,
    /** An earlier stage already cut the first chunk with [FirstChunk] ([FirstChunk.find]). */
    private val upstreamCut: Boolean = false,
) {

    /**
     * What to hand to TTS now: [text], then a TTS flush when [flush], then [tail] (text that came
     * in the same fragment after the first chunk). [first] is set on the release that carries
     * the first chunk.
     */
    data class Release(val text: String, val flush: Boolean, val first: FirstInfo? = null, val tail: String = "")

    data class FirstInfo(val words: Int, val reason: String)

    private val pending = StringBuilder()
    private var open = !enabled

    fun accept(fragment: String): Release {
        if (open) return Release(fragment, flush = false)
        pending.append(fragment)
        if (hasSentenceEnd(pending)) {
            val text = pending.toString()
            pending.setLength(0)
            open = true
            val end = sentenceEnd(text)
            return Release(text, flush = false, first = FirstInfo(FirstChunk.countWords(text.substring(0, end)), "sentence"))
        }
        val split = FirstChunk.find(pending, upstreamCut) ?: return Release("", flush = false)
        val text = pending.substring(0, split.end)
        pending.delete(0, split.end)
        open = true
        val rest = pending.toString()
        pending.setLength(0)
        return Release(text, flush = true, first = FirstInfo(split.words, split.reason.marker), tail = rest)
    }

    /** Whatever is still held (an answer shorter than the first chunk). */
    fun finish(): Release {
        if (open) return Release("", flush = false)
        open = true
        val text = pending.toString()
        pending.setLength(0)
        return if (text.isBlank()) Release("", flush = false) else Release(text, flush = false, first = FirstInfo(FirstChunk.countWords(text), "end"))
    }

    private fun hasSentenceEnd(text: CharSequence): Boolean = sentenceEnd(text) < text.length

    /** Index just past the first sentence end followed by whitespace, or text.length. */
    private fun sentenceEnd(text: CharSequence): Int {
        for (i in 0 until text.length - 1) {
            if (text[i] in ENDS && text[i + 1].isWhitespace()) return i + 1
        }
        return text.length
    }

    private companion object {
        const val ENDS = ".?!।॥۔؟？！"
    }
}
