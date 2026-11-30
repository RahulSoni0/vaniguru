package com.vaniguru.app.domain.viva

import com.vaniguru.app.domain.AppLanguage

/**
 * Fixed spoken lines of the item viva (docs/VIVA_SPEC.md §6.5, §7) and of guided lessons
 * (docs/LESSON_SPEC.md §6, §7). Hinglish, Hindi and English are written here; the other
 * languages use English (the NCERT content is English for them anyway) until native review.
 * Plain words only: never "Vidyarthi", no characters.
 */
object VivaLines {

    private enum class L { HINGLISH, HINDI, ENGLISH }

    private fun l(language: AppLanguage): L = when (language) {
        AppLanguage.HINGLISH -> L.HINGLISH
        AppLanguage.HINDI -> L.HINDI
        else -> L.ENGLISH
    }

    fun intro(language: AppLanguage, name: String?, chapter: String, total: Int): String = when (l(language)) {
        L.HINGLISH -> "${name?.let { "Theek hai $it. " } ?: "Theek hai. "}$chapter: NCERT ke $total sawal. Pehla sawal."
        L.HINDI -> "${name?.let { "ठीक है $it। " } ?: "ठीक है। "}$chapter: NCERT के $total सवाल। पहला सवाल।"
        L.ENGLISH -> "${name?.let { "Okay $it. " } ?: "Okay. "}$chapter: $total NCERT questions. First question."
    }

    /** VIVA_SPEC §5.4: a thin chapter, said honestly. */
    fun fewItems(language: AppLanguage, n: Int): String = when (l(language)) {
        L.HINGLISH -> "Is chapter ke NCERT abhyas mein viva ke liye sirf $n sawal hain. Unka viva karte hain."
        L.HINDI -> "इस अध्याय के NCERT अभ्यास में वाइवा के लिए सिर्फ़ $n सवाल हैं। उन्हीं का वाइवा करते हैं।"
        L.ENGLISH -> "This chapter has only $n NCERT questions for a viva. Let's do those."
    }

    fun noItems(language: AppLanguage): String = when (l(language)) {
        L.HINGLISH -> "Is chapter mein NCERT ke viva layak sawal abhi nahi hain. Doosra chapter chuniye, ya iska lesson suniye."
        L.HINDI -> "इस अध्याय में अभी NCERT के वाइवा लायक सवाल नहीं हैं। दूसरा अध्याय चुनिए, या इसका लेसन सुनिए।"
        L.ENGLISH -> "This chapter has no NCERT viva questions yet. Pick another chapter, or hear its lesson."
    }

    fun questionLead(language: AppLanguage, k: Int, total: Int): String = when (l(language)) {
        L.HINGLISH -> if (k == 1) "" else "Sawal $k."
        L.HINDI -> if (k == 1) "" else "सवाल $k।"
        L.ENGLISH -> if (k == 1) "" else "Question $k."
    }

    fun options(language: AppLanguage, spoken: List<String>): String =
        spoken.mapIndexed { i, text -> "${VivaItem.letter(i)}: $text." }.joinToString(" ")

    fun sayOption(language: AppLanguage): String = when (l(language)) {
        L.HINGLISH -> "A, B, C ya D boliye, ya tap kijiye."
        L.HINDI -> "A, B, C या D बोलिए, या टैप कीजिए।"
        L.ENGLISH -> "Say A, B, C or D, or tap one."
    }

    fun trueFalse(language: AppLanguage): String = when (l(language)) {
        L.HINGLISH -> "Sahi ya galat?"
        L.HINDI -> "सही या गलत?"
        L.ENGLISH -> "True or false?"
    }

    fun longHint(language: AppLanguage): String = when (l(language)) {
        L.HINGLISH -> "Do teen main baatein boliye."
        L.HINDI -> "दो-तीन मुख्य बातें बोलिए।"
        L.ENGLISH -> "Say two or three main points."
    }

    fun feedback(language: AppLanguage, item: VivaItem, grade: Grade, dontKnow: Boolean): String {
        val why = clipWords(item.support, WHY_WORDS)
        return when {
            dontKnow -> when (l(language)) {
                L.HINGLISH -> "Koi baat nahi. Jawab: ${item.spokenAnswer}."
                L.HINDI -> "कोई बात नहीं। जवाब: ${item.spokenAnswer}।"
                L.ENGLISH -> "No problem. The answer: ${item.spokenAnswer}."
            }
            grade.band == Band.PASS && item.type.objective -> when (l(language)) {
                L.HINGLISH -> "Sahi! ${item.spokenAnswer}."
                L.HINDI -> "सही! ${item.spokenAnswer}।"
                L.ENGLISH -> "Right! ${item.spokenAnswer}."
            }
            grade.band == Band.PASS -> when (l(language)) {
                L.HINGLISH -> "Sahi! ${SpokenForms.of(why)}"
                L.HINDI -> "सही! ${SpokenForms.of(why)}"
                L.ENGLISH -> "Right! ${SpokenForms.of(why)}"
            }
            grade.band == Band.PARTLY -> {
                val missing = grade.missed.firstOrNull()?.let { SpokenForms.of(clipWords(it.text, WHY_WORDS)) } ?: SpokenForms.of(item.refAnswer)
                when (l(language)) {
                    L.HINGLISH -> "Aadha sahi. Yeh bhi aata hai: $missing."
                    L.HINDI -> "आधा सही। यह भी आता है: $missing।"
                    L.ENGLISH -> "Partly right. Also: $missing."
                }
            }
            item.type.objective -> when (l(language)) {
                L.HINGLISH -> "Sahi jawab: ${item.spokenAnswer}."
                L.HINDI -> "सही जवाब: ${item.spokenAnswer}।"
                L.ENGLISH -> "It's ${item.spokenAnswer}."
            }
            else -> {
                val ref = SpokenForms.of(clipWords(item.refAnswer.ifBlank { item.keyPoints.firstOrNull()?.text.orEmpty() }, REF_WORDS))
                when (l(language)) {
                    L.HINGLISH -> "Sahi jawab: $ref."
                    L.HINDI -> "सही जवाब: $ref।"
                    L.ENGLISH -> "The answer is $ref."
                }
            }
        }
    }

    fun score(language: AppLanguage, score: Int, total: Int, name: String?): String {
        val tail = when {
            score == total -> when (l(language)) { L.HINGLISH -> "Sab sahi!"; L.HINDI -> "सब सही!"; L.ENGLISH -> "All correct!" }
            score * 2 >= total -> when (l(language)) { L.HINGLISH -> "Bahut badhiya."; L.HINDI -> "बहुत बढ़िया।"; L.ENGLISH -> "Well done." }
            else -> when (l(language)) { L.HINGLISH -> "Accha try."; L.HINDI -> "अच्छी कोशिश।"; L.ENGLISH -> "Good try." }
        }
        return when (l(language)) {
            L.HINGLISH -> "${name?.let { "$it, " } ?: ""}$total mein se $score sahi! $tail"
            L.HINDI -> "${name?.let { "$it, " } ?: ""}$total में से $score सही! $tail"
            L.ENGLISH -> "${name?.let { "$it, " } ?: ""}$score out of $total correct! $tail"
        }
    }

    /** First words of [text] up to [max], cut after a clause mark when one is near the end. */
    fun clipWords(text: String, max: Int): String {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.size <= max) return text.trim().trimEnd('.', '।')
        val cut = words.take(max)
        val clause = cut.indexOfLast { it.endsWith(',') || it.endsWith(';') }
        val kept = if (clause >= max / 2) cut.take(clause + 1) else cut
        return kept.joinToString(" ").trimEnd(',', ';', '.')
    }

    private const val WHY_WORDS = 14
    private const val REF_WORDS = 22
}
