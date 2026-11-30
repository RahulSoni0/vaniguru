package com.vaniguru.app.domain

/**
 * Exact answers to spoken two-number sums (docs/KRD.md §11.2): "barah guna barah", "12 times 12",
 * "100 mein se 37 ghata", "बारह गुणा बारह". A 2B model gets these wrong often enough to matter,
 * and a calculator never does. Pure Kotlin; anything it does not recognise returns null and goes
 * to the model as before.
 */
object Arithmetic {

    enum class Op(val hinglish: String, val hindi: String, val english: String, val symbol: String) {
        TIMES("guna", "गुणा", "times", "×"),
        PLUS("plus", "धन", "plus", "+"),
        MINUS("minus", "घटा", "minus", "−"),
        DIVIDE("bhaag", "भाग", "divided by", "÷"),
    }

    data class Sum(val a: Long, val op: Op, val b: Long) {
        /** Null for division that is not exact or by zero: those go to the model. */
        val result: Long?
            get() = when (op) {
                Op.TIMES -> a * b
                Op.PLUS -> a + b
                Op.MINUS -> a - b
                Op.DIVIDE -> if (b != 0L && a % b == 0L) a / b else null
            }
    }

    /** The sum [transcript] asks for, or null when it is not a plain two-number sum. */
    fun parse(transcript: String): Sum? {
        val words = transcript.lowercase()
            .replace(Regex("(\\d)\\s*([x×*+÷/−-])\\s*(\\d)"), "$1 $2 $3")
            .replace(Regex("[^\\p{L}\\p{M}\\p{N}×*+÷/−\\- ]"), " ")
            .split(Regex("\\s+")).filter { it.isNotEmpty() }
        val numbers = ArrayList<Pair<Int, Long>>()
        var op: Op? = null
        var opIndex = -1
        for ((i, w) in words.withIndex()) {
            val n = number(w)
            if (n != null) { numbers += i to n; continue }
            val o = OPERATORS[w]
            if (o != null && op == null) { op = o; opIndex = i }
        }
        if (op == null || numbers.size != 2) return null
        val (first, second) = numbers
        // "100 mein se 37 ghata": the operator follows both numbers.
        val ordered = first.first < opIndex && second.first > opIndex
        val trailing = opIndex > second.first && op == Op.MINUS
        if (!ordered && !trailing) return null
        val content = words.count { number(it) == null && OPERATORS[it] == null && it !in FILLER }
        if (content > 0) return null
        return Sum(first.second, op, second.second)
    }

    /** The spoken answer, or null when [sum] has no exact result. */
    fun answer(sum: Sum, language: AppLanguage): String? {
        val r = sum.result ?: return null
        return when (language) {
            AppLanguage.HINGLISH -> "${sum.a} ${sum.op.hinglish} ${sum.b} ka jawab $r hai."
            AppLanguage.HINDI -> "${sum.a} ${sum.op.hindi} ${sum.b} का उत्तर $r है।"
            AppLanguage.TAMIL -> "${sum.a} ${sum.op.symbol} ${sum.b} = $r."
            AppLanguage.ENGLISH -> "${sum.a} ${sum.op.english} ${sum.b} is $r."
            // The ten newer languages (docs/REVAMP_SPEC.md §00.6.2): digits and the sign, which
            // every voice reads in its own language. [MT] a worded template per language is P1.
            else -> "${sum.a} ${sum.op.symbol} ${sum.b} = $r."
        }
    }

    private fun number(word: String): Long? = word.toLongOrNull()?.takeIf { it in 0..1_000_000 } ?: NUMBER_WORDS[word]

    private val OPERATORS: Map<String, Op> = buildMap {
        listOf("guna", "gunaa", "gunah", "times", "into", "x", "×", "*", "multiply", "multiplied", "गुणा", "गुना").forEach { put(it, Op.TIMES) }
        listOf("plus", "jama", "jod", "jodo", "+", "added", "धन", "जमा", "जोड़").forEach { put(it, Op.PLUS) }
        listOf("minus", "ghata", "ghatao", "ghataya", "−", "-", "subtract", "घटा", "घटाओ").forEach { put(it, Op.MINUS) }
        listOf("bhaag", "bhag", "divide", "divided", "÷", "/", "भाग").forEach { put(it, Op.DIVIDE) }
    }

    /** Words a sum question may contain besides numbers and the operator. */
    private val FILLER = setOf(
        "kitna", "kitne", "kitni", "hota", "hote", "hoti", "hai", "hain", "kya", "ka", "ki", "ke", "jawab", "batao",
        "mein", "me", "se", "by", "what", "is", "equals", "equal", "to", "the", "of", "answer", "how", "much", "and",
        "बराबर", "कितना", "होता", "है", "क्या", "में", "से", "का", "उत्तर",
    )

    private val NUMBER_WORDS: Map<String, Long> = buildMap {
        val hinglish = listOf(
            "shunya", "ek", "do", "teen", "char", "paanch", "chhah", "saat", "aath", "nau", "das",
            "gyarah", "barah", "terah", "chaudah", "pandrah", "solah", "satrah", "atharah", "unnis", "bees",
        )
        hinglish.forEachIndexed { i, w -> put(w, i.toLong()) }
        mapOf("chaar" to 4, "panch" to 5, "chhe" to 6, "che" to 6, "chah" to 6, "aathh" to 8, "gyaarah" to 11,
            "baarah" to 12, "baara" to 12, "tera" to 13, "chauda" to 14, "pandra" to 15, "sola" to 16, "satra" to 17,
            "athara" to 18, "unees" to 19, "tees" to 30, "chalis" to 40, "chaalis" to 40, "pachas" to 50, "pachaas" to 50,
            "saath" to 60, "sattar" to 70, "assi" to 80, "nabbe" to 90, "sau" to 100, "hazaar" to 1000, "hazar" to 1000,
            "pachchis" to 25, "pachees" to 25, "pachis" to 25,
        ).forEach { (w, n) -> put(w, n.toLong()) }
        listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
            "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty",
        ).forEachIndexed { i, w -> put(w, i.toLong()) }
        mapOf("thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60, "seventy" to 70, "eighty" to 80,
            "ninety" to 90, "hundred" to 100, "thousand" to 1000).forEach { (w, n) -> put(w, n.toLong()) }
        listOf("शून्य", "एक", "दो", "तीन", "चार", "पाँच", "छह", "सात", "आठ", "नौ", "दस", "ग्यारह", "बारह", "तेरह",
            "चौदह", "पंद्रह", "सोलह", "सत्रह", "अठारह", "उन्नीस", "बीस").forEachIndexed { i, w -> put(w, i.toLong()) }
        mapOf("पांच" to 5, "सौ" to 100, "पचास" to 50, "हज़ार" to 1000, "हजार" to 1000).forEach { (w, n) -> put(w, n.toLong()) }
    }
}
