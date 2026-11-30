package com.vaniguru.app.domain

import java.util.Locale

/** The steps of the viva intake, in order (docs/REVAMP_SPEC.md §00.4.2). */
enum class IntakeStep(val marker: String) {
    NAME("name"),
    CLASS("class"),
    SUBJECT("subject"),
    CHAPTER("chapter"),
}

/**
 * One tappable choice of an intake step.
 *
 * @param id what a tap sends back (`class:10`, `subject:Science`, `chapter:10|Science|Science|11`,
 *   `offer:yes`, `offer:no`, `name:skip`; §00.10.4).
 * @param group the book a chapter belongs to, when the class and subject have more than one.
 */
data class IntakeOption(val id: String, val label: String, val group: String? = null)

/**
 * What the intake card shows (docs/REVAMP_SPEC.md §00.4.2): the step, its prompt (also the card
 * title), its options, and "n/total" progress. Published in [OrchestratorState.vivaIntake].
 *
 * @param offer the chapter step in its offer form ("Class 10 Science, Electricity par viva karein?").
 * @param selected an option to show as already chosen (the class after "Doosra chapter").
 * @param message a line shown above the options ("Yeh chapter nahi mila, list se chuniye").
 */
data class VivaIntakeUi(
    val step: IntakeStep,
    val prompt: String,
    val options: List<IntakeOption>,
    val progress: Int,
    val total: Int,
    val offer: Boolean = false,
    val selected: String? = null,
    val message: String? = null,
)

/** Why an intake or a viva was left (`viva.cancel reason=`, §00.10.3). */
enum class VivaCancel(val marker: String) {
    USER("user"),
    NEW_QUESTION("new_question"),
    BACK("back"),
    SESSION_END("session_end"),
}

/**
 * The viva intake (docs/REVAMP_SPEC.md §00.4): name, then class, then subject, then chapter. Each
 * step is answered by one tap ([onOption]) or by voice ([onVoice]); steps the session already
 * knows are skipped, and a chapter the session was just on is offered first. Pure Kotlin: no
 * I/O, no logging (the name must never reach a log), driven by [VoiceOrchestrator].
 *
 * @param chapters every chapter with text in the pack.
 * @param teacher teachers skip the name and get a list of questions (§00.4.5).
 * @param micAvailable without the mic the name step is skipped (typing is friction).
 * @param knownName a name given earlier in this session.
 * @param offerChapter the session thread's chapter, offered after the name.
 * @param knownGrade a class the session already knows.
 */
class VivaIntake(
    private val chapters: List<ChapterRef>,
    private val language: AppLanguage,
    private val teacher: Boolean,
    private val micAvailable: Boolean,
    knownName: String? = null,
    private val offerChapter: ChapterRef? = null,
    knownGrade: Int? = null,
    knownSubject: String? = null,
    /** The name step was already answered (or skipped) earlier in this session. */
    nameAnswered: Boolean = false,
) {
    /** What one answer to a step did. */
    sealed class Outcome {
        /** The intake moved to (or stayed on) a step: speak its prompt. [source] for the marker. */
        data class Next(val step: IntakeStep, val source: String = "ask") : Outcome()

        /** The answer did not fit: say [message] and keep the step (with a narrowed list, maybe). */
        data class Retry(val message: String?) : Outcome()

        /** Every step is answered: the viva runs on [chapter]. */
        data class Done(val chapter: ChapterRef) : Outcome()

        data class Cancel(val reason: VivaCancel) : Outcome()

        /** A real question instead of an answer: the intake ends and the question is answered. */
        object NewQuestion : Outcome()
    }

    var name: String? = knownName?.trim()?.takeIf { it.isNotEmpty() }
        private set
    var grade: Int? = knownGrade?.takeIf { g -> chapters.any { it.grade == g } }
        private set
    var subject: String? = knownSubject?.takeIf { s -> grade != null && chapters.any { it.grade == grade && it.subject == s } }
        private set
    var chapter: ChapterRef? = null
        private set

    lateinit var step: IntakeStep
        private set

    /** True while the chapter step is in its offer form. */
    var offering: Boolean = false
        private set

    private var nameSkipped = teacher || !micAvailable || nameAnswered

    /** True once the name step has been answered or skipped. */
    val nameDone: Boolean get() = nameSkipped || name != null
    private var nameRetries = 0
    private var offerDeclined = offerChapter == null
    private var narrowed: List<ChapterRef>? = null
    private var message: String? = null
    private var preselected: String? = null

    private val steps: List<IntakeStep> =
        if (teacher) listOf(IntakeStep.CLASS, IntakeStep.SUBJECT, IntakeStep.CHAPTER) else IntakeStep.entries

    /** The first step, or [Outcome.Done] when the request already fixed everything. */
    fun start(): Outcome = advance()

    /** Fill class, subject and chapter from a viva request that named a chapter (§00.4.1). */
    fun fillFromRequest(ref: ChapterRef) {
        grade = ref.grade
        subject = ref.subject
        chapter = ref
        offerDeclined = true
    }

    /** The card for the current step. */
    fun ui(): VivaIntakeUi {
        val prompt = promptFor(step)
        val options = when (step) {
            IntakeStep.NAME -> listOf(IntakeOption(SKIP_NAME, UiWords.skip(language)))
            IntakeStep.CLASS -> classOptions()
            IntakeStep.SUBJECT -> subjectOptions()
            IntakeStep.CHAPTER -> if (offering) {
                listOf(IntakeOption(OFFER_YES, UiWords.offerYes(language)), IntakeOption(OFFER_NO, UiWords.offerNo(language)))
            } else {
                chapterOptions(narrowed ?: chaptersFor(grade, subject))
            }
        }
        return VivaIntakeUi(
            step = step,
            prompt = prompt,
            options = options,
            progress = steps.indexOf(step) + 1,
            total = steps.size,
            offer = offering && step == IntakeStep.CHAPTER,
            selected = preselected,
            message = message,
        )
    }

    /** The spoken prompt of [step]. */
    fun promptFor(step: IntakeStep): String = when (step) {
        IntakeStep.NAME -> if (nameRetries > 0) Phrases.askNameAgain(language) else Phrases.askName(language)
        IntakeStep.CLASS -> Phrases.askClass(language, name)
        IntakeStep.SUBJECT -> Phrases.askSubject(language)
        IntakeStep.CHAPTER ->
            if (offering) Phrases.offerChapter(language, offerChapter?.spokenName.orEmpty()) else Phrases.askChapter(language)
    }

    /** A tap on [id]. Unknown ids keep the step. */
    fun onOption(id: String): Outcome {
        message = null
        when {
            id == SKIP_NAME && step == IntakeStep.NAME -> {
                nameSkipped = true
                return advance()
            }
            id == OFFER_YES && offering -> return accept(offerChapter ?: return Outcome.Retry(null))
            id == OFFER_NO && offering -> return declineOffer()
            id.startsWith("class:") -> {
                val g = id.removePrefix("class:").toIntOrNull()?.takeIf { g -> chapters.any { it.grade == g } }
                    ?: return Outcome.Retry(null)
                setGrade(g)
                return advance()
            }
            id.startsWith("subject:") -> {
                val g = grade ?: return Outcome.Retry(null)
                val s = id.removePrefix("subject:")
                if (chapters.none { it.grade == g && it.subject == s }) return Outcome.Retry(null)
                subject = s
                narrowed = null
                return advance()
            }
            id.startsWith("chapter:") -> {
                val ref = chapters.firstOrNull { it.optionId == id } ?: return Outcome.Retry(null)
                grade = ref.grade
                subject = ref.subject
                return accept(ref)
            }
        }
        return Outcome.Retry(null)
    }

    /** A spoken answer to the current step. */
    fun onVoice(text: String): Outcome {
        message = null
        val words = IntentRouter.normalize(text)
        if (words.isEmpty()) return Outcome.Retry(null)
        if (isCancel(words)) return Outcome.Cancel(VivaCancel.USER)
        return when (step) {
            IntakeStep.NAME -> {
                if (isRealQuestion(text, words)) return Outcome.NewQuestion
                val parsed = parseName(text)
                when {
                    parsed != null -> {
                        name = parsed
                        advance()
                    }
                    nameRetries == 0 -> {
                        nameRetries++
                        Outcome.Retry(Phrases.askNameAgain(language))
                    }
                    else -> {
                        nameSkipped = true
                        advance()
                    }
                }
            }
            IntakeStep.CLASS -> {
                val g = parseGrade(text)?.takeIf { g -> chapters.any { it.grade == g } }
                when {
                    g != null -> {
                        setGrade(g)
                        advance()
                    }
                    isRealQuestion(text, words) -> Outcome.NewQuestion
                    parseGrade(text) != null -> {
                        message = Phrases.classEmpty(language)
                        Outcome.Retry(message)
                    }
                    else -> Outcome.Retry(null)
                }
            }
            IntakeStep.SUBJECT -> {
                val g = grade ?: return Outcome.Retry(null)
                val s = matchSubject(text, chapters.filter { it.grade == g }.map { it.subject }.distinct())
                when {
                    s != null -> {
                        subject = s
                        advance()
                    }
                    isRealQuestion(text, words) -> Outcome.NewQuestion
                    else -> Outcome.Retry(null)
                }
            }
            IntakeStep.CHAPTER -> if (offering) answerOffer(text, words) else answerChapter(text, words)
        }
    }

    // --- Steps ------------------------------------------------------------------------------

    private fun advance(): Outcome {
        offering = false
        if (!nameSkipped && name == null) {
            step = IntakeStep.NAME
            return Outcome.Next(step)
        }
        chapter?.let { return Outcome.Done(it) }
        when {
            !offerDeclined && offerChapter != null -> {
                step = IntakeStep.CHAPTER
                offering = true
                return Outcome.Next(step, "session")
            }
            grade == null -> step = IntakeStep.CLASS
            subject == null -> step = IntakeStep.SUBJECT
            else -> step = IntakeStep.CHAPTER
        }
        return Outcome.Next(step)
    }

    private fun accept(ref: ChapterRef): Outcome {
        chapter = ref
        offering = false
        return Outcome.Done(ref)
    }

    /** "Doosra chapter": the class grid, with the offered class preselected (§00.4.2). */
    private fun declineOffer(): Outcome {
        offerDeclined = true
        offering = false
        grade = null
        subject = null
        preselected = offerChapter?.let { "class:${it.grade}" }
        step = IntakeStep.CLASS
        return Outcome.Next(step)
    }

    private fun setGrade(g: Int) {
        if (grade != g) subject = null
        grade = g
        narrowed = null
        preselected = null
    }

    private fun answerOffer(text: String, words: String): Outcome {
        if (isYes(words)) return accept(offerChapter ?: return Outcome.Retry(null))
        if (isNo(words)) return declineOffer()
        if (isRealQuestion(text, words)) return Outcome.NewQuestion
        return Outcome.Retry(null)
    }

    private fun answerChapter(text: String, words: String): Outcome {
        val list = chaptersFor(grade, subject)
        val number = parseChapterNumber(words)
        if (number != null) {
            list.firstOrNull { it.chapter == number }?.let { return accept(it) }
            message = Phrases.chapterNoText(language)
            narrowed = null
            return Outcome.Retry(message)
        }
        val asked = SessionChain.keysOf(text).toSet()
        if (asked.isNotEmpty()) {
            // The share of a title's words the learner said: "bijli" (electricity) is all of
            // "Electricity" but only part of "Magnetic Effects of Electric Current".
            val scored = (narrowed ?: list).map { ref ->
                val title = SessionChain.keysOf(ref.realTitle.orEmpty())
                val hits = title.count { word -> asked.any { sameStem(it, word) } }
                ref to if (title.isEmpty()) 0.0 else hits.toDouble() / title.size
            }
                .filter { it.second > 0.0 }
                .sortedByDescending { it.second }
            if (scored.isNotEmpty()) {
                val best = scored.first().second
                val top = scored.filter { it.second == best }.map { it.first }
                if (top.size == 1) return accept(top.single())
                if (top.size <= MAX_NARROWED) {
                    narrowed = top
                    return Outcome.Retry(null)
                }
            }
        }
        if (isRealQuestion(text, words)) return Outcome.NewQuestion
        message = Phrases.chapterNotFound(language)
        narrowed = null
        return Outcome.Retry(message)
    }

    // --- Options ----------------------------------------------------------------------------

    private fun classOptions(): List<IntakeOption> =
        chapters.map { it.grade }.distinct().sorted().map { IntakeOption("class:$it", it.toString()) }

    private fun subjectOptions(): List<IntakeOption> {
        val g = grade ?: return emptyList()
        return orderSubjects(chapters.filter { it.grade == g }.map { it.subject }.distinct())
            .map { IntakeOption("subject:$it", Phrases.subjectName(language, it)) }
    }

    private fun chapterOptions(list: List<ChapterRef>): List<IntakeOption> {
        val books = list.map { it.book }.distinct()
        return list.map { ref ->
            val label = ref.realTitle?.let { "Ch ${ref.chapter} · $it" } ?: UiWords.chapterShort(language, ref.chapter)
            IntakeOption(ref.optionId, label, group = ref.book.takeIf { books.size > 1 })
        }
    }

    private fun chaptersFor(grade: Int?, subject: String?): List<ChapterRef> =
        chapters.filter { it.grade == grade && it.subject == subject }.sortedWith(compareBy({ it.book }, { it.chapter }))

    // --- Voice parsing ----------------------------------------------------------------------

    /** "electric" (from "bijli") and "electricity" are the same word for a chapter title. */
    private fun sameStem(a: String, b: String): Boolean =
        a == b || (minOf(a.length, b.length) >= MIN_STEM && (a.startsWith(b) || b.startsWith(a)))

    private fun isRealQuestion(text: String, words: String): Boolean =
        IntentRouter.replyKind(text) == ReplyKind.QUESTION && words.split(' ').count { it.isNotEmpty() } >= MIN_QUESTION_WORDS

    companion object {
        const val SKIP_NAME = "name:skip"
        const val OFFER_YES = "offer:yes"
        const val OFFER_NO = "offer:no"
        private const val MIN_QUESTION_WORDS = 3
        private const val MAX_NARROWED = 3
        private const val MAX_NAME_WORDS = 2
        private const val MIN_STEM = 5

        /** Subject chip order (§00.4.4): the common ones first, then the rest alphabetically. */
        private val SUBJECT_ORDER = listOf(
            "Science", "Mathematics", "Social Science", "English", "Hindi", "Physics", "Chemistry",
            "Biology", "Accountancy", "Business Studies", "Economics", "History", "Geography",
            "Political Science",
        )

        fun orderSubjects(subjects: List<String>): List<String> =
            subjects.sortedWith(compareBy({ SUBJECT_ORDER.indexOf(it).let { i -> if (i < 0) Int.MAX_VALUE else i } }, { it }))

        /** "Ruko", "band karo", "cancel", "stop" and per-language words [MT]. */
        private val CANCEL_PHRASES = listOf(
            "ruko", "ruk jao", "band karo", "band kar do", "cancel", "stop", "rehne do", "chhodo", "mat karo",
            "रुको", "बंद करो", "रहने दो", "நிறுத்து", "வேண்டாம்", "থামো", "বন্ধ করো", "थांबा", "ఆపు", "રોકો",
            "بند کرو", "رکو", "ನಿಲ್ಲಿಸು", "ବନ୍ଦ କର", "നിർത്തൂ", "ਰੁਕੋ", "বন্ধ কৰা",
        )

        fun isCancel(words: String): Boolean {
            val padded = " $words "
            return words.split(' ').size <= 4 && CANCEL_PHRASES.any { padded.contains(" ${IntentRouter.normalize(it)} ") }
        }

        private val YES_WORDS = setOf(
            "haan", "han", "ha", "haa", "haanji", "hanji", "ji", "yes", "yeah", "yep", "ok", "okay", "theek", "thik",
            "sahi", "yahi", "chalo", "हाँ", "हां", "जी", "ठीक", "यही", "சரி", "ஆம்", "sari", "aam", "হ্যাঁ", "হয়",
            "हो", "అవును", "సరే", "હા", "ہاں", "جی", "ಹೌದು", "ಸರಿ", "ହଁ", "അതെ", "ശരി", "ਹਾਂ", "হয়",
        )
        private val NO_WORDS = setOf(
            "nahi", "nahin", "no", "doosra", "dusra", "doosri", "another", "other", "different", "नहीं",
            "दूसरा", "இல்லை", "வேறு", "না", "অন্য", "नाही", "వద్దు", "వేరే", "ના", "બીજું", "نہیں", "دوسرا",
            "ಬೇಡ", "ಬೇರೆ", "ନା", "ଅନ୍ୟ", "വേണ്ട", "മറ്റൊരു", "ਨਹੀਂ", "ਹੋਰ", "নহয়", "আন",
        )

        fun isYes(words: String): Boolean {
            val list = words.split(' ').filter { it.isNotEmpty() }
            return list.isNotEmpty() && list.size <= 4 && list.any { it in YES_WORDS } && list.none { it in NO_WORDS }
        }

        fun isNo(words: String): Boolean = words.split(' ').any { it in NO_WORDS }

        /** Lead-ins around a spoken name (§00.4.2), in normalised form. */
        private val NAME_FILLER = setOf(
            "mera", "meri", "naam", "name", "my", "is", "main", "mai", "hai", "hoon", "hun", "hu", "i", "am", "im",
            "this", "it", "ji", "ka", "se", "toh", "to", "bolo", "call", "me", "called", "myself", "aur",
            "मेरा", "नाम", "है", "हूँ", "हूं", "मैं", "என்", "பெயர்", "நான்", "আমার", "নাম", "আমি", "माझं", "माझे",
            "నా", "పేరు", "નામ", "મારું", "میرا", "نام", "ہے", "ನನ್ನ", "ಹೆಸರು", "ମୋ", "ନାମ", "എന്റെ", "പേര്",
            "ਮੇਰਾ", "ਨਾਮ", "ਹੈ", "মোৰ",
        )

        /** At most two words of a spoken name, Roman names capitalised; null when nothing is left. */
        fun parseName(text: String): String? {
            val words = IntentRouter.normalize(text).split(' ')
                .filter { it.isNotEmpty() && it !in NAME_FILLER && it.none(Char::isDigit) }
            if (words.isEmpty()) return null
            if (words.size == 1 && words[0] in setOf("skip", "pata", "nahi")) return null
            return words.take(MAX_NAME_WORDS).joinToString(" ") { word ->
                if (word.all { it in 'a'..'z' }) word.replaceFirstChar { it.titlecase(Locale.ROOT) } else word
            }
        }

        /** Class number words of the newer languages [MT], and Tamil; Hinglish/Hindi/English are in [IntentRouter]. */
        private val GRADE_NUMBER_WORDS: Map<String, Int> = buildMap {
            fun put(grade: Int, vararg words: String) = words.forEach { put(IntentRouter.normalize(it), grade) }
            put(6, "ஆறு", "ছয়", "सहा", "ఆరు", "છ", "چھ", "ಆರು", "ଛଅ", "ആറ്", "ਛੇ", "ছয়")
            put(7, "ஏழு", "সাত", "सात", "ఏడు", "સાત", "سات", "ಏಳು", "ସାତ", "ഏഴ്", "ਸੱਤ")
            put(8, "எட்டு", "আট", "आठ", "ఎనిమిది", "આઠ", "آٹھ", "ಎಂಟು", "ଆଠ", "എട്ട്", "ਅੱਠ", "আঠ")
            put(9, "ஒன்பது", "নয়", "नऊ", "తొమ్మిది", "નવ", "نو", "ಒಂಬತ್ತು", "ନଅ", "ഒമ്പത്", "ਨੌਂ", "ন")
            put(10, "பத்து", "দশ", "दहा", "పది", "દસ", "دس", "ಹತ್ತು", "ଦଶ", "പത്ത്", "ਦਸ", "দহ", "das")
            put(11, "பதினொன்று", "এগারো", "अकरा", "పదకొండు", "અગિયાર", "گیارہ", "ಹನ್ನೊಂದು", "ଏଗାର", "പതിനൊന്ന്", "ਗਿਆਰਾਂ", "এঘাৰ")
            put(12, "பன்னிரண்டு", "বারো", "बारा", "పన్నెండు", "બાર", "بارہ", "ಹನ್ನೆರಡು", "ବାର", "പന്ത്രണ്ട്", "ਬਾਰਾਂ", "বাৰ")
        }

        /** "class 9", "9th", "nau", "नौवीं", "10", "দশ" as a class number 6–12. */
        fun parseGrade(text: String): Int? {
            IntentRouter.gradeHint(text)?.let { return it }
            GradeParser.parse(text)?.let { return it }
            val words = IntentRouter.normalize(text).split(' ').filter { it.isNotEmpty() }
            for (word in words) {
                IntentRouter.gradeWord(word)?.let { return it }
                GRADE_NUMBER_WORDS[word]?.let { return it }
                val digits = word.takeWhile { it.isDigit() }
                if (digits.isNotEmpty() && digits.length <= 2) {
                    val n = digits.fold(0) { acc, c -> acc * 10 + Character.digit(c, 10) }
                    if (n in 6..12) return n
                }
            }
            return null
        }

        /** Common names of subjects (§00.4.4), longest first so "jeev vigyan" wins over "vigyan". */
        private val SUBJECT_ALIASES: List<Pair<String, String>> = buildList {
            fun add(subject: String, vararg names: String) = names.forEach { add(IntentRouter.normalize(it) to subject) }
            add("Science", "science", "vigyan", "vigyaan", "विज्ञान", "அறிவியல்")
            add("Mathematics", "maths", "math", "mathematics", "ganit", "गणित", "கணிதம்")
            add("Social Science", "sst", "social", "social science", "social studies", "samajik vigyan", "samajik", "सामाजिक विज्ञान", "सामाजिक")
            add("English", "english", "angrezi", "angreji", "अंग्रेज़ी", "अंग्रेजी", "ஆங்கிலம்")
            add("Hindi", "hindi", "हिंदी", "हिन्दी")
            add("Physics", "physics", "bhautiki", "bhautik", "भौतिकी", "भौतिक विज्ञान")
            add("Chemistry", "chemistry", "rasayan", "रसायन", "रसायन विज्ञान")
            add("Biology", "biology", "jeev vigyan", "jiv vigyan", "जीव विज्ञान")
            add("History", "history", "itihas", "itihaas", "इतिहास")
            add("Geography", "geography", "bhugol", "भूगोल")
            add("Economics", "economics", "arthshastra", "arthashastra", "अर्थशास्त्र")
            add("Political Science", "political science", "politics", "rajneeti", "rajniti", "civics", "राजनीति", "राजनीति विज्ञान")
            add("Accountancy", "accounts", "accountancy", "accounting", "लेखाशास्त्र")
            add("Business Studies", "business", "business studies", "व्यवसाय अध्ययन")
            // Every language's own name for the common subjects [MT].
            for (language in AppLanguage.entries) {
                SpokenStrings.of(language).subjects.forEach { (subject, name) -> add(subject, name) }
            }
        }.sortedByDescending { it.first.length }

        /** The subject of [available] that [text] names, or null. */
        fun matchSubject(text: String, available: List<String>): String? {
            val padded = " ${IntentRouter.normalize(text)} "
            available.sortedByDescending { it.length }.firstOrNull { padded.contains(" ${IntentRouter.normalize(it)} ") }
                ?.let { return it }
            for ((alias, subject) in SUBJECT_ALIASES) {
                if (subject in available && alias.isNotEmpty() && padded.contains(" $alias ")) return subject
            }
            return null
        }

        private val CHAPTER_WORDS = setOf("chapter", "ch", "adhyay", "adhyaay", "paath", "path", "lesson", "अध्याय", "पाठ", "चैप्टर", "அத்தியாயம்", "पाठ")

        private val SMALL_NUMBERS: Map<String, Int> = buildMap {
            listOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
                "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty")
                .forEachIndexed { i, w -> put(w, i + 1) }
            listOf("ek", "do", "teen", "char", "paanch", "chhe", "saat", "aath", "nau", "das", "gyarah", "barah",
                "terah", "chaudah", "pandrah", "solah", "satrah", "atharah", "unnis", "bees")
                .forEachIndexed { i, w -> put(w, i + 1) }
            listOf("पहला", "दूसरा", "तीसरा").forEachIndexed { i, w -> put(w, i + 1) }
            listOf("एक", "दो", "तीन", "चार", "पाँच", "छह", "सात", "आठ", "नौ", "दस", "ग्यारह", "बारह", "तेरह", "चौदह", "पंद्रह", "सोलह")
                .forEachIndexed { i, w -> put(IntentRouter.normalize(w), i + 1) }
        }

        /** "chapter 11", "ch 11", "adhyay gyarah", or a bare "11": the chapter number. */
        fun parseChapterNumber(words: String): Int? {
            val list = words.split(' ').filter { it.isNotEmpty() }
            fun number(word: String?): Int? {
                if (word.isNullOrEmpty()) return null
                if (word.all { it.isDigit() } && word.length <= 2) return word.fold(0) { acc, c -> acc * 10 + Character.digit(c, 10) }
                return SMALL_NUMBERS[word]
            }
            for ((i, word) in list.withIndex()) {
                if (word in CHAPTER_WORDS) number(list.getOrNull(i + 1))?.let { return it }
                if (word in CHAPTER_WORDS) number(list.getOrNull(i - 1))?.let { return it }
            }
            return if (list.size == 1) number(list[0]) else null
        }
    }
}

/** The intake's tap labels, from the UI copy tables (kept here so the domain stays testable). */
internal object UiWords {
    fun skip(l: AppLanguage) = com.vaniguru.app.ui.copy.UiStrings.of(l).skip
    fun offerYes(l: AppLanguage) = com.vaniguru.app.ui.copy.UiStrings.of(l).offerYes
    fun offerNo(l: AppLanguage) = com.vaniguru.app.ui.copy.UiStrings.of(l).offerNo
    fun chapterShort(l: AppLanguage, n: Int) = com.vaniguru.app.ui.copy.UiStrings.of(l).chapterShort.fill("n" to n)
}
