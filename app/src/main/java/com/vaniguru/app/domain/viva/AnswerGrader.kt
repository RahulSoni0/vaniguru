package com.vaniguru.app.domain.viva

import java.text.Normalizer
import java.util.Locale

enum class Band { PASS, PARTLY, WRONG }

/** One graded answer (docs/VIVA_SPEC.md §6.1). */
data class Grade(
    val score: Double,
    val band: Band,
    val got: List<KeyPoint> = emptyList(),
    val missed: List<KeyPoint> = emptyList(),
    val contradicted: Boolean = false,
    val usedModel: Boolean = false,
) {
    val pass: Boolean get() = band == Band.PASS

    companion object {
        fun of(score: Double, contradicted: Boolean = false, got: List<KeyPoint> = emptyList(), missed: List<KeyPoint> = emptyList(), usedModel: Boolean = false): Grade {
            val band = when {
                score >= PASS_AT && !contradicted -> Band.PASS
                score >= PARTLY_AT -> Band.PARTLY
                else -> Band.WRONG
            }
            return Grade(score, band, got, missed, contradicted, usedModel)
        }

        const val PASS_AT = 0.60
        const val PARTLY_AT = 0.30
    }
}

/**
 * The one grader for viva items and lesson checks (docs/VIVA_SPEC.md §6). Pure Kotlin.
 *
 * Objective items are exact on the option index. A spoken MCQ answer is read as a letter
 * ("C", "si", "सी", "option C"), an ordinal ("teesra", "third") or the option text (token overlap
 * ≥ 0.6 with one option and a 0.3 margin). Open items use the 60% rule over their key points:
 * an alias found after normalisation is full credit, a near miss (edit distance 1 on a word of
 * five letters or more) half; a `wrong` alias of a must point contradicts it.
 */
object AnswerGrader {

    /** The option index a spoken answer names, or null when it is not clear. */
    fun parseOption(answer: String, options: List<String>, spokenOptions: List<String> = emptyList()): Int? {
        val words = normalise(answer).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return null
        // A letter or ordinal said on its own or as "option c" / "c hai" / "jawab c".
        val meaningful = words.filter { it !in FILLERS }
        if (meaningful.size <= 2) {
            for (word in meaningful) {
                LETTERS[word]?.let { if (it in options.indices) return it }
                ORDINALS[word]?.let { if (it in options.indices) return it }
            }
        }
        // The option text itself.
        val said = meaningful.toSet()
        if (said.isEmpty()) return null
        val overlaps = options.indices.map { i ->
            val keys = (tokens(options[i]) + tokens(spokenOptions.getOrNull(i).orEmpty())).toSet()
            if (keys.isEmpty()) 0.0 else keys.count { it in said }.toDouble() / keys.size
        }
        val best = overlaps.indices.maxByOrNull { overlaps[it] } ?: return null
        val second = overlaps.filterIndexed { i, _ -> i != best }.maxOrNull() ?: 0.0
        if (overlaps[best] >= 0.6 && overlaps[best] - second >= 0.3) return best
        // A letter inside a longer sentence ("mera jawab option c hai").
        val letters = meaningful.mapNotNull { LETTERS[it] ?: ORDINALS[it] }.distinct().filter { it in options.indices }
        return letters.singleOrNull()
    }

    fun gradeOption(item: VivaItem, index: Int?): Grade =
        Grade.of(if (index != null && index == item.answerIndex) 1.0 else 0.0)

    /** True/false or a single fill-in word, by normalised equality or alias. */
    fun gradeShortText(item: VivaItem, answer: String): Grade {
        val key = item.answerText ?: return Grade.of(0.0)
        val said = normalise(answer)
        if (item.type == VivaItemType.TF) {
            val truth = key.trim().lowercase(Locale.ROOT) in TRUE_WORDS
            val words = said.split(' ')
            val saysTrue = words.any { it in TRUE_WORDS }
            val saysFalse = words.any { it in FALSE_WORDS }
            if (saysTrue == saysFalse) return Grade.of(0.0)
            return Grade.of(if (saysTrue == truth) 1.0 else 0.0)
        }
        val keys = normalise(key).split(' ').filter { it.isNotEmpty() && it !in FILLERS }
        if (keys.isEmpty()) return Grade.of(0.0)
        val words = said.split(' ').toSet()
        val hits = keys.count { it in words }
        return Grade.of(hits.toDouble() / keys.size)
    }

    /**
     * Lexical credit per key point (VIVA_SPEC §6.3): 1 for an alias or the point's own words,
     * 0.5 for a near miss only, 0 otherwise. Returns the credits in key-point order and whether
     * a must point was contradicted.
     */
    fun lexical(item: VivaItem, answer: String): Pair<List<Double>, Boolean> {
        val said = " ${normalise(answer)} "
        val words = said.trim().split(' ').filter { it.isNotEmpty() }
        var contradicted = false
        val credits = item.keyPoints.map { point ->
            val phrases = point.alias.map { normalise(it) }.filter { it.isNotEmpty() }
            val full = phrases.any { phrase -> phrase.length >= 3 && " $phrase " in said }
            val fuzzy = !full && phrases.any { phrase ->
                val parts = phrase.split(' ')
                parts.size == 1 && phrase.length >= 5 && words.any { it.length >= 5 && editDistanceAtMostOne(it, phrase) }
            }
            if (point.must && point.wrong.any { w -> normalise(w).let { it.length >= 3 && " $it " in said } }) contradicted = true
            when {
                full -> 1.0
                fuzzy -> 0.5
                else -> 0.0
            }
        }
        return credits to contradicted
    }

    /**
     * The open-answer grade from lexical credits and, when there was one, the model judge's
     * verdicts ('Y', 'N', 'X' per key point). Model-only passes need three content words.
     */
    fun gradeOpen(item: VivaItem, answer: String, judge: List<Char>? = null): Grade {
        val points = item.keyPoints
        if (points.isEmpty()) {
            // No key points: compare with the reference answer's words.
            val ref = tokens(item.refAnswer)
            if (ref.isEmpty()) return Grade.of(0.0)
            val said = tokens(answer).toSet()
            return Grade.of(ref.count { it in said }.toDouble() / ref.size)
        }
        if (isEmptyAnswer(answer)) return Grade.of(0.0, missed = points)
        val (credits, lexContradicted) = lexical(item, answer)
        var contradicted = lexContradicted
        var usedModel = false
        val final = credits.mapIndexed { i, c ->
            val verdict = judge?.getOrNull(i)
            when (verdict) {
                'Y' -> { usedModel = true; maxOf(c, 1.0) }
                'X' -> { usedModel = true; if (points[i].must) contradicted = true; c }
                else -> c
            }
        }
        val lexScore = credits.indices.sumOf { credits[it] * points[it].weight }
        var score = final.indices.sumOf { final[it] * points[it].weight }
        if (lexScore == 0.0 && score >= Grade.PASS_AT && contentWords(answer) < 3) score = minOf(score, 0.5)
        val got = points.filterIndexed { i, _ -> final[i] >= 1.0 }
        val missed = points.filterIndexed { i, _ -> final[i] < 1.0 }
        return Grade.of(score, contradicted, got, missed, usedModel)
    }

    /** Lexical score alone, to decide whether the model judge is needed (VIVA_SPEC §6.4). */
    fun lexicalScore(item: VivaItem, answer: String): Double {
        val (credits, _) = lexical(item, answer)
        return credits.indices.sumOf { credits[it] * item.keyPoints[it].weight }
    }

    /** "1Y 2N 3X", "1:Y,2:N" or "Y N" → per-point verdicts; null when unreadable. */
    fun parseJudge(reply: String, points: Int): List<Char>? {
        val upper = reply.uppercase(Locale.ROOT)
        val numbered = Regex("(\\d+)\\s*[:.)-]?\\s*([YNX])").findAll(upper).associate { it.groupValues[1].toInt() to it.groupValues[2][0] }
        if (numbered.isNotEmpty()) {
            val list = (1..points).map { numbered[it] ?: 'N' }
            return if (numbered.keys.any { it in 1..points }) list else null
        }
        val bare = Regex("\\b([YNX])\\b").findAll(upper).map { it.groupValues[1][0] }.toList()
        return if (bare.size >= points) bare.take(points) else null
    }

    fun isEmptyAnswer(answer: String): Boolean {
        val words = normalise(answer).split(' ').filter { it.isNotEmpty() && it !in FILLERS }
        if (words.isEmpty()) return true
        val joined = words.joinToString(" ")
        return DONT_KNOW.any { joined == it || joined.startsWith("$it ") || joined.endsWith(" $it") }
    }

    fun contentWords(answer: String): Int = normalise(answer).split(' ').count { it.length >= 3 && it !in FILLERS }

    /** Lower-case, accents and punctuation off, Devanagari folded to rough Roman (VIVA_SPEC §6.2). */
    fun normalise(text: String): String {
        val lowered = text.lowercase(Locale.ROOT)
        val folded = StringBuilder()
        for (c in lowered) folded.append(DEVANAGARI[c] ?: c.toString())
        val ascii = Normalizer.normalize(folded, Normalizer.Form.NFD).replace(MARKS, "")
        return ascii.replace(NON_WORD, " ").replace(SPACES, " ").trim()
    }

    private fun tokens(text: String): List<String> =
        normalise(text).split(' ').filter { it.length >= 2 && it !in FILLERS }

    private fun editDistanceAtMostOne(a: String, b: String): Boolean {
        if (a == b) return true
        if (kotlin.math.abs(a.length - b.length) > 1) return false
        var i = 0
        var j = 0
        var edits = 0
        while (i < a.length && j < b.length) {
            if (a[i] == b[j]) {
                i++; j++
                continue
            }
            if (++edits > 1) return false
            when {
                a.length > b.length -> i++
                a.length < b.length -> j++
                else -> { i++; j++ }
            }
        }
        return edits + (a.length - i) + (b.length - j) <= 1
    }

    private val MARKS = Regex("\\p{Mn}+")
    private val NON_WORD = Regex("[^\\p{L}\\p{Nd}]+")
    private val SPACES = Regex("\\s+")

    private val LETTERS = mapOf(
        "a" to 0, "b" to 1, "c" to 2, "d" to 3, "e" to 4,
        "ae" to 0, "ay" to 0, "ee" to 0, "bee" to 1, "bi" to 1, "be" to 1, "si" to 2, "see" to 2, "sea" to 2, "ci" to 2,
        "di" to 3, "dee" to 3, "de" to 3,
        // Devanagari letters folded by normalise(): ए बी सी डी
        "e" to 0, "bi" to 1, "si" to 2, "di" to 3,
    )
    private val ORDINALS = mapOf(
        "first" to 0, "second" to 1, "third" to 2, "fourth" to 3,
        "pehla" to 0, "pahla" to 0, "pehle" to 0, "pahle" to 0, "doosra" to 1, "dusra" to 1, "doosre" to 1, "dusre" to 1,
        "teesra" to 2, "tisra" to 2, "teesre" to 2, "tisre" to 2, "chautha" to 3, "chauthe" to 3,
        "one" to 0, "two" to 1, "three" to 2, "four" to 3, "ek" to 0, "do" to 1, "teen" to 2, "char" to 3, "chaar" to 3,
        "1" to 0, "2" to 1, "3" to 2, "4" to 3,
    )
    private val TRUE_WORDS = setOf("true", "sahi", "sahee", "correct", "right", "haan", "han", "yes", "theek", "thik", "sach", "saty", "satya")
    private val FALSE_WORDS = setOf("false", "galat", "galt", "wrong", "nahi", "nahin", "no", "jhooth", "jhuth", "asaty", "asatya")
    private val FILLERS = setOf(
        "umm", "um", "uh", "haan", "toh", "to", "matlab", "ki", "hai", "hain", "hota", "hoti", "is", "the", "an",
        "answer", "jawab", "mera", "option", "sir", "maam", "madam", "wala", "wali", "vala", "vali", "ka", "ke",
    )
    private val DONT_KNOW = listOf("pata nahi", "pata nahin", "nahi pata", "nahin pata", "malum nahi", "maloom nahi", "i don t know", "dont know", "don t know", "no idea", "pta nhi", "pata nhi")

    /** A rough Devanagari → Roman table; vowel signs fold to their vowel, nukta and virama drop. */
    private val DEVANAGARI: Map<Char, String> = buildMap {
        val pairs = listOf(
            "अ" to "a", "आ" to "a", "इ" to "i", "ई" to "i", "उ" to "u", "ऊ" to "u", "ए" to "e", "ऐ" to "ai", "ओ" to "o", "औ" to "au", "ऋ" to "ri",
            "क" to "k", "ख" to "kh", "ग" to "g", "घ" to "gh", "ङ" to "n", "च" to "ch", "छ" to "chh", "ज" to "j", "झ" to "jh", "ञ" to "n",
            "ट" to "t", "ठ" to "th", "ड" to "d", "ढ" to "dh", "ण" to "n", "त" to "t", "थ" to "th", "द" to "d", "ध" to "dh", "न" to "n",
            "प" to "p", "फ" to "ph", "ब" to "b", "भ" to "bh", "म" to "m", "य" to "y", "र" to "r", "ल" to "l", "व" to "v",
            "श" to "sh", "ष" to "sh", "स" to "s", "ह" to "h",
            "ा" to "a", "ि" to "i", "ी" to "i", "ु" to "u", "ू" to "u", "े" to "e", "ै" to "ai", "ो" to "o", "ौ" to "au", "ृ" to "ri",
            "ं" to "n", "ँ" to "n", "ः" to "h", "्" to "", "़" to "",
            "०" to "0", "१" to "1", "२" to "2", "३" to "3", "४" to "4", "५" to "5", "६" to "6", "७" to "7", "८" to "8", "९" to "9",
        )
        for ((k, v) in pairs) put(k[0], v)
    }
}
