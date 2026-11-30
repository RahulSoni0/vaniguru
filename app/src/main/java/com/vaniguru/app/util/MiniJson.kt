package com.vaniguru.app.util

/**
 * A small JSON reader for the pack's JSON columns (`options_json`, `key_points_json`,
 * `digest_json`, ...). Hand-written because `org.json` is only a stub in JVM unit tests and the
 * project adds no dependency for this. Values come back as [String], [Double], [Boolean], null,
 * [List] or [Map] with string keys. Throws [IllegalArgumentException] on malformed input.
 */
object MiniJson {

    fun parse(text: String): Any? = Reader(text).document()

    /** [parse], or null on null/blank/malformed input. */
    fun parseOrNull(text: String?): Any? {
        if (text.isNullOrBlank()) return null
        return try {
            parse(text)
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    fun strings(text: String?): List<String> =
        (parseOrNull(text) as? List<*>)?.mapNotNull { it as? String } ?: emptyList()

    private class Reader(private val s: String) {
        private var i = 0

        fun document(): Any? {
            val value = value()
            space()
            if (i != s.length) fail("trailing characters")
            return value
        }

        private fun value(): Any? {
            space()
            if (i >= s.length) fail("unexpected end")
            return when (val c = s[i]) {
                '"' -> string()
                '[' -> array()
                '{' -> obj()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> if (c == '-' || c.isDigit()) number() else fail("unexpected '$c'")
            }
        }

        private fun literal(word: String, result: Any?): Any? {
            if (!s.startsWith(word, i)) fail("bad literal")
            i += word.length
            return result
        }

        private fun number(): Double {
            val start = i
            if (s[i] == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] in ".eE+-")) i++
            return s.substring(start, i).toDoubleOrNull() ?: fail("bad number")
        }

        private fun array(): List<Any?> {
            i++
            val out = ArrayList<Any?>()
            space()
            if (peek() == ']') {
                i++
                return out
            }
            while (true) {
                out += value()
                space()
                when (next()) {
                    ',' -> Unit
                    ']' -> return out
                    else -> fail("expected , or ]")
                }
            }
        }

        private fun obj(): Map<String, Any?> {
            i++
            val out = LinkedHashMap<String, Any?>()
            space()
            if (peek() == '}') {
                i++
                return out
            }
            while (true) {
                space()
                if (peek() != '"') fail("expected key")
                val key = string()
                space()
                if (next() != ':') fail("expected :")
                out[key] = value()
                space()
                when (next()) {
                    ',' -> Unit
                    '}' -> return out
                    else -> fail("expected , or }")
                }
            }
        }

        private fun string(): String {
            i++
            val out = StringBuilder()
            while (true) {
                when (val c = next()) {
                    '"' -> return out.toString()
                    '\\' -> when (val e = next()) {
                        '"', '\\', '/' -> out.append(e)
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'u' -> {
                            if (i + 4 > s.length) fail("bad escape")
                            out.append(s.substring(i, i + 4).toInt(16).toChar())
                            i += 4
                        }
                        else -> fail("bad escape")
                    }
                    else -> out.append(c)
                }
            }
        }

        private fun space() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        private fun peek(): Char = if (i < s.length) s[i] else fail("unexpected end")

        private fun next(): Char = peek().also { i++ }

        private fun fail(message: String): Nothing = throw IllegalArgumentException("$message at $i")
    }
}
