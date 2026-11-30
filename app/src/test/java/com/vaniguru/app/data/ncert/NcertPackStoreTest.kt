package com.vaniguru.app.data.ncert

import com.vaniguru.app.data.ncert.MatchInfoBlob.Hits
import com.vaniguru.app.domain.KnowledgeStats
import com.vaniguru.app.util.RecordingVgLogger
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The store against a small in-memory stand-in for the pack that answers the store's own MATCH
 * expressions with real `pcnalx` blobs, so the whole path runs on the JVM: question → terms →
 * MATCH → candidates → BM25 → threshold → passages → log lines.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NcertPackStoreTest {

    /** One chunk of the fake pack: how often each quoted phrase occurs in its text and title. */
    private class Doc(
        val id: Long,
        val grade: Int,
        val subject: String,
        val text: Map<String, Int> = emptyMap(),
        val title: Map<String, Int> = emptyMap(),
        val chapter: Int = 1,
        val chapterTitle: String = "Chapter",
    )

    /**
     * @param rowsWithPhrase table-wide statistics per quoted phrase: rows with it in the text
     *   and rows with it in the chapter title.
     */
    private class FakePack(
        private val meta: Map<String, String> = HEALTHY_META,
        private val docs: List<Doc> = emptyList(),
        private val rowsWithPhrase: Map<String, Pair<Int, Int>> = emptyMap(),
    ) : PackDb {
        val statements = ArrayList<String>()
        val matches = ArrayList<String>()
        var closed = false
        var verifyFailure: Exception? = null
        var candidatesFailure: Throwable? = null
        var corruptBlobFor: Long? = null
        var missingChunk: Long? = null
        var probeOverride: ByteArray? = null

        private fun blob(doc: Doc, match: String): ByteArray {
            val phrases = match.split(" OR ").map { phrase ->
                val (textRows, titleRows) = rowsWithPhrase[phrase] ?: (0 to 0)
                MatchInfoBlob.phrase(
                    text = Hits(doc.text[phrase] ?: 0, textRows * 2, textRows),
                    title = Hits(doc.title[phrase] ?: 0, titleRows, titleRows),
                )
            }
            return MatchInfoBlob.of(TABLE_ROWS, listOf(150, 4, 1), listOf(150, 4, 1), *phrases.toTypedArray())
        }

        private fun matching(match: String): List<Doc> {
            val phrases = match.split(" OR ")
            return docs.filter { doc -> phrases.any { (doc.text[it] ?: 0) > 0 || (doc.title[it] ?: 0) > 0 } }
        }

        override fun meta(): Map<String, String> = meta

        override fun verify() {
            statements += "verify"
            verifyFailure?.let { throw it }
        }

        override fun probe(match: String): ByteArray? {
            statements += "probe"
            matches += match
            probeOverride?.let { return it }
            return matching(match).firstOrNull()?.let { blob(it, match) }
        }

        override fun candidates(query: CandidateQuery): List<CandidateRow> {
            statements += if ("UNION ALL" in query.sql || "GROUP BY" in query.sql) "candidates.weighted" else "candidates.all"
            candidatesFailure?.let { throw it }
            val match = query.args.first()
            return matching(match).map { doc ->
                val info = if (doc.id == corruptBlobFor) byteArrayOf(1, 2, 3) else blob(doc, match)
                CandidateRow(doc.id, doc.grade, doc.subject, info)
            }
        }

        override fun chunks(ids: List<Long>): List<ChunkRow> {
            statements += "chunks"
            // Ascending id, like SQLite would return them: the store must restore rank order.
            return docs.filter { it.id in ids && it.id != missingChunk }.sortedBy { it.id }.map { doc ->
                ChunkRow(doc.id, doc.grade, doc.subject, "Book ${doc.grade}", doc.chapter, doc.chapterTitle, "en", "text of ${doc.id}")
            }
        }

        override fun close() {
            closed = true
        }
    }

    private val logger = RecordingVgLogger()
    private val tempFiles = ArrayList<File>()
    private var openCount = 0
    private var now = 0L

    @After
    fun tearDown() {
        tempFiles.forEach { it.delete() }
    }

    private fun packFile(present: Boolean = true): File {
        val file = File.createTempFile("ncert_pack_test", ".db")
        tempFiles += file
        if (present) file.writeBytes(ByteArray(64) { 1 }) else file.delete()
        return file
    }

    private fun TestScope.store(file: File, opener: PackOpener): NcertPackStore = NcertPackStore(
        packFile = { file },
        logger = logger,
        opener = { opened ->
            openCount++
            opener.open(opened)
        },
        ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        clock = { now.also { now += 7 } },
    )

    private fun TestScope.store(pack: FakePack, file: File = packFile()): NcertPackStore = store(file) { pack }

    private fun storeLines(): List<String> = logger.lines.filter { "/NcertPackStore: " in it }

    // ---- the sound pack -------------------------------------------------------------------

    private val sound = "\"sound*\""
    private val speed = "\"speed*\""
    private val speedOfSound = "\"speed* of sound*\""

    private fun soundPack() = FakePack(
        docs = listOf(
            // Class 9 Science, chapter "Sound": both terms, the phrase, and a title hit.
            Doc(11, 9, "Science", text = mapOf(sound to 3, speed to 2, speedOfSound to 1), title = mapOf(sound to 1), chapter = 11, chapterTitle = "Sound"),
            // Class 8 Science: both terms twice, never as the phrase.
            Doc(12, 8, "Science", text = mapOf(sound to 2, speed to 2), chapter = 10, chapterTitle = "Sound"),
            // An English reader that says "sound" once.
            Doc(13, 9, "English", text = mapOf(sound to 1), chapter = 3, chapterTitle = "The Sound of Music"),
            // Class 12 Physics: as firm as class 9, but neither the class nor a title hit.
            Doc(14, 12, "Physics", text = mapOf(sound to 3, speed to 3, speedOfSound to 1), chapter = 14, chapterTitle = "Waves"),
            // Unrelated chunks that match other questions.
            Doc(21, 7, "Mathematics", text = mapOf("\"pizza*\"" to 1), chapter = 2, chapterTitle = "Fractions"),
            Doc(22, 10, "Science", text = mapOf("\"photosynthesis*\"" to 4), chapter = 5, chapterTitle = "Life Processes"),
        ),
        rowsWithPhrase = mapOf(
            sound to (1500 to 120), speed to (1200 to 0), speedOfSound to (150 to 0),
            "\"pizza*\"" to (6 to 0), "\"photosynthesis*\"" to (300 to 0),
        ),
    )

    @Test
    fun `a question about the speed of sound returns sound passages best first`() = runTest {
        val pack = soundPack()
        val store = store(pack)

        val passages = store.search("class 9 science sound ki speed kya hoti hai")

        assertEquals(listOf("text of 11", "text of 14", "text of 12"), passages.map { it.text })
        val best = passages.first()
        assertEquals(9, best.grade)
        assertEquals("Science", best.subject)
        assertEquals("Book 9", best.book)
        assertEquals(11, best.chapter)
        assertEquals("Sound", best.chapterTitle)
        assertEquals("en", best.language)
        assertEquals("NCERT Class 9 Science · Ch 11 Sound", best.citation)
        assertTrue(passages[0].score > passages[1].score && passages[1].score > passages[2].score)

        assertEquals(listOf("\"sound*\" OR \"speed*\" OR \"speed* of sound*\""), pack.matches)
        assertEquals(listOf("verify", "probe", "candidates.weighted", "chunks"), pack.statements)
    }

    @Test
    fun `search logs terms grade hits and time`() = runTest {
        val store = store(soundPack())
        store.search("class 9 science sound ki speed kya hoti hai")
        assertEquals(
            listOf(
                "D/NcertPackStore: pack.ready chunks=100000 books=140 chapters=1300",
                "D/NcertPackStore: search terms=\"sound speed\" grade=9 hits=3 ms=7",
            ),
            storeLines(),
        )
    }

    @Test
    fun `the grade argument wins over the class in the question and reorders results`() = runTest {
        val store = store(soundPack())
        val passages = store.search("class 9 science sound ki speed", gradeHint = 12)
        assertEquals("text of 14", passages.first().text)
        assertTrue(storeLines().last().contains("grade=12 "))

        store.search("sound ki speed", gradeHint = 99)
        assertTrue(storeLines().last().contains("grade=none "))
    }

    @Test
    fun `limit is respected`() = runTest {
        val store = store(soundPack())
        assertEquals(listOf("text of 11"), store.search("class 9 science sound ki speed", limit = 1).map { it.text })
        assertEquals(2, store.search("class 9 science sound ki speed", limit = 2).size)
        assertTrue(store.search("class 9 science sound ki speed", limit = 0).isEmpty())
    }

    @Test
    fun `live questions and small talk never reach the pack`() = runTest {
        val pack = soundPack()
        val store = store(pack)

        assertTrue(store.search("aaj ka cricket score kya hai").isEmpty())
        assertTrue(store.search("tum kaise ho").isEmpty())
        assertTrue(store.search("tumhara naam kya hai").isEmpty())

        assertEquals(listOf("verify"), pack.statements)
        assertEquals(
            listOf(
                "D/NcertPackStore: search terms=\"cricket score\" grade=none hits=0 ms=7",
                "D/NcertPackStore: search terms=\"\" grade=none hits=0 ms=7",
                "D/NcertPackStore: search terms=\"\" grade=none hits=0 ms=7",
            ),
            storeLines().drop(1),
        )
    }

    @Test
    fun `a word that merely occurs somewhere is not handed over as a passage`() = runTest {
        val pack = soundPack()
        val store = store(pack)
        // "pizza" is mentioned once in a fractions chapter.
        assertTrue(store.search("pizza kaise banate hain").isEmpty())
        assertEquals(listOf("verify", "probe", "candidates.all"), pack.statements)
        assertTrue(storeLines().last().contains("terms=\"pizza\" grade=none hits=0"))
        // Four mentions are a passage about it.
        assertEquals(listOf("text of 22"), store.search("prakash sanshleshan kya hota hai").map { it.text })
    }

    @Test
    fun `terms the pack does not contain give no hits and no further statements`() = runTest {
        val pack = soundPack()
        val store = store(pack)
        assertTrue(store.search("xylophone zeppelin").isEmpty())
        assertEquals(listOf("verify", "probe"), pack.statements)
    }

    @Test
    fun `blank questions are answered without opening the pack`() = runTest {
        val store = store(soundPack())
        assertTrue(store.search("").isEmpty())
        assertTrue(store.search("   ").isEmpty())
        assertEquals(0, openCount)
        assertTrue(storeLines().isEmpty())
    }

    @Test
    fun `a malformed matchinfo row or a missing chunk is skipped`() = runTest {
        val pack = soundPack().apply {
            corruptBlobFor = 11
            missingChunk = 14
        }
        val store = store(pack)
        assertEquals(listOf("text of 12"), store.search("class 9 science sound ki speed").map { it.text })
    }

    @Test
    fun `matchinfo that does not fit the expression is reported and nothing is scored`() = runTest {
        // One phrase where the expression has three.
        val pack = soundPack().apply {
            probeOverride = MatchInfoBlob.of(TABLE_ROWS, listOf(150, 4, 1), listOf(150, 4, 1), MatchInfoBlob.phrase(text = Hits(3, 9, 3)))
        }
        val store = store(pack)
        assertTrue(store.search("sound ki speed").isEmpty())
        assertEquals(listOf("verify", "probe"), pack.statements)
        assertTrue(storeLines().any { it == "W/NcertPackStore: search.failed matchinfo bytes=72 phrases=1 expected=3" })
        assertTrue(store.stats().available)
    }

    // ---- opening --------------------------------------------------------------------------

    @Test
    fun `a healthy pack reports its statistics and is opened once`() = runTest {
        val store = store(soundPack())
        val expected = KnowledgeStats(available = true, books = 140, chapters = 1300, chunks = 100000)
        assertEquals(expected, store.stats())
        assertEquals(expected, store.stats())
        store.search("sound ki speed")
        assertEquals(1, openCount)
        assertEquals("D/NcertPackStore: pack.ready chunks=100000 books=140 chapters=1300", storeLines().first())
        assertEquals(1, storeLines().count { "pack.ready" in it })
    }

    @Test
    fun `concurrent first calls open the pack once`() = runTest {
        val file = packFile()
        val store = NcertPackStore({ file }, logger, { openCount++; soundPack() }, StandardTestDispatcher(testScheduler), { 0L })
        val results = (1..8).map { async { store.stats() } }.awaitAll()
        assertTrue(results.all { it.available })
        assertEquals(1, openCount)
    }

    @Test
    fun `a missing file means unavailable with one log line and no crash`() = runTest {
        val store = store(soundPack(), packFile(present = false))
        assertEquals(KnowledgeStats(available = false), store.stats())
        assertTrue(store.search("sound ki speed").isEmpty())
        assertFalse(store.stats().available)
        assertEquals(0, openCount)
        assertEquals(listOf("D/NcertPackStore: pack.absent"), storeLines())
    }

    @Test
    fun `an empty file counts as missing`() = runTest {
        val file = packFile().also { it.writeBytes(ByteArray(0)) }
        val store = store(soundPack(), file)
        assertFalse(store.stats().available)
        assertEquals(0, openCount)
        assertEquals(listOf("D/NcertPackStore: pack.absent"), storeLines())
    }

    @Test
    fun `a file path that cannot be resolved means unavailable`() = runTest {
        val store = NcertPackStore({ throw IllegalStateException("no files dir") }, logger, { soundPack() }, UnconfinedTestDispatcher(testScheduler), { 0L })
        assertFalse(store.stats().available)
        assertTrue(store.search("sound").isEmpty())
        assertEquals(listOf("D/NcertPackStore: pack.absent"), storeLines())
    }

    @Test
    fun `a pack pushed while the app runs is picked up by the next call`() = runTest {
        val file = packFile(present = false)
        val store = store(soundPack(), file)
        assertFalse(store.stats().available)

        file.writeBytes(ByteArray(64) { 1 })

        assertTrue(store.stats().available)
        assertEquals(3, store.search("sound ki speed").size)
        assertEquals(1, openCount)
    }

    @Test
    fun `a wrong schema version means unavailable and the file is released`() = runTest {
        val pack = FakePack(meta = HEALTHY_META + ("schema_version" to "2"))
        val store = store(pack)
        assertEquals(KnowledgeStats(available = false), store.stats())
        assertTrue(store.search("sound ki speed").isEmpty())
        assertTrue(pack.closed)
        assertEquals(listOf("W/NcertPackStore: pack.failed schema_version=2"), storeLines())
        // Not retried on every call while the file is unchanged.
        assertEquals(1, openCount)
    }

    @Test
    fun `a pack without a schema version is refused`() = runTest {
        val pack = FakePack(meta = mapOf("chunks" to "5"))
        val store = store(pack)
        assertFalse(store.stats().available)
        assertEquals(listOf("W/NcertPackStore: pack.failed schema_version=missing"), storeLines())
    }

    @Test
    fun `a corrupt file means unavailable with the reason logged`() = runTest {
        val store = store(packFile()) { throw IllegalStateException("file is not a database (code 26)\nstack...") }
        assertEquals(KnowledgeStats(available = false), store.stats())
        assertTrue(store.search("sound ki speed").isEmpty())
        assertEquals(
            listOf("W/NcertPackStore: pack.failed IllegalStateException: file is not a database (code 26)"),
            storeLines(),
        )
        assertEquals(1, openCount)
    }

    @Test
    fun `a file without the contract tables means unavailable`() = runTest {
        val pack = soundPack().apply { verifyFailure = RuntimeException("no such table: chunks_fts") }
        val store = store(pack)
        assertFalse(store.stats().available)
        assertTrue(pack.closed)
        assertEquals(listOf("W/NcertPackStore: pack.failed RuntimeException: no such table: chunks_fts"), storeLines())
    }

    @Test
    fun `a failed pack is tried again once the file changes`() = runTest {
        val file = packFile()
        var healthy = false
        val store = store(file) { if (healthy) soundPack() else throw RuntimeException("database disk image is malformed") }
        assertFalse(store.stats().available)
        assertFalse(store.stats().available)
        assertEquals(1, openCount)

        healthy = true
        file.writeBytes(ByteArray(128) { 2 })

        assertTrue(store.stats().available)
        assertEquals(2, openCount)
        assertEquals(3, store.search("sound ki speed").size)
    }

    @Test
    fun `missing or odd statistics in meta become zero`() = runTest {
        val pack = FakePack(meta = mapOf("schema_version" to "1", "chunks" to "many", "books" to "-3"))
        val store = store(pack)
        assertEquals(KnowledgeStats(available = true, books = 0, chapters = 0, chunks = 0), store.stats())
    }

    // ---- failures while searching ---------------------------------------------------------

    @Test
    fun `an error in one search leaves a healthy pack in place`() = runTest {
        val pack = soundPack().apply { candidatesFailure = RuntimeException("malformed MATCH expression") }
        val store = store(pack)

        assertTrue(store.search("sound ki speed").isEmpty())
        assertEquals("W/NcertPackStore: search.failed RuntimeException: malformed MATCH expression", storeLines().last())
        assertTrue(store.stats().available)
        assertFalse(pack.closed)

        pack.candidatesFailure = null
        assertEquals(3, store.search("sound ki speed").size)
        assertEquals(1, openCount)
    }

    @Test
    fun `an error from a pack that no longer answers gives it up`() = runTest {
        val pack = soundPack()
        val store = store(pack)
        assertTrue(store.stats().available)

        pack.candidatesFailure = RuntimeException("database disk image is malformed")
        pack.verifyFailure = RuntimeException("database disk image is malformed")

        assertTrue(store.search("sound ki speed").isEmpty())
        assertEquals("W/NcertPackStore: pack.failed RuntimeException: database disk image is malformed", storeLines().last())
        assertTrue(pack.closed)
        assertEquals(KnowledgeStats(available = false), store.stats())
        assertTrue(store.search("sound ki speed").isEmpty())
        assertEquals(1, openCount)
    }

    @Test
    fun `cancellation is rethrown and leaves the store usable`() = runTest {
        val pack = soundPack().apply { candidatesFailure = CancellationException("turn cancelled") }
        val store = store(pack)
        try {
            store.search("sound ki speed")
            fail("CancellationException was swallowed")
        } catch (expected: CancellationException) {
            assertEquals("turn cancelled", expected.message)
        }
        assertFalse(storeLines().any { "failed" in it })

        pack.candidatesFailure = null
        assertTrue(store.stats().available)
        assertEquals(3, store.search("sound ki speed").size)
    }

    @Test
    fun `close releases the file and the next call opens it again`() = runTest {
        val pack = soundPack()
        val store = store(pack)
        assertTrue(store.stats().available)
        store.close()
        assertTrue(pack.closed)
        assertTrue(store.stats().available)
        assertEquals(2, openCount)
    }

    private companion object {
        const val TABLE_ROWS = 100_000
        val HEALTHY_META = mapOf(
            "schema_version" to "1", "built_at" to "2026-11-26", "books" to "140", "chapters" to "1300",
            "chunks" to "100000", "avg_chunk_tokens" to "150",
        )
    }
}
