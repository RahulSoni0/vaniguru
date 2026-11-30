package com.vaniguru.app.domain.viva

import com.vaniguru.app.domain.PromptBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal fun item(
    id: Long,
    type: VivaItemType,
    options: List<String> = emptyList(),
    answerIndex: Int? = null,
    keyPoints: List<KeyPoint> = emptyList(),
    chunk: Long? = id,
    difficulty: Int = 2,
    uid: String = "t$id",
    source: String = "exemplar",
    stem: String = "Question $id",
    answerText: String? = null,
    flags: String = "",
) = VivaItem(
    id = id, uid = uid, grade = 10, subject = "Science", book = "Science", chapter = 11, source = source,
    section = "", number = "$id", page = 0, type = type, stem = stem, stemSpoken = stem, options = options,
    optionsSpoken = emptyList(), answerIndex = answerIndex, answerText = answerText, refAnswer = "ref $id",
    keyPoints = keyPoints, support = "Support sentence $id.", supportChunk = chunk, concept = "", difficulty = difficulty,
    flags = flags, keySource = "exemplar_official",
)

private val point = { t: String, alias: List<String>, w: Double -> KeyPoint(t, w, false, alias, emptyList()) }

/** PM ruling V-9: spoken forms of printed options and stems. */
class SpokenFormsTest {
    @Test fun `fractions are read as by`() = assertEquals("1 by 5 ohm", SpokenForms.of("1/5 Ω"))
    @Test fun `ratios are read as is to`() = assertEquals("1 is to 2", SpokenForms.of("1:2"))
    @Test fun `ohm and percent are words`() {
        assertEquals("2 ohm and 4 ohm", SpokenForms.of("2 Ω and 4 Ω"))
        assertEquals("100 percent", SpokenForms.of("100 %"))
    }
    @Test fun `a prime is read as dash`() = assertEquals("R dash", SpokenForms.of("R′"))
    @Test fun `a trailing dash on a stem goes`() =
        assertEquals("The resistivity does not change if", SpokenForms.of("The resistivity does not change if –"))
    @Test fun `squares and products`() = assertEquals("I square R", SpokenForms.of("I²R"))
}

class AnswerGraderTest {
    private val options = listOf("its length", "its thickness", "its shape", "nature of the material")

    @Test fun `letters, ordinals and option text all name an option`() {
        assertEquals(3, AnswerGrader.parseOption("D", options))
        assertEquals(2, AnswerGrader.parseOption("option c", options))
        assertEquals(2, AnswerGrader.parseOption("si", options))
        assertEquals(1, AnswerGrader.parseOption("doosra", options))
        assertEquals(3, AnswerGrader.parseOption("nature of the material", options))
        assertEquals(0, AnswerGrader.parseOption("A", options))
        assertEquals(0, AnswerGrader.parseOption("ए", options))
    }

    @Test fun `an unclear answer names nothing`() {
        assertNull(AnswerGrader.parseOption("pata nahi kya hai yeh sab", options))
    }

    @Test fun `the 60 percent rule over key points`() {
        val it = item(
            1, VivaItemType.SHORT,
            keyPoints = listOf(
                point("higher resistivity", listOf("resistivity", "resistance zyada"), 0.5),
                point("do not oxidise", listOf("oxidise", "jalta nahi"), 0.5),
            ),
        )
        assertEquals(Band.PASS, AnswerGrader.gradeOpen(it, "alloy ka resistance zyada hota hai aur woh jalta nahi").band)
        assertEquals(Band.PARTLY, AnswerGrader.gradeOpen(it, "alloy ki resistivity zyada hai").band)
        assertEquals(Band.WRONG, AnswerGrader.gradeOpen(it, "pata nahi").band)
        assertEquals(Band.PASS, AnswerGrader.gradeOpen(it, "kuch aisa hai ki garam hota hai metal", listOf('Y', 'Y')).band)
    }

    @Test fun `a model-only pass needs substance`() {
        val it = item(2, VivaItemType.SHORT, keyPoints = listOf(point("x", listOf("xyzzy"), 1.0)))
        assertFalse(AnswerGrader.gradeOpen(it, "haan woh", listOf('Y')).pass)
    }

    @Test fun `judge replies in every accepted shape`() {
        assertEquals(listOf('Y', 'N', 'X', 'Y'), AnswerGrader.parseJudge("1Y 2N 3X 4Y", 4))
        assertEquals(listOf('Y', 'N'), AnswerGrader.parseJudge("1:Y,2:N", 2))
        assertEquals(listOf('N', 'Y'), AnswerGrader.parseJudge("N Y", 2))
        assertNull(AnswerGrader.parseJudge("I think so", 2))
    }

    @Test fun `the judge cap fits four verdicts (V-5)`() {
        assertEquals(6, PromptBuilder.judgeTokens(1))
        assertEquals(12, PromptBuilder.judgeTokens(4))
        assertEquals(12, PromptBuilder.judgeTokens(6))
    }

    @Test fun `true or false`() {
        val tf = item(3, VivaItemType.TF, answerText = "true")
        assertTrue(AnswerGrader.gradeShortText(tf, "haan sahi hai").pass)
        assertFalse(AnswerGrader.gradeShortText(tf, "galat").pass)
    }
}

class VivaSetBuilderTest {
    private val electricity = (1..10).map { item(it.toLong(), VivaItemType.MCQ, listOf("a", "b", "c", "d"), 1, difficulty = it % 3 + 1) } +
        (11..21).map { item(it.toLong(), VivaItemType.SHORT, keyPoints = listOf(point("p", listOf("p"), 1.0))) } +
        (22..23).map { item(it.toLong(), VivaItemType.LONG, keyPoints = listOf(point("p", listOf("p"), 1.0)), difficulty = 5) }

    @Test fun `six items with three types for a chapter like Electricity (V-10)`() {
        val set = VivaSetBuilder.build(electricity)
        assertEquals(6, set.size)
        assertEquals(3, set.map { it.type }.toSet().size)
        assertTrue(set.take(4).all { it.type == VivaItemType.MCQ })
        assertEquals(VivaItemType.LONG, set.last().type)
        assertEquals("mcq:4,short:1,long:1", VivaSetBuilder.typesOf(set))
    }

    @Test fun `no two items on one support sentence and asked items are skipped`() {
        val set = VivaSetBuilder.build(electricity, asked = setOf(1L, 2L))
        assertTrue(set.none { it.id == 1L || it.id == 2L })
        assertEquals(set.size, set.mapNotNull { it.supportChunk }.toSet().size)
    }

    @Test fun `denied and unspeakable items never ship (V-8)`() {
        assertFalse(VivaItem.usable(item(1, VivaItemType.MCQ, listOf("a", "b"), 0, uid = "keep413-q4")))
        assertFalse(VivaItem.usable(item(2, VivaItemType.MCQ, listOf("a", "b"), 0, uid = "keep404-q7")))
        assertFalse(VivaItem.usable(item(3, VivaItemType.MCQ, listOf("a", "b"), 0, flags = "figure")))
        assertTrue(VivaItem.usable(item(4, VivaItemType.MCQ, listOf("a", "b"), 0)))
    }

    @Test fun `exemplar citations read NCERT Exemplar and Q (V-6)`() {
        assertEquals("NCERT Exemplar · Q7", item(7, VivaItemType.MCQ).citation)
        assertTrue(item(8, VivaItemType.SHORT, source = "intext").citation.startsWith("NCERT Class 10 Science · Ch 11 · In-text Q8"))
    }
}
