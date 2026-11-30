package com.vaniguru.app.data.ncert

import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.ChapterRef
import com.vaniguru.app.domain.lesson.LessonScripts
import com.vaniguru.app.domain.lesson.ScriptSource
import com.vaniguru.app.domain.viva.VivaItem
import com.vaniguru.app.domain.viva.VivaItemType
import com.vaniguru.app.domain.viva.VivaSetBuilder
import com.vaniguru.app.util.RecordingVgLogger
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The additive tables of the real pack on this Mac (PM rulings V-1, V-6, V-8, V-9, V-10). Skipped
 * when `~/vaniguru-models/ncert/ncert_pack.db` is not there (CI without the models).
 */
class PackTablesRealPackTest {

    private val packFile = File(System.getProperty("user.home"), "vaniguru-models/ncert/ncert_pack.db")

    private fun store(): NcertPackStore {
        assumeTrue("real pack not on this machine", packFile.isFile)
        return NcertPackStore({ packFile }, RecordingVgLogger(), JdbcOpener, Dispatchers.Unconfined, { 0L })
    }

    private suspend fun electricity(store: NcertPackStore): ChapterRef =
        store.chapters().single { it.grade == 10 && it.subject == "Science" && it.chapter == 11 }

    @Test
    fun `Electricity viva has at least 20 usable items and a 6-item set with three types`() = runBlocking {
        val store = store()
        assertTrue(store.hasVivaItems())
        val items = store.vivaItems(electricity(store))
        val usable = items.filter(VivaItem::usable)
        assertTrue("usable=${usable.size}", usable.size >= 20)
        assertTrue(items.none { it.type == VivaItemType.MATCH || it.type == VivaItemType.FILL || it.type == VivaItemType.TF })
        val set = VivaSetBuilder.build(usable)
        assertEquals(6, set.size)
        assertTrue(VivaSetBuilder.typesOf(set), set.map { it.type }.toSet().size >= 3)
        assertTrue(items.any { it.exemplar && it.citation.startsWith("NCERT Exemplar · Q") })
    }

    @Test
    fun `printed numerical MCQs speak their options (V-9)`() = runBlocking {
        val store = store()
        val items = store.vivaItems(electricity(store)).associateBy { it.uid }
        val q6 = items.getValue("jeep112-q6")
        assertTrue(q6.spokenOption(0), q6.spokenOption(0).contains("1 by 5 ohm"))
        val t021 = items.getValue("jesc111-t021")
        assertEquals("1 is to 2", t021.spokenOption(0))
        val q12 = items.getValue("jeep112-q12")
        assertTrue(q12.spokenOption(0).contains("percent"))
    }

    @Test
    fun `the doubtful Biology items are not asked (V-8)`() = runBlocking {
        val store = store()
        val bio = store.chapters().filter { it.subject == "Biology" && it.grade == 11 && it.chapter in setOf(4, 11) }
        val uids = bio.flatMap { store.vivaItems(it) }.filter(VivaItem::usable).map { it.uid }
        assertTrue(uids.none { it in VivaItem.DENYLIST })
    }

    @Test
    fun `Electricity lesson has 9 authored Hinglish parts (V-1, V-10)`() = runBlocking {
        val store = store()
        val plan = store.lessonPlan(electricity(store))!!
        assertEquals(9, plan.parts.size)
        assertTrue(plan.parts.all { LessonScripts.choose(it, AppLanguage.HINGLISH, modelUsable = true) == ScriptSource.AUTHORED })
        assertTrue(plan.parts.all { it.digest.isNotBlank() })
        // A part with no Hindi script is generated on a GPU model.
        assertEquals(ScriptSource.GENERATED, LessonScripts.choose(plan.parts.first(), AppLanguage.TAMIL, modelUsable = true))
    }

    private object JdbcOpener : PackOpener {
        override fun open(file: File): PackDb = JdbcDb(DriverManager.getConnection("jdbc:sqlite:file:${file.absolutePath}?mode=ro"))
    }

    private class JdbcDb(private val connection: Connection) : PackDb {
        override fun meta(): Map<String, String> = query(NcertSql.META, emptyList()) { it.getString(1) to it.getString(2) }.toMap()
        override fun verify() {
            query(NcertSql.VERIFY_CHUNKS, emptyList()) { }
        }
        override fun probe(match: String): ByteArray? = null
        override fun candidates(query: CandidateQuery): List<CandidateRow> = emptyList()
        override fun chunks(ids: List<Long>): List<ChunkRow> = emptyList()
        override fun chapters(): List<ChapterRef> = query(NcertSql.CHAPTERS, emptyList()) {
            ChapterRef(it.getInt(1), it.getString(2), it.getString(3), it.getInt(4), it.getString(5), it.getString(6), it.getLong(7), it.getLong(8), it.getInt(9))
        }
        override fun chunkRange(first: Long, last: Long): List<ChunkRow> =
            query(NcertSql.CHUNK_RANGE, listOf(first.toString(), last.toString())) {
                ChunkRow(it.getLong(1), it.getInt(2), it.getString(3), it.getString(4), it.getInt(5), it.getString(6), it.getString(7), it.getString(8))
            }
        override fun rows(sql: String, args: List<String>): List<Map<String, Any?>> = query(sql, args) { rs ->
            val meta = rs.metaData
            (1..meta.columnCount).associate { i ->
                meta.getColumnLabel(i) to when (val v = rs.getObject(i)) {
                    is Int -> v.toLong()
                    is Long -> v
                    is Float -> v.toDouble()
                    is Double -> v
                    null -> null
                    else -> v.toString()
                }
            }
        }
        override fun close() = connection.close()

        private fun <T> query(sql: String, args: List<String>, read: (java.sql.ResultSet) -> T): List<T> =
            connection.prepareStatement(sql).use { st ->
                args.forEachIndexed { i, a -> st.setString(i + 1, a) }
                st.executeQuery().use { rs -> buildList { while (rs.next()) add(read(rs)) } }
            }
    }
}
