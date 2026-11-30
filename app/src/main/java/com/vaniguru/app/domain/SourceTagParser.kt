package com.vaniguru.app.domain

/**
 * Reads the hidden source tag at the start of an answer written with textbook passages in the
 * prompt (docs/KRD.md §11.2): `[NCERT]` when the model answered from the passages, `[KHUD]`
 * ("myself") when it found them unrelated and answered from its own knowledge.
 *
 * Fragments arrive in pieces ("[NC" + "ERT] Sound"), so the opening is held back until the tag
 * is resolved, then removed; nothing that looks like the tag is ever shown or spoken. A reply
 * with no tag, or a malformed one, is passed through unchanged with [source] = [Source.UNTAGGED].
 * Pure Kotlin, one instance per answer.
 */
class SourceTagParser {

    enum class Source { NCERT, KHUD, UNTAGGED }

    /** Null until decided; never null after [finish]. */
    var source: Source? = null
        private set

    private val head = StringBuilder()

    /** After a tag, whitespace is dropped until the answer itself starts, across fragments. */
    private var skipSpace = false

    /** @return the text that may be shown and spoken now; empty while the tag is unresolved. */
    fun accept(fragment: String): String {
        if (source != null) return trimLead(scrub(fragment, endOfStream = false))
        head.append(fragment)
        return decide(endOfStream = false) ?: ""
    }

    /** @return whatever was still held back. */
    fun finish(): String =
        if (source == null) decide(endOfStream = true).orEmpty() else scrub("", endOfStream = true)

    /** Text after the opening that starts with a bracket and may yet turn out to be a tag. */
    private val held = StringBuilder()

    /**
     * A small model sometimes writes the tag again in the middle ("... । [NCERT] Passage 1 ...").
     * Remove `[NCERT]` / `[KHUD]` wherever they occur, holding back a fragment that ends inside
     * a possible tag until it is resolved.
     */
    private fun scrub(fragment: String, endOfStream: Boolean): String {
        held.append(fragment)
        var text = MID_TAG.replace(held.toString(), "")
        held.setLength(0)
        val open = text.lastIndexOf('[')
        if (!endOfStream && open >= 0 && text.indexOf(']', open) < 0 && text.length - open <= MAX_TAG_CHARS) {
            held.append(text.substring(open))
            text = text.substring(0, open)
        }
        return text.replace(DOUBLE_SPACE, " ")
    }

    private fun decide(endOfStream: Boolean): String? {
        val text = head.toString()
        var trimmed = text.trimStart()
        // A small model sometimes writes "Tag:" before (or instead of) the tag itself.
        LABEL.find(trimmed)?.let { trimmed = trimmed.substring(it.range.last + 1).trimStart() }
        if (trimmed.isEmpty()) return if (endOfStream) resolve(Source.UNTAGGED, "") else null
        val opener = trimmed[0]
        if (opener == '[' || opener == '(') {
            val closer = if (opener == '[') ']' else ')'
            val close = trimmed.indexOf(closer)
            if (close < 0) {
                // Still inside a possible tag; give up if it has grown far longer than any tag.
                return if (endOfStream || trimmed.length > MAX_TAG_CHARS) resolve(Source.UNTAGGED, text) else null
            }
            val rest = trimmed.substring(close + 1).trimStart().removePrefix(":").trimStart()
            return when (trimmed.substring(1, close).trim().uppercase()) {
                "NCERT" -> resolve(Source.NCERT, rest)
                "KHUD" -> resolve(Source.KHUD, rest)
                else -> resolve(Source.UNTAGGED, text)
            }
        }
        // Bare word form: "NCERT: ..." or "KHUD - ...". Wait until the first word is complete.
        val word = BARE.find(trimmed)
        if (word == null) {
            val partial = trimmed.uppercase()
            val couldBeTag = BARE_WORDS.any { it.startsWith(partial) } && trimmed.length < MAX_TAG_CHARS
            return if (couldBeTag && !endOfStream) null else resolve(Source.UNTAGGED, text)
        }
        val rest = trimmed.substring(word.range.last + 1).trimStart()
        return when (word.groupValues[1].uppercase()) {
            "NCERT" -> resolve(Source.NCERT, rest)
            "KHUD" -> resolve(Source.KHUD, rest)
            else -> resolve(Source.UNTAGGED, text)
        }
    }

    private fun resolve(decided: Source, rest: String): String {
        source = decided
        head.setLength(0)
        skipSpace = decided != Source.UNTAGGED
        return trimLead(rest)
    }

    private fun trimLead(text: String): String {
        if (!skipSpace) return text
        val trimmed = text.trimStart()
        if (trimmed.isNotEmpty()) skipSpace = false
        return trimmed
    }

    private companion object {
        const val MAX_TAG_CHARS = 12
        val LABEL = Regex("^(?i)tag\\s*[:\\-]")
        val BARE = Regex("^(?i)(NCERT|KHUD)\\s*[:\\-]")
        val BARE_WORDS = listOf("NCERT", "KHUD")
        val MID_TAG = Regex("\\s*\\[\\s*(?i:NCERT|KHUD)\\s*]\\s*:?")
        val DOUBLE_SPACE = Regex(" {2,}")
    }
}
