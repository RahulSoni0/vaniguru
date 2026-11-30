package com.vaniguru.app.domain.lesson

import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.ChapterRef

/**
 * One part of a guided lesson (pack table `lesson_segments`, docs/LESSON_SPEC.md §4.3).
 *
 * @param scriptSrc `authored` (written and reviewed on the Mac) or `extractive` (the book's own
 *   sentences read aloud).
 * @param digest the part's key sentences from the book, at most ~2,000 characters, the passage
 *   a generated script is written from.
 */
data class LessonPart(
    val k: Int,
    val n: Int,
    val title: String,
    val headingNo: String?,
    val firstId: Long,
    val lastId: Long,
    val keyPoints: List<String>,
    val digest: String,
    val scriptEn: String?,
    val scriptHinglish: String?,
    val scriptHi: String?,
    val scriptSrc: String,
    val checkGroup: Int,
    val checkItemIds: List<Long>,
    val minutes: Double,
)

data class LessonPlan(
    val ref: ChapterRef,
    val parts: List<LessonPart>,
    val groups: Int,
    val summaryLine: String?,
)

/** Where a part's words come from (PM ruling V-1). */
enum class ScriptSource(val marker: String) {
    /** An authored script for the language: played as it is, no model. */
    AUTHORED("pre"),

    /** Written on the phone in teacher style from the digest. */
    GENERATED("gen"),

    /** The book's sentences read aloud: only with no model or a CPU-only model. */
    EXTRACTIVE("ext"),
}

/**
 * PM ruling V-1: per part, pick the script from `script_src` and which `script_*` columns are
 * filled. Authored → play it. Otherwise, with a usable (GPU) model → generate; the extractive
 * script plays only with no model or a CPU-only one. Pure Kotlin.
 */
object LessonScripts {

    /** The authored or stored script for [language], or null. */
    fun stored(part: LessonPart, language: AppLanguage): String? = when (language) {
        AppLanguage.HINGLISH -> part.scriptHinglish
        AppLanguage.HINDI -> part.scriptHi
        AppLanguage.ENGLISH -> part.scriptEn
        else -> null
    }?.takeIf { it.isNotBlank() }

    fun choose(part: LessonPart, language: AppLanguage, modelUsable: Boolean): ScriptSource {
        val stored = stored(part, language)
        if (part.scriptSrc == "authored" && stored != null) return ScriptSource.AUTHORED
        return if (modelUsable) ScriptSource.GENERATED else ScriptSource.EXTRACTIVE
    }

    /** What is read when nothing is generated: the stored script, else English, else the digest. */
    fun extractive(part: LessonPart, language: AppLanguage): String =
        stored(part, language) ?: part.scriptEn?.takeIf { it.isNotBlank() } ?: part.digest
}
