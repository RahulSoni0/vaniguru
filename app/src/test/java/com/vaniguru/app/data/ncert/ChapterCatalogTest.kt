package com.vaniguru.app.data.ncert

import com.vaniguru.app.domain.ChapterRef
import com.vaniguru.app.util.RecordingVgLogger
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The chapter list of the viva intake (docs/REVAMP_SPEC.md §00.4.4), read from a small pack built
 * with the real schema through a JDBC-backed [PackDb]: one GROUP BY, cached; chapter text by id
 * range; rows inside the range from another chapter left out.
 */
class ChapterCatalogTest {

    private val file: File = File.createTempFile("vg-chapters", ".db").also { it.delete() }
    private val logger = RecordingVgLogger()

    @After
    fun tearDown() {
        file.delete()
    }

    private fun build(rows: List<Row>) {
        DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").use { c ->
            c.createStatement().use { st ->
                st.executeUpdate("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT NOT NULL)")
                st.executeUpdate("INSERT INTO meta VALUES ('schema_version','1'),('chunks','${rows.size}')")
                st.executeUpdate(
                    "CREATE TABLE chunks(id INTEGER PRIMARY KEY, grade INTEGER NOT NULL, subject TEXT NOT NULL, " +
                        "book TEXT NOT NULL, code TEXT NOT NULL, chapter INTEGER NOT NULL, chapter_title TEXT NOT NULL, " +
                        "language TEXT NOT NULL, text TEXT NOT NULL)",
                )
                st.executeUpdate(
                    "CREATE VIRTUAL TABLE chunks_fts USING fts4(content=\"chunks\", text, chapter_title, subject, tokenize=unicode61)",
                )
            }
            c.prepareStatement("INSERT INTO chunks VALUES (?,?,?,?,?,?,?,?,?)").use { ps ->
                for (r in rows) {
                    ps.setLong(1, r.id); ps.setInt(2, r.grade); ps.setString(3, r.subject); ps.setString(4, r.book)
                    ps.setString(5, "x"); ps.setInt(6, r.chapter); ps.setString(7, r.title); ps.setString(8, "en")
                    ps.setString(9, "Text of chunk ${r.id} about ${r.title}.")
                    ps.executeUpdate()
                }
            }
            c.createStatement().use { it.executeUpdate("INSERT INTO chunks_fts(chunks_fts) VALUES('rebuild')") }
        }
    }

    private class Row(val id: Long, val grade: Int, val subject: String, val book: String, val chapter: Int, val title: String)

    private fun store() = NcertPackStore(
        packFile = { file },
        logger = logger,
        opener = JdbcOpener,
        ioDispatcher = Dispatchers.Unconfined,
        clock = { 0L },
    )

    private val rows = listOf(
        Row(1, 10, "Science", "Science", 11, "Electricity"),
        Row(2, 10, "Science", "Science", 11, "Electricity"),
        Row(3, 10, "Science", "Science", 11, "Electricity"),
        Row(4, 10, "Science", "Science", 12, "Magnetic Effects"),
        Row(5, 10, "Science", "Science", 12, "Magnetic Effects"),
        Row(6, 8, "Science", "Curiosity", 1, "Exploring Science"),
        Row(7, 8, "Science", "Curiosity", 1, "Exploring Science"),
        Row(8, 8, "Science", "Science", 10, "Adolescence"),
        Row(9, 8, "Science", "Science", 10, "Adolescence"),
        Row(10, 10, "Mathematics", "Mathematics", 1, "Real Numbers"),
        Row(11, 10, "Mathematics", "Mathematics", 1, "Real Numbers"),
    )

    @Test
    fun `chapters are grouped and ordered by class, subject, book and chapter, with their id ranges`() = runBlocking {
        build(rows)
        val list = store().chapters()
        assertEquals(
            listOf(
                ChapterRef(8, "Science", "Curiosity", 1, "Exploring Science", "en", 6, 7, 2),
                ChapterRef(8, "Science", "Science", 10, "Adolescence", "en", 8, 9, 2),
                ChapterRef(10, "Mathematics", "Mathematics", 1, "Real Numbers", "en", 10, 11, 2),
                ChapterRef(10, "Science", "Science", 11, "Electricity", "en", 1, 3, 3),
                ChapterRef(10, "Science", "Science", 12, "Magnetic Effects", "en", 4, 5, 2),
            ),
            list,
        )
        // Subjects for a class, and two books for Class 8 Science.
        assertEquals(setOf("Mathematics", "Science"), list.filter { it.grade == 10 }.map { it.subject }.toSet())
        assertEquals(listOf("Curiosity", "Science"), list.filter { it.grade == 8 }.map { it.book })
        assertTrue(logger.lines.any { it.contains("SMOKE catalog.ready chapters=5 ms=") })
    }

    @Test
    fun `the list is cached after the first read`() = runBlocking {
        build(rows)
        val store = store()
        store.chapters()
        store.chapters()
        assertEquals(1, logger.lines.count { it.contains("catalog.ready") })
    }

    @Test
    fun `a chapter's text is read by id range, in order`() = runBlocking {
        build(rows)
        val store = store()
        val electricity = store.chapters().single { it.chapter == 11 }
        val passages = store.chapterPassages(electricity)
        assertEquals(listOf("Text of chunk 1 about Electricity.", "Text of chunk 2 about Electricity.", "Text of chunk 3 about Electricity."), passages.map { it.text })
        assertEquals("NCERT Class 10 Science · Ch 11 Electricity", passages.first().citation)
        assertEquals(2, store.chapterPassages(electricity, max = 2).size)
    }

    @Test
    fun `a row inside the range from another chapter is left out`() = runBlocking {
        // A future pack where chunk 2 belongs to another chapter: the range 1..3 spans it.
        build(rows.map { if (it.id == 2L) Row(2, 10, "Science", "Science", 99, "Other") else it })
        val store = store()
        val electricity = ChapterRef(10, "Science", "Science", 11, "Electricity", "en", 1, 3, 2)
        assertEquals(listOf(1L, 3L).map { "Text of chunk $it about Electricity." }, store.chapterPassages(electricity).map { it.text })
    }

    @Test
    fun `no pack means no chapters`() = runBlocking {
        assertEquals(emptyList<ChapterRef>(), store().chapters())
    }

    private object JdbcOpener : PackOpener {
        override fun open(file: File): PackDb = JdbcDb(DriverManager.getConnection("jdbc:sqlite:file:${file.absolutePath}?mode=ro"))
    }

    private class JdbcDb(private val connection: Connection) : PackDb {
        override fun meta(): Map<String, String> = query(NcertSql.META, emptyList()) { it.getString(1) to it.getString(2) }.toMap()
        override fun verify() {
            query(NcertSql.VERIFY_CHUNKS, emptyList()) { }
            probe(NcertSql.VERIFY_MATCH)
        }
        override fun probe(match: String): ByteArray? = query(NcertSql.PROBE, listOf(match)) { it.getBytes(1) }.firstOrNull()
        override fun candidates(query: CandidateQuery): List<CandidateRow> = emptyList()
        override fun chunks(ids: List<Long>): List<ChunkRow> = emptyList()
        override fun chapters(): List<ChapterRef> = query(NcertSql.CHAPTERS, emptyList()) {
            ChapterRef(it.getInt(1), it.getString(2), it.getString(3), it.getInt(4), it.getString(5), it.getString(6), it.getLong(7), it.getLong(8), it.getInt(9))
        }
        override fun chunkRange(first: Long, last: Long): List<ChunkRow> =
            query(NcertSql.CHUNK_RANGE, listOf(first.toString(), last.toString())) {
                ChunkRow(it.getLong(1), it.getInt(2), it.getString(3), it.getString(4), it.getInt(5), it.getString(6), it.getString(7), it.getString(8))
            }
        override fun close() = connection.close()

        private fun <T> query(sql: String, args: List<String>, read: (java.sql.ResultSet) -> T): List<T> =
            connection.prepareStatement(sql).use { st ->
                args.forEachIndexed { i, a -> st.setString(i + 1, a) }
                st.executeQuery().use { rs -> buildList { while (rs.next()) add(read(rs)) } }
            }
    }
}
