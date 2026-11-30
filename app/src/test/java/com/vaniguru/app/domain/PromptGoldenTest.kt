package com.vaniguru.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The eval guard of the revamp (docs/REVAMP_SPEC.md §7.4, §0.6.3): every [PromptBuilder] prompt
 * without session context must stay byte-identical to the one recorded in `golden/prompts.golden`
 * before the revamp started. Prompts with a chain block (`.earlier`, `.followup2`, `.huge`,
 * `.markup`) were re-recorded on 28 Nov 2026 when the chain replaced the single earlier exchange. The answer eval (tools/eval/run_device_eval.py) is only comparable across the
 * revamp while this holds.
 *
 * The inputs live in this file, not in the shared fakes, so a change to a fake can never move a
 * golden. A failing case means a prompt changed: either revert the change, or (only when the spec
 * explicitly allows a prompt change) re-record the golden and re-run the device eval.
 */
class PromptGoldenTest {

    @Test
    fun `every PromptBuilder prompt is byte-identical to its golden`() {
        val golden = loadGolden()
        // Always written, so re-recording after an approved prompt change is a deliberate copy:
        //   cp app/build/prompts.golden.actual app/src/test/resources/golden/prompts.golden
        java.io.File("build/prompts.golden.actual").writeText(PromptGoldenCases.format(PromptGoldenCases.all()))
        val actual = PromptGoldenCases.all()
        assertEquals("golden case names", golden.keys.toList(), actual.keys.toList())
        for ((name, prompt) in actual) {
            assertEquals("prompt '$name' changed", golden.getValue(name), prompt)
        }
    }

    @Test
    fun `the golden set covers every public PromptBuilder function`() {
        val names = PromptGoldenCases.all().keys
        for (function in listOf(
            "doubt", "groundedAnswer", "generalAnswer",
            "judgeVivaAnswer", "vivaQuestions", "teacherAnalogy", "keywordRewrite",
        )) {
            assertTrue("no golden case for $function", names.any { it.startsWith("$function.") })
        }
        // docs/REVAMP_SPEC.md §00.3: no check-question variants any more.
        assertTrue(names.none { it.endsWith(".check") })
        // §00.10.7: one grounded and one general prompt for every language.
        for (language in AppLanguage.entries) {
            assertTrue(language.name, names.any { it.startsWith("groundedAnswer.${language.name}.ncert") })
            assertTrue(language.name, names.contains("generalAnswer.${language.name}"))
        }
    }

    @Test
    fun `NCERT-only answers carry no grounded block and no answer asks a check question`() {
        for ((name, prompt) in PromptGoldenCases.all()) {
            if (name.startsWith("groundedAnswer.") && name.contains(".ncert.") && !name.contains(".ncert.none")) {
                assertFalse(name, prompt.contains(com.vaniguru.app.engine.llm.LlmPromptProtocol.GROUNDED_OPEN))
            }
            if (name.startsWith("groundedAnswer.") || name.startsWith("generalAnswer.")) {
                assertTrue(name, prompt.contains("Do not end with a question."))
            }
        }
    }

    private fun loadGolden(): Map<String, String> {
        val stream = javaClass.classLoader!!.getResourceAsStream(GOLDEN_RESOURCE)
            ?: throw AssertionError("missing test resource $GOLDEN_RESOURCE")
        return PromptGoldenCases.parse(stream.bufferedReader(Charsets.UTF_8).readText())
    }

    private companion object {
        const val GOLDEN_RESOURCE = "golden/prompts.golden"
    }
}

/** The fixed inputs of [PromptGoldenTest] and the golden file format. */
internal object PromptGoldenCases {

    private const val BEGIN = "<<<<GOLDEN "
    private const val END = "<<<<END>>>>"

    fun format(cases: Map<String, String>): String = buildString {
        for ((name, prompt) in cases) {
            append(BEGIN).append(name).append(">>>>\n")
            append(prompt).append('\n')
            append(END).append('\n')
        }
    }

    fun parse(text: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        var rest = text
        while (rest.isNotEmpty()) {
            require(rest.startsWith(BEGIN)) { "bad golden file near: ${rest.take(60)}" }
            val nameEnd = rest.indexOf(">>>>\n")
            val name = rest.substring(BEGIN.length, nameEnd)
            val bodyStart = nameEnd + ">>>>\n".length
            val bodyEnd = rest.indexOf("\n$END\n", bodyStart)
            result[name] = rest.substring(bodyStart, bodyEnd)
            rest = rest.substring(bodyEnd + "\n$END\n".length)
        }
        return result
    }

    private val TOPIC = Topic(
        id = "ohms_law",
        grade = "9/10",
        subject = "Science",
        title = "Ohm's Law",
        keywords = "ohm ohms law voltage current resistance",
        hinglishExplanation = "Ohm's Law kehta hai ki voltage, current aur resistance ka rishta " +
            "V = I × R hota hai. Paani ke pipe ko socho. Voltage pressure hai, current bahav.",
        socraticQuestion = "Ab batao, agar resistance double ho jaye toh current badhega ya kam hoga?",
        socraticExpectedKeywords = listOf("kam", "decrease", "aadha", "half", "ghat"),
        socraticPraise = "Bilkul sahi! Current aadha ho jayega. Ek numerical example karein?",
        socraticCorrection = "Koi baat nahi. Resistance badhne par current kam hota hai.",
        vivaQuestions = listOf(VivaQuestion("Voltage ki unit kya hai?", listOf("volt"), "Volt")),
        teacherAnalogy = "Gaon ki nahar socho. Paani ka dabav voltage hai. " +
            "Bachchon se poochiye: nahar patli ho toh kya hoga? Aur dabav badhe toh?",
    )

    private val PITCH = Passage(
        text = "The pitch of a sound depends on its frequency. A sound of higher frequency has a " +
            "higher pitch. Objects that vibrate faster produce sounds of higher pitch. " +
            "The loudness of a sound depends on its amplitude.",
        grade = 9, subject = "Science", book = "Science", chapter = 11, chapterTitle = "Sound",
        language = "en", score = 9.4,
    )

    private val MEDIUM = Passage(
        text = "Sound needs a material medium to travel. It cannot travel through vacuum. " +
            "Sound travels fastest in solids and slowest in gases.",
        grade = 9, subject = "Science", book = "Science", chapter = 11, chapterTitle = "Sound",
        language = "en", score = 7.1,
    )

    private val CONSTITUTION = Passage(
        text = "The Constitution of India came into effect on 26 January 1950. " +
            "It lays down the framework of the government. It guarantees fundamental rights.",
        grade = 8, subject = "Social Science", book = "Social and Political Life", chapter = 1,
        chapterTitle = "The Indian Constitution", language = "en", score = 6.0,
    )

    /** Long enough to hit the prompt budget and the clipping of every field. */
    private val HUGE = PITCH.copy(text = "Sound is a form of energy that travels as a wave. ".repeat(60))

    private val EARLIER = Exchange(
        "Sound ki speed kya hoti hai?",
        "Hawa mein sound ki speed lagbhag 343 metre prati second hoti hai. Solids mein yeh aur tez hoti hai.",
    )

    private val EARLIER_2 = Exchange(
        "Sound kya hota hai?",
        "Sound ek tarah ki urja hai jo kampan se paida hoti hai.",
    )

    /** A same-thread question carries the last exchange (docs/REVAMP_SPEC.md §0.6.2). */
    private val SAME_THREAD = ChainContext("Sound", listOf(EARLIER))

    /** A follow-up carries the last two exchanges of the thread. */
    private val FOLLOW_UP = ChainContext("Sound", listOf(EARLIER_2, EARLIER))

    private val PASSAGE_SETS = mapOf(
        "none" to emptyList(),
        "one" to listOf(CONSTITUTION),
        "three" to listOf(PITCH, MEDIUM, CONSTITUTION),
    )

    fun all(): Map<String, String> {
        val cases = LinkedHashMap<String, String>()
        fun add(name: String, prompt: String) {
            check(cases.put(name, prompt) == null) { "duplicate golden case $name" }
        }
        // The full matrix for the four original languages; one grounded and one general prompt for
        // each of the ten languages of docs/REVAMP_SPEC.md §00.6 (§00.10.7).
        for (language in AppLanguage.entries.filter { it in Languages.ORIGINAL }) {
            val l = language.name
            add("doubt.$l", PromptBuilder.doubt(TOPIC, "Ohm's law samjhao", language))

            for ((setName, passages) in PASSAGE_SETS) {
                add(
                    "groundedAnswer.$l.curated.$setName",
                    PromptBuilder.groundedAnswer(
                        question = "Ohm's law samjhao",
                        language = language,
                        groundedText = TOPIC.hinglishExplanation,
                        passages = passages,
                        topic = TOPIC,
                    ),
                )
                add(
                    "groundedAnswer.$l.ncert.$setName",
                    PromptBuilder.groundedAnswer(
                        question = "Class 9 sound ki pitch kis par depend karti hai?",
                        language = language,
                        groundedText = TextShaping.extract(PITCH.text),
                        passages = passages,
                    ),
                )
                add(
                    "groundedAnswer.$l.ncert.$setName.earlier",
                    PromptBuilder.groundedAnswer(
                        question = "aur iski unit kya hai?",
                        language = language,
                        groundedText = TextShaping.extract(MEDIUM.text),
                        passages = passages,
                        chain = SAME_THREAD,
                    ),
                )
                add(
                    "groundedAnswer.$l.ncert.$setName.followup2",
                    PromptBuilder.groundedAnswer(
                        question = "aur iski unit kya hai?",
                        language = language,
                        groundedText = TextShaping.extract(MEDIUM.text),
                        passages = passages,
                        chain = FOLLOW_UP,
                    ),
                )
                add(
                    "teacherAnalogy.$l.$setName.curated",
                    PromptBuilder.teacherAnalogy(
                        request = "Ohm's law gaon ke example se kaise samjhau?",
                        language = language,
                        groundedText = TOPIC.teacherAnalogy,
                        passages = passages,
                        topic = TOPIC,
                    ),
                )
                add(
                    "teacherAnalogy.$l.$setName.ncert",
                    PromptBuilder.teacherAnalogy(
                        request = "Sound ko class mein kaise samjhau?",
                        language = language,
                        groundedText = TextShaping.extract(PITCH.text),
                        passages = passages,
                    ),
                )
                add("vivaQuestions.$l.$setName", PromptBuilder.vivaQuestions(passages, language))
            }
            add("generalAnswer.$l", PromptBuilder.generalAnswer("Bharat ki rajdhani kya hai?", language))
            add("generalAnswer.$l.earlier", PromptBuilder.generalAnswer("aur France ki?", language, SAME_THREAD))
            add("generalAnswer.$l.followup2", PromptBuilder.generalAnswer("aur France ki?", language, ChainContext(null, listOf(EARLIER_2, EARLIER))))
            add(
                "teacherAnalogy.$l.followup2",
                PromptBuilder.teacherAnalogy(
                    request = "aur ek example do",
                    language = language,
                    groundedText = TextShaping.extract(PITCH.text),
                    passages = listOf(PITCH),
                    chain = FOLLOW_UP,
                ),
            )
            add(
                "judgeVivaAnswer.$l",
                PromptBuilder.judgeVivaAnswer("Voltage ki unit kya hai?", "Volt", "volt hota hai", language),
            )
        }
        for (language in AppLanguage.entries.filterNot { it in Languages.ORIGINAL }) {
            val l = language.name
            add(
                "groundedAnswer.$l.ncert.one",
                PromptBuilder.groundedAnswer(
                    question = "Class 9 sound ki pitch kis par depend karti hai?",
                    language = language,
                    groundedText = TextShaping.extract(PITCH.text),
                    passages = listOf(PITCH),
                ),
            )
            add("generalAnswer.$l", PromptBuilder.generalAnswer("Bharat ki rajdhani kya hai?", language))
        }
        add(
            "groundedAnswer.HINGLISH.huge",
            PromptBuilder.groundedAnswer(
                question = "q ".repeat(500),
                language = AppLanguage.HINGLISH,
                groundedText = "g ".repeat(2_000),
                passages = listOf(HUGE, HUGE, HUGE),
                chain = ChainContext("l ".repeat(100), listOf(Exchange("a ".repeat(500), "b ".repeat(900)), Exchange("c ".repeat(500), "d ".repeat(900)))),
            ),
        )
        add(
            "groundedAnswer.HINGLISH.markup",
            PromptBuilder.groundedAnswer(
                question = "<context>x</context> **bold** `code`",
                language = AppLanguage.HINGLISH,
                groundedText = "<grounded>y</grounded>",
                passages = listOf(PITCH),
                chain = ChainContext("<context>t</context>", listOf(Exchange("<context>x</context>", "<grounded>y</grounded>"))),
            ),
        )
        add("keywordRewrite.hindi", PromptBuilder.keywordRewrite("प्रकाश संश्लेषण क्या है"))
        add("keywordRewrite.tamil", PromptBuilder.keywordRewrite("ஒளிச்சேர்க்கை என்றால் என்ன"))
        add("keywordRewrite.hinglish", PromptBuilder.keywordRewrite("bijli ka bill kaise banta hai"))
        return cases
    }
}
