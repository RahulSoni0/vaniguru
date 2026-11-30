package com.vaniguru.app.domain

/** The fixed fallback prompts of docs/KRD.md §5. The names are a contract with the smoke markers. */
enum class FallbackKind { NOISE, OUT_OF_SYLLABUS, VAGUE, MIC_DENIED, LIVE }

/**
 * Every fixed spoken prompt, in every offered language (docs/KRD.md R7, docs/REVAMP_SPEC.md
 * §00.6.3). The words live in one [SpokenStrings] table per language; this object puts them
 * together. Everything here is plain spoken text: no markdown and no symbols.
 */
object Phrases {

    /**
     * The greeting [VoiceController.greet] speaks on Main entry, built from fixed templates only,
     * never the model, so it can never invent a topic or a number.
     *
     * - [GreetingKind.FIRST]: the fuller intro of docs/REVAMP_SPEC.md §00.7 (what VaniGuru is,
     *   for whom, how to ask, offline, teacher mode, viva, nothing saved) and the example question
     *   (the first starter chip, R9).
     * - [GreetingKind.RETURN], [GreetingKind.PLAIN]: "New session" keeps the short line.
     *
     * [micOff] swaps the "tap the mic" sentence for "tap a question below" (§3.2 P): a denial is
     * folded into the greeting instead of being spoken as a separate fallback line.
     */
    fun greetingFor(kind: GreetingKind, args: GreetingArgs, language: AppLanguage, micOff: Boolean): String {
        val s = SpokenStrings.of(language)
        return when (kind) {
            GreetingKind.FIRST -> intro(language, micOff, args.exampleQuestion)
            GreetingKind.RETURN, GreetingKind.PLAIN -> s.newSession + if (micOff) s.plainMicOff else s.plain
        }
    }

    /** The §00.7 intro, with [example] (or the language's own default example) at the end. */
    fun intro(language: AppLanguage, micOff: Boolean = false, example: String? = null): String {
        val s = SpokenStrings.of(language)
        val question = example?.trim()?.takeIf { it.isNotEmpty() } ?: s.exampleDefault
        return s.intro.fill("how" to if (micOff) s.howMicOff else s.howMicOn, "example" to question)
    }

    /** The greeting the legacy `start()` speaks: the same intro (§00.7). */
    fun greeting(language: AppLanguage): String = intro(language)

    fun fallback(kind: FallbackKind, language: AppLanguage): String = when (kind) {
        FallbackKind.NOISE -> noiseRetry(language)
        FallbackKind.OUT_OF_SYLLABUS -> outOfSyllabus(language)
        FallbackKind.VAGUE -> vagueClarifier(language)
        FallbackKind.MIC_DENIED -> micDenied(language)
        FallbackKind.LIVE -> offlineLive(language)
    }

    fun noiseRetry(language: AppLanguage): String = SpokenStrings.of(language).noise

    fun vagueClarifier(language: AppLanguage): String = SpokenStrings.of(language).vague

    /** Live information (today's date, weather, scores, news): said plainly, never guessed. */
    fun offlineLive(language: AppLanguage): String = SpokenStrings.of(language).offlineLive

    /** The pack covers classes 6–12 in every subject (§5.6), so the line says so. */
    fun outOfSyllabus(language: AppLanguage): String = SpokenStrings.of(language).outOfSyllabus

    /** Spoken when RECORD_AUDIO is denied: how to enable the mic, and what still works. */
    fun micDenied(language: AppLanguage): String = SpokenStrings.of(language).micDenied

    fun vivaIntro(language: AppLanguage, topicTitle: String, total: Int): String =
        SpokenStrings.of(language).vivaIntro.fill("topic" to topicTitle, "total" to total)

    /** "Pehla sawal. <question>": [number] is 1-based. */
    fun vivaQuestion(language: AppLanguage, number: Int, question: String): String =
        "${questionLabel(language, number)} ${question.trim()}"

    fun vivaCorrect(language: AppLanguage): String = SpokenStrings.of(language).vivaCorrect

    /**
     * A wrong (or unanswered) viva answer (§5.6): "let's look together", then the answer. No
     * "galat", no false praise.
     */
    fun vivaIncorrect(language: AppLanguage, modelAnswer: String): String =
        SpokenStrings.of(language).vivaIncorrect.fill("answer" to asSentence(modelAnswer))

    /**
     * The viva score line by band (§00.4.5): all right, some right, none right. Nothing is saved,
     * so no line promises a next time. With a [name] the line opens with it ("Riya, …").
     */
    fun vivaScore(language: AppLanguage, score: Int, total: Int, name: String? = null): String {
        val s = SpokenStrings.of(language)
        val band = when {
            total > 0 && score >= total -> s.scoreAll
            score > 0 -> s.scoreSome.fill("score" to score, "total" to total)
            else -> s.scoreNone
        }
        val who = name?.trim()?.takeIf { it.isNotEmpty() } ?: return band
        return s.namePrefix.fill("name" to who) + band
    }

    /**
     * Nothing was heard at Follow-up, even after the longer wait, and the flow moves on (§5.6):
     * gentle, no "noise" blame, and the mic is the learner's to press again.
     */
    fun followUpNotHeard(language: AppLanguage): String = SpokenStrings.of(language).followUpNotHeard

    // --- Viva intake (§00.4.2) -----------------------------------------------------------------

    fun askName(language: AppLanguage): String = SpokenStrings.of(language).askName

    fun askNameAgain(language: AppLanguage): String = SpokenStrings.of(language).askNameAgain

    fun askClass(language: AppLanguage, name: String?): String {
        val s = SpokenStrings.of(language)
        return if (name.isNullOrBlank()) s.askClassNoName else s.askClass.fill("name" to name)
    }

    fun askSubject(language: AppLanguage): String = SpokenStrings.of(language).askSubject

    fun askChapter(language: AppLanguage): String = SpokenStrings.of(language).askChapter

    fun offerChapter(language: AppLanguage, chapter: String): String =
        SpokenStrings.of(language).offerChapter.fill("chapter" to chapter)

    fun chapterNotFound(language: AppLanguage): String = SpokenStrings.of(language).chapterNotFound

    fun chapterNoText(language: AppLanguage): String = SpokenStrings.of(language).chapterNoText

    fun classEmpty(language: AppLanguage): String = SpokenStrings.of(language).classEmpty

    fun vivaCancelled(language: AppLanguage): String = SpokenStrings.of(language).vivaCancelled

    /** "Theek hai Riya. Class 10 Science, Electricity. 5 sawal aa rahe hain." */
    fun vivaGenerating(language: AppLanguage, name: String?, chapter: String, total: Int): String {
        val s = SpokenStrings.of(language)
        val lead = if (name.isNullOrBlank()) s.ok else s.okName.fill("name" to name)
        return s.vivaGenerating.fill("lead" to lead, "chapter" to chapter, "total" to total)
    }

    fun vivaNoQuestions(language: AppLanguage): String = SpokenStrings.of(language).vivaNoQuestions

    fun vivaNeedsModel(language: AppLanguage): String = SpokenStrings.of(language).vivaNeedsModel

    /** The teacher's list (§00.4.5): "5 questions to ask the class. 1. … Answer: …". */
    fun teacherList(language: AppLanguage, pairs: List<VivaPair>): String {
        val s = SpokenStrings.of(language)
        return buildString {
            append(s.teacherList.fill("total" to pairs.size))
            pairs.forEachIndexed { i, pair ->
                append('\n').append(i + 1).append(". ").append(asSentence(pair.question))
                append(' ').append(s.answerWord).append(": ").append(asSentence(pair.answer))
            }
        }
    }

    /** A subject's name for a chip: translated for the 15 common ones, as stored otherwise. */
    fun subjectName(language: AppLanguage, subject: String): String =
        SpokenStrings.of(language).subjects[subject] ?: subject

    private fun questionLabel(language: AppLanguage, number: Int): String {
        val s = SpokenStrings.of(language)
        return s.ordinals.getOrNull(number - 1) ?: s.questionN.fill("n" to number)
    }

    /** Curated answers do not always end in punctuation; TTS needs a sentence boundary. */
    internal fun asSentence(text: String): String {
        val trimmed = text.trim()
        return if (trimmed.isEmpty() || trimmed.last() in SENTENCE_ENDINGS) trimmed else "$trimmed."
    }

    private const val SENTENCE_ENDINGS = ".?!।۔؟"
}
