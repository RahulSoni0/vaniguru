package com.vaniguru.app.data.ncert

import com.vaniguru.app.domain.CachedAnswer
import com.vaniguru.app.domain.lesson.LessonPart
import com.vaniguru.app.domain.viva.VivaItem
import com.vaniguru.app.domain.viva.VivaItemType
import com.vaniguru.app.util.MiniJson

/**
 * SQL and row parsing for the additive pack tables (`viva_items`, `lesson_segments`,
 * `lesson_chapters`, `answer_cache`). Pure Kotlin over generic rows, so it is unit-tested
 * without Android. A row that cannot be read is skipped, never thrown.
 */
internal object PackTables {

    private const val CHAPTER_WHERE = "grade = ? AND subject = ? AND book = ? AND chapter = ?"

    const val VIVA_ITEMS = "SELECT * FROM viva_items WHERE $CHAPTER_WHERE ORDER BY id"
    const val LESSON_SEGMENTS = "SELECT * FROM lesson_segments WHERE $CHAPTER_WHERE ORDER BY k"
    const val LESSON_CHAPTER = "SELECT * FROM lesson_chapters WHERE $CHAPTER_WHERE"
    const val ANSWER_CACHE =
        "SELECT a.*, (SELECT MIN(c.chapter_title) FROM chunks c WHERE c.id = a.support_chunk) AS chapter_title FROM answer_cache a"

    fun vivaItem(row: Map<String, Any?>): VivaItem? = try {
        val type = VivaItemType.of(str(row, "type")) ?: return null
        val answerJson = row["answer_json"] as? String
        VivaItem(
            id = long(row, "id"),
            uid = str(row, "uid"),
            grade = long(row, "grade").toInt(),
            subject = str(row, "subject"),
            book = str(row, "book"),
            chapter = long(row, "chapter").toInt(),
            source = str(row, "source"),
            section = str(row, "section"),
            number = str(row, "number"),
            page = (row["page"] as? Long)?.toInt() ?: 0,
            type = type,
            stem = str(row, "stem"),
            stemSpoken = str(row, "stem_spoken"),
            options = MiniJson.strings(row["options_json"] as? String),
            optionsSpoken = MiniJson.strings(row["options_spoken_json"] as? String),
            answerIndex = VivaItem.answerIndex(answerJson),
            answerText = VivaItem.answerText(answerJson),
            refAnswer = (row["ref_answer"] as? String).orEmpty(),
            keyPoints = VivaItem.keyPoints(row["key_points_json"] as? String),
            support = str(row, "support"),
            supportChunk = row["support_chunk"] as? Long,
            concept = (row["concept"] as? String).orEmpty(),
            difficulty = (row["difficulty"] as? Long)?.toInt() ?: 3,
            flags = (row["flags"] as? String).orEmpty(),
            keySource = (row["key_source"] as? String).orEmpty(),
        )
    } catch (e: RuntimeException) {
        null
    }

    fun lessonPart(row: Map<String, Any?>, chunkText: Map<Long, String>): LessonPart? = try {
        val keyPoints = (MiniJson.parseOrNull(row["key_points_json"] as? String) as? List<*>)
            ?.mapNotNull { (it as? Map<*, *>)?.get("t") as? String ?: it as? String }
            .orEmpty()
        LessonPart(
            k = long(row, "k").toInt(),
            n = long(row, "n").toInt(),
            title = str(row, "title"),
            headingNo = row["heading_no"] as? String,
            firstId = long(row, "first_id"),
            lastId = long(row, "last_id"),
            keyPoints = keyPoints,
            digest = digest(row["digest_json"] as? String, chunkText),
            scriptEn = row["script_en"] as? String,
            scriptHinglish = row["script_hinglish"] as? String,
            scriptHi = row["script_hi"] as? String,
            scriptSrc = (row["script_src"] as? String) ?: "extractive",
            checkGroup = (row["check_group"] as? Long)?.toInt() ?: 0,
            checkItemIds = (row["check_item_ids"] as? String).orEmpty().split(',').mapNotNull { it.trim().toLongOrNull() },
            minutes = (row["minutes"] as? Double) ?: 0.0,
        )
    } catch (e: RuntimeException) {
        null
    }

    /** `digest_json` is `[[chunk_id, start, end], ...]`: the sentences, joined in order. */
    fun digest(json: String?, chunkText: Map<Long, String>): String {
        val spans = MiniJson.parseOrNull(json) as? List<*> ?: return ""
        return spans.mapNotNull { span ->
            val parts = span as? List<*> ?: return@mapNotNull null
            val id = (parts.getOrNull(0) as? Double)?.toLong() ?: return@mapNotNull null
            val start = (parts.getOrNull(1) as? Double)?.toInt() ?: return@mapNotNull null
            val end = (parts.getOrNull(2) as? Double)?.toInt() ?: return@mapNotNull null
            val text = chunkText[id] ?: return@mapNotNull null
            if (start < 0 || end > text.length || start >= end) null else text.substring(start, end).trim()
        }.filter { it.isNotEmpty() }.joinToString(" ")
    }

    fun cachedAnswer(row: Map<String, Any?>): CachedAnswer? = try {
        CachedAnswer(
            id = long(row, "id"),
            grade = long(row, "grade").toInt(),
            subject = str(row, "subject"),
            book = str(row, "book"),
            chapter = long(row, "chapter").toInt(),
            chapterTitle = (row["chapter_title"] as? String).orEmpty(),
            language = str(row, "language"),
            kind = str(row, "kind"),
            question = str(row, "question"),
            questionKey = str(row, "question_key"),
            answer = str(row, "answer"),
            support = str(row, "support"),
            supportChunk = row["support_chunk"] as? Long,
            itemId = row["item_id"] as? Long,
        )
    } catch (e: RuntimeException) {
        null
    }

    private fun str(row: Map<String, Any?>, key: String): String = row[key] as? String ?: error("missing $key")
    private fun long(row: Map<String, Any?>, key: String): Long = row[key] as? Long ?: error("missing $key")
}
