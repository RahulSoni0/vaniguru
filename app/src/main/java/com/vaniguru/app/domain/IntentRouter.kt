package com.vaniguru.app.domain

import java.util.Locale

/**
 * What the learner wants from one utterance (docs/KRD.md §5). [GENERAL] is version 2 (§10.3): a
 * question outside the curriculum that a real on-device model answers from its own knowledge.
 */
enum class VoiceIntent { DOUBT, VIVA_START, VIVA_ANSWER, TEACHER_PREP, VAGUE, OUT_OF_SYLLABUS, GENERAL }

/** How a reply to a check question is worded, read off its words alone ([IntentRouter.replyKind]). */
enum class ReplyKind {
    /** It asks or requests something: "earthquake kyun aata hai?", "magnet samjhao". */
    QUESTION,

    /** The learner says they do not know: "pata nahi", "I don't know". */
    UNSURE,

    /** Anything else: an attempt to answer, right or wrong. */
    STATEMENT,
}

/**
 * Pure, deterministic intent routing. No I/O: the caller resolves the topic through
 * [CurriculumRepository.findTopic] and passes the result in.
 */
object IntentRouter {

    /**
     * @param topic what the curriculum lookup found for [transcript], or null.
     * @param vivaQuestionPending true while a viva question is waiting for its answer and the
     *   caller has ruled out a new request with [abandonsViva]; the utterance is then the answer.
     */
    fun route(
        transcript: String,
        mode: AppMode,
        topic: Topic?,
        vivaQuestionPending: Boolean,
    ): VoiceIntent {
        if (vivaQuestionPending) return VoiceIntent.VIVA_ANSWER
        val words = normalize(transcript)
        return when {
            hasVivaTrigger(words) -> VoiceIntent.VIVA_START
            topic != null && namesSomething(words) ->
                if (mode == AppMode.TEACHER) VoiceIntent.TEACHER_PREP else VoiceIntent.DOUBT
            hasExplainCue(words) -> VoiceIntent.VAGUE
            else -> VoiceIntent.OUT_OF_SYLLABUS
        }
    }

    /**
     * Version 2 routing (docs/KRD.md §10.3) for an utterance that names none of the curated
     * topics, once the caller has searched the NCERT pack.
     *
     * - Nothing but filler and request words ("Yeh formula samjhao") stays [VoiceIntent.VAGUE].
     * - With passages it is answered from them: [VoiceIntent.DOUBT], or
     *   [VoiceIntent.TEACHER_PREP] when a real model can write the classroom analogy.
     * - Without passages a real model answers it as [VoiceIntent.GENERAL]; with no model the
     *   version 1 result of [route] stands.
     *
     * @param hasPassages the NCERT search returned at least one passage.
     * @param generative a real model is loaded right now.
     */
    fun routeUncurated(
        transcript: String,
        mode: AppMode,
        hasPassages: Boolean,
        generative: Boolean,
    ): VoiceIntent {
        val words = normalize(transcript)
        val explain = hasExplainCue(words)
        return when {
            explain && !namesSomething(words) -> VoiceIntent.VAGUE
            hasPassages && generative && mode == AppMode.TEACHER -> VoiceIntent.TEACHER_PREP
            hasPassages -> VoiceIntent.DOUBT
            generative -> VoiceIntent.GENERAL
            explain -> VoiceIntent.VAGUE
            else -> VoiceIntent.OUT_OF_SYLLABUS
        }
    }

    /**
     * A request to explain that names nothing at all ("Yeh formula samjhao", "isko samjhao"):
     * there is nothing to search for, so the clarifying question is the only useful reply.
     */
    fun isVagueRequest(transcript: String): Boolean {
        val words = normalize(transcript)
        return hasExplainCue(words) && !namesSomething(words)
    }

    /** True when [transcript] holds at least one word that could identify a subject. */
    /**
     * True when [transcript] only makes sense with the previous turn: it points back with a
     * pronoun ("iski unit", "uska formula", "what is its unit") or opens with a connective
     * ("aur ...", "and ...", "phir ..."). Only then is the earlier exchange put in the prompt
     * and the previous question added to the search (docs/KRD.md §11.2); a fresh question gets
     * neither, so an old topic cannot leak into it.
     */
    fun isFollowUp(transcript: String): Boolean {
        val words = normalize(transcript).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return false
        if (words.first() in FOLLOW_UP_OPENERS && words.size > 1) return true
        return words.any { it in FOLLOW_UP_POINTERS }
    }

    fun mentionsSubject(transcript: String): Boolean = namesSomething(normalize(transcript))

    /**
     * A question about something that changes by the day (today's score, the news, the weather,
     * the date). No textbook passage answers it, so it is never searched for: a real model says
     * it is offline, and without one it is out of syllabus.
     */
    /**
     * Greetings, thanks and questions about VaniGuru itself ("tum kaise ho", "tumhara naam kya
     * hai", "ek joke sunao"): answered by the model directly, never searched in the textbooks,
     * where a stray word would find an unrelated chapter (docs/KRD.md §11.2).
     */
    fun isSmallTalk(transcript: String): Boolean {
        val words = " ${normalize(transcript)} "
        return SMALL_TALK_PHRASES.any { words.contains(" $it ") }
    }

    fun asksLiveInformation(transcript: String): Boolean {
        val words = normalize(transcript).split(' ')
        return words.any { it in LIVE_TOPIC_WORDS } ||
            (words.any { it in TODAY_WORDS } && words.any { it in LIVE_WITH_TODAY_WORDS }) ||
            (words.any { it in SCORE_WORDS } && words.any { it in SPORT_WORDS })
    }

    /**
     * Whether a question that found no passage is worth turning into English textbook keywords
     * (docs/KRD.md §10.3): true for any non-Latin script, and for Roman text that carries
     * Hinglish or Tanglish function words. Plain English already is its own keyword list.
     */
    fun needsKeywordRewrite(transcript: String): Boolean {
        if (transcript.any { it.isLetter() && it.code > LAST_LATIN_CODE }) return true
        return normalize(transcript).split(' ').any { it in NON_ENGLISH_MARKERS }
    }

    /**
     * The class number the learner mentioned ("Class 9 Science", "9th class", "kaksha nau",
     * "कक्षा 9"), or null. Only classes 6 to 12 count: that is what the content pack covers.
     */
    fun gradeHint(transcript: String): Int? {
        val words = normalize(transcript).split(' ')
        for (index in words.indices) {
            if (words[index] !in CLASS_WORDS) continue
            val grade = gradeOf(words.getOrNull(index + 1)) ?: gradeOf(words.getOrNull(index - 1))
            if (grade != null) return grade
        }
        // "9th ka science": an ordinal on its own is enough, a bare number is not.
        return words.firstNotNullOfOrNull { word ->
            if (ORDINAL_SUFFIXES.any { word.endsWith(it) } || word in GRADE_WORDS) gradeOf(word) else null
        }
    }

    /** One word as a class number 6–12 ("9", "9th", "nau", "नौवीं"), or null. */
    fun gradeWord(word: String): Int? = gradeOf(normalize(word))

    /**
     * How [reply] is worded (docs/KRD.md §10.3); the viva intake uses it to tell a real question
     * from an answer to its step (docs/REVAMP_SPEC.md §00.4.2).
     * "I do not know" is recognised first, because Hinglish says it with a question word ("pata
     * nahi kya hota hai"). After that a question mark, a question word or a request to explain
     * or tell makes it a question; everything else is a statement.
     */
    fun replyKind(reply: String): ReplyKind {
        val words = normalize(reply)
        if (words.isEmpty()) return ReplyKind.STATEMENT
        if (UNSURE_PHRASES.any { containsPhrase(words, it) }) return ReplyKind.UNSURE
        val list = words.split(' ')
        val asks = reply.trimEnd().endsWith('?') ||
            list.any { word -> word in QUESTION_WORDS || REQUEST_PREFIXES.any(word::startsWith) } ||
            REQUEST_PHRASES.any { containsPhrase(words, it) }
        return if (asks) ReplyKind.QUESTION else ReplyKind.STATEMENT
    }

    /**
     * Keywords for grading a model-written viva answer offline, should the model be gone by the
     * time the learner replies: the content words of the short model answer, or the whole answer
     * when it has none ("5", "pH").
     */
    fun answerKeywords(modelAnswer: String): List<String> {
        val normalized = normalize(modelAnswer)
        if (normalized.isEmpty()) return emptyList()
        val content = normalized.split(' ')
            .filter { it.length >= MIN_ANSWER_KEYWORD_LENGTH && it !in ANSWER_STOP_WORDS }
            .distinct()
        return content.ifEmpty { listOf(normalized) }
    }

    /** "viva", "quiz", "test lo" and their common spoken variants, in Hinglish or English. */
    fun isVivaTrigger(transcript: String): Boolean = hasVivaTrigger(normalize(transcript))

    /** A request to explain or a study word ("samjhao", "explain", "formula", "sawal"). */
    fun isExplainRequest(transcript: String): Boolean = hasExplainCue(normalize(transcript))

    /**
     * Keyword evaluation for Socratic and viva answers: true when [answer] contains any of
     * [keywords]. Both sides are normalised first. To keep short keywords from matching inside
     * unrelated words, a keyword of one or two characters or made only of digits must be a whole
     * word ("5" does not match "15"), a three-character keyword must start a word ("kam" matches
     * "kam" and "kamti" but not "ekam"), and longer keywords match anywhere ("ghat" in
     * "ghatega", "synthesis" in "photosynthesis").
     */
    fun matchesAnyKeyword(answer: String, keywords: List<String>): Boolean {
        val words = normalize(answer)
        if (words.isEmpty()) return false
        return keywords.any { raw ->
            val keyword = normalize(raw)
            when {
                keyword.isEmpty() -> false
                keyword.length <= 2 || keyword.all { it.isDigit() } -> containsPhrase(words, keyword)
                keyword.length == 3 -> startsAWord(words, keyword)
                else -> words.contains(keyword)
            }
        }
    }

    /**
     * While a viva question is pending: is [transcript] a new request that abandons the viva,
     * rather than an answer to the question?
     *
     * A viva request is one. So is an explicit request to explain a recognised topic ("Ohm's law
     * samjhao"), which is what the demo chips send. Naming a topic is not enough on its own,
     * because the answer to a viva question often does exactly that ("ohm", "Pythagoras theorem").
     *
     * @param topic what the curriculum lookup found for [transcript], or null.
     */
    fun abandonsViva(transcript: String, topic: Topic?): Boolean {
        val words = normalize(transcript)
        return hasVivaTrigger(words) || (topic != null && asksToExplain(words) && namesSomething(words))
    }

    /**
     * Whether [transcript] could abandon a pending viva question at all. False for an ordinary
     * answer, which then needs no curriculum lookup.
     */
    fun mayAbandonViva(transcript: String): Boolean {
        val words = normalize(transcript)
        return hasVivaTrigger(words) || asksToExplain(words)
    }

    /**
     * Lower-case, drop apostrophes ("Ohm's" becomes "ohms"), turn every other punctuation mark or
     * symbol into a space and collapse runs of spaces. Combining marks are kept so Devanagari and
     * Tamil words survive intact.
     */
    fun normalize(text: String): String {
        val out = StringBuilder(text.length)
        var pendingSpace = false
        for (ch in text.lowercase(Locale.ROOT)) {
            when {
                ch in APOSTROPHES || ch.category == CharCategory.FORMAT -> Unit
                ch.isLetterOrDigit() || ch.category in MARK_CATEGORIES -> {
                    if (pendingSpace && out.isNotEmpty()) out.append(' ')
                    pendingSpace = false
                    out.append(ch)
                }
                else -> pendingSpace = true
            }
        }
        return out.toString()
    }

    private fun hasVivaTrigger(words: String): Boolean =
        words.split(' ').any { it in VIVA_WORDS } || VIVA_PHRASES.any { containsPhrase(words, it) }

    private fun hasExplainCue(words: String): Boolean =
        words.split(' ').any { word -> word in STUDY_WORDS || isExplainWord(word) }

    /**
     * False when the utterance is made only of filler, request and study words ("yeh formula
     * samjhao", "class 9 science ka sawal"): it names no topic, whatever a fuzzy full-text search
     * may have matched.
     */
    private fun namesSomething(words: String): Boolean =
        words.split(' ').any { word ->
            word.isNotEmpty() &&
                word !in FILLER_WORDS &&
                word !in STUDY_WORDS &&
                !word.all { it.isDigit() } &&
                !isExplainWord(word)
        }

    private fun isExplainWord(word: String): Boolean = EXPLAIN_PREFIXES.any { word.startsWith(it) }

    /** An explaining verb ("samjhao", "explain"), not just a study word such as "formula". */
    private fun asksToExplain(words: String): Boolean = words.split(' ').any { isExplainWord(it) }

    private fun containsPhrase(words: String, phrase: String): Boolean = " $words ".contains(" $phrase ")

    /** "9", "9th", "9vi", "nau", "nauvi", "नौवीं", "९" as a class number between 6 and 12. */
    private fun gradeOf(word: String?): Int? {
        if (word.isNullOrEmpty()) return null
        GRADE_WORDS_TO_NUMBER[word]?.let { return it }
        val digits = word.takeWhile { it.isDigit() }
        if (digits.isEmpty() || digits.length > 2) return null
        val suffix = word.substring(digits.length)
        if (suffix.isNotEmpty() && suffix !in ORDINAL_SUFFIXES) return null
        var number = 0
        for (digit in digits) {
            val value = Character.digit(digit, 10)
            if (value < 0) return null
            number = number * 10 + value
        }
        return number.takeIf { it in MIN_GRADE..MAX_GRADE }
    }

    private fun startsAWord(words: String, prefix: String): Boolean = " $words".contains(" $prefix")

    private const val APOSTROPHES = "'‘’`´"

    /** Letters above this code point are outside the Latin blocks (Devanagari, Tamil, ...). */
    private const val LAST_LATIN_CODE = 0x024F

    private const val MIN_GRADE = 6
    private const val MAX_GRADE = 12
    private const val MIN_ANSWER_KEYWORD_LENGTH = 4

    private val MARK_CATEGORIES = setOf(
        CharCategory.NON_SPACING_MARK,
        CharCategory.COMBINING_SPACING_MARK,
        CharCategory.ENCLOSING_MARK,
    )

    private val VIVA_WORDS = setOf(
        "viva", "vaiva", "waiva", "quiz", "kwiz",
        "वाइवा", "वायवा", "क्विज", "क्विज़", "வைவா",
        // The ten languages of docs/REVAMP_SPEC.md §00.6 [MT]: Bengali/Assamese, Marathi, Telugu,
        // Gujarati, Urdu, Kannada, Odia, Malayalam, Punjabi.
        "ভাইভা", "কুইজ", "व्हायवा", "వైవా", "క్విజ్", "વાઇવા", "ક્વિઝ", "وائیوا", "کوئز",
        "ವೈವಾ", "ಕ್ವಿಜ್", "ଭାଇଭା", "କୁଇଜ", "വൈവ", "ക്വിസ്", "ਵਾਈਵਾ", "ਕੁਇਜ਼",
    )

    private val VIVA_PHRASES = listOf(
        "test lo", "test le", "test lena", "test lijiye", "test karo", "mera test",
        "take my test", "take a test", "test me",
        "टेस्ट लो", "टेस्ट लीजिए", "வினாடி வினா",
    )

    /** A word starting with one of these asks for an explanation: samjhao, samjhaiye, explain. */
    private val EXPLAIN_PREFIXES = listOf(
        "samjh", "samajh", "explain", "sikha", "padha",
        "समझ", "सिखा", "पढ़ा", "விளக்",
    )

    private val STUDY_WORDS = setOf(
        "formula", "sawal", "question", "topic", "chapter", "lesson", "paath", "doubt",
        "theorem", "concept", "homework", "numerical", "problem",
        "फॉर्मूला", "फ़ॉर्मूला", "सूत्र", "सवाल", "टॉपिक", "पाठ", "अध्याय",
        "சூத்திரம்", "பாடம்", "கேள்வி",
    )

    /** Words that never identify a topic on their own. */
    private val FILLER_WORDS = setOf(
        "yeh", "ye", "yah", "is", "iss", "isko", "isse", "woh", "wo", "vo", "mujhe", "mujhko",
        "hume", "humko", "hamein", "zara", "thoda", "please", "ek", "koi", "kuch", "ka", "ki",
        "ke", "ko", "se", "mein", "me", "hai", "hain", "kya", "kaise", "aur", "bhi", "do", "de",
        "dijiye", "na", "to", "toh", "phir", "dobara", "the", "this", "that", "a", "an", "my",
        "it", "sir", "madam", "teacher", "guru", "vaniguru", "class", "kaksha", "math", "maths",
        "ganit", "science", "vigyan", "wala", "wali",
    )

    /** Small words of a short model answer that say nothing about whether a reply is right. */
    private val ANSWER_STOP_WORDS = setOf(
        "hota", "hoti", "hote", "hain", "kehte", "kahte", "jata", "jati", "jate", "wala", "wali",
        "with", "from", "that", "this", "they", "them", "then", "than", "have", "does", "into",
        "called", "known", "because", "kyunki", "isliye", "होता", "होती", "होते", "कहते",
    )

    private val CLASS_WORDS = setOf(
        "class", "kaksha", "kaksa", "grade", "standard", "std", "कक्षा", "क्लास", "வகுப்பு",
        // [MT] docs/REVAMP_SPEC.md §00.6.
        "ক্লাস", "শ্রেণী", "শ্ৰেণী", "इयत्ता", "తరగతి", "ધોરણ", "جماعت", "کلاس", "ತರಗತಿ", "ଶ୍ରେଣୀ", "ക്ലാസ്", "ਜਮਾਤ",
    )

    private val ORDINAL_SUFFIXES = listOf(
        "st", "nd", "rd", "th", "vi", "vin", "vee", "veen", "wi", "win", "वीं", "वी", "ம்",
    )

    private val GRADE_WORDS_TO_NUMBER = mapOf(
        "six" to 6, "sixth" to 6, "chhe" to 6, "chhah" to 6, "chhathi" to 6, "chhati" to 6,
        "छह" to 6, "छः" to 6, "छठी" to 6, "छठवीं" to 6,
        "seven" to 7, "seventh" to 7, "saat" to 7, "saatvi" to 7, "saatvin" to 7, "satvi" to 7,
        "सात" to 7, "सातवीं" to 7,
        "eight" to 8, "eighth" to 8, "aath" to 8, "aathvi" to 8, "aathvin" to 8,
        "आठ" to 8, "आठवीं" to 8,
        "nine" to 9, "ninth" to 9, "nau" to 9, "nauvi" to 9, "nauvin" to 9, "navi" to 9, "navin" to 9,
        "नौ" to 9, "नौवीं" to 9, "नवीं" to 9,
        "ten" to 10, "tenth" to 10, "das" to 10, "dasvi" to 10, "dasvin" to 10,
        "दस" to 10, "दसवीं" to 10,
        "eleven" to 11, "eleventh" to 11, "gyarah" to 11, "gyarahvi" to 11, "gyarahvin" to 11,
        "ग्यारह" to 11, "ग्यारहवीं" to 11,
        "twelve" to 12, "twelfth" to 12, "barah" to 12, "barahvi" to 12, "barahvin" to 12,
        "बारह" to 12, "बारहवीं" to 12,
    )

    /** Number words that are ordinals: they name a class even without the word "class". */
    private val GRADE_WORDS = setOf(
        "sixth", "seventh", "eighth", "ninth", "tenth", "eleventh", "twelfth",
        "chhathi", "chhati", "saatvi", "saatvin", "satvi", "aathvi", "aathvin", "nauvi", "nauvin",
        "navi", "navin", "dasvi", "dasvin", "gyarahvi", "gyarahvin", "barahvi", "barahvin",
        "छठी", "छठवीं", "सातवीं", "आठवीं", "नौवीं", "नवीं", "दसवीं", "ग्यारहवीं", "बारहवीं",
    )

    /** "I do not know", as whole phrases of the normalised reply. */
    private val UNSURE_PHRASES = listOf(
        "pata nahi", "pata nahin", "nahi pata", "nahin pata", "maloom nahi", "maloom nahin",
        "nahi maloom", "nahin maloom", "malum nahi", "nahi malum", "yaad nahi", "nahi yaad",
        "nahi jaanta", "nahi janta", "nahi jaanti", "nahi janti", "samajh nahi aaya",
        "dont know", "do not know", "no idea", "not sure", "idk",
        "पता नहीं", "नहीं पता", "मालूम नहीं", "नहीं मालूम", "याद नहीं", "தெரியாது", "தெரியவில்லை",
    )

    /** Words that open or carry a question in Hinglish, Hindi, English and Tamil. */
    private val QUESTION_WORDS = setOf(
        "kya", "kyun", "kyon", "kyu", "kaise", "kaisa", "kaisi", "kaun", "kaunsa", "kaunsi", "kab",
        "kahan", "kitna", "kitni", "kitne", "kise", "kisko", "kisne",
        "what", "whats", "why", "how", "who", "whom", "whose", "when", "where", "which",
        "क्या", "क्यों", "कैसे", "कैसा", "कैसी", "कौन", "कौनसा", "कब", "कहां", "कहाँ", "कितना",
        "कितनी", "कितने", "என்ன", "ஏன்", "எப்படி", "யார்", "எங்கே", "எப்போது",
    )

    /**
     * A word starting like this asks to be told or taught something: "samjhao", "samjhaiye",
     * "batao", "explain". Narrower than [EXPLAIN_PREFIXES] on purpose: "haan, samajh gaya" is an
     * answer, not a request.
     */
    private val REQUEST_PREFIXES = listOf(
        "samjhao", "samjhai", "samjhado", "batao", "batai", "batado", "explain", "tell",
        "समझाओ", "समझाइ", "बताओ", "बताइ", "விளக்",
    )

    private val REQUEST_PHRASES = listOf("bata do", "bata dijiye", "samjha do", "samjha dijiye", "बता दो", "समझा दो")

    /** Subjects that only a live source can answer, whatever else the question says. */
    private val LIVE_TOPIC_WORDS = setOf(
        "news", "khabar", "khabrein", "samachar", "weather", "mausam", "headlines",
        "खबर", "ख़बर", "समाचार", "मौसम", "செய்தி", "வானிலை",
    )

    private val TODAY_WORDS = setOf(
        "aaj", "today", "todays", "tonight", "tomorrow", "yesterday", "latest", "आज", "இன்று",
    )

    /** Live only together with a word such as "aaj": "aaj ka score", "today's date". */
    private val LIVE_WITH_TODAY_WORDS = setOf(
        "score", "match", "cricket", "ipl", "football", "date", "tareekh", "tarikh", "taarikh",
        "price", "bhav", "bhaav", "daam", "temperature",
        "स्कोर", "मैच", "क्रिकेट", "तारीख", "तारीख़", "भाव",
    )

    private val SCORE_WORDS = setOf("score", "स्कोर")

    private val SPORT_WORDS = setOf(
        "cricket", "match", "ipl", "football", "hockey", "kabaddi", "क्रिकेट", "मैच",
    )

    /** Roman-script words that mark an utterance as Hinglish or Tanglish, not English. */
    private val NON_ENGLISH_MARKERS = setOf(
        "kya", "kyun", "kyon", "kyu", "kaise", "kaisa", "kaisi", "kaun", "kaunsa", "kaunsi", "kab",
        "kahan", "kitna", "kitni", "kitne", "hai", "hain", "hota", "hoti", "hote", "hoga", "hogi",
        "tha", "thi", "ka", "ki", "ke", "ko", "mein", "aur", "nahi", "nahin", "batao", "bataiye",
        "samjhao", "samjhaiye", "matlab", "kise", "kisko", "kehte", "kahte", "kyunki", "wala", "wali",
        "enna", "eppadi", "sollu", "sollunga", "irukku", "evvalavu",
    )

    private val FOLLOW_UP_OPENERS = setOf("aur", "or", "and", "phir", "fir", "toh", "to", "also", "और", "फिर", "तो")

    private val FOLLOW_UP_POINTERS = setOf(
        "iska", "iski", "iske", "isko", "isse", "isme", "ismein", "ismen", "inka", "inki", "inke",
        "uska", "uski", "uske", "usko", "usse", "usme", "usmein", "unka", "unki", "unke",
        "it", "its", "this", "that", "they", "them", "their", "these", "those",
        "इसका", "इसकी", "इसके", "इसमें", "उसका", "उसकी", "उसके", "उसमें", "इनका", "उनका",
        // Tamil pointers, Romanised and in Tamil script (docs/REVAMP_SPEC.md §0.6.2). [U] native review.
        "idhu", "adhu", "idhan", "adhan", "ithu", "athu", "இது", "அது", "இதன்", "அதன்",
    )

    private val SMALL_TALK_PHRASES = listOf(
        "kaise ho", "kaisi ho", "kaise hain", "kaisa hai", "kya haal", "naam kya", "tum kaun", "aap kaun", "tum kya ho",
        "kaun ho", "joke", "chutkula", "shukriya", "dhanyavad", "dhanyawad", "thank you", "thanks", "hello", "namaste",
        "good morning", "good night", "bye", "how are you", "your name", "who are you", "what are you",
        "कैसे हो", "कैसी हो", "नाम क्या", "कौन हो", "धन्यवाद", "शुक्रिया", "नमस्ते",
    )
}
