package com.vaniguru.app.data.ncert

import com.vaniguru.app.domain.Passage
import com.vaniguru.app.util.NoopVgLogger
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Retrieval eval on the host (docs/KRD.md §11): the app's own QueryNormalizer, FTS query
 * builder, candidate planner, Bm25 and relevance threshold, run against the real NCERT pack
 * through a JDBC-backed [PackDb]. Only the SQLite driver differs from the device.
 *
 * Opt-in, so ordinary test runs stay hermetic:
 *   ./gradlew :app:testDebugUnitTest --tests '*RetrievalEvalTest*' -Pvaniguru.retrievalEval
 * or scripts/eval_retrieval.sh. Reads tools/eval/retrieval.jsonl, writes
 * app/build/reports/retrieval-eval.md, and fails below the gates in [Gates].
 */
class RetrievalEvalTest {

    private object Gates {
        /** Share of textbook questions with an expected passage in the top 3. */
        const val HIT_AT_3 = 0.80

        /** Share of questions that must find nothing (small talk, live info, general facts). */
        const val EMPTY_WHEN_EXPECTED = 0.85

        const val MAX_MEDIAN_MS = 250L
    }

    @Test
    fun retrievalMeetsTheGates() {
        val packPath = System.getProperty("vaniguru.pack").orEmpty()
        val questionsPath = System.getProperty("vaniguru.retrievalQuestions").orEmpty()
        assumeTrue("Retrieval eval not requested", packPath.isNotEmpty() && File(packPath).isFile)
        val items = File(questionsPath).readLines().filter { it.isNotBlank() }.map(::parseItem)

        val store = NcertPackStore(
            packFile = { File(packPath) },
            logger = NoopVgLogger,
            opener = JdbcPackOpener,
            ioDispatcher = Dispatchers.Unconfined,
            clock = { System.nanoTime() / 1_000_000 },
        )

        val rows = mutableListOf<String>()
        var textbook = 0
        var hit1 = 0
        var hit3 = 0
        var empties = 0
        var emptyOk = 0
        val times = mutableListOf<Long>()
        runBlocking {
            check(store.stats().available) { "Pack at $packPath could not be opened" }
            for (item in items) {
                val start = System.nanoTime()
                val passages = store.search(item.q, item.grade, 3)
                times += (System.nanoTime() - start) / 1_000_000
                val top = passages.firstOrNull()?.citation ?: "—"
                val ok: Boolean
                if (item.expectAny) {
                    ok = true
                } else if (item.expectEmpty) {
                    empties++
                    ok = passages.isEmpty()
                    if (ok) emptyOk++
                } else {
                    textbook++
                    val regex = Regex(item.expect, RegexOption.IGNORE_CASE)
                    val first = passages.firstOrNull()?.let { matches(regex, it) } == true
                    val any = passages.any { matches(regex, it) }
                    if (first) hit1++
                    if (any) hit3++
                    ok = any
                }
                val terms = QueryNormalizer.normalize(item.q).display
                rows += "| ${item.id} | ${if (ok) "✅" else "❌"} | ${passages.size} | ${top.replace("|", "/")} | ${item.expect.ifEmpty { "(empty)" }} | $terms |"
            }
            store.close()
        }

        val hitRate3 = hit3.toDouble() / textbook.coerceAtLeast(1)
        val emptyRate = emptyOk.toDouble() / empties.coerceAtLeast(1)
        val median = times.sorted()[times.size / 2]
        val summary = "textbook hit@1 $hit1/$textbook, hit@3 $hit3/$textbook (${pct(hitRate3)}); " +
            "empty when expected $emptyOk/$empties (${pct(emptyRate)}); median ${median} ms"
        val report = File("build/reports/retrieval-eval.md")
        report.parentFile.mkdirs()
        report.writeText(
            "# Retrieval eval\n\n$summary\n\n| id | ok | hits | top citation | expected | terms |\n|---|---|---|---|---|---|\n" +
                rows.joinToString("\n") + "\n",
        )
        println("RETRIEVAL-EVAL $summary")
        println("RETRIEVAL-EVAL report: ${report.absolutePath}")
        rows.filter { "❌" in it }.forEach { println("RETRIEVAL-EVAL miss $it") }

        assertTrue("hit@3 ${pct(hitRate3)} < ${pct(Gates.HIT_AT_3)}", hitRate3 >= Gates.HIT_AT_3)
        assertTrue("empty ${pct(emptyRate)} < ${pct(Gates.EMPTY_WHEN_EXPECTED)}", emptyRate >= Gates.EMPTY_WHEN_EXPECTED)
        assertTrue("median $median ms > ${Gates.MAX_MEDIAN_MS}", median <= Gates.MAX_MEDIAN_MS)
    }

    private fun matches(regex: Regex, passage: Passage): Boolean =
        regex.containsMatchIn(passage.citation) || regex.containsMatchIn(passage.chapterTitle) || regex.containsMatchIn(passage.text.take(400))

    private fun pct(x: Double) = "${(x * 100).toInt()}%"

    /** [expectAny]: general-knowledge questions the answer model decides on; reported, not gated. */
    private class Item(val id: String, val q: String, val grade: Int?, val expect: String, val expectEmpty: Boolean, val expectAny: Boolean)

    /** Tiny reader for the flat one-line JSON objects in retrieval.jsonl (no JSON library in tests). */
    private fun parseItem(line: String): Item {
        fun str(key: String): String? =
            Regex("\"$key\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(line)?.groupValues?.get(1)?.replace("\\\"", "\"")?.replace("\\\\", "\\")
        val grade = Regex("\"grade\"\\s*:\\s*(\\d+)").find(line)?.groupValues?.get(1)?.toInt()
        val empty = Regex("\"expect_empty\"\\s*:\\s*true").containsMatchIn(line)
        val any = Regex("\"expect_any\"\\s*:\\s*true").containsMatchIn(line)
        return Item(str("id")!!, str("q")!!, grade, str("expect").orEmpty(), empty, any)
    }

    private object JdbcPackOpener : PackOpener {
        override fun open(file: File): PackDb {
            val connection = DriverManager.getConnection("jdbc:sqlite:file:${file.absolutePath}?mode=ro")
            return JdbcPackDb(connection)
        }
    }

    private class JdbcPackDb(private val connection: Connection) : PackDb {
        override fun meta(): Map<String, String> =
            query(NcertSql.META, emptyList()) { it.getString(1) to it.getString(2) }.toMap()

        override fun verify() {
            query(NcertSql.VERIFY_CHUNKS, emptyList()) { }
            probe(NcertSql.VERIFY_MATCH)
        }

        override fun probe(match: String): ByteArray? =
            query(NcertSql.PROBE, listOf(match)) { it.getBytes(1) }.firstOrNull()

        override fun candidates(query: CandidateQuery): List<CandidateRow> =
            query(query.sql, query.args) { CandidateRow(it.getLong(1), it.getInt(2), it.getString(3).orEmpty(), it.getBytes(4)) }

        override fun chunks(ids: List<Long>): List<ChunkRow> =
            if (ids.isEmpty()) emptyList() else query(NcertSql.chunks(ids), emptyList()) {
                ChunkRow(it.getLong(1), it.getInt(2), it.getString(3).orEmpty(), it.getString(4).orEmpty(), it.getInt(5),
                    it.getString(6).orEmpty(), it.getString(7).orEmpty(), it.getString(8).orEmpty())
            }

        override fun close() = connection.close()

        private fun <T> query(sql: String, args: List<String>, read: (java.sql.ResultSet) -> T): List<T> =
            connection.prepareStatement(sql).use { st ->
                args.forEachIndexed { i, a -> st.setString(i + 1, a) }
                st.executeQuery().use { rs -> buildList { while (rs.next()) add(read(rs)) } }
            }
    }
}
