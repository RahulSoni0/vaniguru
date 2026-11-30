package com.vaniguru.app.domain

/**
 * Did an answer actually use the textbook passages it was given? (docs/KRD.md §11.2)
 *
 * The model is asked to say so with a hidden tag, but a 2B model leaves the tag out most of the
 * time. For an untagged answer this decides instead, from the words themselves: an answer that
 * used a passage repeats its specific words ("frequency", "vibration", "331"); an answer from the
 * model's own knowledge ("France ki rajdhani Paris hai") does not. Words the learner said are not
 * counted, since every answer repeats the question. Pure Kotlin.
 */
object Attribution {

    /** Share of the answer's own content words that must occur in the passages. */
    const val MIN_SHARE = 0.2

    /** And at least this many of them. */
    const val MIN_SHARED = 1

    fun usesPassages(answer: String, question: String, passages: List<String>): Boolean {
        if (passages.isEmpty()) return false
        val asked = words(question)
        val own = words(answer).filter { it !in asked }.toSet()
        if (own.isEmpty()) return false
        val pool = passages.joinToString(" ").lowercase()
        val shared = own.count { pool.contains(it) }
        return shared >= MIN_SHARED && shared.toDouble() / own.size >= MIN_SHARE
    }

    private fun words(text: String): Set<String> =
        // \p{M}: Devanagari and Tamil vowel signs are marks, not letters.
        text.lowercase().split(Regex("[^\\p{L}\\p{M}\\p{N}]+"))
            // Single digits ("7 din") are everywhere; multi-digit numbers ("331", "1789") are evidence.
            .filter { (it.length >= 4 || (it.length >= 2 && it.all(Char::isDigit))) && it !in COMMON }
            .toSet()

    /** Frequent Hinglish/English words that say nothing about where an answer came from. */
    private val COMMON = setOf(
        "hota", "hoti", "hote", "hain", "karta", "karti", "karte", "kehte", "jaata", "jaati", "jaate", "matlab",
        "yaani", "lekin", "kyunki", "isliye", "aapko", "humein", "jaise", "bahut", "zyada", "sabse", "wala", "wali",
        "this", "that", "with", "from", "have", "which", "when", "what", "there", "their", "they", "also", "very",
        "more", "into", "about", "your", "will", "been", "were", "than", "then", "them", "these", "those", "such",
        "pata", "batao", "samjho", "socho", "example", "important",
        // Hinglish function words of four letters or more.
        "zyada", "jyada", "kitna", "kitni", "kitne", "kaise", "kaisa", "kaisi", "kyun", "kyon", "yahan", "wahan",
        "agar", "toh", "phir", "abhi", "sirf", "bhee", "nahin", "unka", "unki", "unke", "iska", "iski", "iske",
        "uska", "uski", "uske", "hamare", "hamara", "humare", "humara", "tumhe", "aapke", "apne", "apna", "apni",
        "wajah", "tarah", "baat", "cheez", "cheezein", "liye", "saath", "pehle", "baad", "andar", "bahar", "upar",
        "neeche", "rehta", "rehti", "rehte", "milta", "milti", "milte", "banta", "banti", "bante", "lagta", "lagti",
        "dekho", "suno", "chahiye", "sakta", "sakti", "sakte", "wala", "wale", "hogi", "hoga", "honge", "raha",
        "rahi", "rahe", "gaya", "gayi", "gaye", "diya", "kiya", "kiye", "karo", "kariye", "jaao", "aata", "aati",
    )
}
