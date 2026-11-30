package com.vaniguru.app.domain

import java.text.Normalizer
import java.util.Locale

/**
 * docs/VOICE_PLAN.md A5 with PM ruling V-4: match a spoken question to the precomputed
 * `answer_cache` on `question_key` (the same key the Mac build writes, tools/viva/
 * build_answer_cache.py `qkey`) plus the chapter guard: the cached answer is used only when
 * the retrieved top passage is from the same chapter. Pure Kotlin.
 */
object AnswerCacheMatcher {

    /** Jaccard similarity of the key sets needed for a hit. */
    const val MIN_SCORE = 0.8

    data class Match(val answer: CachedAnswer, val score: Double)

    /** The best cached answer for [question], or null. [top] is the retrieved best passage. */
    fun match(question: String, candidates: List<CachedAnswer>, top: Passage?): Match? {
        if (top == null) return null
        val key = keyOf(question)
        if (key.size < MIN_KEY_WORDS) return null
        return candidates.asSequence()
            .filter { it.grade == top.grade && it.subject == top.subject && it.book == top.book && it.chapter == top.chapter }
            .map { Match(it, jaccard(key, it.questionKey.split(' ').filter { w -> w.isNotEmpty() }.toSet())) }
            .filter { it.score >= MIN_SCORE }
            .maxWithOrNull(compareBy<Match> { it.score }.thenBy { -it.answer.id })
    }

    /** The key words of [text], as tools/viva/common.py `tokens` makes them, minus spoken fillers. */
    fun keyOf(text: String): Set<String> {
        val normal = Normalizer.normalize(text.lowercase(Locale.ROOT).replace('’', '\''), Normalizer.Form.NFC)
        return TOKEN.findAll(normal).map { it.value.replace("'s", "") }
            .filter { it.length >= 2 && it !in STOP }
            .map(::stem)
            .toSet()
    }

    private fun jaccard(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val inter = a.count { it in b }
        return inter.toDouble() / (a.size + b.size - inter)
    }

    /** tools/viva/common.py `stem_word`. */
    private fun stem(word: String): String {
        if (!word.all { it.code < 128 }) return word
        for (suffix in SUFFIXES) {
            if (word.length > suffix.length + 3 && word.endsWith(suffix)) {
                val base = word.dropLast(suffix.length)
                return if (suffix == "ies" || suffix == "ied") base + "y" else base
            }
        }
        return word
    }

    private const val MIN_KEY_WORDS = 1
    private val TOKEN = Regex("[a-z0-9]+(?:'[a-z]+)?|[\\u0900-\\u0963\\u0966-\\u097F]+")
    private val SUFFIXES = listOf("ically", "ations", "ation", "ness", "ments", "ment", "ings", "ing", "ies", "ied", "es", "ed", "ly", "s")

    /** EN_STOP + HI_STOP + the extra build stop words (tools/viva/common.py) + spoken fillers. */
    private val STOP: Set<String> = (
        """a an the of and or to in on at for from by with as is are was were be been being it its this that
        these those which who whom whose what when where why how not no can could will would shall should
        may might must has have had do does did we you they he she i our your their his her them us if
        then than so such also into about but there here all some any each more most other only very
        following give name state explain describe write what why how which define mention list brief briefly answer
        question questions short note notes example examples one two three four many much also using used use called known
        shown its it's does doing done make made get gets got very would say said tell told find given among between
        within without about over under after before during each every both either neither true false correct statement
        statements words word sentence sentences fill blanks blank choose option options different means mean meant
        kya hai hain hota hoti hote kise kehte kahte kehlata batao bataiye samjhao kyun kyon kaise matlab ka ki ke ko se mein
        please tell me sir maam meaning
        है हैं था थे थी थीं हो होता होती होते हुआ हुई हुए का की के को में से पर और या तो भी ही कि जो यह वह
        ये वे इस उस इन उन एक नहीं न कर करना करते करता करती किया लिए साथ तक जब तब अपने अपनी अपना क्या
        कौन कैसे क्यों कुछ बहुत जा रहा रही रहे गया गई गए ने वाले वाली हम तुम आप मैं उसे इसे उन्हें"""
        ).split(Regex("\\s+")).filter { it.isNotEmpty() }.toSet()
}
