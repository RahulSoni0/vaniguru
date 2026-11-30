package com.vaniguru.app.domain

import com.vaniguru.app.engine.llm.LlmPromptProtocol

/** One earlier question and its answer, carried into the next prompt for continuity. */
data class Exchange(val question: String, val answer: String)

/**
 * A prompt split into its fixed instruction ([preface]) and the per-request part ([turn])
 * (docs/VOICE_PLAN.md A2). [joined] is byte-identical to the single-string prompt.
 */
data class PromptParts(val preface: String, val turn: String) {
    val joined: String get() = LlmPromptProtocol.join(preface, turn)
}

/**
 * Builds the single prompt string handed to [com.vaniguru.app.engine.llm.LlmEngine].
 *
 * Version 1 (docs/KRD.md §8.3): [doubt], a compact system instruction,
 * the curated NCERT text inside one `<grounded>` block, then the learner's own words. A real
 * model rephrases the block; the offline RAG engine speaks it verbatim.
 *
 * Version 2 (docs/KRD.md §10.3) adds one builder per generative task. Every call to the engine
 * is stateless, so each prompt is self-contained: who is speaking, the reply language, the word
 * budget, spoken style, and what to do when the context does not cover the question. Retrieved
 * passages go in one `<context>` block, cut down so the whole prompt stays within
 * [MAX_PROMPT_CHARS]; where an offline fallback line makes sense it is the `<grounded>` block.
 *
 * The instruction text never contains the block tags itself and everything the learner or the
 * content pack contributes is passed through [LlmPromptProtocol.sanitize], so
 * [LlmPromptProtocol.extractGrounded] and [LlmPromptProtocol.extractContext] always find the
 * blocks this object wrote.
 */
object PromptBuilder {

    /** Token cap for generated text on 4 GB devices (docs/KRD.md §2). */
    const val MAX_GENERATED_TOKENS = 128

    /** The answer cap in force: 96 in the debug low-RAM profile (VOICE_PLAN B3), else 128. */
    fun generatedTokens(): Int = if (VoiceFlags.lowRam) LOW_RAM_GENERATED_TOKENS else MAX_GENERATED_TOKENS

    const val LOW_RAM_GENERATED_TOKENS = 96

    /** Teacher analogies and viva-question writing may run longer (docs/KRD.md §10.1). */
    const val MAX_LONG_TOKENS = 256

    /** The keyword rewrite is three to six words (docs/KRD.md §10.3). */
    const val MAX_KEYWORD_TOKENS = 24

    /** Hard ceiling for any prompt (about 1,400 tokens); [MAX_PROMPT_PASSAGES] is what keeps it short. */
    const val MAX_PROMPT_CHARS = 4_200

    /** How many retrieved passages a prompt carries at most. */
    const val MAX_PASSAGES = 3

    /**
     * How many of the retrieved passages go into the model's prompt. Retrieval still fetches
     * [MAX_PASSAGES] (for the source line, the viva and attribution); the model reads fewer,
     * because on a phone the first word waits for the whole prompt to be read.
     */
    const val MAX_PROMPT_PASSAGES = 1

    /** Hidden opening tags of an answer written with passages (see [SourceTagParser]). */
    const val TAG_NCERT = "[NCERT]"
    const val TAG_KHUD = "[KHUD]"

    // ---------------------------------------------------------------------------------------
    // Version 1
    // ---------------------------------------------------------------------------------------

    /** A student's doubt about [topic]: explain it from the curated explanation. */
    fun doubt(topic: Topic, learnerWords: String, language: AppLanguage): String = build(
        task = "Explain the topic to the learner with one everyday example.",
        groundedText = topic.hinglishExplanation,
        topic = topic,
        learnerWords = learnerWords,
        language = language,
    )

    // ---------------------------------------------------------------------------------------
    // Version 2: one builder per generative task
    // ---------------------------------------------------------------------------------------

    /**
     * An answer grounded on textbook text: the top NCERT [passages] in the context block, and in
     * the grounded block the short speakable text the offline fallback would say (the curated
     * explanation when [topic] is one of the curated topics, otherwise the opening sentences of
     * the best passage).
     *
     * No answer ends with a question (docs/REVAMP_SPEC.md §00.3): every grounded answer is told
     * "Do not end with a question." For an NCERT-only answer (no curated [topic]) there is no
     * grounded block (§00.9 F-b): it only repeated the passage's opening, and the offline engine
     * now reads that from the context block itself.
     *
     * @param chain the earlier conversation of the session, for a follow-up such as "aur iska
     *   unit?" or a question on the same topic (docs/REVAMP_SPEC.md §0.6.3). Null: no chain block,
     *   and the prompt is byte-identical to the one without session context.
     */
    fun groundedAnswer(
        question: String,
        language: AppLanguage,
        groundedText: String,
        passages: List<Passage>,
        topic: Topic? = null,
        chain: ChainContext? = null,
    ): String = groundedAnswerParts(question, language, groundedText, passages, topic, chain).joined

    /** [groundedAnswer] as preface + turn (docs/VOICE_PLAN.md A2). */
    fun groundedAnswerParts(
        question: String,
        language: AppLanguage,
        groundedText: String,
        passages: List<Passage>,
        topic: Topic? = null,
        chain: ChainContext? = null,
    ): PromptParts {
        val instruction = buildString {
            append(TUTOR)
            append("Reply in ").append(languageInstruction(language)).append(". ")
            append("Use 40 to 70 words. ").append(SPOKEN_STYLE).append(STRAIGHT_TO_ANSWER)
            append(KEY_FACT_FIRST).append('\n')
            if (passages.isNotEmpty()) append(SOURCE_DECISION).append('\n')
            when {
                passages.isEmpty() -> append("Answer the learner's question from the grounded block. ")
                topic != null && language == AppLanguage.HINGLISH ->
                    append("Answer from the passage, keeping to the wording of the grounded block where it fits. ")
                topic != null -> append("Answer from the passage and the facts of the grounded block. ")
                // No grounded block here (§00.9 F-b): it was only the passage's opening.
                else -> append("Answer the question in your first sentence, then explain it with facts from the passage. ")
            }
            append(BEYOND_CONTEXT).append('\n')
            append(NO_QUESTION)
            append(wholeReplyIn(language))
        }
        // An NCERT-only answer carries no grounded block (§00.9 F-b).
        val ncertOnly = topic == null && passages.isNotEmpty()
        val tail = buildString {
            if (!ncertOnly) appendGrounded(groundedText)
            appendChain(chain)
            appendTopic(topic)
            appendReplyLanguage(language)
            // A2: with the instruction prefilled as a system preface, the model follows the tag
            // rule and the no-question rule less often unless reminded right before the question.
            if (passages.isNotEmpty() && VoiceFlags.prefaceClone) append(TAG_REMINDER).append('\n')
            append(LEARNER_SAID).append(words(question))
        }
        return assembleParts(instruction, passages, tail, question)
    }

    /**
     * The fixed instructions worth keeping prefilled for [language] (docs/VOICE_PLAN.md A2): the
     * NCERT-grounded answer and the general answer, in that order. They do not depend on the
     * question, the passage or the chain.
     */
    fun warmPrefaces(language: AppLanguage): List<String> = listOf(
        groundedAnswerParts("", language, "", listOf(WARM_PASSAGE)).preface,
        groundedAnswerParts("", language, "x", listOf(WARM_PASSAGE), topic = WARM_TOPIC).preface,
        generalAnswerParts("", language).preface,
    )

    private val WARM_PASSAGE = Passage("warm", 10, "Science", "Science", 1, "", "en", 0.0)

    /** Any curated topic: the curated-answer instruction does not depend on which one. */
    private val WARM_TOPIC = Topic("warm", "10", "Science", "warm", "", "x", "", emptyList(), "", "", emptyList(), "")

    /**
     * A question the offline pack does not cover: the model answers briefly from its own
     * knowledge, with no check question, and must admit that it has no live information.
     * There is no grounded block, so the offline fallback speaks the out-of-syllabus line.
     */
    fun generalAnswer(question: String, language: AppLanguage, chain: ChainContext? = null): String =
        generalAnswerParts(question, language, chain).joined

    /** [generalAnswer] as preface + turn (docs/VOICE_PLAN.md A2). */
    fun generalAnswerParts(question: String, language: AppLanguage, chain: ChainContext? = null): PromptParts {
        val instruction = buildString {
            append(TUTOR)
            append("Reply in ").append(languageInstruction(language)).append(". ")
            append("Use at most 50 words. ").append(SPOKEN_STYLE).append(STRAIGHT_TO_ANSWER)
            append(KEY_FACT_FIRST).append('\n')
            append("This question is outside the offline textbook pack. ")
            append("Answer from your own knowledge, directly and confidently, like a good ")
            append("teacher: facts, definitions, calculations, history, geography, everyday ")
            append("science and study advice are all fine. For a calculation, work it out ")
            append("carefully and say the result in digits. ")
            append("You are offline and have no live information: no scores, news, weather, ")
            append("prices or today's date. Only if the question needs such live information, ")
            append("say plainly that you cannot know it offline and do not guess. ")
            append(NO_QUESTION)
            append(wholeReplyIn(language))
        }
        val tail = buildString {
            appendChain(chain)
            appendReplyLanguage(language)
            if (VoiceFlags.prefaceClone) append(NO_QUESTION_REMINDER).append('\n')
            append(LEARNER_SAID).append(words(question))
        }
        return assembleParts(instruction, emptyList(), tail, question)
    }

    /**
     * Judge one spoken answer in a model-written viva: `[SAHI]` or `[GALAT]` at the front, which
     * [VerdictStreamParser] strips. During a viva every reply is an answer.
     */
    fun judgeVivaAnswer(
        question: String,
        expectedAnswer: String,
        learnerAnswer: String,
        language: AppLanguage,
    ): String = buildString {
        append(TUTOR)
        append("You are taking an oral viva. Judge the learner's answer.\n")
        append("Start with exactly one tag: [SAHI] if the answer means the same as the expected ")
        append("answer, [GALAT] if it is wrong, missing or beside the point.\n")
        append("Then continue in ").append(languageInstruction(language))
        append(" with at most 20 words: a short praise after [SAHI], or the correct answer said ")
        append("gently after [GALAT]. ").append(SPOKEN_STYLE)
        append("Do not greet, do not ask another question and do not add facts beyond the ")
        append("expected answer.\n")
        append("Question: ").append(TextShaping.clip(plain(question), MAX_VIVA_FIELD_CHARS)).append('\n')
        append("Expected answer: ")
        append(TextShaping.clip(plain(expectedAnswer), MAX_VIVA_FIELD_CHARS)).append('\n')
        append(LEARNER_SAID).append(words(learnerAnswer))
    }

    /**
     * The key-point judge of docs/VIVA_SPEC.md §6.4: one line such as `1Y 2N` for the learner's
     * answer against the item's key points. The fixed instruction is the preface (cloned per call,
     * VOICE_PLAN B1); only the question, the points and the answer are read per call. There is no
     * passage block and no name.
     */
    fun judgeKeyPoints(question: String, keyPoints: List<String>, learnerAnswer: String): PromptParts {
        val preface = "You grade a student's spoken answer against key points from an NCERT textbook. " +
            "The answer may be in Hinglish, Hindi, English or another Indian language and may contain " +
            "speech-recognition mistakes. For each key point write Y if the answer states it in any words " +
            "or language, N if it does not, X if it says the opposite. Reply with one line only, like: 1Y 2N"
        val turn = buildString {
            append("Question: ").append(TextShaping.clip(plain(question), MAX_VIVA_FIELD_CHARS)).append('\n')
            append("Key points:\n")
            keyPoints.take(MAX_JUDGE_POINTS).forEachIndexed { i, point ->
                append(i + 1).append(". ").append(TextShaping.clip(plain(point), MAX_KEY_POINT_CHARS)).append('\n')
            }
            append("Student said: ").append(words(learnerAnswer))
        }
        return PromptParts(preface, turn)
    }

    /**
     * Output cap of the judge (PM ruling V-5): 4 + 2 per key point, at most 12, so
     * "1Y 2N 3X 4Y" is never cut into a silent lexical fallback.
     */
    fun judgeTokens(keyPoints: Int): Int = minOf(MAX_JUDGE_TOKENS, 4 + 2 * keyPoints.coerceAtLeast(1))

    const val MAX_JUDGE_TOKENS = 12
    const val MAX_JUDGE_POINTS = 4
    private const val MAX_KEY_POINT_CHARS = 160

    /** docs/VOICE_PLAN.md B2 / PM ruling V-1: a generated lesson part on the phone. */
    const val MAX_LESSON_TOKENS = 240

    /** The lesson digest stays under this so the turn keeps to the 512-token prefill step. */
    const val MAX_LESSON_DIGEST_CHARS = 1_200

    /**
     * One guided-lesson part in teacher style (docs/LESSON_SPEC.md §5.2, PM ruling V-1): the
     * fixed teacher instruction is the preface (cloned), the part's digest is the passage.
     */
    fun lessonSegment(title: String, citation: String, digest: String, language: AppLanguage, k: Int, n: Int): PromptParts {
        val preface = buildString {
            append("You are VaniGuru, a patient NCERT teacher speaking to one student. ")
            append("Teach the textbook passage below in ").append(languageInstruction(language)).append(". ")
            append("Use 120 to 160 words: one everyday hook sentence, then the passage's key points in its order, ")
            append("one simple Indian example that adds no new facts or numbers, and one sentence to remember. ")
            append(SPOKEN_STYLE)
            append("Use only the facts in the passage and keep the NCERT terms. Do not greet. ")
            append("Never mention the passage. ").append(NO_QUESTION)
            append(wholeReplyIn(language))
        }
        val turn = buildString {
            append(LlmPromptProtocol.wrapContext("Passage (${plain(citation)}): " + TextShaping.clip(plain(digest), MAX_LESSON_DIGEST_CHARS)))
            append('\n')
            append("Part ").append(k).append(" of ").append(n).append(": ").append(plain(title))
        }
        return PromptParts(preface, turn)
    }

    /**
     * [count] oral viva questions written from [passages], one per line as
     * `Q: <question> || A: <short answer>`; [VivaLineParser] reads them back. The viva of
     * docs/REVAMP_SPEC.md §00.4.5 passes one chapter-digest passage (`MAX_PROMPT_PASSAGES = 1`)
     * made of short pieces from across the chapter, so the questions are asked in its order.
     */
    fun vivaQuestions(passages: List<Passage>, language: AppLanguage, count: Int = VIVA_QUESTIONS): String {
        val instruction = buildString {
            append(TUTOR)
            append("Prepare an oral viva from the NCERT passage in the context block.\n")
            append("Write exactly ").append(NUMBER_WORDS.getOrElse(count) { count.toString() })
            append(" lines and nothing else, each in this form:\n")
            append("Q: one short question || A: its answer in at most eight words\n")
            append("Ask one question from each part of the text, in order. ")
            append("Write the questions and the answers in ").append(languageInstruction(language))
            append(", in words that are easy to say aloud. Ask only about facts the context ")
            append("states and never invent textbook facts. ")
            append("End every question with a question mark. ")
            append("No numbering, no markdown, no other text.")
        }
        return assemble(instruction, passages, tail = "")
    }

    /**
     * A classroom analogy with two discussion questions for a teacher, following the teacher's
     * own [request] ("gaon ke example se"). Grounded on the curated analogy when [topic] is
     * curated, otherwise on the opening of the best passage.
     */
    fun teacherAnalogy(
        request: String,
        language: AppLanguage,
        groundedText: String,
        passages: List<Passage>,
        topic: Topic? = null,
        chain: ChainContext? = null,
    ): String = teacherAnalogyParts(request, language, groundedText, passages, topic, chain).joined

    /** [teacherAnalogy] as preface + turn (docs/VOICE_PLAN.md A2). */
    fun teacherAnalogyParts(
        request: String,
        language: AppLanguage,
        groundedText: String,
        passages: List<Passage>,
        topic: Topic? = null,
        chain: ChainContext? = null,
    ): PromptParts {
        val instruction = buildString {
            append("You are VaniGuru, a warm offline co-pilot for school teachers in rural India. ")
            append("Reply in ").append(languageInstruction(language)).append(". ")
            append("Use 80 to 110 words in all, and finish your last sentence. ")
            append(SPOKEN_STYLE).append("Do not greet anyone: start with the analogy itself.\n")
            append("Give the teacher one classroom analogy from village or kitchen life for the ")
            append("topic, in the way the teacher asks for. Then write \"")
            append(SpokenStrings.of(language).askTheClassLead)
            // §00.3: the two questions are lesson material for the class, not for the user.
            append("\" and exactly two short discussion questions for the class, one sentence each.\n")
            append("Take the facts from the grounded block and the context block. ")
            append(BEYOND_CONTEXT)
            append(wholeReplyIn(language))
        }
        val tail = buildString {
            appendGrounded(groundedText)
            appendChain(chain)
            appendTopic(topic)
            appendReplyLanguage(language)
            append("Teacher said: ").append(words(request))
        }
        return assembleParts(instruction, passages, tail, request)
    }

    /**
     * Turn a question that found nothing in the pack (Hindi, Tamil, Hinglish) into three to six
     * English textbook keywords for a second search.
     */
    fun keywordRewrite(question: String): String = buildString {
        append("Turn the learner's question into three to six English keywords that a school ")
        append("textbook would use for its topic. Reply with only the keywords, in lower-case ")
        append("English, separated by spaces: no sentence, no punctuation, no explanation.\n")
        append(LEARNER_SAID).append(words(question))
    }

    // ---------------------------------------------------------------------------------------
    // Assembly
    // ---------------------------------------------------------------------------------------

    /**
     * [instruction], then as many of [passages] as the budget allows inside one context block,
     * then [tail], which holds the grounded block and ends with the speaker's own words.
     */
    private fun assemble(instruction: String, passages: List<Passage>, tail: String, question: String = ""): String =
        assembleParts(instruction, passages, tail, question).joined

    /**
     * [assemble] as preface (the instruction) + turn (context block and tail). The passage budget
     * is unchanged by the split (PM ruling V-2: A2's savings are not spent on a longer passage).
     */
    private fun assembleParts(instruction: String, passages: List<Passage>, tail: String, question: String): PromptParts {
        val budget = MAX_PROMPT_CHARS - instruction.length - tail.length - CONTEXT_OVERHEAD_CHARS
        // §00.9: keep the whole prompt within one fast GPU prefill on the phone. The passage is
        // what gives way (cut at a sentence), never below MIN_PASSAGE_CHARS.
        val tokensLeft = PREFILL_TOKENS - estimateTokens(instruction) - estimateTokens(tail) - CONTEXT_OVERHEAD_TOKENS
        val prefillChars = maxOf(MIN_PASSAGE_CHARS + PASSAGE_LABEL_CHARS, (tokensLeft * PASSAGE_CHARS_PER_TOKEN).toInt())
        val context = contextBlock(passages, minOf(budget, prefillChars), question)
        val turn = buildString {
            if (context != null) append(context)
            if (tail.isNotEmpty()) {
                if (isNotEmpty()) append('\n')
                append(tail)
            }
        }
        return PromptParts(instruction, turn)
    }

    /** Best passage first and whole; later ones get what is left, and are dropped below a floor. */
    private fun contextBlock(passages: List<Passage>, budget: Int, question: String = ""): String? {
        var remaining = budget
        val parts = ArrayList<String>()
        for (passage in passages.take(MAX_PROMPT_PASSAGES)) {
            val label = "Passage ${parts.size + 1} (${plain(passage.citation)}): "
            val room = remaining - label.length
            if (room < MIN_PASSAGE_CHARS) break
            val text = if (VoiceFlags.smallPrefill) {
                PassageFocus.best(plain(passage.text), question, room)
            } else {
                TextShaping.clip(plain(passage.text), room)
            }
            if (text.isEmpty()) continue
            parts += label + text
            remaining -= label.length + text.length + 1
        }
        return if (parts.isEmpty()) null else LlmPromptProtocol.wrapContext(parts.joinToString("\n"))
    }

    private fun StringBuilder.appendGrounded(text: String) {
        val grounded = text.trim()
        if (grounded.isEmpty()) return
        val fitted = if (grounded.length <= MAX_GROUNDED_CHARS) {
            grounded
        } else {
            TextShaping.clip(grounded, MAX_GROUNDED_CHARS)
        }
        append(LlmPromptProtocol.wrapGrounded(LlmPromptProtocol.sanitize(fitted))).append('\n')
    }

    /**
     * The chain block (docs/REVAMP_SPEC.md §0.6.3), where the single earlier exchange used to go:
     * the header and the exchange lines within [CHAIN_MAX_CHARS], then the fixed link-back
     * instruction. Nothing at all without a chain.
     */
    private fun StringBuilder.appendChain(chain: ChainContext?) {
        val block = chainBlock(chain) ?: return
        append(block.text).append('\n')
        append(linkBackInstruction(block.label)).append('\n')
    }

    /**
     * The header and exchange lines of [chain], clipped and budgeted: each question at most
     * [CHAIN_QUESTION_CHARS], each answer at most [CHAIN_ANSWER_CHARS], the label at most
     * [CHAIN_LABEL_CHARS], all together at most [CHAIN_MAX_CHARS]. Over budget, the older
     * exchange goes first, then the one left is clipped. Null when nothing usable remains.
     * The orchestrator logs `chain.context turns= chars=` from this.
     */
    fun chainBlock(chain: ChainContext?): ChainBlock? {
        if (chain == null) return null
        val label = chain.threadLabel?.let { TextShaping.clip(plain(it), CHAIN_LABEL_CHARS) }?.ifEmpty { null }
        val header = if (label == null) {
            "Earlier in this session, for reference only."
        } else {
            "Earlier in this session, for reference only (topic: $label)."
        }
        var lines = chain.exchanges.mapNotNull { exchange ->
            val q = TextShaping.clip(plain(exchange.question), CHAIN_QUESTION_CHARS)
            val a = TextShaping.clip(plain(exchange.answer), CHAIN_ANSWER_CHARS)
            if (q.isEmpty() || a.isEmpty()) null else q to a
        }
        fun size(pairs: List<Pair<String, String>>) = header.length + pairs.sumOf { (q, a) -> 1 + line(q, a).length }
        while (lines.size > 1 && size(lines) > CHAIN_MAX_CHARS) lines = lines.drop(1)
        if (lines.isEmpty()) return null
        if (size(lines) > CHAIN_MAX_CHARS) {
            val (q, a) = lines.single()
            val fixed = header.length + 1 + line(q, "").length
            val room = CHAIN_MAX_CHARS - fixed
            val clippedA = TextShaping.clip(a, room)
            lines = if (clippedA.isNotEmpty()) listOf(q to clippedA) else return null
        }
        val text = buildString {
            append(header)
            lines.forEach { (q, a) -> append('\n').append(line(q, a)) }
        }
        return ChainBlock(text = text, turns = lines.size, label = label)
    }

    /** What [chainBlock] made: the text, how many exchanges it kept, and the clipped label. */
    data class ChainBlock(val text: String, val turns: Int, val label: String?) {
        val chars: Int get() = text.length
    }

    private fun line(question: String, answer: String) = "Learner asked: $question You answered: $answer"

    /** Added only with a chain block. The model may link back; it is not forced to (§0.6.4). */
    private fun linkBackInstruction(label: String?): String {
        val example = if (label == null) "Jaise humne abhi dekha" else "Jaise humne abhi $label mein dekha"
        return "The learner's new question may continue this conversation. If it does, answer it in " +
            "that context and you may link back in a few words in the reply language, for example " +
            "\"$example\". If it is about something new, ignore the earlier conversation."
    }

    /**
     * The last line before the speaker's words. The earlier conversation, the curated text and
     * the question itself are often in another language than the chip, and the model follows
     * what it read last.
     */
    private fun StringBuilder.appendReplyLanguage(language: AppLanguage) {
        val line = when (language) {
            AppLanguage.HINGLISH -> return
            AppLanguage.HINDI -> "Reply language: Hindi, in Devanagari letters only."
            AppLanguage.TAMIL -> "Reply language: Tamil, in Tamil letters only."
            AppLanguage.ENGLISH -> "Reply language: English only."
            else -> "Reply language: ${language.label}, in ${scriptName(language)} letters only."
        }
        append(line).append('\n')
    }

    private fun StringBuilder.appendTopic(topic: Topic?) {
        if (topic == null) return
        append("Topic: ").append(plain(topic.title))
        append(" (Class ").append(plain(topic.grade)).append(' ').append(plain(topic.subject))
        append(")\n")
    }

    private fun build(
        task: String,
        groundedText: String,
        topic: Topic,
        learnerWords: String,
        language: AppLanguage,
    ): String = buildString {
        append("You are VaniGuru, a warm offline tutor for Indian school students of Class 6 to 10. ")
        append("Reply in ").append(languageInstruction(language)).append(". ")
        append("Use 35 to 50 words in a simple spoken style, as if talking to a child. ")
        append("No markdown, no lists, no emojis. Do not greet the learner. ")
        append("Stay inside the grounded context below: rephrase it and never add facts ")
        append("that are not in it.")
        // The curated text is Hinglish whatever the chip says.
        append(wholeReplyIn(language))
        append('\n')
        append(task).append('\n')
        append(LlmPromptProtocol.wrapGrounded(groundedText)).append('\n')
        append("Topic: ").append(plain(topic.title))
        append(" (Class ").append(plain(topic.grade)).append(' ').append(plain(topic.subject))
        append(")\n")
        appendReplyLanguage(language)
        append("Learner said: ").append(plain(learnerWords))
    }

    /**
     * Closes an instruction. The blocks that follow are Hinglish and English whatever the chip
     * says, and a small model drifts into the language it read last unless told once more.
     */
    private fun wholeReplyIn(language: AppLanguage): String = when (language) {
        AppLanguage.HINGLISH -> ""
        AppLanguage.HINDI ->
            " The text below may be Hinglish or English: translate what you use from it and " +
                "write the whole reply in Hindi, in Devanagari letters only."
        AppLanguage.TAMIL ->
            " The text below may be Hinglish or English: translate what you use from it and " +
                "write the whole reply in Tamil, in Tamil letters only."
        AppLanguage.ENGLISH ->
            " The text below may be Hinglish: translate what you use from it and write the " +
                "whole reply in English, with no Hindi words."
        // The ten languages of docs/REVAMP_SPEC.md §00.6.2.
        else ->
            " The text below may be Hinglish or English: translate what you use from it and " +
                "write the whole reply in ${language.label}, in ${scriptName(language)} letters only."
    }

    /** The script a language is written in, as the model is told it. */
    private fun scriptName(language: AppLanguage): String = when (language) {
        AppLanguage.MARATHI, AppLanguage.HINDI -> "Devanagari"
        AppLanguage.BENGALI -> "Bengali"
        AppLanguage.ASSAMESE -> "Assamese (Bengali-Assamese)"
        AppLanguage.PUNJABI -> "Gurmukhi"
        AppLanguage.URDU -> "Urdu (Nastaliq, Arabic)"
        else -> language.label
    }

    private fun languageInstruction(language: AppLanguage): String = when (language) {
        AppLanguage.HINGLISH ->
            "natural Hinglish: Hindi written in Roman letters, mixed with simple English words"
        AppLanguage.HINDI ->
            "simple Hindi written in Devanagari script (like this: यह हिंदी है), never in Roman letters"
        AppLanguage.TAMIL -> "simple Tamil written in Tamil script"
        AppLanguage.ENGLISH -> "simple Indian English"
        else -> "simple ${language.label} written in ${scriptName(language)} script"
    }

    /** Free text placed outside the blocks must never look like a tag. */
    private fun plain(text: String): String =
        LlmPromptProtocol.sanitize(text).replace(WHITESPACE, " ").trim()

    /** The speaker's own words: sanitised, and kept from crowding out the passages. */
    private fun words(text: String): String = TextShaping.clip(plain(text), MAX_SPEAKER_CHARS)

    private val WHITESPACE = Regex("\\s+")

    private const val TUTOR =
        "You are VaniGuru, a warm offline tutor for Indian school students of Class 6 to 12. "

    private const val SPOKEN_STYLE =
        "Simple spoken style, as if talking to a child. No markdown, no lists, no emojis. "

    // The instruction texts below were shortened on 28 Nov 2026 (docs/REVAMP_SPEC.md §00.9): on the
    // Galaxy S9+ a prompt over 512 tokens takes the model's 1024-token GPU prefill (~6.3 s to the
    // first token) instead of four 128-token ones (~2.8 s). Same rules, fewer words.

    /** Left alone the model opens every answer with "Hello beta" and the question again. */
    private const val STRAIGHT_TO_ANSWER =
        "Do not greet or repeat the question: start with the answer. "

    /** What every grounded task does when the textbook text does not settle the matter. */
    private const val BEYOND_CONTEXT =
        "Add anything it misses from your own knowledge, but never invent textbook facts."

    /** The fact the question asks for (number, date, name) must come first and in digits. */
    private const val KEY_FACT_FIRST =
        "Put the exact fact asked for (number, date, name, yes/no) in the first sentence, " +
            "numbers in digits such as 144 or 1789. "

    /**
     * The model, not the keyword search, decides whether the passages answer the question
     * (docs/KRD.md §11.2). A keyword search returns look-alikes ("France ki rajdhani" finds a
     * fashion chapter that mentions France), and a question the model can answer directly must
     * not be bent towards them.
     */
    private const val SOURCE_DECISION =
        "The context block is a textbook passage found by keyword search; it may be about " +
            "something else. If it helps, begin your reply with $TAG_NCERT and answer from it. " +
            "If not, begin with $TAG_KHUD and answer from your own knowledge, ignoring it, " +
            "e.g. \"$TAG_KHUD France ki rajdhani Paris hai.\" Never write the word tag or " +
            "mention the passage."

    private const val LEARNER_SAID = "Learner said: "

    /** The per-turn reminder of [SOURCE_DECISION] and [NO_QUESTION] (docs/VOICE_PLAN.md A2). */
    private const val TAG_REMINDER = "Begin with $TAG_NCERT or $TAG_KHUD. No question at the end."

    private const val NO_QUESTION_REMINDER = "No question at the end."

    /** The close of every answer instruction (docs/REVAMP_SPEC.md §00.3). */
    private const val NO_QUESTION = "Do not end with a question."

    /** Questions in a generated viva (docs/REVAMP_SPEC.md §00.4.5). */
    const val VIVA_QUESTIONS = 5

    private val NUMBER_WORDS = listOf("zero", "one", "two", "three", "four", "five", "six")

    /**
     * The prompt size, in estimated tokens, that the Galaxy S9+ prefills in about 2.8 s; above
     * 512 real tokens the runtime switches to its 1024-token prefill and the first word comes
     * after about 6.3 s (measured 28 Nov 2026, docs/REVAMP_SPEC.md §00.9). The estimate is
     * conservative ([estimateTokens]), so this leaves a margin under 512.
     */
    const val PREFILL_TOKENS = 500

    /** Conservative token estimate: Roman text about 3.6 characters a token, other scripts 1.5. */
    fun estimateTokens(text: String): Int {
        var ascii = 0
        var other = 0
        for (c in text) if (c.code < 128) ascii++ else other++
        return (ascii / 3.6 + other / 1.5).toInt() + 1
    }

    private const val CONTEXT_OVERHEAD_TOKENS = 12
    private const val PASSAGE_CHARS_PER_TOKEN = 3.6
    private const val PASSAGE_LABEL_CHARS = 60

    /** The context tags, the line breaks around the block and a little slack. */
    private const val CONTEXT_OVERHEAD_CHARS = 32

    /** A passage cut shorter than this says too little to be worth its label. */
    private const val MIN_PASSAGE_CHARS = 200

    /** A curated teacher analogy is about 900 characters; nothing grounded is longer. */
    private const val MAX_GROUNDED_CHARS = 1_000

    /** Enough of a passage to see what it is about; the relevance check is read, not answered. */

    private const val MAX_SPEAKER_CHARS = 300
    private const val MAX_VIVA_FIELD_CHARS = 240

    /** The chain block: header and exchange lines together (docs/REVAMP_SPEC.md §0.6.3). */
    const val CHAIN_MAX_CHARS = 600
    const val CHAIN_QUESTION_CHARS = 80
    const val CHAIN_ANSWER_CHARS = 140
    const val CHAIN_LABEL_CHARS = 40
}
