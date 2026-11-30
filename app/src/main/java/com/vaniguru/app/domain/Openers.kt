package com.vaniguru.app.domain

/**
 * Sentence openers that say nothing about the question. Shared by the answer card's key-fact
 * rule (`ui/answer/AnswerSections.kt`, docs/REVAMP_SPEC.md §5.3) and the session chain, which
 * keeps an earlier answer's key-fact sentence and must not keep a pleasantry instead (§0.6.3).
 *
 * Pure Kotlin. [U] The Hindi and Tamil entries need a native list (spec 8.5 item 15, §0.11).
 */
object Openers {

    /** Openers a 2B model uses even when told not to (R12). */
    val FILLER: List<String> = listOf(
        // Hinglish
        "achha sawal", "accha sawal", "acha sawal", "bahut achha", "bahut accha", "bilkul", "namaste",
        "chaliye", "chalo", "dekhiye", "suniye", "zaroor", "haan ji",
        // English
        "great question", "good question", "sure", "let's", "lets", "of course", "okay", "ok,", "hello",
        // Hindi
        "अच्छा सवाल", "बहुत अच्छा", "बिल्कुल", "नमस्ते", "चलिए", "चलो", "देखिए", "सुनिए", "ज़रूर", "जरूर",
        // Tamil
        "நல்ல கேள்வி", "வணக்கம்", "சரி", "பார்ப்போம்", "கேளுங்கள்",
    )

    /**
     * The link-back a chained answer may open with ("Jaise humne abhi Ohm's law mein dekha, …",
     * docs/REVAMP_SPEC.md §0.6.4). It points at the earlier answer, so it is never the key fact,
     * whatever words it shares with the question.
     */
    val LINK_BACK: List<String> = listOf(
        // Hinglish
        "jaise humne", "jaisa humne", "jaise ki humne", "jaisa ki humne", "jaise abhi humne", "jaisa abhi humne",
        // English
        "as we just saw", "as we saw", "as we just learned", "as we learned", "like we just saw",
        // Hindi
        "जैसे हमने", "जैसा हमने", "जैसा कि हमने", "जैसे कि हमने", "जैसे अभी हमने",
        // Tamil
        "நாம் இப்போது பார்த்தது போல", "நாம் பார்த்தது போல", "முன்பு பார்த்தது போல",
    )

    /** True when [lower] (already lower-cased, whitespace-normalised) starts with [phrase] as a whole word. */
    fun startsWith(lower: String, phrase: String): Boolean =
        lower.startsWith(phrase) &&
            (lower.length == phrase.length || !lower[phrase.length].isLetterOrDigit() || phrase.endsWith(","))

    /** True when [lower] opens with a link-back phrase. */
    fun isLinkBack(lower: String): Boolean = LINK_BACK.any { startsWith(lower, it) }
}
