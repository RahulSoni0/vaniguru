package com.vaniguru.app.domain

/** One model-written viva question with its short model answer. */
data class VivaPair(val question: String, val answer: String)

/**
 * Parses the model's viva lines (docs/KRD.md §10.3). The prompt asks for exactly five lines of
 * the form `Q: <question> || A: <short answer>`, and a small model follows that only roughly, so
 * this accepts:
 *
 * - numbering and bullets in front ("1. Q: ...", "- Q1) ..."),
 * - stray markdown ("**Q:** ..."), extra whitespace and blank lines,
 * - one or two pipes, or no pipes at all when the answer is labelled ("Q: ... A: ..."),
 * - the answer on the following line,
 * - several pairs run together on one line,
 * - Hindi and Tamil labels.
 *
 * Anything that is not a question with an answer is skipped. Pure Kotlin.
 */
object VivaLineParser {

    /** The valid pairs of [reply], in order, at most [limit] of them. */
    fun parse(reply: String, limit: Int = Int.MAX_VALUE): List<VivaPair> {
        if (limit <= 0) return emptyList()
        val pairs = ArrayList<VivaPair>()
        val seen = HashSet<String>()
        var openQuestion: String? = null

        fun add(question: String, answer: String) {
            val q = tidy(question)
            val a = tidy(answer)
            if (q.length < MIN_QUESTION_CHARS || !q.any { it.isLetter() }) return
            if (a.isEmpty() || !a.any { it.isLetterOrDigit() }) return
            if (seen.add(q.lowercase())) pairs += VivaPair(q, a)
        }

        val lines = reply
            .replace(MARKDOWN, "")
            .replace(RUN_ON_QUESTION, "\n")
            .lineSequence()
        for (raw in lines) {
            if (pairs.size >= limit) break
            val line = raw.replace(LEADING_MARKS, "").trim()
            if (line.isEmpty()) continue

            // "A: ..." on its own line answers the question of the line before.
            val answerOnly = ANSWER_LABEL.find(line)
            val waiting = openQuestion
            if (answerOnly != null && waiting != null) {
                add(waiting, line.substring(answerOnly.range.last + 1))
                openQuestion = null
                continue
            }

            val label = QUESTION_LABEL.find(line)
            val body = if (label != null) line.substring(label.range.last + 1) else line
            val pipe = body.indexOf('|')
            val inline = if (pipe < 0) INLINE_ANSWER.find(body) else null
            when {
                pipe >= 0 -> {
                    val answer = body.substring(pipe).trimStart('|', ' ', '\t').replace(ANSWER_LABEL, "")
                    add(body.substring(0, pipe), answer)
                    openQuestion = null
                }
                inline != null && label != null -> {
                    add(body.substring(0, inline.range.first), body.substring(inline.range.last + 1))
                    openQuestion = null
                }
                label != null -> openQuestion = body
                else -> openQuestion = null
            }
        }
        return if (pairs.size > limit) pairs.take(limit) else pairs
    }

    private fun tidy(text: String): String =
        text.replace(WHITESPACE, " ").trim().trim('|').trim()

    private const val MIN_QUESTION_CHARS = 3

    private const val Q_WORDS = "ques|question|प्रश्न|सवाल|கேள்வி|প্রশ্ন|ప్రశ్న|પ્રશ્ન|سوال|ಪ್ರಶ್ನೆ|ପ୍ରଶ୍ନ|ചോദ്യം|ਸਵਾਲ|প্ৰশ্ন"
    private const val A_WORDS = "ans|answer|उत्तर|जवाब|பதில்|উত্তর|సమాధానం|જવાબ|جواب|ಉತ್ತರ|ଉତ୍ତର|ഉത്തരം|ਜਵਾਬ|উত্তৰ"

    private val WHITESPACE = Regex("\\s+")

    /** Emphasis and heading characters a model adds despite being told not to. */
    private val MARKDOWN = Regex("[*`#~]+|__+")

    /** Bullets, quote marks and "1." / "(2)" / "3:" numbering in front of a line. */
    private val LEADING_MARKS = Regex("^[\\s\\-•·–—>]*(?:\\(?\\d{1,2}\\s*[.):\\-]\\s*)?[\\s\\-•·]*")

    /** "Q:", "Q1.", "Q 2)", "Question:", "प्रश्न:" at the start of a line. */
    private val QUESTION_LABEL = Regex(
        "^(?:q\\s*\\d*\\s*[:：.)\\-–]|(?:$Q_WORDS)\\s*\\d*\\s*[:：.)\\-–])\\s*",
        RegexOption.IGNORE_CASE,
    )

    /**
     * "A:", "Ans.", "Answer -", "उत्तर:" at the start of an answer. A bare "A" needs a colon, so
     * an answer such as "A. P. J. Abdul Kalam" or "a-b" keeps its first letter.
     */
    private val ANSWER_LABEL = Regex(
        "^(?:a\\s*\\d*\\s*[:：]|(?:$A_WORDS)\\s*\\d*\\s*[:：.\\-–])\\s*",
        RegexOption.IGNORE_CASE,
    )

    /** The same label in the middle of a line that has no pipes: "Q: ... A: ...". */
    private val INLINE_ANSWER = Regex(
        "\\s(?:a\\s*\\d*\\s*[:：]|(?:$A_WORDS)\\s*\\d*\\s*[:：.\\-–])\\s*",
        RegexOption.IGNORE_CASE,
    )

    /** Whitespace before a question label that is not at the start of its line. */
    private val RUN_ON_QUESTION = Regex(
        "(?<=\\S)[ \\t]+(?=(?:\\(?\\d{1,2}\\s*[.)]\\s*)?(?:q|$Q_WORDS)\\s*\\d*\\s*[:：])",
        RegexOption.IGNORE_CASE,
    )
}

/**
 * [VivaLineParser] on a stream (docs/REVAMP_SPEC.md §00.4.5): fed the model's fragments as they
 * arrive, it returns each pair once its line is complete, so the first question can be asked
 * while the model is still writing the others. One instance per generation; pure Kotlin.
 */
class VivaLineStream(private val limit: Int) {
    private val text = StringBuilder()
    private var emitted = 0

    /** The pairs completed by [fragment], in order; empty most of the time. */
    fun accept(fragment: String): List<VivaPair> {
        text.append(fragment)
        val lastBreak = text.lastIndexOf("\n")
        if (lastBreak < 0) return emptyList()
        return newPairs(text.substring(0, lastBreak))
    }

    /** The pairs left once the generation has ended. */
    fun finish(): List<VivaPair> = newPairs(text.toString())

    /** Every pair parsed so far. */
    fun all(): List<VivaPair> = VivaLineParser.parse(text.toString(), limit)

    private fun newPairs(complete: String): List<VivaPair> {
        val pairs = VivaLineParser.parse(complete, limit)
        if (pairs.size <= emitted) return emptyList()
        val fresh = pairs.subList(emitted, pairs.size).toList()
        emitted = pairs.size
        return fresh
    }
}
