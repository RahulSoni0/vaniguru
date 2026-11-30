package com.vaniguru.app.data

import java.text.Normalizer
import java.util.Locale

/**
 * Maps what a recogniser actually hears ("ohms lo", "paithagoras", "ओम का नियम") to a topic id
 * of the offline pack (docs/KRD.md §4.4). Pure Kotlin, no Android imports.
 *
 * Matching is on whole words of the normalised text, so "light" never fires inside "flight" or
 * "lightning". When several aliases match, the longest (most specific) one wins:
 * "quadratic equation" beats a bare "equation"-style alias of another topic.
 */
object PhoneticAliasMapper {

    private const val OHMS_LAW = "ohms_law"
    private const val PHOTOSYNTHESIS = "photosynthesis"
    private const val PYTHAGORAS = "pythagoras_theorem"
    private const val FRACTIONS = "fractions_decimals"
    private const val ACIDS = "acids_bases_salts"
    private const val NEWTON = "newtons_laws"
    private const val LINEAR = "linear_equations"
    private const val TRIGONOMETRY = "trigonometry"
    private const val LIGHT = "light_reflection_refraction"
    private const val DIGESTION = "digestive_system"
    private const val QUADRATIC = "quadratic_equations"
    private const val CELL = "cell_structure"

    /**
     * Topic id → aliases. Roman-script mishearings come first, then the Devanagari and Tamil
     * names an hi-IN or ta-IN recogniser returns. Entries are passed through [normalize] when
     * the lookup table is built, so composed and decomposed spellings behave the same.
     */
    private val aliasesByTopic: Map<String, List<String>> = mapOf(
        OHMS_LAW to listOf(
            "ohms law", "ohm law", "ohms lo", "ohm lo", "ohms low", "om law", "om lo", "oms law",
            "oms lo", "homes law", "ohm ka niyam", "ohms ka niyam", "om ka niyam", "ohm ka law",
            "om ka law", "v equal to ir", "v equals ir", "v is equal to ir", "v equal to i r",
            "v equals i r", "v is equal to i r", "v equal to i into r", "v barabar ir",
            "v barabar i r", "v i r", "v ir",
            "ओम का नियम", "ओह्म का नियम", "ओम के नियम", "ओम लॉ", "ओम्स लॉ", "ओह्म",
            "ஓம் விதி", "ஓமின் விதி",
        ),
        PHOTOSYNTHESIS to listOf(
            "photosynthesis", "photo synthesis", "foto synthesis", "fotosynthesis",
            "photosinthesis", "photo sinthesis", "prakash sanshleshan", "prakash sansleshan",
            "prakash sanshlesan", "prakash sanshleshn", "paudhe khana", "paudhe ka khana",
            "paudhe apna khana", "paudha khana", "paudha apna khana", "paudhon ka khana",
            "प्रकाश संश्लेषण", "फोटोसिंथेसिस", "फोटो सिंथेसिस", "फ़ोटोसिंथेसिस",
            "ஒளிச்சேர்க்கை",
        ),
        PYTHAGORAS to listOf(
            "pythagoras", "pythagoras theorem", "pythagoras theorum", "pythagorus", "pythagorean",
            "paithagoras", "pithagoras", "paithagorus", "pythagoras pramey", "baudhayan",
            "पाइथागोरस", "पायथागोरस", "पाइथागोरस प्रमेय", "बौधायन",
            "பித்தாகரஸ்",
        ),
        FRACTIONS to listOf(
            "fraction", "fractions", "fractions and decimals", "decimal", "decimals", "frakshan",
            "desimal", "bhinn", "dashamlav", "dashmlav",
            "भिन्न", "दशमलव", "फ्रैक्शन", "डेसिमल",
            "பின்னம்", "பின்னங்கள்",
        ),
        ACIDS to listOf(
            "acid", "acids", "acid base", "acids bases", "acids bases and salts", "asid",
            "amal kshar", "amal aur kshar", "amla kshar", "amla aur kshar", "kshar", "kshaar",
            "litmus", "ph scale", "ph value", "ph maan",
            "अम्ल", "क्षार", "लवण", "एसिड", "लिटमस",
            "அமிலம்",
        ),
        NEWTON to listOf(
            "newton", "newtons law", "newtons laws", "newton ka niyam", "newton ke niyam",
            "nyuton", "niutan", "newtan", "laws of motion", "law of motion", "gati ke niyam",
            "gati ka niyam", "inertia", "jadatva", "action reaction",
            "न्यूटन", "गति के नियम", "गति का नियम", "जड़त्व",
            "நியூட்டன்",
        ),
        LINEAR to listOf(
            "linear equation", "linear equations", "linear equations in one variable",
            "liner equation", "liner equations", "linear ikveshan", "rekhik samikaran",
            "raikhik samikaran", "ek char wale samikaran", "ek char wala samikaran",
            "one variable",
            "रैखिक समीकरण", "लीनियर इक्वेशन", "एक चर वाले",
        ),
        TRIGONOMETRY to listOf(
            "trigonometry", "trikonmiti", "trikonamiti", "trikon miti", "trignometry",
            "trigonometri", "trigonometric", "trigno", "sin cos", "sin cos tan", "sine cosine",
            "sin theta", "cos theta", "tan theta", "sine theta",
            "त्रिकोणमिति", "ट्रिग्नोमेट्री", "ट्रिगोनोमेट्री", "साइन कॉस",
            "முக்கோணவியல்",
        ),
        LIGHT to listOf(
            "light", "reflection", "refraction", "reflection and refraction", "light reflection",
            "riflection", "refrection", "paravartan", "apvartan", "prakash ka paravartan",
            "prakash ka apvartan", "roshni ka paravartan",
            "परावर्तन", "अपवर्तन", "प्रकाश का परावर्तन", "प्रकाश का अपवर्तन", "रिफ्लेक्शन",
            "रिफ्रैक्शन",
        ),
        DIGESTION to listOf(
            "digestive system", "digestive", "digestion", "human digestive system", "pachan",
            "paachan", "pachan tantra", "pachan kriya", "khana kaise pachta", "khana kaise pachta hai",
            // Longer than "acid", so "pet mein khana pachane ke liye kaun sa acid" is digestion.
            "khana pachane", "khana pachana", "khana pachata", "pet mein khana", "pet me khana",
            "pet ka acid", "pet mein acid", "stomach acid", "pachane", "pachana",
            "पाचन", "पाचन तंत्र", "डाइजेस्टिव सिस्टम",
            "செரிமானம்", "செரிமான மண்டலம்",
        ),
        QUADRATIC to listOf(
            "quadratic", "quadratic equation", "quadratic equations", "quadratic formula",
            "quadratik", "kwadratic", "dwighat", "dvighat", "dwighaat", "dwighat samikaran",
            "द्विघात", "द्विघात समीकरण", "क्वाड्रेटिक",
        ),
        CELL to listOf(
            "cell", "cells", "cell structure", "cell ki sanrachna", "koshika", "koshikaa",
            "organelle", "organelles", "nucleus", "mitochondria",
            "कोशिका", "कोशिकाएं", "न्यूक्लियस", "माइटोकॉन्ड्रिया",
        ),
    )

    /** Every alias in [normalize]d form with its topic id. Exposed for tests and diagnostics. */
    val aliases: Map<String, String> = buildMap {
        for ((topicId, topicAliases) in aliasesByTopic) {
            for (alias in topicAliases) {
                val key = normalize(alias)
                val previous = put(key, topicId)
                require(key.isNotEmpty() && (previous == null || previous == topicId)) {
                    "Alias \"$alias\" is empty or claimed by both $previous and $topicId"
                }
            }
        }
    }

    /** Longest alias first; each padded with spaces for whole-word matching. */
    private val matchOrder: List<Pair<String, String>> = aliases.entries
        .sortedByDescending { it.key.length }
        .map { " ${it.key} " to it.value }

    /**
     * Lower-case, strip punctuation, collapse whitespace.
     *
     * Apostrophes are dropped rather than turned into a space so "Ohm's" becomes "ohms".
     * Combining marks are kept, otherwise Devanagari and Tamil words would lose their vowels.
     */
    fun normalize(text: String): String {
        val folded = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        val out = StringBuilder(folded.length)
        var pendingSpace = false
        for (c in folded) {
            when {
                isJoiner(c) -> Unit
                isWordChar(c) -> {
                    if (pendingSpace && out.isNotEmpty()) out.append(' ')
                    pendingSpace = false
                    out.append(c)
                }
                else -> pendingSpace = true
            }
        }
        return out.toString()
    }

    /** The topic id whose alias appears in [text] as whole words, or null. */
    fun resolveTopicId(text: String): String? {
        val normalized = normalize(text)
        if (normalized.isEmpty()) return null
        val padded = " $normalized "
        return matchOrder.firstOrNull { (alias, _) -> padded.contains(alias) }?.second
    }

    private fun isWordChar(c: Char): Boolean {
        if (c.isLetterOrDigit()) return true
        return when (Character.getType(c)) {
            Character.NON_SPACING_MARK.toInt(),
            Character.COMBINING_SPACING_MARK.toInt(),
            Character.ENCLOSING_MARK.toInt(),
            -> true
            else -> false
        }
    }

    /** Characters removed without leaving a word break: apostrophes and zero-width joiners. */
    private fun isJoiner(c: Char): Boolean =
        c == '\'' || c == '’' || c == '‘' || c == '`' || c == 'ʼ' ||
            Character.getType(c) == Character.FORMAT.toInt()
}
