package com.vaniguru.app.engine.llm

/**
 * What the header of a WAV file says about its audio. Pure Kotlin.
 *
 * @param formatTag 1 for integer PCM, 3 for IEEE float, 0xFFFE for the extensible format.
 * @param dataBytes length of the sample data actually present in the file.
 */
internal data class WavInfo(
    val formatTag: Int,
    val channels: Int,
    val sampleRateHz: Int,
    val bitsPerSample: Int,
    val dataBytes: Int,
) {
    val durationMs: Long
        get() {
            val bytesPerSecond = sampleRateHz.toLong() * channels * (bitsPerSample / 8)
            return if (bytesPerSecond <= 0L) 0L else dataBytes * 1000L / bytesPerSecond
        }

    companion object {
        private const val RIFF_HEADER_BYTES = 12
        private const val CHUNK_HEADER_BYTES = 8
        private const val FMT_MIN_BYTES = 16

        /**
         * Reads the `fmt ` and `data` chunks of a RIFF/WAVE file, skipping any others (`LIST`,
         * `fact`, ...). Null when [wav] is not a WAV file or has no samples.
         */
        fun parse(wav: ByteArray): WavInfo? {
            if (wav.size < RIFF_HEADER_BYTES + CHUNK_HEADER_BYTES) return null
            if (!hasTag(wav, 0, "RIFF") || !hasTag(wav, 8, "WAVE")) return null
            var offset = RIFF_HEADER_BYTES
            var formatTag = -1
            var channels = 0
            var sampleRate = 0
            var bits = 0
            while (offset + CHUNK_HEADER_BYTES <= wav.size) {
                val declared = u32(wav, offset + 4)
                val body = offset + CHUNK_HEADER_BYTES
                val available = (wav.size - body).toLong()
                if (hasTag(wav, offset, "fmt ")) {
                    if (declared < FMT_MIN_BYTES || available < FMT_MIN_BYTES) return null
                    formatTag = u16(wav, body)
                    channels = u16(wav, body + 2)
                    sampleRate = u32(wav, body + 4).toInt()
                    bits = u16(wav, body + 14)
                } else if (hasTag(wav, offset, "data")) {
                    if (formatTag < 0) return null
                    // Streamed files declare 0 or 0xFFFFFFFF; trust what is really there.
                    val dataBytes = if (declared == 0L) available else minOf(declared, available)
                    if (dataBytes <= 0L) return null
                    return WavInfo(formatTag, channels, sampleRate, bits, dataBytes.toInt())
                }
                // Chunks are word-aligned: an odd-sized body is followed by one pad byte.
                val next = body + declared + (declared and 1L)
                if (next <= offset || next > wav.size) return null
                offset = next.toInt()
            }
            return null
        }

        private fun hasTag(bytes: ByteArray, offset: Int, tag: String): Boolean {
            if (offset + tag.length > bytes.size) return false
            for (i in tag.indices) {
                if (bytes[offset + i] != tag[i].code.toByte()) return false
            }
            return true
        }

        private fun u16(bytes: ByteArray, offset: Int): Int =
            (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

        private fun u32(bytes: ByteArray, offset: Int): Long =
            u16(bytes, offset).toLong() or (u16(bytes, offset + 2).toLong() shl 16)
    }
}

/**
 * The pure half of speech recognition through the model (docs/KRD.md §10.1): checking the clip,
 * wording the instruction, and tidying what the model wrote back.
 */
internal object AudioTranscription {

    /** A 20 s utterance is about 60 words; the KRD's 128-token cap on generated text covers it. */
    const val MAX_OUTPUT_TOKENS = 128

    private const val DEFAULT_LANGUAGE_HINT = "Hindi, Hinglish or English"
    private const val MAX_HINT_CHARS = 60

    private val WHITESPACE = Regex("\\s+")

    /** "Transcript:", "Transcription -", "The speaker said:" and the like, before the words. */
    private val LEADING_LABEL = Regex(
        "^(?:(?:here is |here's )?(?:the )?(?:audio )?(?:transcript|transcription)" +
            "|the (?:speaker|student|teacher|user) (?:said|says))\\s*[:\\-]\\s*",
        RegexOption.IGNORE_CASE,
    )

    /** A reply that is only a stage direction: "[silence]", "(no speech)", "[inaudible]". */
    private val ONLY_A_STAGE_DIRECTION = Regex("^[\\[(][^\\])]{0,40}[\\])]\\.?$")

    private const val QUOTES = "\"'“”‘’«»"

    /**
     * The clip's header when the runtime can take it, a failure that says why when it cannot.
     * The runtime decodes and resamples by itself but accepts mono only; an empty or non-WAV
     * buffer is turned away here so it never reaches native code.
     */
    fun inspect(wav: ByteArray): Result<WavInfo> {
        val info = WavInfo.parse(wav)
            ?: return Result.failure(IllegalArgumentException("not a WAV file with audio in it"))
        if (info.channels != 1) {
            return Result.failure(
                IllegalArgumentException("WAV has ${info.channels} channels, mono is required"),
            )
        }
        if (info.sampleRateHz <= 0 || info.bitsPerSample <= 0) {
            return Result.failure(IllegalArgumentException("WAV header has no sample format"))
        }
        return Result.success(info)
    }

    /**
     * The text sent alongside the audio. [languageHint] is a plain language name such as
     * "Hindi or Hinglish"; anything that could look like markup is removed from it.
     */
    fun instruction(languageHint: String): String {
        val hint = LlmPromptProtocol.sanitize(languageHint)
            .replace(WHITESPACE, " ")
            .trim()
            .take(MAX_HINT_CHARS)
            .ifEmpty { DEFAULT_LANGUAGE_HINT }
        return "Transcribe this audio. The speaker is an Indian school student or teacher, " +
            "most likely speaking $hint. Write down exactly what was said, word for word, in " +
            "the language it was spoken in. Write Hindi mixed with English (Hinglish) in Roman " +
            "letters. Do not translate, do not answer the question, and do not add commentary, " +
            "labels or quotation marks. If nothing was said, reply with nothing. " +
            "Output only the transcript."
    }

    /**
     * The transcript as the rest of the app wants it: one line, no markup, no label, no
     * wrapping quotes. Blank when the model reported silence instead of words.
     */
    fun cleanTranscript(raw: String): String {
        var text = LlmMarkupStripper.strip(raw).replace(WHITESPACE, " ").trim()
        text = LEADING_LABEL.replaceFirst(text, "").trim()
        while (text.length >= 2 && text.first() in QUOTES && text.last() in QUOTES) {
            text = text.substring(1, text.length - 1).trim()
        }
        return if (ONLY_A_STAGE_DIRECTION.matches(text)) "" else text
    }
}
