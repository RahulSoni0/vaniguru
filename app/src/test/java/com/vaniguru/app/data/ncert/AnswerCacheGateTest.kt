package com.vaniguru.app.data.ncert

import com.vaniguru.app.domain.AnswerCacheMatcher
import com.vaniguru.app.domain.CachedAnswer
import com.vaniguru.app.domain.Passage
import com.vaniguru.app.util.MiniJson
import java.io.File
import java.sql.DriverManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * PM ruling V-4, the A5 keep gate: 0 wrong matches on 50 paraphrases and 20 near misses of the
 * real pack's `answer_cache`. A paraphrase may miss (that only costs speed); it must never hit a
 * different question. A near miss must never hit. The chapter guard is given its worst case: the
 * retrieval "agrees" with the chapter of the closest cached question.
 */
class AnswerCacheGateTest {

    private val packFile = File(System.getProperty("user.home"), "vaniguru-models/ncert/ncert_pack.db")

    /** Paraphrase → the cache id it means. */
    private val paraphrases = listOf(
        "Why do the stars twinkle" to 113L,
        "why stars twinkle at night" to 113L,
        "Explain why stars twinkle" to 113L,
        "What is the power of accommodation of the eye" to 108L,
        "power of accommodation of eye kya hai" to 108L,
        "define power of accommodation of the eye" to 108L,
        "On what factors does resistance of a conductor depend" to 116L,
        "factors on which the resistance of a conductor depends" to 116L,
        "resistance of a conductor depends on what factors" to 116L,
        "Why are coils of electric toasters and irons made of alloy rather than pure metal" to 119L,
        "why are the coils of toasters and electric irons made of an alloy and not a pure metal" to 119L,
        "Why does the cord of an electric heater not glow but the heating element glows" to 121L,
        "What determines the rate at which energy is delivered by current" to 122L,
        "How is a voltmeter connected in a circuit to measure potential difference between two points" to 123L,
        "Should the resistance of an ammeter be high or low? Give the reason" to 124L,
        "How does a fuse wire protect electrical appliances" to 125L,
        "how do fuse wires protect our electrical appliances" to 125L,
        "Why is parallel arrangement used in domestic wiring" to 126L,
        "why parallel arrangement is used in the domestic wiring" to 126L,
        "What is angle of incidence" to 610L,
        "define angle of incidence" to 610L,
        "angle of incidence kise kehte hain" to 610L,
        "What are buntings" to 288L,
        "What is a soil suspension" to 500L,
        "What is cyclonic circulation" to 1289L,
        "define cyclonic circulation" to 1289L,
        "What is a solute" to 525L,
        "What is a live wire" to 854L,
        "live wire kya hota hai" to 854L,
        "What is inversion of configuration" to 1741L,
        "What are polyatomic ions" to 720L,
        "define polyatomic ions" to 720L,
        "What are contact forces" to 507L,
        "contact force kya hai" to 507L,
        "What are nucleotides" to 963L,
        "What are polyploids" to 1054L,
        "What is stroke volume" to 992L,
        "What is the angle of depression" to 793L,
        "angle of depression kya hai" to 793L,
        "What are soft ferromagnetic materials" to 1934L,
        "What are exotic species" to 1316L,
        "What is menarche" to 593L,
        "What is anatomy" to 465L,
        "What is a major segment" to 796L,
        "What is a thermocycler" to 1644L,
        "What is a nucleoside" to 1033L,
        "What is a half wave rectifier" to 1968L,
        "Why does the rate of a reaction increase with a rise in temperature" to 177L,
        "Why are sulphide ores converted to oxides before reduction" to 190L,
        "Why do all gametes formed in human females have an X chromosome" to 103L,
    )

    /** Questions that share words with a cached one but ask something else. */
    private val nearMisses = listOf(
        "What is angle of elevation",
        "What is angle of refraction",
        "What is the unit of resistance of a conductor",
        "Why do planets shine at night",
        "What is the power of the eye lens",
        "What is the colour of the neutral wire",
        "What is earth wire",
        "What are non contact forces",
        "What is a solvent",
        "What is minor segment",
        "What is a full wave rectifier",
        "What are hard ferromagnetic materials",
        "What are endemic species",
        "What is soil erosion",
        "What is anticyclonic circulation",
        "What is the resistance of an ideal voltmeter",
        "Why is series arrangement not used in domestic wiring",
        "How does a circuit breaker protect appliances",
        "What determines the colour of a star",
        "What are nucleic acids",
    )

    private fun rows(): List<CachedAnswer> {
        assumeTrue("real pack not on this machine", packFile.isFile)
        val out = ArrayList<CachedAnswer>()
        DriverManager.getConnection("jdbc:sqlite:file:${packFile.absolutePath}?mode=ro").use { c ->
            c.createStatement().use { st ->
                st.executeQuery(PackTables.ANSWER_CACHE).use { rs ->
                    val meta = rs.metaData
                    while (rs.next()) {
                        val row = (1..meta.columnCount).associate { i ->
                            meta.getColumnLabel(i) to when (val v = rs.getObject(i)) {
                                is Int -> v.toLong()
                                is Long -> v
                                null -> null
                                else -> v.toString()
                            }
                        }
                        PackTables.cachedAnswer(row)?.let(out::add)
                    }
                }
            }
        }
        return out
    }

    private fun passageOf(row: CachedAnswer) =
        Passage("text", row.grade, row.subject, row.book, row.chapter, row.chapterTitle, row.language, 1.0)

    @Test
    fun `the cache key matches the Mac build's question_key`() {
        val all = rows()
        val mismatched = all.filter { it.language == "en" }.filter { row ->
            AnswerCacheMatcher.keyOf(row.question) != row.questionKey.split(' ').filter { it.isNotEmpty() }.toSet()
        }
        // The device key also drops spoken fillers ("kya", "please"), so a few rows may differ.
        assertTrue("${mismatched.size} of ${all.size} differ, e.g. ${mismatched.take(3).map { it.question }}", mismatched.size * 50 <= all.size)
    }

    @Test
    fun `0 wrong matches on 50 paraphrases and 20 near misses (V-4)`() {
        val all = rows().filter { it.language == "en" }
        val byId = all.associateBy { it.id }
        assertEquals(50, paraphrases.size)
        assertEquals(20, nearMisses.size)
        var hits = 0
        val wrong = ArrayList<String>()
        for ((question, id) in paraphrases) {
            val target = byId.getValue(id)
            val match = AnswerCacheMatcher.match(question, all, passageOf(target))
            if (match != null) {
                if (match.answer.id == id || match.answer.question.equals(target.question, ignoreCase = true)) hits++
                else wrong += "$question -> ${match.answer.question}"
            }
        }
        for (question in nearMisses) {
            // Worst case for the guard: retrieval lands on the chapter of the closest cached question.
            val key = AnswerCacheMatcher.keyOf(question)
            val closest = all.maxByOrNull { row -> row.questionKey.split(' ').count { it in key } } ?: continue
            val match = AnswerCacheMatcher.match(question, all, passageOf(closest))
            if (match != null) wrong += "near miss: $question -> ${match.answer.question}"
        }
        println("answer_cache gate: paraphrase hits $hits/50, wrong ${wrong.size}")
        File("build/answer-cache-gate.txt").writeText("hits=$hits/50 wrong=${wrong.size}\n${wrong.joinToString("\n")}\n")
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }
}
