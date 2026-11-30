package com.vaniguru.app.domain

/**
 * Small pure text helpers for version 2 answers (docs/KRD.md §10.3): cutting a textbook passage
 * down to something short enough to say aloud, fitting text into a prompt budget, and telling
 * whether a generated answer ended by asking the learner something.
 */
object TextShaping {

    /**
     * Split [text] into sentences at `.` `?` `!` `।`. A dot inside a number ("3.5"), after list
     * numbering ("1. The cell"), after an initial ("C. V. Raman") or after a common abbreviation
     * ("Fig. 4") does not end a sentence. Whitespace, including line breaks, is collapsed.
     */
    fun sentences(text: String): List<String> {
        val clean = text.replace(WHITESPACE, " ").trim()
        val out = ArrayList<String>()
        var start = 0
        var i = 0
        while (i < clean.length) {
            val ch = clean[i]
            if (ch !in TERMINATORS) {
                i++
                continue
            }
            var end = i + 1
            while (end < clean.length && (clean[end] in TERMINATORS || clean[end] in CLOSERS)) end++
            val atBoundary = end == clean.length || clean[end] == ' '
            if (atBoundary && !(ch == '.' && isNotSentenceEnd(clean, start, i))) {
                val sentence = clean.substring(start, end).trim()
                if (sentence.isNotEmpty()) out += sentence
                start = end
            }
            i = end
        }
        val tail = clean.substring(start).trim()
        if (tail.isNotEmpty()) out += tail
        return out
    }

    /**
     * The opening of a passage as a short spoken answer: its first two sentences, and a third
     * when that still fits in [softChars]. Never longer than [hardChars]; a single very long
     * sentence is cut at a word and closed with a full stop.
     */
    fun extract(
        text: String,
        maxSentences: Int = 3,
        softChars: Int = 320,
        hardChars: Int = 420,
    ): String {
        val picked = ArrayList<String>()
        var length = 0
        for (sentence in sentences(text)) {
            if (picked.size >= maxSentences) break
            val next = length + sentence.length + if (picked.isEmpty()) 0 else 1
            if (picked.size >= 2 && next > softChars) break
            if (picked.isNotEmpty() && next > hardChars) break
            picked += sentence
            length = next
        }
        val joined = picked.joinToString(" ")
        if (joined.length <= hardChars) return joined
        val cut = clip(joined, hardChars).trimEnd { it.isWhitespace() || it in TRAILING_JOINERS }
        return if (cut.isEmpty() || cut.last() in TERMINATORS) cut else "$cut."
    }

    /**
     * [text] shortened to at most [maxChars], ending on a sentence when one ends in the second
     * half of the allowance and on a whole word otherwise. Whitespace is collapsed first.
     */
    fun clip(text: String, maxChars: Int): String {
        val clean = text.replace(WHITESPACE, " ").trim()
        if (maxChars <= 0) return ""
        if (clean.length <= maxChars) return clean
        val cut = clean.substring(0, maxChars)
        val sentenceEnd = cut.indexOfLast { it in TERMINATORS }
        if (sentenceEnd >= maxChars / 2) return cut.substring(0, sentenceEnd + 1)
        // The character after the cut tells whether the last word is whole.
        if (clean[maxChars] == ' ') return cut.trimEnd()
        val space = cut.lastIndexOf(' ')
        return if (space > 0) cut.substring(0, space).trimEnd() else cut
    }

    /** The last [maxChars] of [text], starting on a whole word. Whitespace is collapsed first. */
    fun clipStart(text: String, maxChars: Int): String {
        val clean = text.replace(WHITESPACE, " ").trim()
        if (maxChars <= 0) return ""
        if (clean.length <= maxChars) return clean
        val from = clean.length - maxChars
        if (clean[from - 1] == ' ') return clean.substring(from).trimStart()
        val space = clean.indexOf(' ', from)
        return if (space in 0 until clean.length - 1) clean.substring(space + 1) else clean.substring(from)
    }

    /**
     * True when a generated answer ends by asking the learner something: its last sentence ends
     * in a question mark, or, since Hindi and Hinglish questions are often written with a full
     * stop or a danda or nothing at all, it carries a question word ("kya", "kaise", "batao").
     */
    fun endsWithQuestion(text: String): Boolean {
        val trimmed = text.trim().trimEnd { it.isWhitespace() || it in CLOSERS }
        if (trimmed.isEmpty()) return false
        if (trimmed.last() in QUESTION_MARKS) return true
        val last = sentences(trimmed).lastOrNull() ?: return false
        if (last.trimEnd { it in CLOSERS }.lastOrNull()?.let { it in QUESTION_MARKS } == true) return true
        return IntentRouter.normalize(last).split(' ').any { it in QUESTION_WORDS }
    }

    /** True when the dot at [dot] belongs to numbering, an initial or an abbreviation. */
    private fun isNotSentenceEnd(text: String, sentenceStart: Int, dot: Int): Boolean {
        var from = dot
        while (from > sentenceStart && text[from - 1] != ' ') from--
        val token = text.substring(from, dot).trimStart { it in OPENERS }
        if (token.isEmpty()) return false
        val startsSentence = text.substring(sentenceStart, from).isBlank()
        return when {
            token.all { it.isDigit() } -> startsSentence
            token.length == 1 && token[0].isLetter() -> token[0].isUpperCase() || startsSentence
            else -> token.lowercase() in ABBREVIATIONS
        }
    }

    private val WHITESPACE = Regex("\\s+")

    private const val TERMINATORS = ".?!।॥？！۔؟"
    private const val QUESTION_MARKS = "?？؟"
    private const val CLOSERS = "\"'”’)]»"
    private const val OPENERS = "\"'“‘(["
    private const val TRAILING_JOINERS = ",;:-–—"

    private val ABBREVIATIONS = setOf(
        "fig", "figs", "eq", "eqn", "e.g", "i.e", "eg", "ie", "viz", "cf", "vs", "dr", "mr",
        "mrs", "ms", "prof", "sr", "jr", "st", "approx", "ch", "sec", "vol", "pp", "nos",
    )

    /** Words that make the closing sentence of an answer a question even without a "?". */
    private val QUESTION_WORDS = setOf(
        "kya", "kyun", "kyon", "kyu", "kaise", "kaisa", "kaisi", "kaun", "kaunsa", "kaunsi",
        "kaunse", "kitna", "kitni", "kitne", "kab", "kahan", "kidhar", "kis", "kisne", "kisko",
        "kiska", "kiski", "kiske", "batao", "bataiye", "bataiyega", "bataoge", "bataenge",
        "क्या", "क्यों", "कैसे", "कैसा", "कैसी", "कौन", "कौनसा", "कौनसी", "कितना", "कितनी", "कितने",
        "कब", "कहाँ", "कहां", "किस", "किसने", "किसको", "बताओ", "बताइए", "बताइये",
        "என்ன", "ஏன்", "எப்படி", "எது", "யார்", "எங்கே", "எப்போது", "சொல்லுங்கள்",
    )
}
