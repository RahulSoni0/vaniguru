package com.vaniguru.app.domain

import java.util.Locale

/**
 * docs/VOICE_PLAN.md A7: the sentences of a passage that matter for the question, instead of
 * its head. A chunk is ~800 characters but only ~300 fit the phone's fast prefill, and the
 * sentence that answers the question is often not the first one.
 *
 * Sentences are scored by how many of the question's content words they contain (BM25-like:
 * rarer words in the chunk count more); the best ones are kept, up to the budget, and put back
 * in book order. A question that shares no word with the passage gets the head of the passage,
 * as before. Pure Kotlin.
 */
object PassageFocus {

    fun best(text: String, question: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        val keys = keysOf(question)
        if (keys.isEmpty()) return TextShaping.clip(text, maxChars)
        val sentences = TextShaping.sentences(text).filter { it.isNotBlank() }
        if (sentences.size < 2) return TextShaping.clip(text, maxChars)
        val words = sentences.map { keysOf(it) }
        // How many sentences hold each key: a key in every sentence says little.
        val df = keys.associateWith { key -> words.count { key in it }.coerceAtLeast(1) }
        val scores = words.map { sentenceWords ->
            keys.sumOf { key -> if (key in sentenceWords) 1.0 + 1.0 / df.getValue(key) else 0.0 }
        }
        if (scores.all { it == 0.0 }) return TextShaping.clip(text, maxChars)
        val order = sentences.indices.sortedWith(compareByDescending<Int> { scores[it] }.thenBy { it })
        val chosen = ArrayList<Int>()
        var used = 0
        for (index in order) {
            if (scores[index] == 0.0 && chosen.isNotEmpty()) break
            val length = sentences[index].length + 1
            if (used + length > maxChars) {
                if (chosen.isEmpty()) return TextShaping.clip(sentences[index], maxChars)
                continue
            }
            chosen += index
            used += length
            if (chosen.size >= MAX_SENTENCES) break
        }
        // Room left: the sentence right after the best one usually carries on its thought.
        val top = chosen.first()
        val nextOne = top + 1
        if (nextOne < sentences.size && nextOne !in chosen && used + sentences[nextOne].length + 1 <= maxChars &&
            chosen.size < MAX_SENTENCES
        ) {
            chosen += nextOne
        }
        return chosen.sorted().joinToString(" ") { sentences[it].trim() }
    }

    /** Lower-case content words of three letters or more, minus the commonest function words. */
    internal fun keysOf(text: String): Set<String> =
        text.lowercase(Locale.ROOT)
            .split(NON_WORD)
            .filter { it.length >= MIN_KEY_LENGTH && it !in STOP }
            .map { stem(it) }
            .toSet()

    private fun stem(word: String): String = when {
        word.length > 4 && word.endsWith("ies") -> word.dropLast(3) + "y"
        word.length > 3 && word.endsWith("s") && !word.endsWith("ss") -> word.dropLast(1)
        else -> word
    }

    private const val MAX_SENTENCES = 3
    private const val MIN_KEY_LENGTH = 3
    private val NON_WORD = Regex("[^\\p{L}\\p{Nd}]+")
    private val STOP = setOf(
        "the", "and", "for", "are", "was", "were", "with", "that", "this", "from", "which", "what", "why",
        "how", "when", "where", "who", "its", "has", "have", "can", "will", "into", "than", "then", "also",
        "kya", "hai", "hain", "hota", "hoti", "hote", "kaise", "kyun", "kyon", "batao", "bataiye", "samjhao",
        "mein", "aur", "yeh", "kis", "kaun", "kitna", "kitni", "kitne", "class", "chapter", "science",
        "explain", "tell", "about", "please", "ka", "ki", "ke", "को", "का", "की", "के", "है", "क्या", "में",
    )
}
