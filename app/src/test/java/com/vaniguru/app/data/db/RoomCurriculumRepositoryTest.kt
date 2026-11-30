package com.vaniguru.app.data.db

import com.vaniguru.app.domain.Topic
import com.vaniguru.app.util.RecordingVgLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Exercises the repository against an in-memory [TopicDao], so it runs on the plain JVM.
 * The fake rejects any MATCH term real FTS4 could misparse, which makes "never throws on
 * hostile input" a meaningful assertion here.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RoomCurriculumRepositoryTest {

    private class FakeTopicDao : TopicDao() {
        val rows = mutableListOf<TopicEntity>()
        var replaceCalls = 0
        var searchCalls = 0
        var failWith: Exception? = null
        var failSearchOnly = false

        private val safeTerm = Regex("[\\p{L}\\p{M}\\p{N}]+\\*?")

        private fun failIfBroken() {
            if (!failSearchOnly) failWith?.let { throw it }
        }

        override suspend fun getAll(): List<TopicEntity> {
            failIfBroken()
            return rows.sortedBy { it.rowId }
        }

        override suspend fun getById(id: String): TopicEntity? {
            failIfBroken()
            return rows.firstOrNull { it.id == id }
        }

        override suspend fun random(): TopicEntity? {
            failIfBroken()
            return rows.randomOrNull()
        }

        override suspend fun titles(): List<String> {
            failIfBroken()
            return rows.sortedBy { it.rowId }.map { it.title }
        }

        override suspend fun searchIds(matchTerm: String): List<String> {
            searchCalls++
            failWith?.let { throw it }
            check(safeTerm.matches(matchTerm)) { "fts4: syntax error near \"$matchTerm\"" }
            val stored = rows.sortedBy { it.rowId }.map { it.toDomain() }
            return InMemoryTopicSearch.matchIds(stored, matchTerm)
        }

        override suspend fun insertAll(topics: List<TopicEntity>) {
            failIfBroken()
            check(topics.none { new -> rows.any { it.rowId == new.rowId || it.id == new.id } }) {
                "UNIQUE constraint failed"
            }
            rows.addAll(topics)
        }

        override suspend fun deleteAll() {
            failIfBroken()
            rows.clear()
        }

        override suspend fun replaceAll(topics: List<TopicEntity>) {
            replaceCalls++
            super.replaceAll(topics)
        }
    }

    private val dao = FakeTopicDao()
    private val logger = RecordingVgLogger()

    private fun TestScope.repository(): RoomCurriculumRepository =
        RoomCurriculumRepository(dao, StandardTestDispatcher(testScheduler), logger)

    private fun warnings(): List<String> = logger.lines.filter { it.startsWith("W/") }

    // ---- seeding ----

    @Test
    fun `awaitSeeded writes the 12 topics once`() = runTest {
        val repo = repository()
        repo.awaitSeeded()
        repo.awaitSeeded()

        assertEquals(NcertSeedData.topicIds, dao.rows.sortedBy { it.rowId }.map { it.id })
        assertEquals((1..12).toList(), dao.rows.map { it.rowId }.sorted())
        assertEquals(1, dao.replaceCalls)
        assertTrue(logger.lines.any { it.contains("seed.ok topics=12 written=true") })
        assertTrue(warnings().isEmpty())
    }

    @Test
    fun `a second launch finds the pack current and does not rewrite it`() = runTest {
        repository().awaitSeeded()
        repository().awaitSeeded()

        assertEquals(1, dao.replaceCalls)
        assertTrue(logger.lines.any { it.contains("written=false") })
    }

    @Test
    fun `a stale or partial pack is replaced`() = runTest {
        val stale = TopicEntity.fromDomain(NcertSeedData.topics.first(), rowId = 1)
            .copy(hinglishExplanation = "purana text")
        dao.rows.add(stale)
        dao.rows.add(TopicEntity.fromDomain(NcertSeedData.topics.last(), rowId = 7))

        val repo = repository()
        repo.awaitSeeded()

        assertEquals(12, dao.rows.size)
        assertEquals(NcertSeedData.topics.first(), repo.getTopic("ohms_law"))
    }

    @Test
    fun `concurrent callers seed exactly once`() = runTest {
        val repo = repository()
        repeat(20) { launch { repo.awaitSeeded() } }
        launch { assertNotNull(repo.findTopic("Ohm's law")) }
        advanceUntilIdle()

        assertEquals(1, dao.replaceCalls)
        assertEquals(12, dao.rows.size)
    }

    @Test
    fun `lookups seed on demand so the very first call already works`() = runTest {
        val repo = repository()

        assertEquals("ohms_law", repo.findTopic("Class 9 Science, Ohm's law samjhao.")?.id)
        assertEquals(12, dao.rows.size)
    }

    // ---- reads ----

    @Test
    fun `getTopic returns the full curated topic or null`() = runTest {
        val repo = repository()
        for (topic in NcertSeedData.topics) {
            assertEquals(topic, repo.getTopic(topic.id))
        }
        assertNull(repo.getTopic("organic_chemistry"))
        assertNull(repo.getTopic(""))
    }

    @Test
    fun `allTitles lists the 12 titles in pack order`() = runTest {
        assertEquals(NcertSeedData.topics.map { it.title }, repository().allTitles())
    }

    @Test
    fun `randomTopic always returns a topic of the pack`() = runTest {
        val repo = repository()
        val seen = (1..200).map { repo.randomTopic() }.toSet()
        assertTrue(seen.all { it in NcertSeedData.topics })
        assertTrue("random should not be stuck on one topic", seen.size > 1)
    }

    // ---- findTopic resolution order ----

    @Test
    fun `alias resolution wins and needs no FTS query`() = runTest {
        val repo = repository()

        assertEquals("ohms_law", repo.findTopic("ohms lo")?.id)
        assertEquals("photosynthesis", repo.findTopic("Photosynthesis ko gaon ke example se kaise samjhau?")?.id)
        assertEquals("trigonometry", repo.findTopic("trikonmiti samjhao")?.id)
        assertEquals("pythagoras_theorem", repo.findTopic("paithagoras")?.id)
        assertEquals(0, dao.searchCalls)
    }

    @Test
    fun `exact ids resolve in any casing`() = runTest {
        val repo = repository()
        for (id in NcertSeedData.topicIds) {
            assertEquals(id, repo.findTopic(id)?.id)
            assertEquals(id, repo.findTopic("  ${id.uppercase()}  ")?.id)
        }
    }

    @Test
    fun `an id without any alias still resolves through the exact-id step`() = runTest {
        val extra = NcertSeedData.topics.first().copy(id = "zzz_extra", title = "Zzz", keywords = "qqqq")
        val repo = RoomCurriculumRepository(
            dao,
            StandardTestDispatcher(testScheduler),
            logger,
            NcertSeedData.topics + extra,
        )

        assertEquals("zzz_extra", repo.findTopic("zzz_extra")?.id)
        assertEquals("zzz_extra", repo.findTopic("Zzz Extra")?.id)
        assertEquals(0, dao.searchCalls)
    }

    @Test
    fun `FTS finds topics by keyword when no alias matches`() = runTest {
        val repo = repository()
        val cases = mapOf(
            "Voltage aur resistance ka rishta batao" to "ohms_law",
            "bijli ka circuit" to "ohms_law",
            "Chlorophyll kya hota hai?" to "photosynthesis",
            "samkon tribhuj ka hypotenuse" to "pythagoras_theorem",
            "numerator aur denominator" to "fractions_decimals",
            "antacid kaise kaam karta hai" to "acids_bases_salts",
            "force aur acceleration" to "newtons_laws",
            "variable wala samikaran" to "linear_equations",
            "theta ka tangent" to "trigonometry",
            "concave mirror samjhao" to "light_reflection_refraction",
            "liver aur stomach ka kaam" to "digestive_system",
            "discriminant kya hota hai" to "quadratic_equations",
            "cytoplasm aur vacuole" to "cell_structure",
        )
        for ((query, expected) in cases) {
            assertEquals(query, expected, repo.findTopic(query)?.id)
        }
        assertTrue(dao.searchCalls > 0)
    }

    @Test
    fun `FTS ranks by matched terms and breaks ties by pack order`() = runTest {
        val repo = repository()

        // "equation" is shared; the extra term decides.
        assertEquals("quadratic_equations", repo.findTopic("equation ke mool")?.id)
        assertEquals("linear_equations", repo.findTopic("variable wali equation")?.id)
        // A bare shared word goes to the earlier topic.
        assertEquals("linear_equations", repo.findTopic("equation")?.id)
        assertEquals("ohms_law", repo.findTopic("niyam")?.id)
    }

    @Test
    fun `smoke-test utterances resolve the way the demo needs`() = runTest {
        val repo = repository()

        assertEquals("ohms_law", repo.findTopic("Class 9 Science, Ohm's law samjhao.")?.id)
        assertEquals("photosynthesis", repo.findTopic("Photosynthesis ko gaon ke example se kaise samjhau?")?.id)
        val mustNotResolve = listOf(
            "Kam hoga",
            "Mera jawab number 1",
            "Mera jawab number 2",
            "Mera jawab number 3",
            "Aaj ka cricket score kya hai?",
            "Yeh formula samjhao",
            "Chapter 4 ka viva lo",
            "Viva quiz",
            "Solar system samjhao",
            "Atom ka structure batao",
        )
        for (text in mustNotResolve) {
            assertNull(text, repo.findTopic(text))
        }
    }

    @Test
    fun `an expected answer never resolves to a different topic`() = runTest {
        val repo = repository()
        for (topic in NcertSeedData.topics) {
            val answers = topic.socraticExpectedKeywords + topic.vivaQuestions.flatMap { it.expectedKeywords }
            for (answer in answers) {
                val resolved = repo.findTopic(answer)?.id
                assertTrue(
                    "answer \"$answer\" of ${topic.id} resolves to $resolved",
                    resolved == null || resolved == topic.id,
                )
            }
        }
    }

    @Test
    fun `the Ohm's Law check-in answers resolve to no topic at all`() = runTest {
        val repo = repository()
        val ohm: Topic = NcertSeedData.topics.first()
        for (answer in ohm.socraticExpectedKeywords + listOf("kam ho jayega", "aadha ho jayega", "badhega")) {
            assertNull(answer, repo.findTopic(answer))
        }
    }

    // ---- hostile input ----

    @Test
    fun `quotes apostrophes hyphens operators and empty strings never throw`() = runTest {
        val repo = repository()
        val hostile = listOf(
            "",
            "   ",
            "\"",
            "'",
            "\"\"",
            "-",
            "--",
            "*",
            "***",
            "((((",
            "AND OR NOT NEAR",
            "\"unterminated phrase",
            "voltage NEAR/2 current",
            "title:ohm",
            "' OR '1'='1",
            "voltage; DROP TABLE topics;--",
            "🙂🙂🙂",
            "a\"b'c-d*e:f(g)h",
            "\\",
            "voltage\u0000current",
        )
        for (input in hostile) {
            repo.findTopic(input) // must not throw
        }

        assertEquals("ohms_law", repo.findTopic("\"voltage\" -current*")?.id)
        assertEquals("ohms_law", repo.findTopic("voltage OR resistance")?.id)
        assertEquals("ohms_law", repo.findTopic("(voltage AND current) NOT")?.id)
        assertEquals("newtons_laws", repo.findTopic("force-acceleration")?.id)
        assertTrue("no query may have fallen back to memory: ${warnings()}", warnings().isEmpty())
        assertEquals(12, dao.rows.size)
    }

    // ---- failure handling ----

    @Test
    fun `when Room cannot be opened the built-in pack answers from memory`() = runTest {
        dao.failWith = IllegalStateException("disk I/O error")
        val repo = repository()

        repo.awaitSeeded() // must not throw
        assertEquals("ohms_law", repo.findTopic("Ohm's law samjhao")?.id)
        assertEquals("quadratic_equations", repo.findTopic("discriminant kya hota hai")?.id)
        assertNull(repo.findTopic("Aaj ka cricket score kya hai?"))
        assertEquals(NcertSeedData.topics[1], repo.getTopic("photosynthesis"))
        assertNull(repo.getTopic("nope"))
        assertTrue(repo.randomTopic() in NcertSeedData.topics)
        assertEquals(12, repo.allTitles().size)

        assertEquals("the failure is logged once, at seeding", 1, warnings().size)
        assertTrue(warnings().single().contains("seed.failed"))
    }

    @Test
    fun `a read failure after seeding falls back to memory for that call`() = runTest {
        val repo = repository()
        repo.awaitSeeded()
        dao.failWith = IllegalStateException("database is locked")

        assertEquals(NcertSeedData.topics.first(), repo.getTopic("ohms_law"))
        assertEquals("cell_structure", repo.findTopic("cytoplasm aur vacuole")?.id)
        assertEquals(12, repo.allTitles().size)
        assertTrue(repo.randomTopic() in NcertSeedData.topics)
        assertTrue(warnings().all { it.contains("read.failed") })
        assertFalse(warnings().isEmpty())

        dao.failWith = null
        assertEquals("the database is used again once it recovers", "ohms_law", repo.findTopic("voltage")?.id)
    }

    @Test
    fun `an FTS failure alone still resolves the topic from memory`() = runTest {
        val repo = repository()
        repo.awaitSeeded()
        dao.failSearchOnly = true
        dao.failWith = IllegalStateException("no such module: fts4")

        assertEquals("light_reflection_refraction", repo.findTopic("convex lens")?.id)
        assertNull(repo.findTopic("cricket"))
    }

    @Test
    fun `cancellation is rethrown and seeding is retried on the next call`() = runTest {
        dao.failWith = CancellationException("scope cancelled")
        val repo = repository()

        val thrown = runCatching { repo.awaitSeeded() }.exceptionOrNull()
        assertTrue("expected CancellationException but was $thrown", thrown is CancellationException)
        assertTrue(dao.rows.isEmpty())
        assertTrue(warnings().isEmpty())

        dao.failWith = null
        repo.awaitSeeded()
        assertEquals(12, dao.rows.size)
    }

    @Test
    fun `cancellation during a read is rethrown, not swallowed by the fallback`() = runTest {
        val repo = repository()
        repo.awaitSeeded()
        dao.failWith = CancellationException("turn cancelled")

        val thrown = runCatching { repo.findTopic("voltage") }.exceptionOrNull()
        assertTrue("expected CancellationException but was $thrown", thrown is CancellationException)
        assertTrue(warnings().isEmpty())
    }
}
