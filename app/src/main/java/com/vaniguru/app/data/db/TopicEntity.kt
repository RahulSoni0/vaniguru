package com.vaniguru.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey
import com.vaniguru.app.domain.Topic
import com.vaniguru.app.domain.VivaQuestion

/**
 * One curated NCERT topic (docs/KRD.md §4.4).
 *
 * [rowId] is an explicit INTEGER PRIMARY KEY so the external-content FTS index in
 * [TopicFtsEntity] keeps pointing at the right row even after a VACUUM; it doubles as the
 * seed order. [id] is the stable topic id the rest of the app uses.
 *
 * List-valued fields are stored as JSON text written and read by [TopicJsonCodec].
 * This file has no Android imports, so the mapping is testable on the JVM.
 */
@Entity(
    tableName = "topics",
    indices = [Index(value = ["id"], unique = true)],
)
data class TopicEntity(
    @PrimaryKey
    @ColumnInfo(name = "rowid")
    val rowId: Int,
    val id: String,
    val grade: String,
    val subject: String,
    val title: String,
    /** Space-separated lower-case search terms; indexed by FTS4 together with [title]. */
    val keywords: String,
    val hinglishExplanation: String,
    val socraticQuestion: String,
    /** JSON array of lower-case strings. */
    val socraticExpectedKeywords: String,
    val socraticPraise: String,
    val socraticCorrection: String,
    /** JSON array of `{"question","expectedKeywords","answer"}` objects. */
    val vivaQuestionsJson: String,
    val teacherAnalogy: String,
) {
    /** @throws IllegalArgumentException when a JSON column is corrupt. */
    fun toDomain(): Topic = Topic(
        id = id,
        grade = grade,
        subject = subject,
        title = title,
        keywords = keywords,
        hinglishExplanation = hinglishExplanation,
        socraticQuestion = socraticQuestion,
        socraticExpectedKeywords = TopicJsonCodec.decodeStrings(socraticExpectedKeywords),
        socraticPraise = socraticPraise,
        socraticCorrection = socraticCorrection,
        vivaQuestions = TopicJsonCodec.decodeVivaQuestions(vivaQuestionsJson),
        teacherAnalogy = teacherAnalogy,
    )

    companion object {
        /** @param rowId 1-based position of [topic] in the seed list. */
        fun fromDomain(topic: Topic, rowId: Int): TopicEntity = TopicEntity(
            rowId = rowId,
            id = topic.id,
            grade = topic.grade,
            subject = topic.subject,
            title = topic.title,
            keywords = topic.keywords,
            hinglishExplanation = topic.hinglishExplanation,
            socraticQuestion = topic.socraticQuestion,
            socraticExpectedKeywords = TopicJsonCodec.encodeStrings(topic.socraticExpectedKeywords),
            socraticPraise = topic.socraticPraise,
            socraticCorrection = topic.socraticCorrection,
            vivaQuestionsJson = TopicJsonCodec.encodeVivaQuestions(topic.vivaQuestions),
            teacherAnalogy = topic.teacherAnalogy,
        )
    }
}

/**
 * FTS4 index over the title and keywords of [TopicEntity]. External content: the text lives
 * once in `topics`, and Room installs triggers that keep this index in sync on every insert,
 * update and delete.
 */
@Fts4(contentEntity = TopicEntity::class)
@Entity(tableName = "topics_fts")
data class TopicFtsEntity(
    val title: String,
    val keywords: String,
)

/**
 * Minimal JSON writer and reader for the two list-valued columns of [TopicEntity].
 *
 * Hand-written on purpose: `org.json` is only a stub in JVM unit tests, and the project adds no
 * serialisation dependency. It handles exactly what the columns need (strings, arrays and
 * objects) and rejects everything else with an [IllegalArgumentException].
 */
object TopicJsonCodec {
    private const val KEY_QUESTION = "question"
    private const val KEY_KEYWORDS = "expectedKeywords"
    private const val KEY_ANSWER = "answer"

    fun encodeStrings(values: List<String>): String = buildString { appendStringArray(values) }

    fun decodeStrings(json: String): List<String> = asStringList(JsonReader(json).readDocument(), "document")

    fun encodeVivaQuestions(questions: List<VivaQuestion>): String = buildString {
        append('[')
        questions.forEachIndexed { index, question ->
            if (index > 0) append(',')
            append('{')
            appendQuoted(KEY_QUESTION).append(':').appendQuoted(question.question).append(',')
            appendQuoted(KEY_KEYWORDS).append(':').appendStringArray(question.expectedKeywords).append(',')
            appendQuoted(KEY_ANSWER).append(':').appendQuoted(question.answer)
            append('}')
        }
        append(']')
    }

    fun decodeVivaQuestions(json: String): List<VivaQuestion> {
        val root = JsonReader(json).readDocument() as? List<*>
            ?: throw IllegalArgumentException("Viva questions must be a JSON array")
        return root.map { item ->
            val fields = item as? Map<*, *>
                ?: throw IllegalArgumentException("Each viva question must be a JSON object")
            VivaQuestion(
                question = asString(fields[KEY_QUESTION], KEY_QUESTION),
                expectedKeywords = asStringList(fields[KEY_KEYWORDS], KEY_KEYWORDS),
                answer = asString(fields[KEY_ANSWER], KEY_ANSWER),
            )
        }
    }

    private fun asString(value: Any?, name: String): String =
        value as? String ?: throw IllegalArgumentException("\"$name\" must be a JSON string")

    private fun asStringList(value: Any?, name: String): List<String> {
        val items = value as? List<*> ?: throw IllegalArgumentException("\"$name\" must be a JSON array")
        return items.map { asString(it, name) }
    }

    private fun StringBuilder.appendStringArray(values: List<String>): StringBuilder {
        append('[')
        values.forEachIndexed { index, value ->
            if (index > 0) append(',')
            appendQuoted(value)
        }
        return append(']')
    }

    private fun StringBuilder.appendQuoted(value: String): StringBuilder {
        append('"')
        for (c in value) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> if (c < ' ') append("\\u").append(c.code.toString(16).padStart(4, '0')) else append(c)
            }
        }
        return append('"')
    }

    /** Recursive-descent reader. Values are [String], [List] or [Map] with string keys. */
    private class JsonReader(private val source: String) {
        private var pos = 0

        fun readDocument(): Any {
            val value = readValue()
            skipWhitespace()
            if (pos != source.length) fail("Unexpected trailing characters")
            return value
        }

        private fun readValue(): Any {
            skipWhitespace()
            return when (peek()) {
                '"' -> readString()
                '[' -> readArray()
                '{' -> readObject()
                else -> fail("Unsupported JSON value")
            }
        }

        private fun readArray(): List<Any> {
            pos++ // [
            val items = ArrayList<Any>()
            skipWhitespace()
            if (peek() == ']') {
                pos++
                return items
            }
            while (true) {
                items.add(readValue())
                skipWhitespace()
                when (next()) {
                    ',' -> Unit
                    ']' -> return items
                    else -> fail("Expected ',' or ']'")
                }
            }
        }

        private fun readObject(): Map<String, Any> {
            pos++ // {
            val fields = LinkedHashMap<String, Any>()
            skipWhitespace()
            if (peek() == '}') {
                pos++
                return fields
            }
            while (true) {
                skipWhitespace()
                if (peek() != '"') fail("Expected a quoted key")
                val key = readString()
                skipWhitespace()
                if (next() != ':') fail("Expected ':'")
                fields[key] = readValue()
                skipWhitespace()
                when (next()) {
                    ',' -> Unit
                    '}' -> return fields
                    else -> fail("Expected ',' or '}'")
                }
            }
        }

        private fun readString(): String {
            pos++ // opening quote
            val out = StringBuilder()
            while (true) {
                when (val c = next()) {
                    '"' -> return out.toString()
                    '\\' -> out.append(readEscape())
                    else -> out.append(c)
                }
            }
        }

        private fun readEscape(): Char = when (next()) {
            '"' -> '"'
            '\\' -> '\\'
            '/' -> '/'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'b' -> '\b'
            'f' -> '\u000C'
            'u' -> {
                if (pos + 4 > source.length) fail("Truncated unicode escape")
                val hex = source.substring(pos, pos + 4)
                if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) fail("Bad unicode escape")
                pos += 4
                hex.toInt(16).toChar()
            }
            else -> fail("Unknown escape sequence")
        }

        private fun skipWhitespace() {
            while (pos < source.length && source[pos].isWhitespace()) pos++
        }

        private fun peek(): Char = if (pos < source.length) source[pos] else fail("Unexpected end of JSON")

        private fun next(): Char = peek().also { pos++ }

        private fun fail(message: String): Nothing =
            throw IllegalArgumentException("$message at index $pos")
    }
}
