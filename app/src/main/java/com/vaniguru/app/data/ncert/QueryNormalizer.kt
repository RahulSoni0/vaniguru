package com.vaniguru.app.data.ncert

import java.text.Normalizer
import java.util.Locale

/**
 * Turns free-form speech ("class 9 science sound ki speed kya hoti hai", "प्रकाश संश्लेषण क्या है")
 * into search terms for the English-medium NCERT pack (docs/KRD.md §10.2). Pure Kotlin.
 *
 * Steps, in this order:
 * 1. [clean]: lower-case, strip punctuation, fold Devanagari spelling variants.
 * 2. Grade hint: "class 9", "9th", "kaksha nau", "नौवीं कक्षा". Those words are consumed.
 * 3. Glossary, longest phrase first: Hinglish and Hindi school terms become the English words
 *    the textbooks use ("prakash sanshleshan" → photosynthesis, "gati ke niyam" → law of motion).
 *    Subject names ("science", "itihas") become [NormalizedQuery.subjectHints].
 * 4. Stop-words and request words are dropped ("samjhao", "kya", "hai", "explain", "what"),
 *    and so is the setting of a requested example ("gaon ke example se"; see [StyleWords]).
 * 5. Whatever is left is kept as it is: English technical words already in the question
 *    ("velocity", "mitochondria") and names ("ashoka").
 *
 * The glossary is consulted before the stop-word list, so a word that is both a filler word and a
 * school term in some phrase ("uttar" in "uttari dhruv", "kar" in "aay kar") is never lost.
 */
object QueryNormalizer {

    /** Upper bound on search terms, so a long sentence cannot produce a huge MATCH expression. */
    const val MAX_TERMS = 8

    const val MIN_GRADE = 6
    const val MAX_GRADE = 12

    fun normalize(raw: String): NormalizedQuery {
        val tokens = tokenize(raw)
        if (tokens.isEmpty()) return NormalizedQuery.EMPTY

        val consumed = BooleanArray(tokens.size)
        val grade = GradeDetector.detect(tokens, consumed)
        StyleWords.consume(tokens, consumed)

        val terms = ArrayList<QueryTerm>()
        val seen = HashSet<String>()
        val subjects = LinkedHashSet<String>()
        var glossaryHit = false
        // Index of the last token of the previously kept term; decides how the next one links.
        var previousEnd = NO_PREVIOUS

        fun keep(words: List<String>, link: TermLink, fromGlossary: Boolean): Boolean {
            val primary = words.firstOrNull() ?: return false
            if (terms.size >= MAX_TERMS || !seen.add(primary)) return false
            terms += QueryTerm(words, if (terms.isEmpty()) TermLink.NONE else link, fromGlossary)
            return true
        }

        var i = 0
        while (i < tokens.size) {
            if (consumed[i]) {
                i++
                continue
            }
            val match = Glossary.lookup(tokens, i, consumed)
            if (match != null) {
                when (val entry = match.entry) {
                    is GlossaryEntry.Subject -> subjects += entry.name
                    is GlossaryEntry.Terms -> {
                        glossaryHit = true
                        // The first word links to the question; the rest link as the entry says
                        // ("chemical reaction", "law of motion"). A dropped duplicate breaks the
                        // chain: its neighbour is no longer next to the term kept before it.
                        var previousKept = true
                        for ((slotIndex, slot) in entry.slots.withIndex()) {
                            val link = when {
                                slotIndex == 0 -> linkTo(tokens, previousEnd, i)
                                !previousKept -> TermLink.NONE
                                slot.ofPrevious -> TermLink.OF
                                else -> TermLink.ADJACENT
                            }
                            previousKept = keep(slot.words, link, true)
                            if (previousKept) previousEnd = i + match.length - 1
                        }
                    }
                }
                i += match.length
                continue
            }
            val token = tokens[i]
            if (isContentWord(token) && keep(listOf(token), linkTo(tokens, previousEnd, i), false)) {
                previousEnd = i
            }
            i++
        }

        // "Science kya hai?", "itihas kise kehte hain": the subject name is all there is to search.
        if (terms.isEmpty()) {
            for (subject in subjects) {
                var link = TermLink.NONE
                for (word in subject.split(' ')) {
                    if (word in SUBJECT_FILLER) continue
                    keep(listOf(word), link, true)
                    link = TermLink.ADJACENT
                }
            }
        }

        return NormalizedQuery(
            terms = terms,
            gradeHint = grade,
            subjectHints = subjects.toList(),
            scope = ScopeGuard.classify(tokens, glossaryHit),
        )
    }

    /**
     * Lower-case words of letters, combining marks and digits, separated by single spaces.
     * Apostrophes vanish ("Ohm's" → "ohms"); every other symbol becomes a space. Devanagari is
     * folded so spelling variants agree: nukta dropped ("ज़" → "ज"), chandrabindu → anusvara,
     * Devanagari digits → ASCII digits, zero-width joiners removed.
     */
    fun clean(raw: String): String {
        val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD)
        val out = StringBuilder(decomposed.length)
        for (ch in decomposed) {
            when {
                ch == NUKTA || ch == ZWNJ || ch == ZWJ || ch in APOSTROPHES -> Unit
                ch == CHANDRABINDU -> out.append(ANUSVARA)
                ch in DEVANAGARI_ZERO..DEVANAGARI_NINE -> out.append('0' + (ch - DEVANAGARI_ZERO))
                ch.isLetterOrDigit() || isCombiningMark(ch) -> out.append(ch)
                else -> out.append(' ')
            }
        }
        return Normalizer.normalize(out, Normalizer.Form.NFC)
            .lowercase(Locale.ROOT)
            .trim()
            .replace(SPACES, " ")
    }

    fun tokenize(raw: String): List<String> {
        val cleaned = clean(raw)
        return if (cleaned.isEmpty()) emptyList() else cleaned.split(' ')
    }

    internal fun isStopWord(token: String): Boolean = token in StopWords.ALL

    /** A word worth searching for once the glossary and the stop-word list have had their turn. */
    private fun isContentWord(token: String): Boolean {
        if (token in StopWords.ALL) return false
        if (token.all { it in '0'..'9' }) return token.length in YEAR_DIGITS
        if (token.all { it.code < 128 }) return token.length >= MIN_LATIN_LENGTH
        // Non-Latin scripts: count base letters, not vowel signs.
        return token.count { it.isLetterOrDigit() } >= MIN_SCRIPT_LETTERS
    }

    /** How the term starting at token [index] relates to the term that ended at [previousEnd]. */
    private fun linkTo(tokens: List<String>, previousEnd: Int, index: Int): TermLink = when {
        previousEnd == NO_PREVIOUS -> TermLink.NONE
        index == previousEnd + 1 -> TermLink.ADJACENT
        index == previousEnd + 2 && tokens[previousEnd + 1] in StopWords.GENITIVE -> TermLink.GENITIVE
        index == previousEnd + 2 && tokens[previousEnd + 1] == "of" -> TermLink.OF
        else -> TermLink.NONE
    }

    private fun isCombiningMark(ch: Char): Boolean = when (Character.getType(ch).toByte()) {
        Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> true
        else -> false
    }

    private const val NO_PREVIOUS = -10
    private const val MIN_LATIN_LENGTH = 3
    private const val MIN_SCRIPT_LETTERS = 2
    private val YEAR_DIGITS = 3..4
    private const val NUKTA = '\u093C'
    private const val CHANDRABINDU = '\u0901'
    private const val ANUSVARA = '\u0902'
    private const val ZWNJ = '\u200C'
    private const val ZWJ = '\u200D'
    private const val DEVANAGARI_ZERO = '\u0966'
    private const val DEVANAGARI_NINE = '\u096F'
    private const val APOSTROPHES = "'’‘ʼ`´"
    private val SPACES = Regex(" +")
    private val SUBJECT_FILLER = setOf("and", "of")
}

/** How a term relates to the term before it in the question. Drives the phrase bonus. */
enum class TermLink {
    /** Unrelated, or other words stood between them. */
    NONE,

    /** Spoken one after the other: "chemical reaction", "french revolution". */
    ADJACENT,

    /** "<previous> of <this>": "speed of sound", "law of motion". */
    OF,

    /** Hindi possessive, "<previous> ka/ki/ke <this>": English order is "<this> of <previous>". */
    GENITIVE,
}

/**
 * One concept of the question.
 *
 * @param words alternatives for the concept, most usual first ("money", "currency"); lower-case
 *   single words of letters, marks and digits.
 */
data class QueryTerm(
    val words: List<String>,
    val link: TermLink = TermLink.NONE,
    val fromGlossary: Boolean = false,
) {
    /** The most usual word for the concept; empty only for a term built without words. */
    val primary: String get() = words.firstOrNull().orEmpty()
}

/** Why a question is, or is not, worth looking up in the textbooks. */
enum class QueryScope {
    CURRICULUM,

    /** Needs today's world: scores, news, weather, the date, the time. No book has it. */
    LIVE_INFORMATION,

    /** About the assistant itself: "tumhara naam kya hai", "what is your name". */
    SMALL_TALK,
}

data class NormalizedQuery(
    val terms: List<QueryTerm>,
    /** Class number 6..12 the learner mentioned, or null. */
    val gradeHint: Int?,
    /** Canonical subject names the learner mentioned ("science", "history"); see [SubjectHints]. */
    val subjectHints: List<String> = emptyList(),
    val scope: QueryScope = QueryScope.CURRICULUM,
) {
    /** True when the pack should be searched at all. */
    val searchable: Boolean get() = terms.isNotEmpty() && scope == QueryScope.CURRICULUM

    /** Primary words, space separated: what the `search terms="…"` log line shows. */
    val display: String get() = terms.joinToString(" ") { it.primary }

    companion object {
        val EMPTY = NormalizedQuery(emptyList(), null)
    }
}

/** Maps a spoken subject name to the `chunks.subject` values of the pack it should favour. */
object SubjectHints {
    private val packSubjects: Map<String, Set<String>> = mapOf(
        "science" to setOf("science", "physics", "chemistry", "biology"),
        "physics" to setOf("physics", "science"),
        "chemistry" to setOf("chemistry", "science"),
        "biology" to setOf("biology", "science", "biotechnology"),
        "mathematics" to setOf("mathematics"),
        "social science" to setOf(
            "social science", "history", "geography", "political science", "economics", "sociology",
        ),
        "history" to setOf("history", "social science"),
        "geography" to setOf("geography", "social science"),
        "civics" to setOf("political science", "social science"),
        "economics" to setOf("economics", "social science"),
        "english" to setOf("english"),
        "hindi" to setOf("hindi"),
        "computer science" to setOf(
            "computer science", "informatics practices", "computers and communication technology",
        ),
        "accountancy" to setOf("accountancy"),
        "business studies" to setOf("business studies"),
        "psychology" to setOf("psychology"),
        "sociology" to setOf("sociology", "social science"),
        "home science" to setOf("home science"),
        "physical education" to setOf(
            "physical education and well being", "health and physical education",
        ),
        "arts" to setOf("arts", "fine art"),
    )

    val names: Set<String> get() = packSubjects.keys

    /** True when a chunk whose subject column is [packSubject] belongs to one of [hints]. */
    fun matches(hints: List<String>, packSubject: String): Boolean {
        if (hints.isEmpty()) return false
        val subject = packSubject.trim().lowercase(Locale.ROOT)
        return hints.any { hint -> packSubjects[hint]?.contains(subject) ?: (hint == subject) }
    }
}

/**
 * Finds the class number. A class word ("class", "kaksha", "कक्षा") takes a number on either
 * side ("class 9", "9 class", "kaksha nau", "nauvi kaksha"); an ordinal stands alone ("9th",
 * "dasvi", "नौवीं"). Bare cardinals ("nau", "ten") and English ordinal words ("sixth") only count
 * next to a class word, because "das" and "sixth" are ordinary words in a question.
 */
internal object GradeDetector {

    private val classWords = wordSetOf(
        "class", "klass", "clas", "kaksha", "kaksa", "kaksh", "kaksaa", "grade", "std", "standard",
        "कक्षा", "क्लास", "दर्जा",
    )

    private val cardinals: Map<String, Int> = cleanKeys(rawCardinals())

    private fun rawCardinals(): Map<String, Int> = buildMap {
        for (n in 1..12) put(n.toString(), n)
        putAll(
            mapOf(
                "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11,
                "twelve" to 12,
                "sixth" to 6, "seventh" to 7, "eighth" to 8, "ninth" to 9, "tenth" to 10,
                "eleventh" to 11, "twelfth" to 12,
                "vi" to 6, "vii" to 7, "viii" to 8, "ix" to 9, "x" to 10, "xi" to 11, "xii" to 12,
                "chhe" to 6, "chhah" to 6, "cheh" to 6, "chah" to 6, "che" to 6, "chhai" to 6,
                "saat" to 7, "aath" to 8, "ath" to 8, "nau" to 9, "das" to 10, "dus" to 10,
                "gyarah" to 11, "gyaarah" to 11, "gyara" to 11, "gyaara" to 11,
                "barah" to 12, "baarah" to 12, "bara" to 12, "baara" to 12,
                "छह" to 6, "छः" to 6, "छे" to 6, "सात" to 7, "आठ" to 8, "नौ" to 9, "दस" to 10,
                "ग्यारह" to 11, "बारह" to 12,
            ),
        )
    }

    private val ordinals: Map<String, Int> = cleanKeys(
        mapOf(
        "chhathi" to 6, "chathi" to 6, "chhati" to 6, "chhathvi" to 6, "chhatvi" to 6,
        "chhathvin" to 6, "chatti" to 6,
        "saatvi" to 7, "satvi" to 7, "saatvin" to 7, "saatveen" to 7, "saatwi" to 7, "satvin" to 7,
        "saatween" to 7, "satwi" to 7,
        "aathvi" to 8, "athvi" to 8, "aathvin" to 8, "aathveen" to 8, "aathwi" to 8, "athvin" to 8,
        "aathween" to 8, "athwi" to 8,
        "nauvi" to 9, "nauvin" to 9, "nauveen" to 9, "nauwi" to 9, "navvi" to 9,
        "nauween" to 9, "nauvee" to 9,
        "dasvi" to 10, "dasvin" to 10, "dasveen" to 10, "daswi" to 10, "dasween" to 10,
        "dasvee" to 10, "dusvi" to 10,
        "gyarahvi" to 11, "gyarvi" to 11, "gyarahvin" to 11, "gyaravi" to 11, "gyarahween" to 11,
        "gyarvin" to 11, "gyarahwi" to 11, "gyaarvi" to 11,
        "barahvi" to 12, "barvi" to 12, "baarvi" to 12, "barahvin" to 12, "baarahvi" to 12,
        "barahween" to 12, "barvin" to 12, "barahwi" to 12, "baarvin" to 12,
        "छठी" to 6, "छठवीं" to 6, "छठवी" to 6, "सातवीं" to 7, "सातवी" to 7, "आठवीं" to 8,
        "आठवी" to 8, "नौवीं" to 9, "नौवी" to 9, "नवीं" to 9, "नवी" to 9, "दसवीं" to 10,
        "दसवी" to 10, "ग्यारहवीं" to 11, "ग्यारहवी" to 11, "बारहवीं" to 12, "बारहवी" to 12,
        ),
    )

    /** Keys in the form [QueryNormalizer.clean] gives tokens, so they compare equal. */
    private fun cleanKeys(raw: Map<String, Int>): Map<String, Int> =
        raw.mapKeys { QueryNormalizer.clean(it.key) }

    /** "9th", "10vi", "9वीं": digits glued to an ordinal ending. */
    private val digitOrdinal =
        Regex("(\\d{1,2})(?:st|nd|rd|th|vi|vin|vee|veen|wi|win|ween|thi|वीं|वी|वें|वां|वा|ठी)")

    /**
     * @param consumed set to true for every token that only served to name the class, also for
     *   a class the pack does not cover ("class 5").
     * @return the first class number mentioned that the pack covers, else null.
     */
    fun detect(tokens: List<String>, consumed: BooleanArray): Int? {
        var grade: Int? = null
        fun note(value: Int, vararg indices: Int) {
            indices.forEach { consumed[it] = true }
            if (grade == null && value in covered) grade = value
        }
        for (i in tokens.indices) {
            if (consumed[i]) continue
            val token = tokens[i]
            if (token in classWords) {
                val next = tokens.getOrNull(i + 1)?.takeIf { !consumed[i + 1] }?.let(::numberBesideClass)
                if (next != null) {
                    note(next, i, i + 1)
                    continue
                }
                val before = if (i > 0 && !consumed[i - 1]) numberBesideClass(tokens[i - 1]) else null
                if (before != null) note(before, i - 1, i)
                continue
            }
            // Standing alone, only a class the pack covers counts: "3rd law" keeps its "3rd".
            val standalone = (ordinals[token] ?: digitOrdinalOf(token))?.takeIf { it in covered }
            if (standalone != null) note(standalone, i)
        }
        return grade
    }

    private val covered = QueryNormalizer.MIN_GRADE..QueryNormalizer.MAX_GRADE

    private fun numberBesideClass(token: String): Int? =
        cardinals[token] ?: ordinals[token] ?: digitOrdinalOf(token)

    private fun digitOrdinalOf(token: String): Int? =
        digitOrdinal.matchEntire(token)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..12 }
}

/**
 * Questions no textbook can answer are recognised from their words alone, before any search:
 * a few stray matches among 100,000 chunks must not be handed to the model as "the passage".
 *
 * - **Live information**: a word for "now" (aaj, abhi, today, kal) together with something that
 *   changes daily (score, match, news, mausam, tareekh, time, price); a clock question
 *   ("kitne baje", "what time is it"); or a sport together with a result word ("cricket
 *   score", "cricket match kaun jeeta"). "Aaj kal" (nowadays) is not a word for "now".
 * - **Small talk**: a second-person possessive ("tumhara naam", "aapki umar"), a question
 *   about favourites, or a request for a joke or a song, with no school term from the
 *   glossary in it. English "your" only counts beside a personal noun ("your name"), since
 *   "how does your heart work" is a real question.
 */
internal object ScopeGuard {

    private val now = wordSetOf(
        "aaj", "aj", "today", "todays", "abhi", "kal", "tomorrow", "yesterday", "parso",
        "parson", "tonight", "currently", "latest", "taza", "taaza", "filhal",
        "आज", "अभी", "कल", "परसों", "ताजा", "फिलहाल",
    )
    private val changesDaily = wordSetOf(
        "score", "scores", "match", "news", "khabar", "khabren", "khabrein", "samachar", "mausam",
        "weather", "forecast", "barish", "baarish", "temperature", "taapmaan", "tapman", "tapmaan",
        "tareekh", "tarikh", "tarik", "date", "din", "day", "vaar", "time", "samay", "waqt",
        "price", "daam", "bhav", "bhaav", "keemat", "kimat", "headline", "headlines",
        "स्कोर", "मैच", "खबर", "खबरें", "समाचार", "मौसम", "बारिश", "तापमान", "तारीख", "दिन",
        "समय", "वक्त", "दाम", "भाव", "कीमत",
    )
    private val clock = wordSetOf("baje", "baja", "bajey", "bajay", "oclock", "बजे", "बजा")

    /** Asking the hour or the date without a word for "now": "what time is it", "time kya hua". */
    private val clockPhrases = listOf(
        listOf("what", "time"), listOf("whats", "the", "time"), listOf("time", "kya", "hua"),
        listOf("time", "kya", "ho"), listOf("kya", "time", "hua"), listOf("time", "kitna", "hua"),
        listOf("samay", "kya", "hua"), listOf("kya", "samay", "hua"), listOf("what", "day", "is", "it"),
        listOf("whats", "the", "date"), listOf("what", "is", "the", "date"),
        listOf("समय", "क्या", "हुआ"), listOf("टाइम", "क्या", "हुआ"),
    )
    private val sport = wordSetOf(
        "cricket", "ipl", "football", "hockey", "kabaddi", "tennis", "badminton", "worldcup",
        "क्रिकेट", "आईपीएल", "फुटबॉल", "हॉकी", "कबड्डी",
    )
    private val result = wordSetOf(
        "score", "scores", "jeeta", "jeeti", "jeete", "jita", "jiti", "haara", "haari",
        "result", "winner", "won", "स्कोर", "जीता", "जीती", "हारा",
    )
    private val yourInHindi = wordSetOf(
        "tumhara", "tumhari", "tumhare", "tumhaara", "tumhaari", "tumhaare", "tumara", "tumari",
        "aapka", "aapki", "aapke", "apka", "apki", "apke", "tera", "teri", "tere",
        "तुम्हारा", "तुम्हारी", "तुम्हारे", "आपका", "आपकी", "आपके", "तेरा", "तेरी", "तेरे",
    )
    private val yourInEnglish = wordSetOf("your", "yours", "ur")
    private val favourites = wordSetOf("favourite", "favorite", "favourites", "favorites", "fav", "pasandida", "पसंदीदा")
    private val amusements = wordSetOf(
        "joke", "jokes", "chutkula", "chutkule", "paheli", "gana", "gaana", "gaane",
        "चुटकुला", "चुटकुले", "पहेली", "गाना",
    )
    private val personal = wordSetOf(
        "name", "naam", "age", "umar", "umra", "favourite", "favorite", "hobby", "hobbies",
        "birthday", "janamdin", "home", "ghar", "friend", "dost", "mother", "father", "family",
    )

    fun classify(tokens: List<String>, glossaryHit: Boolean): QueryScope {
        var hasNow = false
        for ((i, token) in tokens.withIndex()) {
            if (token !in now) continue
            // "aaj kal" / "aajkal" means "these days": a fair start to a textbook question.
            val nowadays = (token == "aaj" || token == "aj" || token == "आज") &&
                (tokens.getOrNull(i + 1) == "kal" || tokens.getOrNull(i + 1) == "कल")
            val afterAaj = (token == "kal" || token == "कल") &&
                tokens.getOrNull(i - 1).let { it == "aaj" || it == "aj" || it == "आज" }
            if (!nowadays && !afterAaj) hasNow = true
        }
        if (hasNow && tokens.any { it in changesDaily }) return QueryScope.LIVE_INFORMATION
        if (tokens.any { it in clock } || clockPhrases.any { containsPhrase(tokens, it) }) {
            return QueryScope.LIVE_INFORMATION
        }
        if (tokens.any { it in sport } && tokens.any { it in result }) return QueryScope.LIVE_INFORMATION

        if (!glossaryHit) {
            if (tokens.any { it in favourites || it in amusements }) return QueryScope.SMALL_TALK
            if (tokens.any { it in yourInHindi }) return QueryScope.SMALL_TALK
            if (tokens.any { it in yourInEnglish } && tokens.any { it in personal }) {
                return QueryScope.SMALL_TALK
            }
        }
        return QueryScope.CURRICULUM
    }

    private fun containsPhrase(tokens: List<String>, phrase: List<String>): Boolean =
        (0..tokens.size - phrase.size).any { start -> tokens.subList(start, start + phrase.size) == phrase }
}

/** A set of words in the form [QueryNormalizer.clean] gives tokens, so lookups compare equal. */
internal fun wordSetOf(vararg words: String): Set<String> =
    words.mapTo(HashSet()) { QueryNormalizer.clean(it) }.also { it.remove("") }

/**
 * Words that are content in one sentence and manner of speaking in another. They are consumed
 * only in the constructions listed here, and searched for everywhere else.
 *
 * - A setting named for an example: "gaon ke example se", "kitchen ka udaharan", "example from
 *   a village". The teacher wants that flavour, not a passage about villages.
 * - "work" closing a "how" question: "how does a lever work". ("How much work is done" keeps it.)
 * - "mean" beside "do" / "does" / "you": "what does osmosis mean". ("Mean of the data" keeps it.)
 */
internal object StyleWords {
    private val settings = wordSetOf(
        "gaon", "gaanv", "gav", "village", "villages", "kitchen", "rasoi", "ghar", "home", "khet",
        "daily", "everyday", "rozmarra", "real", "life", "zindagi", "jeevan", "गांव", "रसोई", "घर", "खेत",
    )
    private val examples = wordSetOf(
        "example", "examples", "udaharan", "udahran", "misal", "misaal", "analogy", "उदाहरण", "मिसाल",
    )
    private val joiners = StopWords.GENITIVE + setOf("wala", "wali", "wale", "se", "from", "of", "in", "a", "the", "with")

    fun consume(tokens: List<String>, consumed: BooleanArray) {
        for (i in tokens.indices) {
            if (tokens[i] !in examples) continue
            // "gaon [ke] example", "daily life [ka] udaharan": settings just before the word.
            var j = i - 1
            if (j >= 0 && tokens[j] in joiners) j--
            while (j >= 0 && tokens[j] in settings) consumed[j--] = true
            // "example from a village": settings just after it.
            var k = i + 1
            while (k < tokens.size && k <= i + 2 && tokens[k] in joiners) k++
            while (k < tokens.size && tokens[k] in settings) consumed[k++] = true
        }
        val last = tokens.lastIndex
        if (last > 0 && (tokens[last] == "work" || tokens[last] == "works") && "how" in tokens) consumed[last] = true
        if ("do" in tokens || "does" in tokens || "you" in tokens) {
            tokens.forEachIndexed { index, token -> if (token == "mean") consumed[index] = true }
        }
    }
}

/** Filler, question and request words in English, Roman Hinglish, Devanagari and a little Tanglish. */
internal object StopWords {

    /** Hindi possessive particles: "sound ki speed" reads "speed of sound" in a textbook. */
    val GENITIVE: Set<String> = setOf("ka", "ki", "ke", "का", "की", "के")

    val ALL: Set<String> = buildSet {
        addAll(GENITIVE)
        addWords(
            // English articles, pronouns, prepositions, auxiliaries.
            """
            a an the this that these those it its is am are was were be been being do does did
            done doing has have had having will would shall should can could may might must
            i me my mine we us our ours you your yours he him his she her hers they them their
            of in on at to from by with without about into onto over under between among through
            during before after above below up down out off for and or but nor not no so than then
            too very just also only as if because while there here some any each every all both
            such own same other another more most much many few less least again once ever never
            always often usually sometimes really actually basically simply
            """,
            // English question and request words, and words about the lesson rather than in it.
            """
            what whats which who whom whose when where why how tell say said show give get got
            explain explains explained explanation describe define definition definitions meaning
            means meant called call known know knows understand understanding please plz pls
            kindly help want wants need needs like let lets teach learn learning study studying
            read reading write answer answers question questions doubt doubts query example
            examples formula formulas topic topics chapter chapters lesson lessons page pages book
            books textbook ncert class grade subject subjects syllabus exam exams test
            tests quiz viva homework sir madam mam maam teacher student students thing things
            something anything everything way ways type types kind kinds difference differences
            different use uses used using short brief briefly simple full
            easy easily detail details detailed words word language hindi hinglish english
            hello hi hey okay ok yes yeah thanks thank today todays tomorrow yesterday now tonight
            confusion confused information info best good better
            """,
            // Roman Hinglish: question words, pronouns, postpositions, auxiliaries.
            """
            kya kyaa kyon kyun kyu kyo kaise kaisa kaisi kaun kon kaunsa kaunsi kaunse konsa
            konsi kab kahan kaha kidhar kitna kitni kitne kis kisi kise kisko kiska kiski kiske
            kisne kinhe jo jis jise jiska jiski jiske jab jahan jaise jitna
            hai hain he hein ho hoon hun hu tha thi the hota hoti hote hua hui hue huye hoga hogi
            honge hona hone hokar raha rahi rahe rehta rehti rehte
            main mai mein me mujhe mujhko mujhse mera meri mere hum ham hamein hame humko hamara
            hamari hamare humara humari humare tum tumhe tumhein tumko tumse tu tujhe aap aapko
            aapse apna apni apne khud yeh ye yah yahi woh wo voh vo wah wahi is us in un ise use
            isko usko iska iski iske uska uski uske inka inki inke unka unki unke inhe unhe isme
            usme isse usse isliye
            ko se par pe tak bhi hi to toh na nahi nahin mat aur ya evam tatha lekin magar kyonki
            kyunki ki agar yadi phir fir ab abhi tab kabhi sirf bas keval liye saath sath dwara
            andar bahar upar niche neeche beech bich paas pas baad bad pehle pahle wala wali wale
            vala vali vale koi kuch kuchh sab sabhi sabse bahut bohot bahot zyada jyada kam thoda
            thodi thode zara jara ek do dono har baare bare sahit aaj aj kal aajkal parso parson
            tumhara tumhari tumhare tumhaara tumhaari tumhaare aapka aapki aapke apka apki apke
            tera teri tere
            """,
            // Roman Hinglish: request verbs, common verbs, lesson words, politeness, chit-chat.
            """
            samjhao samjha samjhaiye samjhaye samjhau samjhaun samjhana samjhna samajh samajhna
            samajhaiye samjhado samjhade samjhaao batao bata bataiye bataye batana batado batade
            bataao btao sikhao sikha sikhaiye padhao padha padhaiye padhna padhai padhenge sunao
            suna sunaiye suno bolo boliye bol kaho kahiye kehte kehta kehti kahte kahta kahti
            kehlata kehlati kahlata kahlati poocho puchho puchna poochna dikhao dikha likho
            kar karo karna karne karke karte karta karti karu karun karein karen kare kiya kiye kari
            kijiye kardo karde de do dijiye dena deta deti dete diya le lo lena leta leti lete liya
            ja jao jana jata jati jate gaya gayi gaye aa aao aana aata aati aate aaya aayi aaye
            ban bana banta banti bante banate banata banati banaya banai lagta lagti lagte laga
            lagi chalta chalti chalte milta milti milte mila mili pata malum maloom chahiye
            chahta chahti chahte sakta sakti sakte sakun paya payi paye dekho dekh dekhna dekhun dekhu dekhoon socho
            matlab arth paribhasha udaharan udahran misal sawal saval prashn prashna jawab javab
            uttar path adhyay adhyaya paath kitab vishay vishaya kaksha
            antar fark farak prakar tarah tarika tarike upyog istemal kaam vistar vistaar
            sankshep aasan asaan saral seedha sidha chhota chota chhoti choti bada badi bade
            lamba lambi accha achha achhe acche theek thik sahi galat haan han ji nahi
            please kripya zaroor jaldi dobara phirse dheere shabd shabdon bhasha
            namaste namaskar hello shukriya dhanyavad bhaiya bhai didi yaar dost guruji
            naam haal sutra sootra lagu laagu hisab hisaab karan kaaran wajah vajah jankari jaankari
            nikalte nikalta nikalti nikalna nikalne nikalo nikale nikaalte nikaalna nikaalo
            badh badhta badhti badhte badhna badhne badhega ghat ghatta ghatti ghatte ghatne
            padta padti padte girta girti girte dikhta dikhti dikhte dikhai rakhta rakhti rakhte
            badalta badalti badalte seekhna sikhna janna jaanna samjhte samajhte
            """,
            // Hinglish number words. The class number is read before stop-words are removed.
            """
            teen char chaar paanch panch chhe saat aath nau das gyarah barah sau hazar hazaar
            one two three four five six seven eight nine ten
            """,
            // Devanagari.
            """
            क्या क्यों क्यूं कैसे कैसा कैसी कौन कौनसा कौनसी कब कहां किधर कितना कितनी कितने किस
            किसी किसे किसको किसका किसकी किसके किसने जो जिस जिसे जिसका जिसकी जिसके जब जहां जैसे
            है हैं हो हूं था थी थे होता होती होते हुआ हुई हुए होगा होगी होंगे होना होने रहा रही
            रहे रहता रहती रहते
            मैं मुझे मुझको मेरा मेरी मेरे हम हमें हमको हमारा हमारी हमारे तुम तुम्हें तुमको तू आप
            आपको अपना अपनी अपने खुद यह ये यही वह वो वही इस उस इन उन इसे उसे इसको उसको इसका इसकी
            इसके उसका उसकी उसके इनका इनकी इनके उनका उनकी उनके इसमें उसमें इससे उससे इसलिए
            को से पर पे तक भी ही तो न ना नहीं मत और या एवं तथा लेकिन मगर क्योंकि कि अगर यदि फिर
            अब तब कभी सिर्फ बस केवल लिए साथ द्वारा अंदर बाहर ऊपर नीचे बीच पास बाद पहले वाला
            वाली वाले कोई कुछ सब सभी सबसे बहुत ज्यादा कम थोड़ा थोडा थोडी थोडे जरा एक दो दोनों हर में
            समझाओ समझा समझाइए समझाइये समझाएं समझाना समझना समझ बताओ बता बताइए बताइये बताएं
            बताना सिखाओ सिखाइए पढ़ाओ पढाओ पढ़ाइए पढ़ना पढना सुनाओ सुनो बोलो बोलिए कहो कहिए कहते
            कहता कहती कहलाता कहलाती पूछो पूछना दिखाओ लिखो
            कर करो करना करने करके करते करता करती करूं करें करे किया किए कीजिए दे दो दीजिए देना
            देता देती देते दिया ले लो लेना लेता लेती लेते लिया जा जाओ जाना जाता जाती जाते गया गई
            गए आ आओ आना आता आती आते आया आई आए बन बना बनता बनती बनते बनाते बनाता बनाती बनाया
            लगता लगती लगते लगा लगी चलता चलती चलते मिलता मिलती मिलते मिला मिली पता मालूम चाहिए
            चाहता चाहती चाहते सकता सकती सकते देखो सोचो
            मतलब अर्थ परिभाषा उदाहरण सवाल प्रश्न जवाब उत्तर पाठ अध्याय किताब विषय कक्षा
            अंतर फर्क प्रकार तरह तरीका तरीके उपयोग इस्तेमाल काम विस्तार संक्षेप आसान सरल सीधा
            छोटा छोटी बड़ा बडा बड़ी बडी लंबा अच्छा अच्छे ठीक सही गलत हां जी कृपया जरूर जल्दी
            दोबारा धीरे शब्द शब्दों भाषा नमस्ते नमस्कार धन्यवाद शुक्रिया भैया भाई दीदी यार नाम
            हाल सूत्र आज कल आजकल परसों तुम्हारा तुम्हारी तुम्हारे आपका आपकी आपके तेरा तेरी तेरे लागू कारण वजह जानकारी
            निकालते निकालना निकलता निकलती बढ़ता बढता बढ़ती बढती घटता घटती बारे सहित तीन चार पांच छह सात आठ नौ दस
            """,
            // Tanglish and Tamil request words.
            """
            enna ennadhu eppadi yen yaen yaar enga eppo sollu sollunga solluga pathi patri
            irukku irukkum enbathu endral enraal vilakkam vilakkavum puriyala theriyuma
            என்ன எப்படி ஏன் யார் எங்கே எப்போது சொல்லு சொல்லுங்கள் பற்றி இருக்கிறது என்பது என்றால்
            விளக்கம் விளக்கவும்
            """,
        )
    }

    private fun MutableSet<String>.addWords(vararg blocks: String) {
        for (block in blocks) {
            for (word in block.split(Regex("\\s+"))) {
                val cleaned = QueryNormalizer.clean(word)
                if (cleaned.isNotEmpty()) add(cleaned)
            }
        }
    }
}

internal sealed interface GlossaryEntry {
    /** A subject name: a ranking hint, not a search term. */
    data class Subject(val name: String) : GlossaryEntry

    /** English textbook words for one Hinglish or Hindi phrase. */
    data class Terms(val slots: List<Slot>) : GlossaryEntry

    /**
     * @param words alternatives for one word position ("money", "currency").
     * @param ofPrevious true when the target read "<previous> of <this>".
     */
    class Slot(val words: List<String>, val ofPrevious: Boolean)
}

/**
 * Hinglish / Hindi → English school vocabulary: physics, chemistry, biology, mathematics,
 * history, geography, civics and economics, in the Roman spellings learners type and recognisers
 * return, and in Devanagari.
 *
 * Table format, one entry per line: `english target = key, key, key`.
 * - Target: space-separated words become separate search terms that are expected side by side
 *   ("chemical reaction"); `|` separates alternatives for one word ("money|currency"); a literal
 *   `of` records the connector ("law of motion").
 * - Keys: one or more words; a multi-word key only matches as that exact phrase.
 *
 * Lookup order for a position in the question: the longest key first (up to [MAX_KEY_TOKENS]
 * words), each tried exactly and then by a spelling-insensitive form ([squash]: "prakaash",
 * "prakash" and "prakas" agree). A single word is finally tried without its Hindi plural or
 * oblique ending ("paudhon" → "paudha", "koshikayen" → "koshika", "कोशिकाओं" → "कोशिका").
 * The loose steps only apply to words of five letters or more, and never to a stop-word.
 */
internal object Glossary {

    const val MAX_KEY_TOKENS = 4

    /** Tokens shorter than this are only matched exactly: "taap" must not collide with "tap". */
    private const val MIN_FUZZY_LENGTH = 5

    class Match(val entry: GlossaryEntry, val length: Int)

    private val exact = HashMap<String, GlossaryEntry>()

    /** Squashed key → entry; a squashed key that two different entries share is left out. */
    private val fuzzy = HashMap<String, GlossaryEntry>()

    private val entries = ArrayList<GlossaryEntry>()
    private val problems = ArrayList<String>()

    /** Every key exactly as it is looked up; exposed for tests. */
    val keys: Set<String> get() = exact.keys

    /** Number of entries (targets), each with several keys. */
    val size: Int get() = entries.size

    /**
     * Mistakes in the table: a key given to two entries (the first one wins) or a malformed
     * line (skipped). Empty in a healthy build; a unit test keeps it that way. Never thrown,
     * because a typo in the vocabulary must not take the app down.
     */
    val dataProblems: List<String> get() = problems

    /** The entry whose key starts at token [start], preferring the longest key. */
    fun lookup(tokens: List<String>, start: Int, consumed: BooleanArray): Match? {
        val longest = minOf(MAX_KEY_TOKENS, tokens.size - start)
        for (length in longest downTo 1) {
            if ((start until start + length).any { consumed[it] }) continue
            val entry = if (length == 1) {
                val token = tokens[start]
                // Only an exact key may claim a filler word; the looser matches leave it alone.
                exact[token] ?: if (QueryNormalizer.isStopWord(token)) null else fuzzy(token) ?: inflected(token)
            } else {
                val key = tokens.subList(start, start + length).joinToString(" ")
                exact[key] ?: fuzzy(key)
            }
            if (entry != null) return Match(entry, length)
        }
        return null
    }

    private fun fuzzy(key: String, minLength: Int = MIN_FUZZY_LENGTH): GlossaryEntry? =
        if (key.length >= minLength) fuzzy[squash(key)] else null

    /** [token] without a Hindi plural or oblique ending, if that is a key. */
    private fun inflected(token: String): GlossaryEntry? {
        if (token.length < MIN_FUZZY_LENGTH) return null
        for ((ending, replacement) in INFLECTIONS) {
            if (!token.endsWith(ending)) continue
            val stem = token.dropLast(ending.length) + replacement
            if (stem.length < MIN_STEM_LENGTH) continue
            (exact[stem] ?: fuzzy(stem, MIN_FUZZY_STEM_LENGTH))?.let { return it }
        }
        return null
    }

    /**
     * Spelling-insensitive form of a Roman Hinglish word: long vowels shortened (aa→a, ee→i,
     * oo→u), w→v, ph→f, z→j, sh→s, doubled letters collapsed. Devanagari passes through.
     */
    fun squash(text: String): String {
        val replaced = text
            .replace("aa", "a").replace("ee", "i").replace("oo", "u")
            .replace("ph", "f").replace("sh", "s")
            .replace('w', 'v').replace('z', 'j')
        val out = StringBuilder(replaced.length)
        for (ch in replaced) {
            if (ch != ' ' && out.isNotEmpty() && out[out.length - 1] == ch && ch.code < 128) continue
            out.append(ch)
        }
        return out.toString()
    }

    private fun splitLine(line: String): Pair<String, List<String>>? {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#")) return null
        val at = trimmed.indexOf('=')
        if (at <= 0) {
            problems += "line without '=': \"$trimmed\""
            return null
        }
        val target = trimmed.substring(0, at).trim()
        val keyList = trimmed.substring(at + 1).split(',').map { it.trim() }.filter { it.isNotEmpty() }
        return target to keyList
    }

    private fun parseTarget(target: String): GlossaryEntry.Terms? {
        val slots = ArrayList<GlossaryEntry.Slot>()
        var ofPrevious = false
        for (part in target.split(' ')) {
            if (part.isEmpty() || part in TARGET_FILLER) continue
            if (part == "of") {
                ofPrevious = slots.isNotEmpty()
                continue
            }
            val words = part.split('|').map { QueryNormalizer.clean(it).replace(" ", "") }.filter { it.isNotEmpty() }
            if (words.isEmpty()) continue
            slots += GlossaryEntry.Slot(words, ofPrevious)
            ofPrevious = false
        }
        return if (slots.isEmpty()) null else GlossaryEntry.Terms(slots)
    }

    /**
     * Shortest singular the inflection rules may produce, and the shortest one that may also be
     * matched loosely. Two loose steps on a short word turn English into Hindi: "mason" is not
     * "masa" + plural, "write" is not "vritt" + oblique.
     */
    private const val MIN_STEM_LENGTH = 5
    private const val MIN_FUZZY_STEM_LENGTH = 6

    /** Small words a target may contain for readability; they are not search terms. */
    private val TARGET_FILLER = setOf("to", "and", "the", "in", "a")

    /**
     * Hindi plural and oblique endings, longest first, with what the singular ends in.
     * Deliberately short: every rule here is also applied to English words of the question
     * ("motion", "force"), and must not turn one of them into a glossary key.
     */
    private val INFLECTIONS: List<Pair<String, String>> = listOf(
        "iyon" to "i", "iyan" to "i", "iyaan" to "i",
        "ayen" to "a", "ayein" to "a", "aen" to "a", "aon" to "a",
        "yen" to "", "yein" to "", "ein" to "", "on" to "", "en" to "",
        "on" to "a", "e" to "a",
        "ियों" to "ी", "ियां" to "ी", "ाएं" to "ा", "ाओं" to "ा",
        "ों" to "", "ें" to "", "ों" to "ा", "े" to "ा",
    )

    // Last on purpose: an object initialises top to bottom, and this reads the tables above.
    init {
        val ambiguous = HashSet<String>()
        fun register(key: String, entry: GlossaryEntry) {
            val cleaned = QueryNormalizer.clean(key)
            if (cleaned.isEmpty()) return
            val existing = exact[cleaned]
            if (existing != null) {
                if (existing !== entry) problems += "key \"$cleaned\" is defined twice"
                return
            }
            exact[cleaned] = entry
            if (cleaned.length < MIN_FUZZY_LENGTH) return
            val squashed = squash(cleaned)
            if (squashed in ambiguous) return
            val clash = fuzzy[squashed]
            if (clash != null && clash !== entry) {
                fuzzy.remove(squashed)
                ambiguous += squashed
            } else {
                fuzzy[squashed] = entry
            }
        }
        for (line in GlossaryData.SUBJECTS.lineSequence()) {
            val (target, keyList) = splitLine(line) ?: continue
            val entry = GlossaryEntry.Subject(target)
            entries += entry
            keyList.forEach { register(it, entry) }
        }
        for (block in GlossaryData.TERMS) {
            for (line in block.lineSequence()) {
                val (target, keyList) = splitLine(line) ?: continue
                val entry = parseTarget(target)
                if (entry == null) {
                    problems += "no target words in \"${line.trim()}\""
                    continue
                }
                entries += entry
                keyList.forEach { register(it, entry) }
            }
        }
    }
}

/** The vocabulary itself. See [Glossary] for the line format. */
internal object GlossaryData {

    val SUBJECTS = """
        science = science, vigyan, vigyaan, saains, sains, विज्ञान, साइंस
        physics = physics, bhautiki, bhautik vigyan, bhautik shastra, fiziks, भौतिकी, भौतिक विज्ञान, फिजिक्स
        chemistry = chemistry, rasayan vigyan, rasayan shastra, kemistri, रसायन विज्ञान, रसायन शास्त्र, केमिस्ट्री
        biology = biology, jeev vigyan, jeevvigyan, jiv vigyan, bio, जीव विज्ञान, जीवविज्ञान, बायोलॉजी
        mathematics = mathematics, maths, math, ganit, गणित, मैथ, मैथ्स
        social science = social science, social studies, sst, samajik vigyan, samajik adhyayan, सामाजिक विज्ञान, सामाजिक अध्ययन
        history = history, itihas, itihaas, इतिहास, हिस्ट्री
        geography = geography, bhugol, bhoogol, भूगोल, जियोग्राफी
        civics = civics, nagrik shastra, nagarik shastra, rajniti vigyan, rajniti shastra, political science, polity, नागरिक शास्त्र, राजनीति विज्ञान, राजनीति शास्त्र
        economics = economics, arthashastra, arthshastra, अर्थशास्त्र, इकोनॉमिक्स
        english = angrezi, angreji, अंग्रेजी
        computer science = computer science, informatics
        accountancy = accountancy, lekhashastra, lekha shastra, लेखाशास्त्र
        business studies = business studies, vyavsay adhyayan, व्यवसाय अध्ययन
        psychology = psychology, manovigyan, मनोविज्ञान
        sociology = sociology, samajshastra, samaj shastra, समाजशास्त्र
        home science = home science, grih vigyan, गृह विज्ञान
        physical education = physical education, sharirik shiksha, शारीरिक शिक्षा
    """.trimIndent()

    private val PHYSICS = """
        force = bal, balon, बल, बलों
        motion = gati, gatiman, गति
        law of motion = gati ke niyam, gati ka niyam, gati niyam, गति के नियम, गति का नियम
        newton law of motion = newton ke niyam, newton ka niyam, newton ke gati ke niyam, nyuton ke niyam, न्यूटन के नियम, न्यूटन का नियम
        newton = nyuton, niutan, newtan, न्यूटन
        speed = raftaar, raftar, chaal, रफ्तार, चाल
        velocity = veg, vaig, वेग
        acceleration = tvaran, twaran, tvarn, त्वरण
        retardation|deceleration = mandan, मंदन
        distance = doori, duri, dooriyan, दूरी
        displacement = visthapan, vistapan, विस्थापन
        time = samay, समय
        mass = dravyaman, dravyamaan, द्रव्यमान
        weight = bhar, bhaar, vajan, wajan, vazan, भार, वजन
        gravitation|gravity = gurutvakarshan, gurutva akarshan, gurutva, gurutvakarshan bal, gurutv, गुरुत्वाकर्षण, गुरुत्व, गुरुत्वाकर्षण बल
        density = ghanatva, ghanatv, घनत्व
        pressure = dabav, daab, dabaav, दबाव, दाब
        energy = urja, oorja, urjaa, ऊर्जा, उर्जा
        kinetic energy = gatij urja, gatij oorja, गतिज ऊर्जा
        potential energy = sthitij urja, sthitij oorja, स्थितिज ऊर्जा
        conservation of energy = urja sanrakshan, urja ka sanrakshan, oorja sanrakshan, ऊर्जा संरक्षण, ऊर्जा का संरक्षण
        conservation = sanrakshan, sanrakshn, संरक्षण
        work = karya, kaarya, कार्य
        power = shakti, shakthi, शक्ति
        heat = ushma, ooshma, garmi, garmee, ऊष्मा, उष्मा, गर्मी
        temperature = taapmaan, tapman, taapman, tapmaan, taap, तापमान, ताप
        conduction = chalan, ushma chalan, चालन
        convection = sanvahan, संवहन
        radiation = vikiran, vikiraan, विकिरण
        light = prakash, prakaash, roshni, roshani, प्रकाश, रोशनी
        reflection = paravartan, pravartan, paraavartan, परावर्तन
        reflection of light = prakash ka paravartan, prakash paravartan, प्रकाश का परावर्तन
        refraction = apvartan, apavartan, अपवर्तन
        refraction of light = prakash ka apvartan, prakash apvartan, प्रकाश का अपवर्तन
        dispersion = vikshepan, varn vikshepan, विक्षेपण, वर्ण विक्षेपण
        mirror = darpan, aaina, aayna, sheesha, दर्पण, आईना
        lens = lens, lains, लेंस
        convex = uttal, uttal lens, उत्तल
        concave = avtal, avatal, अवतल
        image = pratibimb, प्रतिबिंब, प्रतिबिम्ब
        shadow = chhaya, parchhai, parchai, छाया, परछाई
        rainbow = indradhanush, indradhanus, इंद्रधनुष, इन्द्रधनुष
        spectrum = varnkram, वर्णक्रम
        sound = dhwani, dhvani, awaaz, awaz, aawaz, avaaz, ध्वनि, आवाज
        speed of sound = dhwani ki chaal, dhwani ki gati, dhwani ka veg, awaz ki raftaar, awaaz ki speed, ध्वनि की चाल, ध्वनि की गति
        wave = tarang, tarange, तरंग
        frequency = aavritti, avritti, aavriti, आवृत्ति
        wavelength = tarangdairghya, tarang dairghya, तरंगदैर्घ्य
        amplitude = aayam, आयाम
        echo = pratidhwani, pratidhvani, goonj, gunj, प्रतिध्वनि, गूंज
        vibration = kampan, kampann, कंपन, कम्पन
        electric = vidyut, bijli, bijlee, विद्युत, बिजली
        electric energy = vidyut urja, vidyut oorja, विद्युत ऊर्जा
        electric current = vidyut dhara, bijli ki dhara, vidyut dhaara, विद्युत धारा
        current = dhara, dhaara, धारा
        potential difference|voltage = vibhavantar, vibhav antar, vibhav, विभवांतर, विभवान्तर, विभव
        resistance = pratirodh, pratirodhak, प्रतिरोध
        ohm law = ohm ka niyam, om ka niyam, ohms law, ohm law, ohms lo, om law, ओम का नियम, ओह्म का नियम
        circuit = paripath, vidyut paripath, परिपथ
        conductor = chalak, suchalak, चालक, सुचालक
        insulator = kuchalak, avrodhak, vidyutrodhi, कुचालक, अवरोधक
        charge = aavesh, avesh, vidyut aavesh, आवेश
        magnet = chumbak, chumbakatva, चुंबक, चुम्बक
        magnetic field = chumbakiya kshetra, chumbakiy kshetra, चुंबकीय क्षेत्र, चुम्बकीय क्षेत्र
        electromagnet = vidyut chumbak, विद्युत चुंबक
        friction = gharshan, ghirshan, gharshan bal, घर्षण, घर्षण बल
        inertia = jadatva, jadatv, jadta, जड़त्व
        momentum = samveg, sanveg, संवेग
        buoyancy|buoyant = utplavan, utplavakta, utplavan bal, उत्प्लावन, उत्प्लावकता
        floating|float = tairna, tairta, tairti, तैरना
        sinking|sink = doobna, doobta, doobti, dubna, dubta, डूबना
        lever = uttolak, उत्तोलक
        pulley = ghirni, ghirnee, घिरनी
        simple machine = saral machine, saral yantra, सरल मशीन, सरल यंत्र
        atom = parmanu, parmaanu, paramanu, परमाणु
        molecule = anu, anuon, अणु, अणुओं
        nucleus = nabhik, nabhikiya, नाभिक
        solar system = saur mandal, sauryamandal, saurmandal, saur parivar, सौर मंडल, सौरमंडल, सौर परिवार
        solar energy = saur urja, saur oorja, सौर ऊर्जा
        eclipse = grahan, ग्रहण
        solar eclipse = surya grahan, suryagrahan, सूर्य ग्रहण, सूर्यग्रहण
        lunar eclipse = chandra grahan, chandragrahan, चंद्र ग्रहण, चंद्रग्रहण
        planet = grah, graha, grahon, ग्रह, ग्रहों
        satellite = upgrah, upagrah, उपग्रह
        star = tara, taara, taare, taron, taaron, sitara, sitare, तारा, तारे, तारों, सितारा
        sun = suraj, surya, sooraj, soorya, सूरज, सूर्य
        moon = chand, chaand, chandrama, chandramaa, चांद, चंद्रमा, चन्द्रमा
        earth = prithvi, prithvee, dharti, dharati, पृथ्वी, धरती
        galaxy = aakashganga, akashganga, आकाशगंगा
        universe = brahmand, brahmaand, ब्रह्मांड, ब्रह्माण्ड
        orbit = parikrama path, parikrama marg, kakshiya path, परिक्रमा पथ
        revolution of earth = prithvi ki parikrama, prithvi ka parikraman, पृथ्वी की परिक्रमा
        rotation = ghurnan, ghoornan, घूर्णन
        measurement = mapan, maapan, maap, मापन, माप
        unit = ikai, ikaai, matrak, maatrak, इकाई, मात्रक
        length = lambai, lambaai, लंबाई, लम्बाई
        thermometer = tapmapi, taapmapi, तापमापी, थर्मामीटर
        telescope = doorbeen, durbeen, doordarshi, दूरबीन, दूरदर्शी
        microscope = sukshmadarshi, sookshmadarshi, सूक्ष्मदर्शी
        nuclear energy = nabhikiya urja, parmanu urja, नाभिकीय ऊर्जा, परमाणु ऊर्जा
        renewable energy = navikarniya urja, akshay urja, नवीकरणीय ऊर्जा, अक्षय ऊर्जा
    """.trimIndent()

    private val CHEMISTRY = """
        matter = padarth, padaarth, dravya, पदार्थ, द्रव्य
        element = tatva, tatv, तत्व, तत्त्व
        compound = yaugik, yogik, यौगिक
        mixture = mishran, mishrann, मिश्रण
        solution = vilayan, ghol, vilyan, विलयन, घोल
        solute = vilay, vileya, विलेय
        solvent = vilayak, विलायक
        solubility|dissolve = ghulansheelta, vileyta, ghulna, ghulta, ghulti, घुलनशीलता, विलेयता, घुलना
        acid|acidic = amal, aml, amla, tezab, tejab, amliya, अम्ल, तेजाब, अम्लीय
        base|alkali = kshar, kshaar, kshariya, kshaarak, क्षार, क्षारक, क्षारीय
        salt = lavan, namak, lavann, लवण, नमक
        acid base salt = amal kshar lavan, amal kshar aur lavan, amla kshar aur lavan, अम्ल क्षार और लवण, अम्ल क्षार एवं लवण
        indicator = suchak, soochak, सूचक
        neutralisation|neutralization = udasinikaran, udaseenikaran, उदासीनीकरण
        metal = dhatu, dhaatu, dhatuen, dhatuon, धातु, धातुओं
        non metal = adhatu, adhaatu, अधातु
        alloy = mishra dhatu, mishradhatu, मिश्र धातु, मिश्रधातु
        ore = ayask, ayaska, अयस्क
        chemical = rasayanik, rasayan, raasayanik, रासायनिक, रसायन
        chemical reaction = rasayanik abhikriya, raasayanik abhikriya, rasayanik kriya, रासायनिक अभिक्रिया
        reaction = abhikriya, abhikriyaa, अभिक्रिया
        chemical equation = rasayanik samikaran, raasayanik samikaran, रासायनिक समीकरण
        chemical change = rasayanik parivartan, raasayanik parivartan, रासायनिक परिवर्तन
        physical change = bhautik parivartan, भौतिक परिवर्तन
        chemical formula = rasayanik sutra, rasayanik sootra, रासायनिक सूत्र
        chemical bond = rasayanik bandh, rasayanik aabandh, रासायनिक बंध, रासायनिक आबंध
        oxidation = upchayan, oxikaran, oxidikaran, उपचयन, ऑक्सीकरण
        reduction = apchayan, apachayan, अपचयन
        combustion|burning = dahan, jalna, jalana, jalta, दहन, जलना
        flame = jwala, lau, ज्वाला, लौ
        corrosion = sanksharan, sankshaaran, संक्षारण
        rusting|rust = jung lagna, jang lagna, zang lagna, jung lagana, loha jung, zang, जंग लगना, जंग
        catalyst = utprerak, उत्प्रेरक
        periodic table = aavart sarni, avart sarni, aavart saarni, आवर्त सारणी
        valency = sanyojakta, sanyojakata, संयोजकता
        atomic number = parmanu kramank, parmanu sankhya, परमाणु क्रमांक, परमाणु संख्या
        atomic mass = parmanu dravyaman, parmanu bhar, परमाणु द्रव्यमान, परमाणु भार
        solid = thos, thhos, ठोस
        liquid = drav, taral, द्रव, तरल
        gas = gas, gais, gaisen, गैस
        state of matter = padarth ki avastha, padarth ki avasthayen, padarth ki avasthaen, पदार्थ की अवस्था, पदार्थ की अवस्थाएं
        evaporation = vashpikaran, vashpan, vaashpikaran, vashpikarn, वाष्पीकरण, वाष्पन
        condensation = sanghanan, sanghnan, संघनन
        melting point = galnank, galanank, गलनांक
        boiling point = kvathnank, kwathnank, kvathanank, क्वथनांक
        melting = pighalna, galan, pighalta, पिघलना, गलन
        boiling = ubalna, ubalta, ubaal, उबलना
        freezing = jamna, himikaran, जमना, हिमीकरण
        sublimation = urdhvapatan, urdhwapatan, ऊर्ध्वपातन
        crystallisation|crystallization = kristalikaran, crystalikaran, क्रिस्टलीकरण
        distillation = aasavan, asavan, आसवन
        filtration = nispandan, chhanana, chhanna, निस्यंदन, छानना
        separation = prithakkaran, prithakkarn, alag karna, पृथक्करण
        soap = sabun, saabun, साबुन
        coal = koyla, koyala, कोयला
        fuel = indhan, eendhan, ईंधन, इंधन
        fibre|fiber = resha, reshe, tantu, रेशा, रेशे, तंतु
        iron = loha, lauh, लोहा
        copper = tamba, taamba, तांबा
        silver = chandi, chaandi, चांदी
        gold = swarn, suvarna, स्वर्ण
        water = pani, paani, jal, पानी, जल
        air = hawa, vayu, vaayu, havaa, हवा, वायु
        fire = aag, agni, आग, अग्नि
        ion = aayan, आयन
        electron = ilektron, इलेक्ट्रॉन
        proton = protaan, प्रोटॉन
        neutron = nyutron, न्यूट्रॉन
        carbon = karban, कार्बन
        oxygen = oxijan, pranvayu, ऑक्सीजन, प्राणवायु
        hydrogen = haidrojan, हाइड्रोजन
        nitrogen = naitrojan, नाइट्रोजन
        carbon dioxide = karban daioxide, कार्बन डाइऑक्साइड
        ph = ph, ph maan, ph scale, ph value, पीएच
        mole = mol sankalpana, मोल
        concentration = sandrata, saandrata, सांद्रता
        pure substance = shuddh padarth, शुद्ध पदार्थ
        colloid = kolaid, कोलाइड
        suspension = nilamban, निलंबन
    """.trimIndent()

    private val BIOLOGY = """
        cell = koshika, koshikaa, koshikayen, koshikaon, कोशिका, कोशिकाएं, कोशिकाओं
        structure = sanrachna, sanrachana, banawat, संरचना, बनावट
        cell wall = koshika bhitti, koshika bhiti, कोशिका भित्ति
        cell membrane = koshika jhilli, koshika jhili, कोशिका झिल्ली
        nucleus = kendrak, kendrk, केंद्रक, केन्द्रक
        cytoplasm = koshika dravya, jeev dravya, कोशिका द्रव्य, जीवद्रव्य
        tissue = utak, ootak, ऊतक, उत्तक
        organ = ang, angon, अंग
        organ system = ang tantra, ang tantr, अंग तंत्र
        digestion|digestive = pachan, paachan, pachan kriya, pachana, pachane, pachata, पाचन, पचाना
        digestive system = pachan tantra, paachan tantra, pachan tantr, पाचन तंत्र
        respiration|breathing = shwasan, swasan, shvasan, saans, sans lena, saans lena, श्वसन, सांस
        respiratory system = shwasan tantra, swasan tantra, श्वसन तंत्र
        circulation|circulatory = parisancharan, rakt parisancharan, rakt sanchar, परिसंचरण, रक्त परिसंचरण
        circulatory system = parisancharan tantra, परिसंचरण तंत्र
        excretion|excretory = utsarjan, utsarjan tantra, उत्सर्जन, उत्सर्जन तंत्र
        reproduction = prajanan, janan, prajnan, प्रजनन, जनन
        nervous system = tantrika tantra, tantrika tantr, तंत्रिका तंत्र
        nerve|neuron = tantrika, tantrika koshika, तंत्रिका
        skeleton|skeletal = kankal, kankaal, kankal tantra, कंकाल, कंकाल तंत्र
        heart = hriday, hridaya, dil, हृदय, दिल
        lung = fefde, phephde, fefda, phephda, fefdon, फेफड़े, फेफड़ा, फेफडे
        kidney = gurda, gurde, vrikk, गुर्दा, गुर्दे, वृक्क
        liver = yakrit, jigar, यकृत, जिगर
        stomach = amashay, aamashay, pet, peit, आमाशय, पेट
        stomach pain = pet dard, pet mein dard, pet me dard, पेट दर्द, पेट में दर्द
        pain = dard, peeda, दर्द, पीड़ा
        intestine = aant, aanth, aanten, आंत
        brain = dimag, dimaag, mastishk, दिमाग, मस्तिष्क
        blood = rakt, khoon, khun, rudhir, रक्त, खून, रुधिर
        bone = haddi, asthi, haddiyan, हड्डी, अस्थि
        muscle = peshi, manspeshi, maanspeshi, पेशी, मांसपेशी
        teeth|tooth = daant, dant, daanton, दांत
        skin = twacha, tvacha, त्वचा
        eye = aankh, aankhen, netra, आंख, नेत्र
        ear = kaan, karn indriya, कान
        tongue = jeebh, jibh, जीभ
        sense organ = gyanendriya, gyanendriyan, ज्ञानेंद्रिय, ज्ञानेन्द्रिय
        plant = paudha, paudhe, podha, paudhon, padap, पौधा, पौधे, पादप
        tree = ped, pedh, pedon, vriksh, पेड़, पेड, पेड़ों, वृक्ष
        animal = janwar, jaanwar, jantu, pashu, janvar, जानवर, जंतु, जन्तु, पशु
        organism|living = jeev, jiv, jeevon, jeevit, sajeev, जीव, जीवों, जीवित, सजीव
        non living = nirjeev, nirjiv, निर्जीव
        living thing = jeevit vastu, sajeev vastu, jeevit cheez, सजीव वस्तु
        microorganism|microbe = sukshmajeev, sukshm jeev, sookshm jeev, sukshmjeev, सूक्ष्मजीव, सूक्ष्म जीव
        bacteria = jeevanu, jivanu, jeewanu, जीवाणु
        virus = vishanu, vishaanu, विषाणु
        fungi|fungus = kavak, phaphund, fafund, कवक, फफूंद
        algae = shaival, shaiwal, शैवाल
        disease = rog, rogon, bimari, beemari, bimariyan, bimariyon, रोग, रोगों, बीमारी
        vaccine|vaccination = tika, teeka, tikakaran, teekakaran, टीका, टीकाकरण
        nutrition = poshan, poshann, पोषण
        nutrient = poshak tatva, poshak tatv, poshak padarth, पोषक तत्व
        balanced diet = santulit aahar, santulit ahar, santulit bhojan, संतुलित आहार
        food = bhojan, khana, aahar, ahar, khaana, भोजन, खाना, आहार
        fat = vasa, vasaa, वसा
        photosynthesis = prakash sanshleshan, prakash sansleshan, prakash sanshlesan, prakash sanshleshn, prakaash sanshleshan, foto synthesis, photo synthesis, fotosynthesis, photosinthesis, प्रकाश संश्लेषण, फोटोसिंथेसिस
        chlorophyll = parnharit, parnaharit, harit lavak, पर्णहरित, हरित लवक
        stomata = randhra, parn randhra, रंध्र, पर्णरंध्र
        transpiration = vashpotsarjan, vaashpotsarjan, वाष्पोत्सर्जन
        pollination = paragan, paraagan, परागण
        fertilisation|fertilization = nishechan, nishechn, निषेचन
        germination = ankuran, ankurit, अंकुरण
        seed = beej, bij, beejon, बीज, बीजों
        flower = phool, phul, pushp, फूल, पुष्प
        fruit = phal, fal, फल
        root = jad, jadein, jaden, jadon, जड़, जड, जड़ें
        stem = tana, tanaa, तना
        leaf|leaves = patti, patta, patte, pattiyan, parn, पत्ती, पत्ता, पत्ते, पर्ण
        heredity|genetics = anuvanshikta, anuvanshiki, aanuvanshikta, आनुवंशिकता, अनुवांशिकता, आनुवंशिकी
        evolution = jaiv vikas, kramik vikas, jaivik vikas, जैव विकास, क्रमिक विकास
        ecosystem = paritantra, paristhitiki tantra, paristhitik tantra, पारितंत्र, पारिस्थितिकी तंत्र
        food chain = khadya shrinkhala, aahar shrinkhala, khadya shrankhla, bhojan shrinkhala, खाद्य श्रृंखला, आहार श्रृंखला
        food web = khadya jaal, aahar jaal, खाद्य जाल
        habitat = aawas, awas, vaas sthan, आवास, वास स्थान
        adaptation = anukulan, anukoolan, अनुकूलन
        biodiversity = jaiv vividhta, jaiv vividhata, jaivik vividhta, जैव विविधता
        deforestation = vanon ki katai, van katai, nirvanikaran, jungle katna, वनों की कटाई, निर्वनीकरण
        forest = jungle, jangal, van kshetra, जंगल, वन
        wildlife = vanya jeev, vanyajeev, vanya prani, वन्य जीव, वन्यजीव
        gland = granthi, granthiyan, ग्रंथि
        hormone = harmon, हार्मोन
        adolescence = kishoravastha, kishor avastha, किशोरावस्था
        insect = keet, kida, keeda, keede, kide, कीट, कीड़ा, कीड़े
        bird = pakshi, chidiya, panchhi, पक्षी, चिड़िया
        fish = machhli, machli, machhali, matsya, मछली
        mammal = stanadhari, stanpayi, stanadhaari, स्तनधारी, स्तनपायी
        reptile = sarisrip, sarisrup, सरीसृप
        amphibian = ubhaychar, ubhayachar, उभयचर
        vertebrate = kasheruki, कशेरुकी
        silk = resham, रेशम
        wool = oon, ऊन
        cotton = kapas, kapaas, rui, कपास, रुई
        agriculture|farming = kheti, krishi, khetibadi, kheti badi, खेती, कृषि
        crop = fasal, phasal, fasalen, फसल
        farmer = kisan, kisaan, krishak, किसान, कृषक
        soil = mitti, mrida, मिट्टी, मृदा
        fertiliser|fertilizer|manure = khad, khaad, urvarak, khaad urvarak, खाद, उर्वरक
        irrigation = sinchai, seenchai, सिंचाई
        weed = kharpatwar, kharpatvar, खरपतवार
        pesticide = kitnashak, keetnashak, कीटनाशक
        harvest|harvesting = katai, fasal katai, कटाई
        milk = doodh, dudh, दूध
        sunlight = dhoop, dhup, surya ka prakash, suraj ki roshni, धूप, सूर्य का प्रकाश
        health = swasthya, svasthya, sehat, स्वास्थ्य, सेहत
        hygiene|cleanliness = swachhta, safai, svachhta, स्वच्छता, सफाई
        growth = vriddhi, vridhi, वृद्धि
        life process = jaiv prakram, jaivik prakriya, jeevan prakriya, जैव प्रक्रम
        dna = dna, डीएनए
    """.trimIndent()

    private val MATHEMATICS = """
        number = sankhya, sankhyaa, sankhyaen, sankhyayen, संख्या
        natural number = prakritik sankhya, prakrit sankhya, प्राकृतिक संख्या, प्राकृत संख्या
        whole number = purn sankhya, poorn sankhya, पूर्ण संख्या
        integer = purnank, poornank, purnaank, पूर्णांक
        rational number = parimey sankhya, parimeya sankhya, परिमेय संख्या
        irrational number = aparimey sankhya, aparimeya sankhya, अपरिमेय संख्या
        real number = vastavik sankhya, vaastavik sankhya, वास्तविक संख्या
        prime number = abhajya sankhya, abhajy sankhya, अभाज्य संख्या
        composite number = bhajya sankhya, भाज्य संख्या
        even number = sam sankhya, सम संख्या
        odd number = visham sankhya, विषम संख्या
        negative number = rinatmak sankhya, rinatmak, ऋणात्मक संख्या, ऋणात्मक
        positive number = dhanatmak sankhya, dhanatmak, धनात्मक संख्या, धनात्मक
        digit = ank, anko, अंक
        place value = sthaniya maan, sthaniy maan, स्थानीय मान
        fraction = bhinn, bhinna, bhinnon, frakshan, भिन्न
        decimal = dashamlav, dashmlav, dashamlaw, desimal, दशमलव
        percentage|percent = pratishat, pratishatta, प्रतिशत
        ratio = anupat, anupaat, अनुपात
        proportion = samanupat, samanupaat, समानुपात
        ratio proportion = anupat aur samanupat, anupat samanupat, अनुपात और समानुपात
        addition|sum = jod, jodna, yogfal, jodh, जोड़, जोड, योगफल
        subtraction = ghatana, ghatav, ghataav, ghatao, घटाना, घटाव
        multiplication|product = guna, gunan, gunanfal, gunaa, गुणा, गुणन, गुणनफल
        division = bhag, bhaag, vibhajan kriya, bhagfal, भाग, भागफल
        remainder = sheshfal, shesh, शेषफल, शेष
        factor|factorisation = gunankhand, gunan khand, गुणनखंड, गुणनखण्ड
        multiple = gunaj, apvartya, गुणज, अपवर्त्य
        lcm = lasa, laghuttam samapvartya, laghutam samapvartya, लसा, लघुत्तम समापवर्त्य
        hcf = masa, mahattam samapvartak, mahatam samapvartak, मसा, महत्तम समापवर्तक
        square = varg, वर्ग
        square root = vargmool, varg mool, vargmul, वर्गमूल
        cube = ghan, घन
        cube root = ghanmool, ghan mool, ghanmul, घनमूल
        exponent|power = ghatank, ghaat, ghaatank, घातांक, घात
        algebra|algebraic = beejganit, bijganit, beej ganit, बीजगणित
        equation = samikaran, sameekaran, samikarn, समीकरण
        linear equation = rekhik samikaran, raikhik samikaran, rekhiya samikaran, रैखिक समीकरण, रेखीय समीकरण
        quadratic equation = dwighat samikaran, dvighat samikaran, dwighaat samikaran, द्विघात समीकरण
        polynomial = bahupad, bahupadh, बहुपद
        variable = char rashi, chhar rashi, चर राशि
        constant = achar rashi, sthirank, अचर राशि, स्थिरांक
        expression = vyanjak, beejiya vyanjak, व्यंजक, बीजीय व्यंजक
        identity = sarvasamika, sarvsamika, सर्वसमिका
        geometry = jyamiti, rekhaganit, jyaamiti, ज्यामिति, रेखागणित
        point = bindu, bindoo, बिंदु, बिन्दु
        line = rekha, rekhaa, rekhaen, rekhayen, rekhaon, रेखा, रेखाएं, रेखाओं
        line segment = rekhakhand, rekha khand, रेखाखंड, रेखाखण्ड
        ray = kiran, kirnen, किरण
        angle = kona, kono, konon, कोण, कोणों
        right angle = samkon, sam kon, समकोण
        acute angle = nyun kon, nyoon kon, न्यून कोण
        obtuse angle = adhik kon, अधिक कोण
        triangle = tribhuj, tribhuja, tribhujon, त्रिभुज
        right triangle = samkon tribhuj, समकोण त्रिभुज
        equilateral triangle = sambahu tribhuj, समबाहु त्रिभुज
        isosceles triangle = samdwibahu tribhuj, samdvibahu tribhuj, समद्विबाहु त्रिभुज
        quadrilateral = chaturbhuj, chaturbhuja, चतुर्भुज
        rectangle = aayat, aayaat, आयत
        parallelogram = samantar chaturbhuj, samanter chaturbhuj, समांतर चतुर्भुज, समान्तर चतुर्भुज
        rhombus = samchaturbhuj, sam chaturbhuj, समचतुर्भुज
        trapezium = samlamb, samlamb chaturbhuj, समलंब, समलम्ब
        polygon = bahubhuj, bahubhuja, बहुभुज
        circle = vritt, vrit, vritta, वृत्त
        radius = trijya, trijyaa, त्रिज्या
        diameter = vyas, vyaas, व्यास
        circumference = paridhi, paridhee, परिधि
        chord = jeeva, jiva, जीवा
        tangent = sparsh rekha, sparshrekha, स्पर्श रेखा
        perimeter = parimap, parimaap, परिमाप
        area = kshetrafal, kshetraphal, kshetrfal, क्षेत्रफल
        volume = aayatan, ayatan, आयतन
        surface area = prishthiya kshetrafal, prishth kshetrafal, prishthiy kshetrafal, पृष्ठीय क्षेत्रफल
        cuboid = ghanabh, ghanaabh, घनाभ
        cylinder = belan, belnakar, बेलन
        cone = shanku, shankhu, शंकु
        sphere = gola, golakar, गोला
        side = bhuja, bhujaa, bhujaen, bhujayen, bhujaon, भुजा, भुजाएं, भुजाओं
        hypotenuse = karn, karn rekha, कर्ण
        diagonal = vikarn, vikarna, विकर्ण
        perpendicular = lambvat, lamb rekha, लंब, लम्ब
        height = unchai, oonchai, uchai, ऊंचाई, ऊँचाई
        parallel line = samantar rekha, samanter rekha, samantar rekhayen, समांतर रेखा, समान्तर रेखा
        congruent|congruence = sarvangsam, sarvangasam, sarvangsamta, sarvangasamta, सर्वांगसम, सर्वांगसमता
        similar|similarity = samrup, samroop, samrupta, समरूप, समरूपता
        symmetry = sammiti, samamiti, सममिति
        theorem = pramey, prameya, प्रमेय
        pythagoras theorem = pythagoras pramey, paithagoras pramey, pythagoras theorum, paithagoras, pithagoras, baudhayan pramey, पाइथागोरस प्रमेय, पाइथागोरस, पायथागोरस
        trigonometry|trigonometric = trikonmiti, trikonamiti, trignometry, trikonmitiya, त्रिकोणमिति
        statistics = sankhyiki, sankhyaki, सांख्यिकी
        mean|average = madhyaman, ausat, madhya maan, samantar madhya, माध्य, औसत
        median = madhyika, maadhyika, माध्यिका
        mode = bahulak, bahulaka, बहुलक
        probability = prayikta, prayikata, sambhavna, sambhavana, प्रायिकता, संभावना
        data = aankde, aankda, ankde, aankdon, आंकड़े, आंकड़ा, आंकडे
        graph = aalekh, alekh, lekhachitra, आलेख, लेखाचित्र
        bar graph = dand aalekh, dand alekh, दंड आलेख
        pie chart = vritt aalekh, vritt alekh, वृत्त आलेख
        coordinate = nirdeshank, nirdeshaank, निर्देशांक
        coordinate geometry = nirdeshank jyamiti, निर्देशांक ज्यामिति
        set = samuchchay, samuchay, समुच्चय
        function = falan, phalan, फलन
        sequence|series = anukram, shreni, अनुक्रम, श्रेणी
        arithmetic progression = samantar shreni, samantar shredhi, समांतर श्रेणी, समांतर श्रेढ़ी
        logarithm = laghuganak, laghu ganak, लघुगणक
        derivative|differentiation = avkalan, avkalaj, अवकलन, अवकलज
        integral|integration = samakalan, samakal, समाकलन
        matrix|matrices = aavyuh, avyuh, आव्यूह
        determinant = sarnik, saarnik, सारणिक
        vector = sadish, sadish rashi, सदिश
        scalar = adish, adish rashi, अदिश
        permutation = kramchay, kramchaya, क्रमचय
        combination = sanchay, sanchaya, संचय
        simple interest = simple interest, sadharan byaj, saadharan byaj, sadharan byaaj, sadharan vyaj, saral byaj, साधारण ब्याज, सरल ब्याज
        compound interest = chakravriddhi byaj, chakravridhi byaj, chakravriddhi byaaj, chakravriddhi, चक्रवृद्धि ब्याज, चक्रवृद्धि
        interest = byaj, byaaj, vyaj, sood, ब्याज, सूद
        principal = mooldhan, muldhan, मूलधन
        profit = labh, laabh, munafa, munaafa, लाभ, मुनाफा
        loss = hani, haani, nuksan, nuksaan, हानि, नुकसान
        profit loss = labh hani, labh aur hani, laabh haani, लाभ हानि, लाभ और हानि
        discount = chhoot, chhut, batta, छूट, बट्टा
        cost price = kray mulya, kray moolya, क्रय मूल्य
        selling price = vikray mulya, vikray moolya, विक्रय मूल्य
        unitary method = aikik niyam, ekik niyam, ऐकिक नियम
        proof = upapatti, pramaan, उपपत्ति, प्रमाण
        mensuration = kshetramiti, kshetra miti, क्षेत्रमिति
        infinity|infinite = anant, अनंत, अनन्त
        zero = shunya, shoonya, शून्य
    """.trimIndent()

    private val HISTORY = """
        india = bharat, bhaarat, hindustan, hindusthan, bharatvarsh, भारत, हिंदुस्तान, हिन्दुस्तान
        country|nation = desh, deshon, rashtra, raashtra, देश, देशों, राष्ट्र
        world = duniya, vishwa, vishva, sansar, दुनिया, विश्व, संसार
        king = raja, raaja, rajaon, samrat, shasak, राजा, राजाओं, सम्राट, शासक
        queen = rani, raani, रानी
        empire = samrajya, saamrajya, samrajy, साम्राज्य
        kingdom|state = rajya, raajya, राज्य
        dynasty = vansh, rajvansh, वंश, राजवंश
        civilisation|civilization = sabhyata, sabhyataa, सभ्यता
        indus valley civilisation|civilization = sindhu ghati sabhyata, sindhu ghati ki sabhyata, sindhu sabhyata, सिंधु घाटी सभ्यता, सिन्धु घाटी सभ्यता
        indus valley = sindhu ghati, sindhu ghaati, सिंधु घाटी
        harappa|harappan = hadappa, harappa sabhyata, hadappa sabhyata, हड़प्पा, हडप्पा
        vedic = vaidik, vaidik kaal, vedik, वैदिक
        mughal = mugal, mughal samrajya, mugal samrajya, मुगल, मुग़ल
        maurya|mauryan = maurya vansh, maurya samrajya, mauryan, मौर्य
        gupta = gupta vansh, gupta samrajya, gupt samrajya, गुप्त वंश, गुप्त साम्राज्य
        ashoka = ashok, samrat ashok, ashoka samrat, अशोक, सम्राट अशोक
        akbar = akbar badshah, अकबर
        gandhi = gandhiji, gandhi ji, mahatma gandhi, bapu, गांधी, गांधीजी, महात्मा गांधी
        nehru = jawaharlal nehru, pandit nehru, नेहरू
        ambedkar = babasaheb, baba saheb, dr ambedkar, bhimrao ambedkar, अंबेडकर, आंबेडकर
        british = angrez, angrej, angrezi shasan, angrezi raj, british raj, अंग्रेज, ब्रिटिश
        east india company = east india company, ईस्ट इंडिया कंपनी
        colony|colonial|colonialism = upnivesh, upniveshvad, aupniveshik, उपनिवेश, उपनिवेशवाद, औपनिवेशिक
        freedom|independence = swatantrata, azadi, aazadi, swadhinta, svatantrata, स्वतंत्रता, आजादी, स्वाधीनता
        freedom struggle = swatantrata sangram, azadi ki ladai, swatantrata andolan, स्वतंत्रता संग्राम, आजादी की लड़ाई
        national movement = rashtriya andolan, राष्ट्रीय आंदोलन
        movement = andolan, aandolan, आंदोलन, आन्दोलन
        revolution = kranti, kraanti, क्रांति, क्रान्ति
        french revolution = francisi kranti, fransisi kranti, french kranti, france ki kranti, फ्रांसीसी क्रांति, फ्रांस की क्रांति
        russian revolution = roosi kranti, rusi kranti, roos ki kranti, रूसी क्रांति
        industrial revolution = audyogik kranti, audhyogik kranti, औद्योगिक क्रांति
        revolt|rebellion = vidroh, vidroha, bagawat, विद्रोह, बगावत
        revolt 1857 = 1857 ka vidroh, 1857 ki kranti, sipahi vidroh, attharah sau sattavan, 1857 का विद्रोह, सिपाही विद्रोह
        war = yuddh, yudh, ladai, yuddha, युद्ध, लड़ाई
        world war = vishwa yuddh, vishva yuddh, vishwayuddh, विश्व युद्ध, विश्वयुद्ध
        first world war = pratham vishwa yuddh, pehla vishwa yuddh, प्रथम विश्व युद्ध
        second world war = dwitiya vishwa yuddh, doosra vishwa yuddh, dusra vishwa yuddh, द्वितीय विश्व युद्ध
        nationalism = rashtravad, raashtravad, rashtrawad, राष्ट्रवाद
        non cooperation movement = asahyog andolan, asahayog andolan, असहयोग आंदोलन
        civil disobedience movement = savinay avagya andolan, savinay avagya, सविनय अवज्ञा आंदोलन, सविनय अवज्ञा
        quit india movement = bharat chhodo andolan, bharat chodo andolan, bharat chhodo, भारत छोड़ो आंदोलन
        salt march|satyagraha = namak satyagraha, dandi yatra, dandi march, namak andolan, नमक सत्याग्रह, दांडी यात्रा
        satyagraha = satyagrah, सत्याग्रह
        partition = bantwara, batwara, desh ka vibhajan, bharat ka vibhajan, vibhajan, बंटवारा, विभाजन
        socialism = samajwad, samajvad, समाजवाद
        communism = samyavad, saamyavad, साम्यवाद
        capitalism = punjivad, poonjivad, पूंजीवाद
        caste = jaati, jati pratha, jaati pratha, jati vyavastha, varn vyavastha, जाति, जाति प्रथा
        religion = dharm, dharma, mazhab, धर्म
        culture = sanskriti, sanskruti, संस्कृति
        tradition = parampara, paramparaa, परंपरा, परम्परा
        temple = mandir, mandiron, मंदिर
        mosque = masjid, मस्जिद
        fort = kila, qila, kile, kilon, durg, किला, किले, दुर्ग
        inscription = shilalekh, abhilekh, शिलालेख, अभिलेख
        archaeology|archaeological|archaeologist = puratatva, puratattva, puratatv, पुरातत्व
        coin = sikka, sikke, sikkon, mudrayen, सिक्का, सिक्के
        trader|merchant = vyapari, vyapaari, saudagar, व्यापारी
        tribe|tribal = janjati, adivasi, aadivasi, janjaati, जनजाति, आदिवासी
        peasant = krishak varg, raiyat, रैयत
        slavery|slave = gulami, daas pratha, ghulami, गुलामी, दास प्रथा
        reform = sudhar, sudhaar, samaj sudhar, सुधार
        social reformer = samaj sudharak, समाज सुधारक
        ancient = prachin, praachin, prachin kaal, प्राचीन
        medieval = madhyakalin, madhyakaleen, madhya kaal, मध्यकालीन, मध्यकाल
        modern = aadhunik, adhunik, आधुनिक
        source of history = itihas ke srot, itihas ke strot, इतिहास के स्रोत
        stone age = pashan kaal, pashan yug, paashan kaal, पाषाण काल, पाषाण युग
        buddhism|buddha = bauddh dharm, bauddh, buddh, gautam buddh, बौद्ध धर्म, बुद्ध, बौद्ध
        jainism|mahavira = jain dharm, mahavir, महावीर, जैन धर्म
        first = pehla, pahla, pratham, pehli, pahli, 1st, पहला, प्रथम, पहली
        second = doosra, dusra, dwitiya, doosri, dusri, 2nd, दूसरा, द्वितीय, दूसरी
        third = teesra, tisra, tritiya, teesri, tisri, 3rd, तीसरा, तृतीय, तीसरी
    """.trimIndent()

    private val GEOGRAPHY = """
        climate = jalvayu, jalwayu, jalvaayu, जलवायु
        weather = mausam, mosam, mausum, मौसम
        season = ritu, rituen, ऋतु
        monsoon = mansoon, mansun, monsun, मानसून
        rain|rainfall = barish, baarish, varsha, barsat, baris, बारिश, वर्षा
        atmosphere = vayumandal, vaayumandal, vayu mandal, वायुमंडल, वायुमण्डल
        latitude = akshansh, akshaansh, अक्षांश
        longitude = deshantar, deshaantar, देशांतर, देशान्तर
        equator = bhumadhya rekha, bhoomadhya rekha, vishuvat rekha, भूमध्य रेखा, विषुवत रेखा
        tropic of cancer = kark rekha, karka rekha, कर्क रेखा
        tropic of capricorn = makar rekha, मकर रेखा
        north pole = uttari dhruv, uttar dhruv, उत्तरी ध्रुव
        south pole = dakshini dhruv, dakshin dhruv, दक्षिणी ध्रुव
        north india = uttar bharat, uttari bharat, उत्तर भारत
        south india = dakshin bharat, dakshini bharat, दक्षिण भारत
        continent = mahadweep, mahadvip, mahadwip, महाद्वीप
        ocean = mahasagar, mahaasagar, महासागर
        sea = samudra, sagar, samundar, samudr, समुद्र, सागर
        island = dweep, dvip, taapu, द्वीप, टापू
        river = nadi, nadiyan, nadiyon, nadee, नदी, नदियां, नदियों
        lake = jheel, jhil, झील
        mountain = pahad, parvat, pahaad, pahadon, पहाड़, पहाड, पर्वत
        plateau = pathar, pathaar, पठार
        plain = maidan, maidaan, maidani, मैदान
        desert = registan, marusthal, registaan, रेगिस्तान, मरुस्थल
        valley = ghati, ghaati, घाटी
        glacier = himnad, himani, हिमनद, हिमानी
        volcano = jwalamukhi, jvalamukhi, ज्वालामुखी
        earthquake = bhukamp, bhookamp, भूकंप, भूकम्प
        rock = chattan, chattaan, patthar, shail, चट्टान, पत्थर, शैल
        mineral = khanij, khanij padarth, खनिज
        erosion = apardan, mrida apardan, अपरदन
        flood = baadh, baadhen, बाढ़, बाढ
        drought|famine = sookha, sukha, akaal, akal, सूखा, अकाल
        cyclone = chakravat, chakrawat, toofan, tufan, चक्रवात, तूफान
        disaster = aapda, apda, prakritik aapda, आपदा
        pollution = pradushan, pradooshan, pradushn, प्रदूषण
        air pollution = vayu pradushan, hawa pradushan, वायु प्रदूषण
        water pollution = jal pradushan, pani pradushan, जल प्रदूषण
        environment = paryavaran, paryaavaran, paryavarn, पर्यावरण
        global warming = vaishvik tapan, bhumandaliya ushmikaran, vaishvik ushnata, वैश्विक तापन, भूमंडलीय ऊष्मीकरण
        greenhouse effect = harit grih prabhav, green house prabhav, हरित गृह प्रभाव
        ozone layer = ozone parat, ojon parat, ओजोन परत
        map = naksha, manchitra, maanchitra, nakshe, नक्शा, मानचित्र
        direction = disha, dishayen, dishaen, दिशा
        globe = glob, ग्लोब
        water cycle = jal chakra, jal chakr, pani ka chakra, जल चक्र
        groundwater = bhujal, bhoojal, bhumigat jal, भूजल, भूमिगत जल
        rainwater harvesting = varsha jal sanchayan, varsha jal sangrahan, वर्षा जल संचयन, वर्षा जल संग्रहण
        water conservation = jal sanrakshan, pani bachao, जल संरक्षण
        natural resource = prakritik sansadhan, praakritik sansadhan, प्राकृतिक संसाधन
        resource = sansadhan, sansaadhan, संसाधन
        natural vegetation = prakritik vanaspati, प्राकृतिक वनस्पति
        vegetation = vanaspati, वनस्पति
        population = jansankhya, aabadi, abadi, jan sankhya, जनसंख्या, आबादी
        migration = pravas, pravasan, palayan, प्रवास, पलायन
        village|rural = gaon, gaanv, gramin, graamin, गांव, ग्रामीण
        city|urban = shahar, shahr, nagar, shahari, शहर, नगर, शहरी
        transport = parivahan, yatayat, yaatayat, परिवहन, यातायात
        communication = sanchar, sanchaar, संचार
        industry = udyog, udhyog, udyogon, उद्योग
        mining = khanan, khadan, खनन, खदान
        dam = bandh pariyojana, baandh, बांध
        tide = jwar bhata, jwar bhaata, jvar bhata, ज्वार भाटा
        day night = din raat, din aur raat, din rat, दिन रात, दिन और रात
        day = din, divas, दिन, दिवस
        night = raat, ratri, रात, रात्रि
        sky = aakash, aasman, akash, aasmaan, आकाश, आसमान
        cloud = badal, baadal, badalon, बादल
        wind = pawan, pavan, aandhi, पवन, आंधी
        snow|ice = barf, baraf, बर्फ, हिम
        himalaya = himalay, himaalay, हिमालय
        ganga = ganga nadi, gangaa, गंगा
        capital city = rajdhani, raajdhani, राजधानी
        week = hafta, hafte, haftaa, saptah, हफ्ता, हफ़्ता, सप्ताह
        national = rashtriya, raashtriya, राष्ट्रीय
        boundary|border = seema, sarhad, सीमा, सरहद
        tropical = ushnakatibandhiya, ushn katibandhiya, उष्णकटिबंधीय
        biosphere = jaivmandal, jaiv mandal, जैवमंडल
        lithosphere = sthalmandal, sthal mandal, स्थलमंडल
        hydrosphere = jalmandal, jal mandal, जलमंडल
    """.trimIndent()

    private val CIVICS = """
        policy = niti, neeti, नीति
        constitution = samvidhan, sanvidhan, samvidhaan, sanvidhaan, संविधान
        constitution of india = bharat ka samvidhan, bharatiya samvidhan, bhartiya samvidhan, भारत का संविधान, भारतीय संविधान
        preamble = prastavana, prastaavana, uddeshika, प्रस्तावना, उद्देशिका
        amendment = sanshodhan, samvidhan sanshodhan, संशोधन
        democracy|democratic = loktantra, loktantr, prajatantra, jantantra, loktantrik, लोकतंत्र, प्रजातंत्र, लोकतांत्रिक
        republic = ganatantra, gantantra, ganrajya, गणतंत्र, गणराज्य
        government = sarkar, sarkaar, shasan, सरकार, शासन
        central government = kendra sarkar, kendriya sarkar, केंद्र सरकार, केन्द्र सरकार
        state government = rajya sarkar, raajya sarkar, राज्य सरकार
        local government = sthaniya sarkar, sthaniya shasan, sthaniya swashasan, स्थानीय सरकार, स्थानीय शासन
        law = kanoon, kanun, qanoon, kaanoon, niyam, कानून, नियम
        right = adhikar, adhikaar, adhikaron, अधिकार
        fundamental right = maulik adhikar, moulik adhikar, mool adhikar, मौलिक अधिकार, मूल अधिकार
        fundamental duty = maulik kartavya, mool kartavya, मौलिक कर्तव्य, मूल कर्तव्य
        duty = kartavya, kartavy, farz, कर्तव्य, फर्ज
        human right = manav adhikar, maanav adhikar, manvadhikar, मानव अधिकार, मानवाधिकार
        right to education = shiksha ka adhikar, शिक्षा का अधिकार
        right to equality = samanta ka adhikar, समानता का अधिकार
        election = chunav, chunaav, nirvachan, चुनाव, निर्वाचन
        vote|voting = matdan, matdaan, vote dena, मतदान
        election commission = chunav aayog, nirvachan aayog, चुनाव आयोग, निर्वाचन आयोग
        parliament = sansad, sansad bhavan, संसद
        legislature|legislative = vidhayika, vidhanmandal, vyavasthapika, विधायिका, व्यवस्थापिका
        executive = karyapalika, kaaryapalika, कार्यपालिका
        judiciary|court = nyaypalika, nyayapalika, nyayalaya, adalat, adaalat, न्यायपालिका, न्यायालय, अदालत
        supreme court = sarvoch nyayalaya, sarvochch nyayalaya, uchchatam nyayalaya, सर्वोच्च न्यायालय, उच्चतम न्यायालय
        high court = uchch nyayalaya, uchcha nyayalaya, उच्च न्यायालय
        judge = nyayadhish, nyayadheesh, न्यायाधीश
        president = rashtrapati, raashtrapati, राष्ट्रपति
        vice president = uprashtrapati, up rashtrapati, उपराष्ट्रपति
        prime minister = pradhan mantri, pradhanmantri, pradhaan mantri, प्रधान मंत्री, प्रधानमंत्री
        chief minister = mukhya mantri, mukhyamantri, मुख्य मंत्री, मुख्यमंत्री
        minister = mantri, mantree, मंत्री
        council of minister = mantri parishad, mantriparishad, मंत्रिपरिषद, मंत्री परिषद
        governor = rajyapal, raajyapal, राज्यपाल
        legislative assembly = vidhan sabha, vidhansabha, vidhaan sabha, विधान सभा, विधानसभा
        lok sabha = lok sabha, loksabha, लोक सभा, लोकसभा
        rajya sabha = rajya sabha, rajyasabha, राज्य सभा, राज्यसभा
        panchayat|panchayati = panchayat, gram panchayat, panchayati raj, panchaayat, पंचायत, ग्राम पंचायत, पंचायती राज
        gram sabha = gram sabha, graam sabha, ग्राम सभा
        municipality|municipal = nagar palika, nagarpalika, nagar nigam, nagar parishad, नगर पालिका, नगरपालिका, नगर निगम
        citizen = nagrik, naagrik, nagarik, नागरिक
        citizenship = nagrikta, naagrikta, nagarikta, नागरिकता
        secularism|secular = dharmnirpekshta, dharm nirpekshta, dharmnirpeksh, panthnirpeksh, panthnirpekshta, धर्मनिरपेक्षता, धर्मनिरपेक्ष, पंथनिरपेक्ष
        equality = samanta, samaanta, barabari, samta, समानता, बराबरी, समता
        inequality = asamanta, asamaanta, gair barabari, असमानता
        justice = nyay, nyaay, insaf, न्याय, इंसाफ
        liberty = swatantrata ka adhikar, स्वतंत्रता का अधिकार
        discrimination = bhedbhav, bhed bhav, bhedbhaav, भेदभाव
        federalism|federal = sanghvad, sanghwad, sanghiya, sanghiya vyavastha, संघवाद, संघीय
        political party = rajnitik dal, rajnaitik dal, raajnitik dal, rajnitik party, राजनीतिक दल, राजनैतिक दल
        politics|political = rajniti, raajniti, rajneeti, rajnitik, राजनीति, राजनीतिक
        power sharing = satta ki sajhedari, satta ki saajhedari, satta sajhedari, सत्ता की साझेदारी
        separation of power = shakti prithakkaran, shaktiyon ka prithakkaran, शक्ति पृथक्करण
        child labour = bal shram, baal shram, bal majdoori, bal mazdoori, बाल श्रम, बाल मजदूरी
        education = shiksha, shikshaa, शिक्षा
        gender = ling, laingik, ling bhed, लिंग, लैंगिक
        women = mahila, mahilayen, mahilaon, aurat, nari, striyan, महिला, महिलाएं, औरत, नारी
        emergency = apatkal, aapatkal, aapaatkal, आपातकाल
        public facility = sarvajanik suvidha, sarvajanik suvidhayen, सार्वजनिक सुविधा, सार्वजनिक सुविधाएं
        diversity = vividhta, vividhata, anekta, विविधता, अनेकता
        unity = ekta, ekata, एकता
        society = samaj, samaaj, समाज
        community = samuday, samudaay, समुदाय
        marginalisation|marginalised = hashiyakaran, hashiye par, हाशियाकरण
        united nations = sanyukt rashtra, sanyukta rashtra, sanyukt rashtra sangh, संयुक्त राष्ट्र, संयुक्त राष्ट्र संघ
        dictatorship = tanashahi, taanashahi, तानाशाही
        monarchy = rajtantra, raajtantra, राजतंत्र
        bill = vidheyak, विधेयक
        police = pulis, thana, पुलिस
    """.trimIndent()

    private val ECONOMICS = """
        money|currency = mudra, mudraa, paisa, paise, rupaya, rupaye, dhan, मुद्रा, पैसा, पैसे, रुपया, धन
        loan|credit = rin, karz, karza, karj, udhaar, udhar, ऋण, कर्ज, उधार
        bank = bank, baink, बैंक
        saving = bachat, bachaat, बचत
        investment = nivesh, niveshak, निवेश
        income = aay, aamdani, amdani, kamai, आय, आमदनी, कमाई
        expenditure|expense = vyay, kharch, kharcha, व्यय, खर्च
        income tax = aay kar, aaykar, आय कर, आयकर
        tax = kar pranali, tax, lagaan, lagan, कर प्रणाली, टैक्स, लगान
        budget = bajat, budget, बजट
        poverty = garibi, gareebi, nirdhanta, गरीबी, निर्धनता
        poverty line = garibi rekha, gareebi rekha, गरीबी रेखा
        unemployment = berozgari, berojgari, bekari, berozgaari, बेरोजगारी, बेकारी
        employment = rozgar, rojgar, rozgaar, naukri, रोजगार, नौकरी
        inflation = mehngai, mahangai, mehangai, mudrasfiti, mudra sfiti, महंगाई, मुद्रास्फीति
        market = bazaar, bazar, baazar, mandi, बाजार, मंडी
        demand = maang, मांग
        supply = aapurti, apurti, purti, आपूर्ति, पूर्ति
        production = utpadan, utpaadan, उत्पादन
        factor of production = utpadan ke sadhan, utpadan ke saadhan, उत्पादन के साधन
        consumer = upbhokta, upabhokta, उपभोक्ता
        consumer right = upbhokta adhikar, upbhokta ke adhikar, उपभोक्ता अधिकार, उपभोक्ता के अधिकार
        trade = vyapar, vyapaar, vyaapar, व्यापार
        export = niryat, niryaat, निर्यात
        import = aayat vyapar, aayaat vyapar, आयात व्यापार
        import export = aayat niryat, aayat aur niryat, आयात निर्यात, आयात और निर्यात
        economy = arthvyavastha, arthavyavastha, arth vyavastha, अर्थव्यवस्था
        indian economy = bharatiya arthvyavastha, bhartiya arthvyavastha, भारतीय अर्थव्यवस्था
        development = vikas, vikaas, विकास
        sustainable development = satat vikas, satat poshniya vikas, dharaniya vikas, सतत विकास, सतत पोषणीय विकास
        human development = manav vikas, maanav vikas, मानव विकास
        globalisation|globalization = vaishvikaran, vaishwikaran, bhumandalikaran, bhoomandalikaran, वैश्वीकरण, भूमंडलीकरण
        liberalisation|liberalization = udarikaran, udaarikaran, उदारीकरण
        privatisation|privatization = nijikaran, nijeekaran, निजीकरण
        gross domestic product = sakal gharelu utpad, sakal gharelu utpaad, सकल घरेलू उत्पाद
        gdp = gdp, jeedeepee, जीडीपी
        national income = rashtriya aay, raashtriya aay, राष्ट्रीय आय
        per capita income = prati vyakti aay, prativyakti aay, प्रति व्यक्ति आय
        sector = kshetrak, क्षेत्रक
        primary sector = prathmik kshetra, prathmik kshetrak, प्राथमिक क्षेत्र, प्राथमिक क्षेत्रक
        secondary sector = dwitiyak kshetra, dwitiyak kshetrak, द्वितीयक क्षेत्र, द्वितीयक क्षेत्रक
        tertiary|service sector = tritiyak kshetra, seva kshetra, tritiyak kshetrak, तृतीयक क्षेत्र, सेवा क्षेत्र
        labour|worker = shram, shramik, majdoor, mazdoor, majdur, श्रम, श्रमिक, मजदूर
        wage = mazdoori, majdoori, vetan, majduri, मजदूरी, वेतन
        capital = poonji, punji, punjee, पूंजी
        land = bhumi, bhoomi, zameen, zamin, jameen, भूमि, जमीन
        food security = khadya suraksha, khaadya suraksha, खाद्य सुरक्षा
        public distribution system = sarvajanik vitaran pranali, ration ki dukan, सार्वजनिक वितरण प्रणाली, राशन की दुकान
        barter system = vastu vinimay, vastu vinimay pranali, वस्तु विनिमय, वस्तु विनिमय प्रणाली
        self help group = swayam sahayata samuh, svayam sahayata samooh, स्वयं सहायता समूह
        green revolution = harit kranti, hareet kranti, हरित क्रांति
        white revolution = shwet kranti, swet kranti, श्वेत क्रांति
        business = vyavsay, vyavasay, karobar, dhandha, व्यवसाय, कारोबार
        price = keemat, kimat, daam, mulya, moolya, कीमत, दाम, मूल्य
        goods = vastuen, vastu, वस्तुएं, वस्तु, सामान
        service = seva, sevayen, sevaen, सेवा, सेवाएं
        insurance = bima, beema, बीमा
        cooperative = sahkari, sahakari, sahkari samiti, सहकारी, सहकारी समिति
    """.trimIndent()

    val TERMS: List<String> = listOf(PHYSICS, CHEMISTRY, BIOLOGY, MATHEMATICS, HISTORY, GEOGRAPHY, CIVICS, ECONOMICS)
}
