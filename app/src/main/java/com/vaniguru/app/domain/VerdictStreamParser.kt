package com.vaniguru.app.domain

import java.util.Locale

/**
 * How the model judged a spoken reply (docs/KRD.md §10.3). The names are a contract with the
 * `followup.eval verdict=<...>` smoke marker and with the tags the judge prompt asks for.
 */
enum class Verdict {
    /** The reply answers the question correctly. */
    SAHI,

    /** The reply is wrong, or the learner does not know. */
    GALAT,

    /** The reply is not an answer at all but a new question. */
    NAYA,
}

/**
 * Reads the verdict tag off the front of a judge reply while it streams.
 *
 * The reply starts with `[SAHI]`, `[GALAT]` or `[NAYA]`, but it arrives in fragments, so the tag
 * can be split anywhere ("[SA" + "HI] Bilkul"). [accept] holds text back until the opening is
 * decided, then hands the rest through untouched. A tag is never part of what comes out: not
 * the leading one, and not a stray repeat later in the reply.
 *
 * A reply with no tag, or with one that cannot be read, is neutral feedback: [verdict] becomes
 * [Verdict.GALAT] with [tagged] false and the text is passed on as it is.
 *
 * Pure and single-use: one instance per reply.
 */
class VerdictStreamParser {

    /** Null until enough of the reply has arrived to decide. Never null after [finish]. */
    var verdict: Verdict? = null
        private set

    /** True when the reply really carried a tag; false when [verdict] is the neutral default. */
    var tagged: Boolean = false
        private set

    /** The opening of the reply, while it is still undecided. */
    private val head = StringBuilder()

    /** Text after the decision that starts with a bracket and may yet turn out to be a tag. */
    private val held = StringBuilder()

    /**
     * Feed the next fragment.
     *
     * @return the text that may be shown and spoken now; empty while the tag is unresolved.
     */
    fun accept(fragment: String): String {
        if (verdict != null) return scrub(fragment, endOfStream = false)
        head.append(fragment)
        val rest = decide(endOfStream = false) ?: return ""
        return scrub(rest, endOfStream = false)
    }

    /**
     * The reply is complete: decide now if still undecided.
     *
     * @return whatever text was still being held back.
     */
    fun finish(): String {
        val rest = if (verdict == null) decide(endOfStream = true).orEmpty() else ""
        return scrub(rest, endOfStream = true)
    }

    /**
     * @return the text that follows the opening once it is decided, or null to keep waiting.
     *   Never null when [endOfStream].
     */
    private fun decide(endOfStream: Boolean): String? {
        val text = head.toString().trimStart { it.isWhitespace() || it in LEADING_NOISE }
        if (text.isEmpty()) return if (endOfStream) settle(Verdict.GALAT, false, "") else null
        return if (text[0] == '[') decideBracketed(text, endOfStream) else decideBare(text, endOfStream)
    }

    private fun decideBracketed(text: String, endOfStream: Boolean): String? {
        val close = text.indexOf(']')
        if (close < 0) {
            if (!endOfStream && text.length <= MAX_TAG_CHARS) return null
            // Never closed. A readable word still counts: "[SAHI Bilkul theek".
            val word = text.drop(1).takeWhile { it.isLetter() }
            val read = verdictOf(word)
            return if (read != null) {
                settle(read, true, text.substring(1 + word.length))
            } else {
                settle(Verdict.GALAT, false, text.substring(1))
            }
        }
        // Too long to be a tag: an ordinary reply that happens to open with a bracket.
        if (close > MAX_TAG_CHARS) return settle(Verdict.GALAT, false, text)
        val read = verdictOf(text.substring(1, close))
        val after = text.substring(close + 1)
        // An unreadable tag is dropped all the same: nothing in brackets is ever spoken.
        return if (read != null) settle(read, true, after) else settle(Verdict.GALAT, false, after)
    }

    /** No bracket: accept the bare upper-case tag ("SAHI: Bilkul"), otherwise there is no tag. */
    private fun decideBare(text: String, endOfStream: Boolean): String? {
        val run = text.takeWhile { it in 'A'..'Z' }
        if (run.isEmpty()) return settle(Verdict.GALAT, false, text)
        if (run.length == text.length) {
            // All capitals so far: "SA" may still grow into "SAHI".
            if (!endOfStream && BARE_TAGS.any { it.startsWith(run) }) return null
            val read = if (run in BARE_TAGS) Verdict.valueOf(run) else null
            return if (read != null) settle(read, true, "") else settle(Verdict.GALAT, false, text)
        }
        val next = text[run.length]
        return if (run in BARE_TAGS && !next.isLetterOrDigit()) {
            settle(Verdict.valueOf(run), true, text.substring(run.length))
        } else {
            settle(Verdict.GALAT, false, text)
        }
    }

    private fun settle(decided: Verdict, hadTag: Boolean, rest: String): String {
        verdict = decided
        tagged = hadTag
        head.setLength(0)
        return if (hadTag) rest.trimStart { it.isWhitespace() || it in AFTER_TAG_NOISE } else rest.trimStart()
    }

    /** Pass [text] on, minus any verdict tag that shows up again inside the reply. */
    private fun scrub(text: String, endOfStream: Boolean): String {
        held.append(text)
        val out = StringBuilder()
        while (held.isNotEmpty()) {
            val open = held.indexOf("[")
            if (open < 0) {
                out.append(held)
                held.setLength(0)
                break
            }
            out.append(held, 0, open)
            held.delete(0, open)
            val close = held.indexOf("]")
            if (close < 0) {
                if (!endOfStream && held.length <= MAX_TAG_CHARS) break
                if (endOfStream && isTagPrefix(held.substring(1))) {
                    // The reply was cut off in the middle of a tag.
                    held.setLength(0)
                    break
                }
                out.append('[')
                held.delete(0, 1)
                continue
            }
            if (close <= MAX_TAG_CHARS && verdictOf(held.substring(1, close)) != null) {
                held.delete(0, close + 1)
            } else {
                out.append('[')
                held.delete(0, 1)
            }
        }
        return out.toString()
    }

    private fun isTagPrefix(text: String): Boolean {
        val word = clean(text)
        // A dangling bracket with nothing after it is dropped too.
        return word.isEmpty() || BARE_TAGS.any { it.startsWith(word) }
    }

    private fun verdictOf(inner: String): Verdict? {
        val word = clean(inner)
        if (word.isEmpty()) return null
        return TAG_WORDS.firstOrNull { (name, _) -> word == name || word.startsWith(name) }?.second
    }

    private fun clean(text: String): String =
        text.uppercase(Locale.ROOT).filter { !it.isWhitespace() && it !in TAG_PUNCTUATION }

    private companion object {
        /** "[" + the longest tag word we read + "]", with a little slack. */
        const val MAX_TAG_CHARS = 12

        /** Markdown and quote characters a model may put in front of the tag. */
        const val LEADING_NOISE = "*#`_\"'“”‘’"

        /** What may sit between the tag and the feedback: "[SAHI]: Bilkul", "SAHI - Bilkul". */
        const val AFTER_TAG_NOISE = ":-–—.,]*_`"

        const val TAG_PUNCTUATION = "[]().:-–—*_`\"'"

        val BARE_TAGS = listOf("SAHI", "GALAT", "NAYA")

        /** The tags, plus the spellings a small model drifts into. Longest match is not needed. */
        val TAG_WORDS: List<Pair<String, Verdict>> = listOf(
            "SAHI" to Verdict.SAHI,
            "SAHEE" to Verdict.SAHI,
            "CORRECT" to Verdict.SAHI,
            "RIGHT" to Verdict.SAHI,
            "सही" to Verdict.SAHI,
            "GALAT" to Verdict.GALAT,
            "GALT" to Verdict.GALAT,
            "GHALAT" to Verdict.GALAT,
            "WRONG" to Verdict.GALAT,
            "INCORRECT" to Verdict.GALAT,
            "गलत" to Verdict.GALAT,
            "ग़लत" to Verdict.GALAT,
            "NAYA" to Verdict.NAYA,
            "NAYI" to Verdict.NAYA,
            "NEW" to Verdict.NAYA,
            "नया" to Verdict.NAYA,
        )
    }
}
