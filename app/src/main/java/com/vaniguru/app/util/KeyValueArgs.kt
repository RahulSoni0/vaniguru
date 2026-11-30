package com.vaniguru.app.util

/**
 * Parses the `key=value` options a debug command carries inside its one string `arg`
 * (docs/REVAMP_SPEC.md §7.5, R23): `"lang=HINGLISH role=STUDENT grade=none enter=main"`.
 * Pairs are separated by whitespace; keys are lower-cased; a token without `=` is ignored.
 * One pair of quotes around the whole argument is dropped: `tools/eval/run_device_eval.py`
 * quotes `arg` twice, so it arrives as `'lang=… enter=main'`.
 * Pure Kotlin, so it is unit-tested on the JVM.
 */
object KeyValueArgs {
    fun parse(arg: String): Map<String, String> =
        unquote(arg.trim()).trim().split(Regex("\\s+"))
            .mapNotNull { token ->
                val eq = token.indexOf('=')
                if (eq <= 0) null else token.substring(0, eq).lowercase() to token.substring(eq + 1)
            }
            .toMap()

    private fun unquote(text: String): String =
        if (text.length >= 2 && text.first() == text.last() && text.first() in "'\"") {
            text.substring(1, text.length - 1)
        } else {
            text
        }
}
