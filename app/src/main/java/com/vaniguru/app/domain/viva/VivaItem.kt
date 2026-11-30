package com.vaniguru.app.domain.viva

import com.vaniguru.app.util.MiniJson

/** The printed item types of docs/VIVA_SPEC.md §5.2. */
enum class VivaItemType(val marker: String) {
    MCQ("mcq"), MATCH("match"), FILL("fill"), TF("tf"), SHORT("short"), LONG("long");

    val objective: Boolean get() = this == MCQ || this == MATCH || this == FILL || this == TF

    companion object {
        fun of(text: String): VivaItemType? = values().firstOrNull { it.marker == text.trim().lowercase() }
    }
}

/** One key point of an open answer (VIVA_SPEC §6.3). */
data class KeyPoint(
    val text: String,
    val weight: Double,
    val must: Boolean,
    val alias: List<String>,
    val wrong: List<String>,
)

/**
 * One precomputed NCERT viva item (pack table `viva_items`, docs/VIVA_SPEC.md §3.5). Read-only
 * data: nothing about the student is ever stored with it.
 *
 * @param source `exercise`, `intext` or `exemplar` (PM ruling V-6).
 * @param keySource `exemplar_official`, `authored` or `textbook_extractive`.
 */
data class VivaItem(
    val id: Long,
    val uid: String,
    val grade: Int,
    val subject: String,
    val book: String,
    val chapter: Int,
    val source: String,
    val section: String,
    val number: String,
    val page: Int,
    val type: VivaItemType,
    val stem: String,
    val stemSpoken: String,
    val options: List<String>,
    val optionsSpoken: List<String>,
    val answerIndex: Int?,
    val answerText: String?,
    val refAnswer: String,
    val keyPoints: List<KeyPoint>,
    val support: String,
    val supportChunk: Long?,
    val concept: String,
    val difficulty: Int,
    val flags: String,
    val keySource: String,
) {
    val exemplar: Boolean get() = source == "exemplar"

    /**
     * The citation chip (PM rulings V-6, UI-12): "NCERT Exemplar · Q12" (the page only when
     * known) for Exemplar items, "NCERT Class 10 Science · Ch 11 · Exercises Q5 · p. 23" otherwise.
     */
    val citation: String
        get() = if (exemplar) {
            buildString {
                append("NCERT Exemplar · Q").append(number)
                if (page > 0) append(" · p. ").append(page)
            }
        } else {
            buildString {
                append("NCERT Class ").append(grade).append(' ').append(subject).append(" · Ch ").append(chapter)
                append(" · ").append(if (source == "intext") "In-text" else "Exercises").append(" Q").append(number)
                if (page > 0) append(" · p. ").append(page)
            }
        }

    /** The correct option or answer as it is shown. */
    val shownAnswer: String
        get() = when {
            answerIndex != null && answerIndex in options.indices -> "${letter(answerIndex)}, ${options[answerIndex]}"
            !answerText.isNullOrBlank() -> answerText
            else -> refAnswer
        }

    /** The correct answer as it is spoken. */
    val spokenAnswer: String
        get() = when {
            answerIndex != null && answerIndex in options.indices -> "${letter(answerIndex)}, ${spokenOption(answerIndex)}"
            !answerText.isNullOrBlank() -> SpokenForms.of(answerText)
            else -> SpokenForms.of(refAnswer)
        }

    fun spokenOption(index: Int): String =
        optionsSpoken.getOrNull(index)?.takeIf { it.isNotBlank() } ?: SpokenForms.of(options[index])

    /** The stem as spoken: the pack's spoken form, normalised, without a trailing dash (V-9). */
    val spokenStem: String get() = SpokenForms.of(stemSpoken.ifBlank { stem })

    companion object {
        fun letter(index: Int): String = ('A' + index).toString()

        /**
         * PM ruling V-8: items dropped from the pack before the next push; also skipped here in
         * case an older pack is still on a device.
         */
        val DENYLIST = setOf("keep413-q4", "keep404-q7")

        /** Flags that keep an item out of a spoken viva (VIVA_SPEC §5.1). */
        private val UNSPEAKABLE = setOf("figure", "activity", "math_unsafe")

        /** Whether the item can be asked by voice. */
        fun usable(item: VivaItem): Boolean {
            if (item.uid in DENYLIST) return false
            val flags = item.flags.split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() }
            if (flags.any { it in UNSPEAKABLE }) return false
            return when (item.type) {
                VivaItemType.MCQ -> item.options.size in 2..6 && item.answerIndex in item.options.indices
                VivaItemType.TF, VivaItemType.FILL -> !item.answerText.isNullOrBlank() || item.answerIndex != null
                VivaItemType.SHORT, VivaItemType.LONG -> item.keyPoints.isNotEmpty() || item.refAnswer.isNotBlank()
                VivaItemType.MATCH -> false // 0 ship; the board is P1 (PM ruling UI-8)
            }
        }

        /** Parses `key_points_json`. */
        fun keyPoints(json: String?): List<KeyPoint> =
            (MiniJson.parseOrNull(json) as? List<*>)?.mapNotNull { raw ->
                val map = raw as? Map<*, *> ?: return@mapNotNull null
                val text = map["t"] as? String ?: return@mapNotNull null
                KeyPoint(
                    text = text,
                    weight = (map["w"] as? Double) ?: 0.0,
                    must = map["must"] == true,
                    alias = (map["alias"] as? List<*>)?.mapNotNull { it as? String } ?: emptyList(),
                    wrong = (map["wrong"] as? List<*>)?.mapNotNull { it as? String } ?: emptyList(),
                )
            }?.let(::normaliseWeights) ?: emptyList()

        private fun normaliseWeights(points: List<KeyPoint>): List<KeyPoint> {
            if (points.isEmpty()) return points
            val sum = points.sumOf { it.weight }
            return if (sum <= 0.0) points.map { it.copy(weight = 1.0 / points.size) } else points.map { it.copy(weight = it.weight / sum) }
        }

        /** `answer_json`: `{"index":3}`, `{"value":true}` or `{"text":"..."}`. */
        fun answerIndex(json: String?): Int? =
            ((MiniJson.parseOrNull(json) as? Map<*, *>)?.get("index") as? Double)?.toInt()

        fun answerText(json: String?): String? {
            val map = MiniJson.parseOrNull(json) as? Map<*, *> ?: return null
            return when (val v = map["text"] ?: map["value"] ?: map["answer"]) {
                is String -> v
                is Boolean -> if (v) "true" else "false"
                is List<*> -> v.joinToString(", ") { it.toString() }
                else -> null
            }
        }
    }
}

/**
 * Spoken forms of printed text (PM ruling V-9), for TTS only; the card shows the printed text:
 * `a/b` → "a by b", `a:b` → "a is to b", `Ω` → "ohm", `%` → "percent", `′` → "dash", `²` →
 * "square", and a trailing dash on a stem is removed. Pure Kotlin.
 */
object SpokenForms {
    private val FRACTION = Regex("(?<=[\\p{L}\\d)])\\s*/\\s*(?=[\\p{L}\\d(])")
    private val RATIO = Regex("(?<=\\d)\\s*:\\s*(?=\\d)")
    private val PERCENT = Regex("\\s*%")
    private val TRAILING_DASH = Regex("[\\s–—-]+$")
    private val SPACES = Regex("\\s{2,}")

    fun of(text: String): String {
        var out = text.trim()
        out = TRAILING_DASH.replace(out, "")
        out = RATIO.replace(out, " is to ")
        out = FRACTION.replace(out, " by ")
        out = out.replace("Ω", " ohm ")
        out = PERCENT.replace(out, " percent")
        out = out.replace("′", " dash ")
        out = out.replace("²", " square ")
        out = out.replace("×", " into ")
        return SPACES.replace(out, " ").trim()
    }
}

/**
 * Builds the set for one viva (docs/VIVA_SPEC.md §5.1, owner decision 2: printed formats only).
 * Default six items; at most two open answers; never two items on the same support sentence;
 * objective items first and easiest first; Exemplar before textbook at equal difficulty.
 */
object VivaSetBuilder {
    const val DEFAULT_SIZE = 6
    private const val MAX_OPEN = 3

    fun build(items: List<VivaItem>, asked: Set<Long> = emptySet(), size: Int = DEFAULT_SIZE): List<VivaItem> {
        val pool = items.filter { VivaItem.usable(it) && it.id !in asked }
        if (pool.isEmpty()) return emptyList()
        val objective = pool.filter { it.type.objective }
            .sortedWith(compareBy<VivaItem> { it.difficulty }.thenBy { if (it.exemplar) 0 else 1 }.thenBy { it.id })
        val open = pool.filter { !it.type.objective }
            .sortedWith(compareBy<VivaItem> { if (it.type == VivaItemType.SHORT) 0 else 1 }.thenBy { it.difficulty }.thenBy { it.id })
        val chosen = ArrayList<VivaItem>()
        val chunks = HashSet<Long>()
        fun take(item: VivaItem): Boolean {
            val chunk = item.supportChunk
            if (chunk != null && chunk in chunks) return false
            chosen += item
            if (chunk != null) chunks += chunk
            return true
        }
        // Slots 1-4 objective (when there are), then 5-6 open (VIVA_SPEC §5.1).
        val openWanted = minOf(MAX_OPEN, maxOf(size - objective.size, 2), open.size)
        val objectiveWanted = size - openWanted
        for (item in objective) {
            if (chosen.size >= objectiveWanted) break
            take(item)
        }
        // Slot 5 a short answer; slot 6 a long one when the chapter has one (PM ruling V-10:
        // the set should show three types), else another short. At most one long.
        val shorts = open.filter { it.type == VivaItemType.SHORT }
        val longs = open.filter { it.type == VivaItemType.LONG }
        val openOrder = buildList {
            shorts.firstOrNull()?.let { add(it) }
            longs.firstOrNull()?.let { add(it) }
            addAll(shorts.drop(1))
        }
        var openTaken = 0
        for (item in openOrder) {
            if (chosen.size >= size || openTaken >= openWanted) break
            if (take(item)) openTaken++
        }
        // Still short (support-chunk clashes, few objective items): relax the rules.
        for (item in objective + open.filter { it.type == VivaItemType.SHORT } + open) {
            if (chosen.size >= size) break
            if (item !in chosen) chosen += item
        }
        val objectivePart = chosen.filter { it.type.objective }
        // Slot 5 short, slot 6 long (VIVA_SPEC §5.1).
        val openPart = chosen.filter { !it.type.objective }.sortedBy { if (it.type == VivaItemType.SHORT) 0 else 1 }
        return (objectivePart + openPart).take(size)
    }

    /** `mcq:3,short:2,long:1` for the `viva.set types=` marker. */
    fun typesOf(set: List<VivaItem>): String =
        VivaItemType.values().mapNotNull { type -> set.count { it.type == type }.takeIf { it > 0 }?.let { "${type.marker}:$it" } }
            .joinToString(",")
}
