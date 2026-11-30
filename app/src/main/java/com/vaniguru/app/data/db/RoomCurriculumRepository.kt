package com.vaniguru.app.data.db

import com.vaniguru.app.data.PhoneticAliasMapper
import com.vaniguru.app.domain.CurriculumRepository
import com.vaniguru.app.domain.Topic
import com.vaniguru.app.util.AndroidVgLogger
import com.vaniguru.app.util.VgLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Room-backed [CurriculumRepository] (docs/KRD.md §4.4).
 *
 * Seeding happens here, guarded by a [Mutex], rather than in a `RoomDatabase.Callback`: the
 * callback only fires when the file is first opened and gives callers nothing to wait on.
 * Every read awaits the seed first, so a lookup can never race the very first launch.
 *
 * The store must never take the voice loop down. If Room cannot be opened, written or read,
 * the failure is logged and the same lookup is answered from [seedTopics] in memory.
 */
class RoomCurriculumRepository internal constructor(
    private val dao: TopicDao,
    private val ioDispatcher: CoroutineDispatcher,
    private val logger: VgLogger,
    private val seedTopics: List<Topic> = NcertSeedData.topics,
) : CurriculumRepository {

    constructor(database: CurriculumDatabase, logger: VgLogger = AndroidVgLogger) :
        this(database.topicDao(), Dispatchers.IO, logger)

    private val seedOrder: List<String> = seedTopics.map { it.id }
    private val seedMutex = Mutex()

    @Volatile
    private var seeded = false

    /** True once Room failed during seeding; reads then skip the database altogether. */
    @Volatile
    private var roomUnavailable = false

    init {
        require(seedTopics.isNotEmpty()) { "The offline pack must contain at least one topic" }
    }

    override suspend fun awaitSeeded() {
        if (seeded) return
        seedMutex.withLock {
            if (seeded) return
            try {
                val written = withContext(ioDispatcher) { seedIfStale() }
                logger.d(TAG, "seed.ok topics=${seedTopics.size} written=$written")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                roomUnavailable = true
                logger.w(TAG, "seed.failed, serving the built-in pack from memory", e)
            }
            seeded = true
        }
    }

    override suspend fun findTopic(query: String): Topic? {
        if (query.isBlank()) return null

        PhoneticAliasMapper.resolveTopicId(query)?.let { aliasId ->
            getTopic(aliasId)?.let { return it }
        }

        val idCandidate = PhoneticAliasMapper.normalize(query).replace(' ', '_')
        if (idCandidate.isNotEmpty()) {
            getTopic(idCandidate)?.let { return it }
        }

        val terms = FtsQuerySanitizer.terms(query)
        if (terms.isEmpty()) return null
        val hitsPerTerm = read(
            fallback = { terms.map { term -> InMemoryTopicSearch.matchIds(seedTopics, term) } },
        ) { terms.map { term -> dao.searchIds(term) } }
        val bestId = TopicSearchRanker.best(hitsPerTerm, seedOrder) ?: return null
        return getTopic(bestId)
    }

    override suspend fun getTopic(id: String): Topic? = read(
        fallback = { seedTopics.firstOrNull { it.id == id } },
    ) { dao.getById(id)?.toDomain() }

    override suspend fun randomTopic(): Topic = read(
        fallback = { seedTopics.random() },
    ) { dao.random()?.toDomain() ?: seedTopics.random() }

    override suspend fun allTitles(): List<String> = read(
        fallback = { seedTopics.map { it.title } },
    ) { dao.titles() }

    /** @return true when the pack was (re)written, false when the stored rows were current. */
    private suspend fun seedIfStale(): Boolean {
        val expected = seedTopics.mapIndexed { index, topic -> TopicEntity.fromDomain(topic, rowId = index + 1) }
        if (dao.getAll() == expected) return false
        dao.replaceAll(expected)
        return true
    }

    /**
     * Run [query] against Room once the seed is in place. Any failure other than cancellation
     * is logged and answered by [fallback] from the in-memory pack.
     */
    private suspend fun <T> read(fallback: () -> T, query: suspend () -> T): T {
        awaitSeeded()
        if (roomUnavailable) return fallback()
        return try {
            query()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.w(TAG, "read.failed, answering from the built-in pack", e)
            fallback()
        }
    }

    private companion object {
        const val TAG = "Curriculum"
    }
}

/**
 * Turns free-form speech into FTS4 `MATCH` terms that can never be a syntax error.
 *
 * Each term is a single word of letters, digits and combining marks only, so quotes,
 * apostrophes, hyphens, colons, parentheses and `*` in the input are gone before SQLite sees
 * them. Words are lower-cased, which also disarms the upper-case operators `AND`, `OR`, `NOT`
 * and `NEAR`. Words of 5 or more characters get a trailing `*` so "equation" finds
 * "equations"; shorter words match exactly so "bas" cannot find "bases".
 *
 * Filler words are dropped, as are words that are common to every topic or too generic to
 * identify one ("science", "formula", "system"), so "Yeh formula samjhao" yields no terms.
 */
internal object FtsQuerySanitizer {
    const val MAX_TERMS = 8
    const val MIN_TERM_LENGTH = 3
    const val PREFIX_MIN_LENGTH = 5

    val STOP_WORDS: Set<String> = setOf(
        // Framing: class, subject, request verbs.
        "class", "kaksha", "grade", "science", "vigyan", "math", "maths", "mathematics", "ganit",
        "chapter", "lesson", "path", "topic", "subject", "padhai", "homework", "viva", "quiz",
        "test", "exam", "samjhao", "samjha", "samjhaiye", "samjhau", "samjhaun", "samjhaye",
        "samjhana", "samajh", "samajhna", "batao", "bataiye", "bata", "bataye", "batana",
        "sikhao", "padhao", "padhna", "sunao", "suno", "bolo", "boliye", "poocho", "explain",
        "tell", "please", "chahiye", "chahta", "chahti", "dobara", "dheere", "thoda", "zara",
        // Generic nouns that appear in every lesson, or in a title without identifying it.
        "formula", "sawal", "prashn", "question", "questions", "jawab", "answer", "uttar",
        "number", "numbers", "sankhya", "example", "udaharan", "matlab", "arth", "meaning",
        "definition", "define", "gaon", "village", "teacher", "student", "bachche", "bachchon",
        "system", "human", "basics", "basic", "structure", "one",
        // English function words.
        "the", "and", "not", "near", "for", "from", "with", "about", "into", "are", "was",
        "can", "does", "what", "which", "when", "where", "why", "how", "this", "that", "these",
        "those", "you", "your",
        // Hinglish function words.
        "kya", "kyon", "kyun", "kyu", "kaise", "kaisa", "kaisi", "kaun", "kaunsa", "kaunsi",
        "kab", "kahan", "kitna", "kitne", "kitni", "hai", "hain", "hota", "hoti", "hote",
        "hoga", "hogi", "honge", "tha", "thi", "raha", "rahi", "rahe", "kar", "karo", "karna",
        "karte", "karta", "karti", "kiya", "mein", "main", "mujhe", "mujhko", "mera", "meri",
        "mere", "hum", "hamein", "humko", "aap", "aapka", "tum", "tumhara", "yeh", "yah", "woh",
        "wah", "iska", "iske", "iski", "uska", "uske", "uski", "isko", "usko", "aur", "par",
        "liye", "wala", "wali", "wale", "bhi", "toh", "phir", "abhi", "aaj", "kal", "koi",
        "kuch", "sab", "sabse", "baare", "bare", "nahi", "nahin", "haan", "pata", "accha",
        "achha", "theek", "thik", "okay", "sahi", "galat", "kam", "zyada", "jyada", "bada",
        "badi", "chhota", "chhoti", "chota", "choti", "double", "dugna", "jayega", "jayegi",
        "jata", "jati", "jate", "badhega", "ghatega", "badhta", "ghatta", "hello", "namaste",
    )

    fun terms(raw: String): List<String> =
        PhoneticAliasMapper.normalize(raw)
            .split(' ')
            .asSequence()
            .filter { it.length >= MIN_TERM_LENGTH && it !in STOP_WORDS && !it.all(Char::isDigit) }
            .distinct()
            .take(MAX_TERMS)
            .map { if (it.length >= PREFIX_MIN_LENGTH) "$it*" else it }
            .toList()
}

/**
 * The same lookup FTS4 performs with its default `simple` tokenizer, in memory: title and
 * keywords are split into lower-case words, and a term matches a whole word, or a word prefix
 * when it ends in `*`. Used when Room is unavailable and to check the seed data on the JVM.
 */
internal object InMemoryTopicSearch {
    private val nonWord = Regex("[^\\p{L}\\p{M}\\p{N}]+")

    fun matchIds(topics: List<Topic>, term: String): List<String> {
        val prefix = term.endsWith('*')
        val needle = term.removeSuffix("*")
        if (needle.isEmpty()) return emptyList()
        return topics
            .filter { topic ->
                words(topic).any { word -> if (prefix) word.startsWith(needle) else word == needle }
            }
            .map { it.id }
    }

    private fun words(topic: Topic): List<String> =
        "${topic.title} ${topic.keywords}".lowercase().split(nonWord).filter { it.isNotEmpty() }
}

/** Picks the topic matched by the most query terms; ties go to the earlier topic in the pack. */
internal object TopicSearchRanker {
    fun best(hitsPerTerm: List<List<String>>, idOrder: List<String>): String? {
        val scores = LinkedHashMap<String, Int>()
        for (hits in hitsPerTerm) {
            for (id in hits.distinct()) scores[id] = (scores[id] ?: 0) + 1
        }
        var bestId: String? = null
        var bestScore = 0
        var bestRank = Int.MAX_VALUE
        for ((id, score) in scores) {
            val position = idOrder.indexOf(id)
            val rank = if (position < 0) Int.MAX_VALUE else position
            if (bestId == null || score > bestScore || (score == bestScore && rank < bestRank)) {
                bestId = id
                bestScore = score
                bestRank = rank
            }
        }
        return bestId
    }
}
