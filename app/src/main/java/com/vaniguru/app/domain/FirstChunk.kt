package com.vaniguru.app.domain

/**
 * Where the first spoken chunk of a generated answer may end before its sentence does
 * (docs/VOICE_PLAN.md A1, PM rule V-3). Pure Kotlin.
 *
 * Every streaming stage (meta filter, trailing-question filter, TTS chunker) used to release
 * whole sentences only, so on the Galaxy S9+ (~5 tokens/s) the first word waited for the whole
 * first sentence (~4.9 s after the first token). The first chunk may now end:
 *
 * - at a clause mark (`,` `;` `:` `—` `–`) followed by whitespace, once it has at least
 *   [MIN_WORDS] words (`reason=clause`), or
 * - after word [CAP_WORDS] (`reason=cap`), but only at a "safe" word boundary: never right after
 *   a number, a one-letter symbol, an operator or a function word ("ke", "of", "the"), never
 *   before a number, unit or operator, never inside brackets. A cap that finds no safe end by
 *   word [MAX_WORDS] gives up and the sentence is released whole, as before.
 *
 * Text that already holds a sentence end (`.` `?` `!` `।` followed by whitespace) is never split
 * here: the sentence path releases it at once. Text holding a `?` is never split either.
 * After the first chunk everything goes back to whole sentences.
 */
object FirstChunk {

    const val MIN_WORDS = 6
    const val CAP_WORDS = 8
    const val MAX_WORDS = 12

    enum class Reason(val marker: String) { CLAUSE("clause"), CAP("cap") }

    /** [end] is the index just past the chunk (its trailing whitespace included). */
    data class Split(val end: Int, val words: Int, val reason: Reason)

    /**
     * The first-chunk split of [text], or null when it must wait (or be released whole).
     *
     * @param upstreamCut [text] was already cut by an earlier stage that ran this same rule, so
     *   text ending in whitespace right after the cap word is a finished chunk (the earlier stage
     *   already checked the word that follows).
     */
    fun find(text: CharSequence, upstreamCut: Boolean = false): Split? {
        var i = 0
        val n = text.length
        var words = 0
        var depth = 0
        while (i < n) {
            while (i < n && text[i].isWhitespace()) i++
            if (i >= n) return null
            val start = i
            while (i < n && !text[i].isWhitespace()) i++
            val word = text.subSequence(start, i).toString()
            words++
            for (c in word) {
                if (c == '(' || c == '[' || c == '{') depth++
                if ((c == ')' || c == ']' || c == '}') && depth > 0) depth--
                if (c == '?' || c == '؟' || c == '？') return null
            }
            // Not followed by whitespace yet: the next token decides ("3," then "5").
            if (i >= n) return null
            val last = word.last()
            if (last in SENTENCE_ENDS) return null
            if (words > MAX_WORDS) return null
            var next = i
            while (next < n && text[next].isWhitespace()) next++
            if (words >= MIN_WORDS && depth == 0 && last in CLAUSE_MARKS && word.length > 1 &&
                !isNumeric(word.dropLast(1))
            ) {
                return Split(next, words, Reason.CLAUSE)
            }
            if (words >= CAP_WORDS && depth == 0) {
                // The cap needs to see the first character of the next word.
                if (next >= n) {
                    return if (upstreamCut && isSafeEnd(word)) Split(next, words, Reason.CAP) else null
                }
                val following = nextWord(text, next)
                if (isSafeEnd(word) && isSafeStart(following)) return Split(next, words, Reason.CAP)
            }
        }
        return null
    }

    /** Words in [text], as the `tts.first_chunk words=` marker counts them. */
    fun countWords(text: CharSequence): Int = text.split(WHITESPACE).count { it.isNotEmpty() }

    private fun nextWord(text: CharSequence, from: Int): String {
        var j = from
        while (j < text.length && !text[j].isWhitespace()) j++
        return text.subSequence(from, j).toString()
    }

    private fun isSafeEnd(word: String): Boolean {
        val bare = word.trim { !it.isLetterOrDigit() }
        if (bare.isEmpty()) return false
        if (bare.length == 1) return false
        if (isNumeric(bare) || bare.any { it.isDigit() }) return false
        if (word.last() in OPERATORS || word.first() in OPERATORS) return false
        return bare.lowercase() !in WEAK_ENDS
    }

    private fun isSafeStart(word: String): Boolean {
        if (word.isEmpty()) return false
        val first = word.first()
        if (first.isDigit() || first in OPERATORS || first in CLAUSE_MARKS || first in SENTENCE_ENDS) return false
        val bare = word.trim { !it.isLetterOrDigit() }
        if (bare.length <= 1) return false
        val lower = bare.lowercase()
        // "... unit watt hoti | hai." would cut one word before the sentence ends.
        return lower !in UNITS && lower !in AUXILIARIES
    }

    /** Words that finish the clause before them: never the first word after a cut. */
    private val AUXILIARIES = setOf(
        "hai", "hain", "hota", "hoti", "hote", "hoga", "hogi", "honge", "tha", "thi", "the", "jata", "jati", "jate",
        "raha", "rahi", "rahe", "sakta", "sakti", "sakte", "is", "are", "was", "were", "be", "been",
        "hua", "hui", "hue", "gaya", "gayi", "gaye", "diya", "liya",
        // Postpositions belong to the word before them ("do levels | mein banti hai").
        "mein", "me", "ko", "se", "ka", "ki", "ke", "par", "pe", "tak", "wala", "wali", "wale",
        "में", "को", "से", "का", "की", "के", "पर", "तक",
        "है", "हैं", "था", "थी", "थे", "होता", "होती", "होते", "जाता", "जाती", "जाते",
    )

    private fun isNumeric(text: String): Boolean =
        text.isNotEmpty() && text.any { it.isDigit() } && text.all { it.isDigit() || it == '.' || it == ',' || it == '/' }

    private val WHITESPACE = Regex("\\s+")

    private const val SENTENCE_ENDS = ".?!।॥۔؟？！"
    private const val CLAUSE_MARKS = ",;:—–،"
    private const val OPERATORS = "=+×*/÷-−^<>%"

    /** Ending the first chunk on these sounds broken off ("Resistance ki"). */
    private val WEAK_ENDS = setOf(
        // Hinglish
        "ke", "ki", "ka", "ko", "se", "mein", "me", "par", "pe", "aur", "ya", "jo", "jab", "agar", "toh", "to",
        "ek", "is", "us", "iska", "uska", "yeh", "ye", "woh", "wo", "hi", "bhi", "na", "nahi", "jaise", "kyunki",
        // English
        "the", "a", "an", "of", "and", "or", "in", "on", "at", "to", "for", "by", "with", "from", "as", "that",
        "which", "who", "its", "their", "his", "her", "this", "these", "those", "than", "into", "per", "very",
        "are", "was", "were", "be", "been", "not", "no", "when", "if", "because", "so", "but",
        // Hindi
        "के", "की", "का", "को", "से", "में", "पर", "और", "या", "जो", "जब", "अगर", "तो", "एक", "यह", "वह", "भी",
        "ही", "न", "नहीं", "जैसे", "क्योंकि", "इस", "उस",
    )

    /** A unit right after the cap would split a quantity ("2 ohm"). */
    private val UNITS = setOf(
        "ohm", "ohms", "volt", "volts", "v", "a", "amp", "ampere", "amperes", "watt", "watts", "w", "kw", "kwh",
        "j", "joule", "joules", "m", "cm", "mm", "km", "kg", "g", "mg", "s", "sec", "second", "seconds",
        "hz", "n", "newton", "pa", "c", "k", "mol", "l", "ml", "percent",
    )
}
