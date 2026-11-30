package com.vaniguru.app.data.ncert

import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import com.vaniguru.app.domain.CachedAnswer
import com.vaniguru.app.domain.ChapterCatalog
import com.vaniguru.app.domain.ChapterRef
import com.vaniguru.app.domain.KnowledgeRepository
import com.vaniguru.app.domain.KnowledgeStats
import com.vaniguru.app.domain.Passage
import com.vaniguru.app.domain.lesson.LessonPlan
import com.vaniguru.app.domain.viva.VivaItem
import com.vaniguru.app.util.VgLogger
import com.vaniguru.app.util.smoke
import java.io.File
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The NCERT class 6–12 content pack on the device (docs/KRD.md §10.2): a prebuilt SQLite FTS4
 * file at `files/ncert/ncert_pack.db`, pushed next to the model and never bundled in the APK.
 *
 * This class is a thin shell. What to search for is decided by [QueryNormalizer], the MATCH
 * expression by [FtsQueryBuilder], the candidate set by [CandidatePlanner], ranking by [Bm25]
 * and the cut-off by [Relevance]; all of those are pure Kotlin. Here are only the file, the
 * lock, the dispatcher and the log lines.
 *
 * The pack is opened read-only on first use, on [Dispatchers.IO], behind a [Mutex]. A missing
 * file, a wrong `schema_version`, a corrupt file or any SQLite error means
 * `stats().available == false` and empty searches, with one log line; nothing is thrown except
 * cancellation. A file that was absent or broken is looked at again when it changes on disk, so
 * a pack pushed while the app is running is picked up by the next call.
 */
class NcertPackStore internal constructor(
    private val packFile: () -> File?,
    private val logger: VgLogger,
    private val opener: PackOpener,
    private val ioDispatcher: CoroutineDispatcher,
    private val clock: () -> Long,
) : KnowledgeRepository, ChapterCatalog {

    constructor(context: Context, logger: VgLogger) : this(
        // Resolved on the IO dispatcher at first use; the application context cannot leak a screen.
        packFile = { File((context.applicationContext ?: context).filesDir, PACK_PATH) },
        logger = logger,
        opener = FrameworkPackOpener,
        ioDispatcher = Dispatchers.IO,
        clock = { System.nanoTime() / 1_000_000 },
    )

    private val mutex = Mutex()

    /** Guarded by [mutex]. */
    private var state: State = State.Unopened

    override suspend fun stats(): KnowledgeStats = withContext(ioDispatcher) {
        mutex.withLock { ready()?.stats ?: UNAVAILABLE }
    }

    override suspend fun search(query: String, gradeHint: Int?, limit: Int): List<Passage> {
        if (limit <= 0 || query.isBlank()) return emptyList()
        return withContext(ioDispatcher) {
            val normalized = QueryNormalizer.normalize(query)
            val grade = gradeHint?.takeIf { it in 1..QueryNormalizer.MAX_GRADE } ?: normalized.gradeHint
            mutex.withLock {
                val pack = ready() ?: return@withLock emptyList()
                val startedAt = clock()
                val passages = try {
                    retrieve(pack.db, normalized, grade, limit)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onSearchFailure(pack, e)
                    return@withLock emptyList()
                }
                logger.d(
                    TAG,
                    "search terms=\"${normalized.display}\" grade=${grade ?: "none"} " +
                        "hits=${passages.size} ms=${clock() - startedAt}",
                )
                passages
            }
        }
    }

    /** The chapter list, read once per process (docs/REVAMP_SPEC.md §00.4.4). Guarded by [mutex]. */
    private var chapterCache: List<ChapterRef>? = null

    /**
     * Every chapter with text: one GROUP BY over the chunks table, run once on the IO dispatcher
     * and cached (`catalog.ready chapters= ms=`). The pack has no index on these columns, so this
     * is one full scan; no intake step scans the table again.
     */
    override suspend fun chapters(): List<ChapterRef> = withContext(ioDispatcher) {
        mutex.withLock {
            chapterCache?.let { return@withLock it }
            val pack = ready() ?: return@withLock emptyList()
            val startedAt = clock()
            val list = try {
                pack.db.chapters()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.w(TAG, "catalog.failed ${describe(e)}", e)
                return@withLock emptyList()
            }
            logger.smoke("catalog.ready chapters=${list.size} ms=${clock() - startedAt}")
            chapterCache = list
            list
        }
    }

    /**
     * The chunks of [ref], by primary-key range (fast). A row inside the range that belongs to
     * another chapter (a future pack) is left out.
     */
    override suspend fun chapterPassages(ref: ChapterRef, max: Int): List<Passage> = withContext(ioDispatcher) {
        mutex.withLock {
            val pack = ready() ?: return@withLock emptyList()
            try {
                pack.db.chunkRange(ref.firstId, ref.lastId)
                    .filter { it.grade == ref.grade && it.subject == ref.subject && it.book == ref.book && it.chapter == ref.chapter }
                    .take(max)
                    .map { chunk ->
                        Passage(
                            text = chunk.text,
                            grade = chunk.grade,
                            subject = chunk.subject,
                            book = chunk.book,
                            chapter = chunk.chapter,
                            chapterTitle = chunk.chapterTitle,
                            language = chunk.language,
                            score = 0.0,
                        )
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.w(TAG, "chapter.failed ${describe(e)}", e)
                emptyList()
            }
        }
    }

    // --- Additive pack tables (docs/VIVA_SPEC.md §3.5, LESSON_SPEC §4.3, VOICE_PLAN A5) ---

    override suspend fun hasVivaItems(): Boolean = withContext(ioDispatcher) {
        mutex.withLock {
            val pack = ready() ?: return@withLock false
            try {
                (pack.db.meta()["viva_items"]?.trim()?.toIntOrNull() ?: 0) > 0
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
        }
    }

    override suspend fun vivaItems(ref: ChapterRef): List<VivaItem> = withContext(ioDispatcher) {
        mutex.withLock {
            val pack = ready() ?: return@withLock emptyList()
            val rows = optionalRows(pack, PackTables.VIVA_ITEMS, ref) ?: return@withLock emptyList()
            rows.mapNotNull { PackTables.vivaItem(it) }
        }
    }

    override suspend fun lessonPlan(ref: ChapterRef): LessonPlan? = withContext(ioDispatcher) {
        mutex.withLock {
            val pack = ready() ?: return@withLock null
            val rows = optionalRows(pack, PackTables.LESSON_SEGMENTS, ref) ?: return@withLock null
            if (rows.isEmpty()) return@withLock null
            val chapterRow = optionalRows(pack, PackTables.LESSON_CHAPTER, ref)?.firstOrNull()
            // The digests point into the chapter's chunks: read them once.
            val chunkText = try {
                pack.db.chunkRange(ref.firstId, ref.lastId).associate { it.id to it.text }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyMap()
            }
            val parts = rows.mapNotNull { PackTables.lessonPart(it, chunkText) }.sortedBy { it.k }
            if (parts.isEmpty()) return@withLock null
            LessonPlan(
                ref = ref,
                parts = parts,
                groups = (chapterRow?.get("groups") as? Long)?.toInt() ?: parts.maxOf { it.checkGroup },
                summaryLine = chapterRow?.get("summary_line") as? String,
            )
        }
    }

    /** All answer-cache keys, read once (1,984 rows, ~200 KB). Guarded by [mutex]. */
    private var cacheRows: List<CachedAnswer>? = null

    override suspend fun cachedAnswers(questionKey: Set<String>): List<CachedAnswer> = withContext(ioDispatcher) {
        if (questionKey.isEmpty()) return@withContext emptyList()
        mutex.withLock {
            val all = cacheRows ?: run {
                val pack = ready() ?: return@withLock emptyList()
                val rows = try {
                    pack.db.rows(PackTables.ANSWER_CACHE, emptyList())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.d(TAG, "answer_cache absent: ${describe(e)}")
                    emptyList()
                }
                rows.mapNotNull { PackTables.cachedAnswer(it) }.also { cacheRows = it }
            }
            all.filter { row -> row.questionKey.split(' ').any { it in questionKey } }
        }
    }

    private fun optionalRows(pack: State.Ready, sql: String, ref: ChapterRef): List<Map<String, Any?>>? = try {
        pack.db.rows(sql, listOf(ref.grade.toString(), ref.subject, ref.book, ref.chapter.toString()))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.d(TAG, "optional table unavailable: ${describe(e)}")
        null
    }

    /** Releases the file. The next call opens it again. */
    internal suspend fun close() = withContext(ioDispatcher) {
        mutex.withLock {
            (state as? State.Ready)?.let { closeQuietly(it.db) }
            state = State.Unopened
        }
    }

    private suspend fun retrieve(db: PackDb, query: NormalizedQuery, grade: Int?, limit: Int): List<Passage> {
        if (!query.searchable) return emptyList()
        val fts = FtsQueryBuilder.build(query.terms) ?: return emptyList()

        // One row is enough to learn how common each term is in the whole pack.
        val blob = db.probe(fts.match) ?: return emptyList()
        val probe = MatchInfo.parse(blob)
        val corpus = probe?.let { Bm25.corpus(it, fts.layout) }
        if (probe == null || corpus == null) {
            // SQLite read the expression differently from how it was built: score nothing
            // rather than attribute hits to the wrong terms.
            logger.w(
                TAG,
                "search.failed matchinfo bytes=${blob.size} phrases=${probe?.phraseCount ?: "?"} " +
                    "expected=${fts.layout.phraseCount}",
            )
            return emptyList()
        }
        coroutineContext.ensureActive()

        val rows = db.candidates(CandidatePlanner.plan(fts, probe, corpus))
        coroutineContext.ensureActive()

        val scored = rows.mapNotNull { row ->
            val info = MatchInfo.parse(row.matchInfo) ?: return@mapNotNull null
            val subjectMatches = SubjectHints.matches(query.subjectHints, row.subject)
            Scored(row.id, Bm25.score(info, fts.layout, corpus, row.grade, grade, subjectMatches))
        }
        val best = Relevance.select(scored, limit) { it.score }
        if (best.isEmpty()) return emptyList()

        val chunks = db.chunks(best.map { it.id }).associateBy { it.id }
        return best.mapNotNull { hit ->
            val chunk = chunks[hit.id] ?: return@mapNotNull null
            Passage(
                text = chunk.text,
                grade = chunk.grade,
                subject = chunk.subject,
                book = chunk.book,
                chapter = chunk.chapter,
                chapterTitle = chunk.chapterTitle,
                language = chunk.language,
                score = hit.score.rank,
            )
        }
    }

    /** Must be called with [mutex] held, off the main thread. */
    private fun ready(): State.Ready? {
        val current = state
        if (current is State.Ready) return current

        val file = try {
            packFile()
        } catch (e: Exception) {
            null
        }
        val signature = signatureOf(file)
        if (current is State.Unavailable && current.signature == signature) return null
        if (file == null || signature == null) {
            logger.d(TAG, "pack.absent")
            state = State.Unavailable(null)
            return null
        }

        var db: PackDb? = null
        return try {
            db = opener.open(file)
            val meta = db.meta()
            val version = meta[META_SCHEMA_VERSION]
            if (version != SCHEMA_VERSION) throw PackFormatException("schema_version=${version ?: "missing"}")
            db.verify()
            val stats = KnowledgeStats(
                available = true,
                books = meta.count("books"),
                chapters = meta.count("chapters"),
                chunks = meta.count("chunks"),
            )
            logger.d(TAG, "pack.ready chunks=${stats.chunks} books=${stats.books} chapters=${stats.chapters}")
            State.Ready(db, stats, signature).also { state = it }
        } catch (e: CancellationException) {
            closeQuietly(db)
            throw e
        } catch (e: Exception) {
            closeQuietly(db)
            logger.w(TAG, "pack.failed ${describe(e)}", e)
            state = State.Unavailable(signature)
            null
        }
    }

    /**
     * A search threw. If the pack still answers a trivial query the fault was in this one
     * question, and the pack stays; otherwise the file is bad and the pack is given up.
     */
    private fun onSearchFailure(pack: State.Ready, error: Exception) {
        val healthy = try {
            pack.db.verify()
            true
        } catch (e: Exception) {
            false
        }
        if (healthy) {
            logger.w(TAG, "search.failed ${describe(error)}", error)
            return
        }
        logger.w(TAG, "pack.failed ${describe(error)}", error)
        closeQuietly(pack.db)
        state = State.Unavailable(pack.signature)
    }

    private fun closeQuietly(db: PackDb?) {
        try {
            db?.close()
        } catch (e: Exception) {
            logger.w(TAG, "close failed: ${describe(e)}")
        }
    }

    private fun signatureOf(file: File?): String? = try {
        if (file != null && file.isFile && file.length() > 0L) "${file.length()}:${file.lastModified()}" else null
    } catch (e: SecurityException) {
        null
    }

    private fun Map<String, String>.count(key: String): Int = this[key]?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0

    private fun describe(t: Throwable): String {
        val message = t.message?.lineSequence()?.firstOrNull()?.trim().orEmpty()
        return if (t is PackFormatException) message else "${t.javaClass.simpleName}: $message".trimEnd(' ', ':')
    }

    private class Scored(val id: Long, val score: DocScore)

    private class PackFormatException(message: String) : Exception(message)

    private sealed interface State {
        object Unopened : State
        class Ready(val db: PackDb, val stats: KnowledgeStats, val signature: String) : State

        /** @param signature size and time of the file that failed, or null when there was none. */
        class Unavailable(val signature: String?) : State
    }

    internal companion object {
        const val TAG = "NcertPackStore"
        const val PACK_PATH = "ncert/ncert_pack.db"
        const val SCHEMA_VERSION = "1"
        const val META_SCHEMA_VERSION = "schema_version"
        val UNAVAILABLE = KnowledgeStats(available = false)
    }
}

/**
 * The MATCH expression of one search and how its phrases map back onto the question.
 *
 * @param match every spelling of every term, then the two-term phrases, joined by `OR`.
 * @param layout which matchinfo phrase belongs to which term.
 * @param termMatch per term, the `OR` of its spellings alone.
 * @param titleMatch per term, the same restricted to `chapter_title`, or null when the term
 *   is not plain ASCII (FTS4 cannot put a column filter on a quoted phrase).
 */
internal class FtsQuery(
    val match: String,
    val layout: PhraseLayout,
    val termMatch: List<String>,
    val titleMatch: List<String?>,
)

/**
 * Builds FTS4 MATCH expressions that cannot be a syntax error, whatever was said.
 *
 * - **Sanitising.** A word keeps only letters, combining marks and digits, lower-cased. Quotes,
 *   `*`, `-`, `:`, parentheses and every other operator character are gone before SQLite sees
 *   the text, and lower case disarms the keywords `AND`, `OR`, `NOT` and `NEAR`.
 * - **Quoting.** Every spelling is a quoted phrase: `"sound*"`. FTS4 has no escape inside
 *   quotes and needs none here. Quoting also keeps a Devanagari word together: the `unicode61`
 *   tokenizer splits it at vowel signs, and a quoted phrase matches those pieces in order.
 * - **Only `OR`.** Standard and "enhanced" FTS query syntax disagree on how `AND` and `OR`
 *   nest; an expression that is a flat `OR` of phrases means the same in both.
 * - **Prefixes.** `unicode61` does not stem. A word of [PREFIX_MIN_LENGTH] letters or more is
 *   searched as a prefix of its singular (`"equation*"` finds "equations"); a shorter word is
 *   searched exactly, together with its plural (`"cell" OR "cells"`), so "cell" does not find
 *   "cellar". Numbers and symbols such as "1857" and "h2o" are exact.
 * - **Two-term phrases.** Neighbouring terms add one phrase each, in textbook word order:
 *   "sound ki speed" adds `"speed* of sound*"`. They exist for the phrase bonus of [Bm25].
 */
internal object FtsQueryBuilder {
    const val PREFIX_MIN_LENGTH = 5
    const val PHRASE_PREFIX_MIN_LENGTH = 4
    const val MAX_SPELLINGS_PER_TERM = 4
    const val MAX_WORD_LENGTH = 40

    /** @return null when no term survives sanitising. */
    fun build(terms: List<QueryTerm>): FtsQuery? {
        class Kept(val primary: String, val spellings: List<String>, val link: TermLink)

        val kept = ArrayList<Kept>()
        var previousDropped = false
        for (term in terms.take(QueryNormalizer.MAX_TERMS)) {
            val words = term.words.map(::sanitize).filter { it.isNotEmpty() }
            val spellings = withoutCovered(words.flatMap(::spellings)).take(MAX_SPELLINGS_PER_TERM)
            if (spellings.isEmpty()) {
                previousDropped = true
                continue
            }
            kept += Kept(words.first(), spellings, if (previousDropped || kept.isEmpty()) TermLink.NONE else term.link)
            previousDropped = false
        }
        if (kept.isEmpty()) return null

        val phrases = ArrayList<String>()
        val termPhrases = ArrayList<IntArray>()
        for (term in kept) {
            termPhrases += IntArray(term.spellings.size) { phrases.size + it }
            term.spellings.mapTo(phrases, ::quote)
        }
        val bigrams = ArrayList<PhraseLayout.Bigram>()
        for (i in 1 until kept.size) {
            val first = phraseWord(kept[i - 1].primary)
            val second = phraseWord(kept[i].primary)
            val phrase = when (kept[i].link) {
                TermLink.NONE -> continue
                TermLink.ADJACENT -> "$first $second"
                TermLink.OF -> "$first of $second"
                TermLink.GENITIVE -> "$second of $first"
            }
            bigrams += PhraseLayout.Bigram(phrases.size, i - 1, i)
            phrases += quote(phrase)
        }

        return FtsQuery(
            match = phrases.joinToString(" OR "),
            layout = PhraseLayout(termPhrases, bigrams),
            termMatch = kept.map { term -> term.spellings.joinToString(" OR ", transform = ::quote) },
            titleMatch = kept.map { term ->
                if (term.spellings.all(::isPlainAscii)) {
                    term.spellings.joinToString(" OR ") { "chapter_title:$it" }
                } else {
                    null
                }
            },
        )
    }

    /** Letters, combining marks and digits of [word], lower-cased; empty when nothing is left. */
    fun sanitize(word: String): String {
        val out = StringBuilder(word.length)
        for (ch in word) {
            when {
                ch.isLetterOrDigit() -> out.append(ch)
                // A mark needs a letter to sit on; alone it would be an empty FTS phrase.
                isMark(ch) && out.isNotEmpty() -> out.append(ch)
            }
            if (out.length >= MAX_WORD_LENGTH) break
        }
        return out.toString().lowercase(Locale.ROOT)
    }

    /**
     * How one sanitised word is searched: `sound*` (prefix) or `cell`, `cells` (exact forms).
     * Each element goes inside one pair of quotes.
     */
    fun spellings(word: String): List<String> {
        if (word.isEmpty()) return emptyList()
        if (!word.all(::isAsciiLetter)) {
            // Digits ("1857", "h2o") are exact. Other scripts inflect at the end: prefix.
            val exact = word.any { it in '0'..'9' } || word.length < SCRIPT_PREFIX_MIN_LENGTH
            return listOf(if (exact) word else "$word*")
        }
        IRREGULAR[word]?.let { return it }
        val stem = singular(word)
        if (stem.length >= PREFIX_MIN_LENGTH && stem !in EXACT_ONLY) return listOf("$stem*")
        return listOf(stem, plural(stem), word).distinct()
    }

    private fun quote(spelling: String): String = "\"$spelling\""

    /** A word inside a two-term phrase: prefix-matched sooner, the phrase itself is strict enough. */
    private fun phraseWord(word: String): String {
        if (!word.all(::isAsciiLetter)) return spellings(word).first()
        val stem = IRREGULAR[word]?.first() ?: singular(word)
        return if (stem.length >= PHRASE_PREFIX_MIN_LENGTH) "$stem*" else stem
    }

    /** Drops spellings another prefix already finds: `electricity*` beside `electric*`. */
    private fun withoutCovered(spellings: List<String>): List<String> {
        val distinct = spellings.distinct()
        val prefixes = distinct.filter { it.endsWith('*') }.map { it.dropLast(1) }
        return distinct.filter { spelling ->
            val body = spelling.removeSuffix("*")
            prefixes.none { prefix -> prefix != body && body.startsWith(prefix) } &&
                (spelling.endsWith('*') || body !in prefixes)
        }
    }

    /** "plants" → "plant", "energies" → "energ", "energy" → "energ", "cities" → "city", "classes" → "class". */
    private fun singular(word: String): String {
        val n = word.length
        return when {
            n >= 7 && word.endsWith("ies") -> word.dropLast(3)
            n >= 5 && word.endsWith("ies") -> word.dropLast(3) + "y"
            n >= 6 && word.endsWith("y") && !isVowel(word[n - 2]) -> word.dropLast(1)
            n >= 5 && (word.endsWith("sses") || word.endsWith("ches") || word.endsWith("shes") || word.endsWith("xes")) ->
                word.dropLast(2)
            n >= 5 && word.endsWith("s") && !word.endsWith("ss") && !word.endsWith("us") && !word.endsWith("is") ->
                word.dropLast(1)
            else -> word
        }
    }

    private fun plural(word: String): String = when {
        word.endsWith("s") || word.endsWith("x") || word.endsWith("z") || word.endsWith("ch") || word.endsWith("sh") ->
            word + "es"
        word.length >= 3 && word.endsWith("y") && !isVowel(word[word.length - 2]) -> word.dropLast(1) + "ies"
        else -> word + "s"
    }

    private fun isVowel(ch: Char): Boolean = ch == 'a' || ch == 'e' || ch == 'i' || ch == 'o' || ch == 'u'

    private fun isAsciiLetter(ch: Char): Boolean = ch in 'a'..'z'

    private fun isPlainAscii(spelling: String): Boolean =
        spelling.removeSuffix("*").let { body -> body.isNotEmpty() && body.all { it in 'a'..'z' || it in '0'..'9' } }

    private fun isMark(ch: Char): Boolean = when (Character.getType(ch).toByte()) {
        Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> true
        else -> false
    }

    private const val SCRIPT_PREFIX_MIN_LENGTH = 3

    /** Five letters or more, yet a prefix would mostly find other words ("ratio" → "rational"). */
    private val EXACT_ONLY = setOf("ratio", "organ", "plane", "state", "media", "count")

    /** Plurals the rules above cannot undo. */
    private val IRREGULAR: Map<String, List<String>> = mapOf(
        "gases" to listOf("gas", "gases"),
        "lenses" to listOf("lens", "lenses"),
        "leaf" to listOf("leaf", "leaves"),
        "leaves" to listOf("leaf", "leaves"),
        "tooth" to listOf("tooth", "teeth"),
        "teeth" to listOf("tooth", "teeth"),
        "foot" to listOf("foot", "feet"),
        "feet" to listOf("foot", "feet"),
        "nucleus" to listOf("nucleus", "nuclei"),
        "nuclei" to listOf("nucleus", "nuclei"),
        "radius" to listOf("radius", "radii"),
        "radii" to listOf("radius", "radii"),
        "fungus" to listOf("fungus", "fungi"),
        "fungi" to listOf("fungus", "fungi"),
        "bacteria" to listOf("bacteria", "bacterium", "bacterial"),
        "matrix" to listOf("matrix", "matrices"),
        "matrices" to listOf("matrix", "matrices"),
        "vertex" to listOf("vertex", "vertices"),
        "vertices" to listOf("vertex", "vertices"),
        "axis" to listOf("axis", "axes"),
        "axes" to listOf("axis", "axes"),
        "women" to listOf("women", "woman"),
        "woman" to listOf("women", "woman"),
        "children" to listOf("child", "children"),
        "child" to listOf("child", "children"),
        "life" to listOf("life", "lives"),
        "half" to listOf("half", "halves"),
        "species" to listOf("species"),
        "series" to listOf("series"),
    )
}

/** One SQL statement with its positional string arguments. */
internal class CandidateQuery(val sql: String, val args: List<String>)

/** Every SQL statement the store runs. The pack schema is the contract of docs/KRD.md §10.2. */
internal object NcertSql {
    const val META = "SELECT key, value FROM meta"

    /** Fails on a file that lacks the contract's columns. */
    const val VERIFY_CHUNKS =
        "SELECT id, grade, subject, book, chapter, chapter_title, language, text FROM chunks LIMIT 1"

    const val PROBE =
        "SELECT matchinfo(chunks_fts, '${MatchInfo.FORMAT}') FROM chunks_fts WHERE chunks_fts MATCH ? LIMIT 1"

    /** A term that occurs nowhere: proves the FTS table and matchinfo answer, at no cost. */
    const val VERIFY_MATCH = "\"vaniguruhealthcheck\""

    /**
     * CROSS JOIN pins the join order: the full-text index drives, `chunks` is a rowid lookup.
     * Columns: id, grade, subject, matchinfo.
     */
    private const val CANDIDATES =
        "SELECT c.id, c.grade, c.subject, matchinfo(chunks_fts, '${MatchInfo.FORMAT}') " +
            "FROM chunks_fts CROSS JOIN chunks AS c ON c.id = chunks_fts.docid " +
            "WHERE chunks_fts MATCH ?"

    /** Every matching row, when at most [limit] can match. */
    fun candidates(limit: Int): String = "$CANDIDATES LIMIT $limit"

    /**
     * The [limit] rows that match the heaviest terms, when more than [limit] rows match. Each
     * weight belongs to one MATCH argument ("arm"); a row's weights are added up over the arms
     * it matches, and the rows with the largest sums are scored.
     */
    fun weightedCandidates(weights: List<Double>, limit: Int): String {
        val arms = weights.joinToString(" UNION ALL ") { weight ->
            "SELECT docid, ${String.format(Locale.US, "%.4f", weight)} AS w FROM chunks_fts WHERE chunks_fts MATCH ?"
        }
        return "$CANDIDATES AND chunks_fts.docid IN (" +
            "SELECT docid FROM ($arms) GROUP BY docid ORDER BY SUM(w) DESC, docid LIMIT $limit)"
    }

    /**
     * The chapter list (docs/REVAMP_SPEC.md §00.4.4). Columns: grade, subject, book, chapter,
     * chapter_title, language, MIN(id), MAX(id), COUNT(*).
     */
    const val CHAPTERS =
        "SELECT grade, subject, book, chapter, MIN(chapter_title), MIN(language), MIN(id), MAX(id), COUNT(*) " +
            "FROM chunks GROUP BY grade, subject, book, chapter ORDER BY grade, subject, book, chapter"

    /** One chapter's text by primary key range. Columns as [chunks]. */
    const val CHUNK_RANGE =
        "SELECT id, grade, subject, book, chapter, chapter_title, language, text FROM chunks " +
            "WHERE id BETWEEN ? AND ? ORDER BY id"

    /** Columns: id, grade, subject, book, chapter, chapter_title, language, text. */
    fun chunks(ids: List<Long>): String =
        "SELECT id, grade, subject, book, chapter, chapter_title, language, text FROM chunks " +
            "WHERE id IN (${ids.joinToString(",")})"
}

/**
 * Chooses which rows get scored. Scoring needs one matchinfo blob per row, so the number of rows
 * is capped at [MAX_CANDIDATES]; the question is which ones when a common word ("water",
 * "energy") matches thousands.
 *
 * - If every row that can match fits under the cap (the sum of the terms' row counts is an upper
 *   bound), all of them are scored.
 * - Otherwise rows are preselected inside SQLite by a cheap stand-in for BM25: the sum of the
 *   idf of the terms a row contains, where a term found in the chapter title counts twice. The
 *   cap then keeps the rows with several terms of the question, or its rarest term, or a
 *   chapter named after it, instead of whichever rows happen to have the lowest ids.
 */
internal object CandidatePlanner {
    const val MAX_CANDIDATES = 400

    fun plan(query: FtsQuery, probe: MatchInfo, corpus: CorpusStats, limit: Int = MAX_CANDIDATES): CandidateQuery {
        if (corpus.documentFrequency.sum() <= limit) {
            return CandidateQuery(NcertSql.candidates(limit), listOf(query.match))
        }
        val weights = ArrayList<Double>()
        val args = ArrayList<String>()
        args += query.match
        for (term in query.layout.terms.indices) {
            if (corpus.documentFrequency[term] == 0L) continue
            weights += corpus.idf[term]
            args += query.termMatch[term]
            val titleMatch = query.titleMatch[term] ?: continue
            val titleRows = query.layout.terms[term].sumOf { probe.rowsWithHits(it, Bm25.TITLE_COLUMN).toLong() }
            if (titleRows == 0L) continue
            weights += corpus.idf[term]
            args += titleMatch
        }
        return CandidateQuery(NcertSql.weightedCandidates(weights, limit), args)
    }
}

internal class CandidateRow(val id: Long, val grade: Int, val subject: String, val matchInfo: ByteArray?)

internal class ChunkRow(
    val id: Long,
    val grade: Int,
    val subject: String,
    val book: String,
    val chapter: Int,
    val chapterTitle: String,
    val language: String,
    val text: String,
)

/** The open pack file. Every method may throw; [NcertPackStore] turns that into "unavailable". */
internal interface PackDb {
    fun meta(): Map<String, String>

    /** Throws unless the tables and columns of the contract are there and FTS answers. */
    fun verify()

    /** The matchinfo blob of any one row matching [match], or null when no row matches. */
    fun probe(match: String): ByteArray?

    fun candidates(query: CandidateQuery): List<CandidateRow>

    fun chunks(ids: List<Long>): List<ChunkRow>

    /** Every chapter of the pack (§00.4.4). A test double may leave it empty. */
    fun chapters(): List<ChapterRef> = emptyList()

    /** The chunks with ids from [first] to [last], in id order. */
    fun chunkRange(first: Long, last: Long): List<ChunkRow> = emptyList()

    /**
     * Generic rows (column name → String, Long, Double or null) for the additive tables
     * `viva_items`, `lesson_segments`, `lesson_chapters` and `answer_cache`. Throws when a table is
     * missing (an older pack); the caller treats that as "none".
     */
    fun rows(sql: String, args: List<String>): List<Map<String, Any?>> = emptyList()

    fun close()
}

internal fun interface PackOpener {
    /** Opens [file] read-only, or throws. */
    fun open(file: File): PackDb
}

internal object FrameworkPackOpener : PackOpener {
    override fun open(file: File): PackDb {
        // The default handler deletes a file it believes corrupt. This one is a pushed asset:
        // leave it where it is and let the failing call report it.
        val keepFile = DatabaseErrorHandler { }
        val flags = SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
        return FrameworkPackDb(SQLiteDatabase.openDatabase(file.path, null, flags, keepFile))
    }
}

/** [PackDb] on the framework SQLite API. Every cursor is closed before a method returns. */
internal class FrameworkPackDb(private val db: SQLiteDatabase) : PackDb {

    override fun meta(): Map<String, String> =
        query(NcertSql.META, emptyList()) { cursor ->
            val key: String? = cursor.getString(0)
            val value: String? = cursor.getString(1)
            if (key != null && value != null) key to value else null
        }.filterNotNull().toMap()

    override fun verify() {
        query(NcertSql.VERIFY_CHUNKS, emptyList()) { }
        probe(NcertSql.VERIFY_MATCH)
    }

    override fun probe(match: String): ByteArray? =
        query(NcertSql.PROBE, listOf(match)) { it.getBlob(0) }.firstOrNull()

    override fun candidates(query: CandidateQuery): List<CandidateRow> =
        query(query.sql, query.args) {
            CandidateRow(id = it.getLong(0), grade = it.getInt(1), subject = it.getString(2).orEmpty(), matchInfo = it.getBlob(3))
        }

    override fun chunks(ids: List<Long>): List<ChunkRow> {
        if (ids.isEmpty()) return emptyList()
        return query(NcertSql.chunks(ids), emptyList()) {
            ChunkRow(
                id = it.getLong(0),
                grade = it.getInt(1),
                subject = it.getString(2).orEmpty(),
                book = it.getString(3).orEmpty(),
                chapter = it.getInt(4),
                chapterTitle = it.getString(5).orEmpty(),
                language = it.getString(6).orEmpty(),
                text = it.getString(7).orEmpty(),
            )
        }
    }

    override fun chapters(): List<ChapterRef> =
        query(NcertSql.CHAPTERS, emptyList()) {
            ChapterRef(
                grade = it.getInt(0),
                subject = it.getString(1).orEmpty(),
                book = it.getString(2).orEmpty(),
                chapter = it.getInt(3),
                title = it.getString(4).orEmpty(),
                language = it.getString(5).orEmpty(),
                firstId = it.getLong(6),
                lastId = it.getLong(7),
                chunks = it.getInt(8),
            )
        }

    override fun chunkRange(first: Long, last: Long): List<ChunkRow> =
        query(NcertSql.CHUNK_RANGE, listOf(first.toString(), last.toString())) {
            ChunkRow(
                id = it.getLong(0),
                grade = it.getInt(1),
                subject = it.getString(2).orEmpty(),
                book = it.getString(3).orEmpty(),
                chapter = it.getInt(4),
                chapterTitle = it.getString(5).orEmpty(),
                language = it.getString(6).orEmpty(),
                text = it.getString(7).orEmpty(),
            )
        }

    override fun rows(sql: String, args: List<String>): List<Map<String, Any?>> =
        query(sql, args) { cursor ->
            val row = LinkedHashMap<String, Any?>()
            for (i in 0 until cursor.columnCount) {
                row[cursor.getColumnName(i)] = when (cursor.getType(i)) {
                    Cursor.FIELD_TYPE_NULL -> null
                    Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(i)
                    Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(i)
                    else -> cursor.getString(i)
                }
            }
            row
        }

    override fun close() = db.close()

    private inline fun <T> query(sql: String, args: List<String>, read: (Cursor) -> T): List<T> =
        db.rawQuery(sql, args.toTypedArray()).use { cursor ->
            val rows = ArrayList<T>()
            while (cursor.moveToNext()) rows += read(cursor)
            rows
        }
}
