package com.vaniguru.app.engine.stt

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** WAV header bytes (docs/KRD.md §10.4, §10.8): what LlmEngine.transcribe is handed. */
class PcmWavTest {

    private fun ascii(bytes: ByteArray, offset: Int, length: Int) = String(bytes, offset, length, Charsets.US_ASCII)

    private fun u16(bytes: ByteArray, offset: Int) =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun u32(bytes: ByteArray, offset: Int) =
        u16(bytes, offset).toLong() or (u16(bytes, offset + 2).toLong() shl 16)

    @Test
    fun `the header is the canonical 44 bytes for 16 kHz mono 16-bit PCM`() {
        val wav = PcmWav.encode(ShortArray(16_000))

        assertEquals(44 + 32_000, wav.size)
        assertEquals("RIFF", ascii(wav, 0, 4))
        assertEquals(36L + 32_000L, u32(wav, 4))
        assertEquals("WAVE", ascii(wav, 8, 4))
        assertEquals("fmt ", ascii(wav, 12, 4))
        assertEquals(16L, u32(wav, 16))
        assertEquals(1, u16(wav, 20)) // integer PCM
        assertEquals(1, u16(wav, 22)) // mono
        assertEquals(16_000L, u32(wav, 24))
        assertEquals(32_000L, u32(wav, 28)) // byte rate
        assertEquals(2, u16(wav, 32)) // block align
        assertEquals(16, u16(wav, 34))
        assertEquals("data", ascii(wav, 36, 4))
        assertEquals(32_000L, u32(wav, 40))
    }

    @Test
    fun `the exact header bytes of a two-sample clip`() {
        val wav = PcmWav.encode(shortArrayOf(1, -2))
        val expected = byteArrayOf(
            'R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte(), 40, 0, 0, 0,
            'W'.code.toByte(), 'A'.code.toByte(), 'V'.code.toByte(), 'E'.code.toByte(),
            'f'.code.toByte(), 'm'.code.toByte(), 't'.code.toByte(), ' '.code.toByte(), 16, 0, 0, 0,
            1, 0, 1, 0,
            0x80.toByte(), 0x3E, 0, 0, // 16000
            0x00, 0x7D, 0, 0, // 32000
            2, 0, 16, 0,
            'd'.code.toByte(), 'a'.code.toByte(), 't'.code.toByte(), 'a'.code.toByte(), 4, 0, 0, 0,
            1, 0, 0xFE.toByte(), 0xFF.toByte(),
        )
        assertArrayEquals(expected, wav)
    }

    @Test
    fun `samples are little-endian two's complement`() {
        val wav = PcmWav.encode(shortArrayOf(0, 1, -1, Short.MAX_VALUE, Short.MIN_VALUE, 0x1234))
        val data = wav.copyOfRange(PcmWav.HEADER_BYTES, wav.size)
        assertArrayEquals(
            byteArrayOf(0, 0, 1, 0, -1, -1, -1, 0x7F, 0, 0x80.toByte(), 0x34, 0x12),
            data,
        )
    }

    @Test
    fun `only the first sampleCount samples are written and the count is clamped`() {
        val pcm = shortArrayOf(7, 8, 9, 10)
        assertEquals(44 + 4, PcmWav.encode(pcm, sampleCount = 2).size)
        assertEquals(4L, u32(PcmWav.encode(pcm, sampleCount = 2), 40))
        assertEquals(44 + 8, PcmWav.encode(pcm, sampleCount = 99).size)
        assertEquals(44, PcmWav.encode(pcm, sampleCount = -3).size)
    }

    @Test
    fun `an empty clip is a header with no data`() {
        val wav = PcmWav.encode(ShortArray(0))
        assertEquals(44, wav.size)
        assertEquals(36L, u32(wav, 4))
        assertEquals(0L, u32(wav, 40))
    }

    @Test
    fun `another sample rate changes the rate fields only`() {
        val wav = PcmWav.encode(ShortArray(10), sampleRateHz = 8_000)
        assertEquals(8_000L, u32(wav, 24))
        assertEquals(16_000L, u32(wav, 28))
        assertEquals(2, u16(wav, 32))
    }

    @Test
    fun `duration in milliseconds`() {
        assertEquals(1_000L, PcmWav.durationMs(16_000))
        assertEquals(50L, PcmWav.durationMs(800))
        assertEquals(0L, PcmWav.durationMs(0))
        assertEquals(0L, PcmWav.durationMs(-5))
        assertEquals(0L, PcmWav.durationMs(100, sampleRateHz = 0))
        assertEquals(20_000L, PcmWav.durationMs(320_000))
    }
}
