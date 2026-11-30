package com.vaniguru.app.engine.stt

/**
 * Wraps raw microphone samples as a WAV file, the form LlmEngine.transcribe expects
 * (docs/KRD.md §10.4). Pure Kotlin.
 *
 * The output is the canonical 44-byte RIFF header followed by the samples, little-endian:
 *
 * | Offset | Bytes | Field                                   |
 * | -----: | ----: | :-------------------------------------- |
 * |      0 |     4 | `RIFF`                                  |
 * |      4 |     4 | file size minus 8                       |
 * |      8 |     4 | `WAVE`                                  |
 * |     12 |     4 | `fmt ` (with the trailing space)        |
 * |     16 |     4 | 16, the size of the format chunk        |
 * |     20 |     2 | 1, integer PCM                          |
 * |     22 |     2 | 1 channel                               |
 * |     24 |     4 | sample rate                             |
 * |     28 |     4 | byte rate = sample rate × 2             |
 * |     32 |     2 | 2, bytes per sample frame               |
 * |     34 |     2 | 16 bits per sample                      |
 * |     36 |     4 | `data`                                  |
 * |     40 |     4 | number of sample bytes                  |
 */
object PcmWav {
    const val HEADER_BYTES = 44

    private const val BYTES_PER_SAMPLE = 2
    private const val BITS_PER_SAMPLE = 16
    private const val CHANNELS = 1
    private const val FORMAT_PCM = 1
    private const val FMT_CHUNK_BYTES = 16

    /**
     * A complete mono 16-bit WAV file holding the first [sampleCount] samples of [pcm].
     * A [sampleCount] outside the array is clamped to it.
     */
    fun encode(pcm: ShortArray, sampleCount: Int = pcm.size, sampleRateHz: Int = 16_000): ByteArray {
        val samples = sampleCount.coerceIn(0, pcm.size)
        val dataBytes = samples * BYTES_PER_SAMPLE
        val wav = ByteArray(HEADER_BYTES + dataBytes)

        putAscii(wav, 0, "RIFF")
        putInt(wav, 4, HEADER_BYTES - 8 + dataBytes)
        putAscii(wav, 8, "WAVE")
        putAscii(wav, 12, "fmt ")
        putInt(wav, 16, FMT_CHUNK_BYTES)
        putShort(wav, 20, FORMAT_PCM)
        putShort(wav, 22, CHANNELS)
        putInt(wav, 24, sampleRateHz)
        putInt(wav, 28, sampleRateHz * CHANNELS * BYTES_PER_SAMPLE)
        putShort(wav, 32, CHANNELS * BYTES_PER_SAMPLE)
        putShort(wav, 34, BITS_PER_SAMPLE)
        putAscii(wav, 36, "data")
        putInt(wav, 40, dataBytes)

        var offset = HEADER_BYTES
        for (i in 0 until samples) {
            putShort(wav, offset, pcm[i].toInt())
            offset += BYTES_PER_SAMPLE
        }
        return wav
    }

    /** Playing time of [sampleCount] mono samples, in milliseconds. */
    fun durationMs(sampleCount: Int, sampleRateHz: Int = 16_000): Long =
        if (sampleRateHz <= 0) 0L else sampleCount.coerceAtLeast(0) * 1000L / sampleRateHz

    private fun putAscii(target: ByteArray, offset: Int, text: String) {
        for (i in text.indices) target[offset + i] = text[i].code.toByte()
    }

    private fun putShort(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value and 0xFF).toByte()
        target[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }

    private fun putInt(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value and 0xFF).toByte()
        target[offset + 1] = ((value shr 8) and 0xFF).toByte()
        target[offset + 2] = ((value shr 16) and 0xFF).toByte()
        target[offset + 3] = ((value shr 24) and 0xFF).toByte()
    }
}
