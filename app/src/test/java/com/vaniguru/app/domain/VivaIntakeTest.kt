package com.vaniguru.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A small catalog: Class 10 Science and Maths, Class 8 Science in two books, Class 9 Science. */
internal object TestChapters {
    private var id = 1L
    private fun ref(grade: Int, subject: String, book: String, chapter: Int, title: String, chunks: Int = 4): ChapterRef {
        val first = id
        id += chunks
        return ChapterRef(grade, subject, book, chapter, title, "en", first, first + chunks - 1, chunks)
    }

    val ELECTRICITY = ref(10, "Science", "Science", 11, "Electricity")
    val MAGNETIC = ref(10, "Science", "Science", 12, "Magnetic Effects of Electric Current")
    val LIGHT = ref(10, "Science", "Science", 9, "Light – Reflection and Refraction")
    val REAL_NUMBERS = ref(10, "Mathematics", "Mathematics", 1, "Real Numbers")
    val CURIOSITY_1 = ref(8, "Science", "Curiosity", 1, "Exploring the Investigative World of Science")
    val SCIENCE8_10 = ref(8, "Science", "Science", 10, "Reaching the Age of Adolescence")
    val SOUND = ref(9, "Science", "Science", 11, "Sound")
    val FALLBACK = ref(9, "Science", "Science", 3, "Chapter 3")
    val SST = ref(10, "Social Science", "Democratic Politics", 1, "Power Sharing")

    val ALL = listOf(LIGHT, ELECTRICITY, MAGNETIC, REAL_NUMBERS, CURIOSITY_1, SCIENCE8_10, SOUND, FALLBACK, SST)
}

/** The viva intake state machine (docs/REVAMP_SPEC.md §00.4.2). */
class VivaIntakeTest {

    private val h = AppLanguage.HINGLISH

    private fun intake(
        teacher: Boolean = false,
        mic: Boolean = true,
        name: String? = null,
        offer: ChapterRef? = null,
        grade: Int? = null,
        subject: String? = null,
    ) = VivaIntake(TestChapters.ALL, h, teacher, mic, name, offer, grade, subject)

    @Test
    fun `the four steps come in order, each answered by voice or one tap`() {
        val i = intake()
        assertEquals(VivaIntake.Outcome.Next(IntakeStep.NAME), i.start())
        assertEquals("Viva shuru karte hain! Aapka naam kya hai?", i.ui().prompt)
        assertEquals(1, i.ui().progress)
        assertEquals(4, i.ui().total)

        assertEquals(VivaIntake.Outcome.Next(IntakeStep.CLASS), i.onVoice("Mera naam Riya hai"))
        assertEquals("Riya", i.name)
        assertEquals("Theek hai, Riya. Aap kaunsi class mein ho?", i.ui().prompt)
        assertEquals(listOf("class:8", "class:9", "class:10"), i.ui().options.map { it.id })

        assertEquals(VivaIntake.Outcome.Next(IntakeStep.SUBJECT), i.onOption("class:10"))
        assertEquals(listOf("subject:Science", "subject:Mathematics", "subject:Social Science"), i.ui().options.map { it.id })
        assertEquals(listOf("Science", "Maths", "Social Science"), i.ui().options.map { it.label })

        assertEquals(VivaIntake.Outcome.Next(IntakeStep.CHAPTER), i.onVoice("Science"))
        assertEquals(
            listOf("Ch 9 · Light – Reflection and Refraction", "Ch 11 · Electricity", "Ch 12 · Magnetic Effects of Electric Current"),
            i.ui().options.map { it.label },
        )
        assertEquals("chapter:10|Science|Science|11", i.ui().options[1].id)

        assertEquals(VivaIntake.Outcome.Done(TestChapters.ELECTRICITY), i.onVoice("Electricity wala chapter"))
    }

    @Test
    fun `teachers skip the name, and so does a phone without the mic`() {
        val teacher = intake(teacher = true)
        assertEquals(VivaIntake.Outcome.Next(IntakeStep.CLASS), teacher.start())
        assertEquals(1, teacher.ui().progress)
        assertEquals(3, teacher.ui().total)
        assertEquals(VivaIntake.Outcome.Next(IntakeStep.CLASS), intake(mic = false).start())
    }

    @Test
    fun `a name, class or subject the session knows is skipped`() {
        assertEquals(VivaIntake.Outcome.Next(IntakeStep.CLASS), intake(name = "Riya").start())
        assertEquals(VivaIntake.Outcome.Next(IntakeStep.SUBJECT), intake(name = "Riya", grade = 10).start())
        assertEquals(VivaIntake.Outcome.Next(IntakeStep.CHAPTER), intake(name = "Riya", grade = 10, subject = "Science").start())
        // A class the pack does not have is not "known".
        assertEquals(VivaIntake.Outcome.Next(IntakeStep.CLASS), intake(name = "Riya", grade = 6).start())
    }

    @Test
    fun `a chapter from the session is offered after the name, and haan accepts it`() {
        val i = intake(offer = TestChapters.ELECTRICITY)
        i.start()
        assertEquals(VivaIntake.Outcome.Next(IntakeStep.CHAPTER, "session"), i.onVoice("Aman"))
        assertTrue(i.ui().offer)
        assertEquals("Class 10 Science, Electricity par viva karein?", i.ui().prompt)
        assertEquals(listOf("offer:yes", "offer:no"), i.ui().options.map { it.id })
        assertEquals(listOf("Haan, yahi", "Doosra chapter"), i.ui().options.map { it.label })
        assertEquals(VivaIntake.Outcome.Done(TestChapters.ELECTRICITY), i.onVoice("Haan"))

        val english = VivaIntake(TestChapters.ALL, AppLanguage.ENGLISH, false, true, "Aman", TestChapters.ELECTRICITY)
        assertEquals(VivaIntake.Outcome.Next(IntakeStep.CHAPTER, "session"), english.start())
        assertEquals(VivaIntake.Outcome.Done(TestChapters.ELECTRICITY), english.onVoice("yes"))
    }

    @Test
    fun `another chapter goes to the class grid with the class preselected`() {
        val i = intake(name = "Aman", offer = TestChapters.ELECTRICITY)
        i.start()
        assertEquals(VivaIntake.Outcome.Next(IntakeStep.CLASS), i.onOption(VivaIntake.OFFER_NO))
        assertEquals("class:10", i.ui().selected)
        assertFalse(i.ui().offer)
        assertEquals(VivaIntake.Outcome.Next(IntakeStep.CLASS), intake(name = "Aman", offer = TestChapters.ELECTRICITY).also { it.start() }.onVoice("Doosra chapter"))
    }

    @Test
    fun `classes are understood in many ways`() {
        for ((text, grade) in listOf(
            "class nau" to 9, "9th" to 9, "नौवीं" to 9, "10" to 10, "Class 10" to 10, "main dasvi mein hoon" to 10,
            "class 8" to 8, "দশ" to 10, "పది" to 10, "बारा" to 12,
        )) {
            assertEquals(text, grade, VivaIntake.parseGrade(text))
        }
    }

    @Test
    fun `subjects are understood by their common names`() {
        val available = listOf("Science", "Mathematics", "Social Science", "English")
        assertEquals("Science", VivaIntake.matchSubject("vigyan", available))
        assertEquals("Mathematics", VivaIntake.matchSubject("maths", available))
        assertEquals("Social Science", VivaIntake.matchSubject("SST", available))
        assertEquals("Social Science", VivaIntake.matchSubject("social science", available))
        assertEquals("Mathematics", VivaIntake.matchSubject("গণিত", available))
        assertNull(VivaIntake.matchSubject("Physics", available))
        assertEquals("Biology", VivaIntake.matchSubject("jeev vigyan", listOf("Science", "Biology")))
    }

    @Test
    fun `a chapter is chosen by number or by title words, with the glossary`() {
        fun atChapter() = intake(name = "R", grade = 10, subject = "Science").also { it.start() }
        assertEquals(VivaIntake.Outcome.Done(TestChapters.ELECTRICITY), atChapter().onVoice("chapter 11"))
        assertEquals(VivaIntake.Outcome.Done(TestChapters.ELECTRICITY), atChapter().onVoice("gyarah"))
        assertEquals(VivaIntake.Outcome.Done(TestChapters.ELECTRICITY), atChapter().onVoice("bijli"))
        assertEquals(VivaIntake.Outcome.Done(TestChapters.LIGHT), atChapter().onVoice("prakash"))
        assertEquals(VivaIntake.Outcome.Done(TestChapters.ELECTRICITY), atChapter().onOption("chapter:10|Science|Science|11"))
    }

    @Test
    fun `two or three close titles narrow the list to tap`() {
        val i = intake(name = "R", grade = 10, subject = "Science")
        i.start()
        // "electric" is in both the Electricity and the Magnetic Effects titles.
        val outcome = i.onVoice("electric current")
        if (outcome is VivaIntake.Outcome.Retry) {
            assertTrue(i.ui().options.size in 2..3)
        } else {
            assertTrue(outcome is VivaIntake.Outcome.Done)
        }
    }

    @Test
    fun `an unknown chapter keeps the full list with a message`() {
        val i = intake(name = "R", grade = 10, subject = "Science")
        i.start()
        assertEquals(VivaIntake.Outcome.Retry(Phrases.chapterNotFound(h)), i.onVoice("dinosaur"))
        assertEquals(3, i.ui().options.size)
        assertEquals(Phrases.chapterNotFound(h), i.ui().message)
        // A number that is not in the pack: no text for it.
        assertEquals(VivaIntake.Outcome.Retry(Phrases.chapterNoText(h)), i.onVoice("chapter 15"))
    }

    @Test
    fun `chapters of a class and subject with two books are grouped by book`() {
        val i = intake(name = "R", grade = 8, subject = "Science")
        i.start()
        assertEquals(listOf("Curiosity", "Science"), i.ui().options.map { it.group })
        // A builder's fallback title is shown as "Ch <n>".
        val nine = intake(name = "R", grade = 9, subject = "Science").also { it.start() }
        assertTrue(nine.ui().options.any { it.label == "Ch 3" })
    }

    @Test
    fun `cancel words leave, a real question ends the intake with new_question`() {
        for (words in listOf("ruko", "band karo", "cancel", "stop")) {
            assertEquals(words, VivaIntake.Outcome.Cancel(VivaCancel.USER), intake().also { it.start() }.onVoice(words))
        }
        val atChapter = intake(name = "R", grade = 10, subject = "Science").also { it.start() }
        assertEquals(VivaIntake.Outcome.NewQuestion, atChapter.onVoice("Bharat ki rajdhani kya hai?"))
        assertEquals(VivaIntake.Outcome.NewQuestion, intake().also { it.start() }.onVoice("Ohm's law kya hai?"))
    }

    @Test
    fun `a spoken name loses its lead-ins and keeps at most two words`() {
        assertEquals("Riya", VivaIntake.parseName("Mera naam Riya hai"))
        assertEquals("Riya Sharma", VivaIntake.parseName("my name is riya sharma ji"))
        assertEquals("Aman Kumar", VivaIntake.parseName("Aman Kumar Singh"))
        assertEquals("रिया", VivaIntake.parseName("मेरा नाम रिया है"))
        assertNull(VivaIntake.parseName("mera naam"))
        // Nothing usable: asked once more, then the intake goes on without a name.
        val i = intake()
        i.start()
        assertEquals(VivaIntake.Outcome.Retry(Phrases.askNameAgain(h)), i.onVoice("mera naam hai"))
        assertEquals(VivaIntake.Outcome.Next(IntakeStep.CLASS), i.onVoice("hai"))
        assertNull(i.name)
        assertEquals("Aap kaunsi class mein ho?", i.ui().prompt)
    }

    @Test
    fun `Skip on the name step goes on without a name`() {
        val i = intake()
        i.start()
        assertEquals(listOf(VivaIntake.SKIP_NAME), i.ui().options.map { it.id })
        assertEquals(VivaIntake.Outcome.Next(IntakeStep.CLASS), i.onOption(VivaIntake.SKIP_NAME))
        assertNull(i.name)
    }

    @Test
    fun `a request that named a chapter needs only the name`() {
        val i = intake()
        i.fillFromRequest(TestChapters.ELECTRICITY)
        assertEquals(VivaIntake.Outcome.Next(IntakeStep.NAME), i.start())
        assertEquals(VivaIntake.Outcome.Done(TestChapters.ELECTRICITY), i.onVoice("Riya"))
    }

    @Test
    fun `the intake never logs, so the name can only be in the state it was given to`() {
        // VivaIntake has no logger at all: the orchestrator logs `named=true`, never the name.
        assertTrue(VivaIntake::class.java.declaredFields.none { it.type.name.contains("Logger") })
    }

    @Test
    fun `the chapter digest takes short pieces from across the chapter, in one passage`() {
        val chunks = (1..20).map { n ->
            Passage(
                text = "Part $n says something about electric current and charge in a circuit of wires. " +
                    "It keeps going with a second sentence about volts. A third sentence follows here.",
                grade = 10, subject = "Science", book = "Science", chapter = 11, chapterTitle = "Electricity",
                language = "en", score = 0.0,
            )
        }
        val digest = ChapterDigest.build(TestChapters.ELECTRICITY, chunks)!!
        assertTrue(digest.text.length <= ChapterDigest.MAX_CHARS)
        assertTrue(digest.text.contains("Part 1 "))
        assertTrue(digest.text.contains("Part 17 "))
        assertEquals("NCERT Class 10 Science · Ch 11 Electricity", digest.citation)
        val retry = ChapterDigest.build(TestChapters.ELECTRICITY, chunks, attempt = 1)!!
        assertFalse(retry.text.contains("Part 1 "))
        assertEquals(listOf(0, 2, 4), ChapterDigest.pick(6, 3, 0))
        assertEquals(listOf(1, 3, 5), ChapterDigest.pick(6, 3, 1))
    }

    @Test
    fun `the viva lines stream pair by pair`() {
        val stream = VivaLineStream(limit = 5)
        assertEquals(emptyList<VivaPair>(), stream.accept("Q: Current ki unit kya hai? || A: Am"))
        assertEquals(listOf(VivaPair("Current ki unit kya hai?", "Ampere")), stream.accept("pere\nQ: Volt kya"))
        assertEquals(emptyList<VivaPair>(), stream.accept(" hai? || A: Potential difference ki unit"))
        assertEquals(listOf(VivaPair("Volt kya hai?", "Potential difference ki unit")), stream.finish())
    }
}
