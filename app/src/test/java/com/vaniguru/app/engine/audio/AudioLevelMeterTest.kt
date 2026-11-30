package com.vaniguru.app.engine.audio

import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioLevelMeterTest {

    private class FakeClock(var nowMs: Long = 1_000L) : () -> Long {
        override fun invoke(): Long = nowMs

        fun advance(ms: Long) {
            nowMs += ms
        }
    }

    private fun constantFrame(value: Int, size: Int = AudioLevelMeter.FRAME_SAMPLES): ShortArray =
        ShortArray(size) { value.toShort() }

    /** A whole number of periods, so the RMS is exactly amplitude / sqrt(2) up to rounding. */
    private fun sineFrame(amplitude: Int, size: Int = AudioLevelMeter.FRAME_SAMPLES): ShortArray {
        val samplesPerPeriod = 40
        return ShortArray(size) { i ->
            (amplitude * sin(2.0 * PI * i / samplesPerPeriod)).roundToInt().toShort()
        }
    }

    // region RMS

    @Test
    fun `rms of digital silence is zero`() {
        assertEquals(0.0, AudioLevelMeter.rms(ShortArray(800)), 0.0)
    }

    @Test
    fun `rms of an empty frame is zero`() {
        assertEquals(0.0, AudioLevelMeter.rms(ShortArray(0)), 0.0)
        assertEquals(0.0, AudioLevelMeter.rms(constantFrame(500), sampleCount = 0), 0.0)
    }

    @Test
    fun `rms of a constant signal is its magnitude`() {
        assertEquals(1234.0, AudioLevelMeter.rms(constantFrame(1234)), 1e-9)
        assertEquals(1234.0, AudioLevelMeter.rms(constantFrame(-1234)), 1e-9)
    }

    @Test
    fun `rms of a square wave is its amplitude`() {
        val square = ShortArray(800) { i -> if (i % 2 == 0) 2000 else -2000 }
        assertEquals(2000.0, AudioLevelMeter.rms(square), 1e-9)
    }

    @Test
    fun `rms of a sine wave is amplitude over root two`() {
        assertEquals(1000.0 / sqrt(2.0), AudioLevelMeter.rms(sineFrame(1000)), 0.5)
    }

    @Test
    fun `rms only reads the first sampleCount samples`() {
        val frame = ShortArray(800) { i -> if (i < 400) 100 else 30_000 }
        assertEquals(100.0, AudioLevelMeter.rms(frame, sampleCount = 400), 1e-9)
    }

    @Test
    fun `rms tolerates an out of range sampleCount`() {
        val frame = constantFrame(300, size = 10)
        assertEquals(300.0, AudioLevelMeter.rms(frame, sampleCount = 5_000), 1e-9)
        assertEquals(0.0, AudioLevelMeter.rms(frame, sampleCount = -3), 0.0)
    }

    @Test
    fun `rms does not overflow on a full scale frame`() {
        val frame = ShortArray(16_000) { Short.MIN_VALUE }
        assertEquals(32_768.0, AudioLevelMeter.rms(frame), 1e-6)
    }

    // endregion

    // region dB scale

    @Test
    fun `dB is twenty log ten of rms`() {
        assertEquals(0f, AudioLevelMeter.levelDb(constantFrame(1)), 0.001f)
        assertEquals(20f, AudioLevelMeter.levelDb(constantFrame(10)), 0.001f)
        assertEquals(40f, AudioLevelMeter.levelDb(constantFrame(100)), 0.001f)
        assertEquals(60f, AudioLevelMeter.levelDb(constantFrame(1_000)), 0.001f)
        assertEquals(80f, AudioLevelMeter.levelDb(constantFrame(10_000)), 0.001f)
    }

    @Test
    fun `digital silence reads zero dB`() {
        assertEquals(0f, AudioLevelMeter.levelDb(ShortArray(800)), 0f)
        assertEquals(0f, AudioLevelMeter.rmsToDb(0.0), 0f)
        assertEquals(0f, AudioLevelMeter.rmsToDb(0.4), 0f)
        assertEquals(0f, AudioLevelMeter.rmsToDb(Double.NaN), 0f)
    }

    @Test
    fun `full scale reads the top of the scale`() {
        val db = AudioLevelMeter.levelDb(ShortArray(800) { Short.MIN_VALUE })
        assertEquals(90.31f, db, 0.01f)
        assertTrue(db <= AudioLevelMeter.MAX_DB)
        assertEquals(AudioLevelMeter.MAX_DB, AudioLevelMeter.rmsToDb(1e9), 0f)
    }

    @Test
    fun `doubling the amplitude adds six dB`() {
        val quiet = AudioLevelMeter.levelDb(constantFrame(500))
        val loud = AudioLevelMeter.levelDb(constantFrame(1_000))
        assertEquals(6.0206f, loud - quiet, 0.001f)
    }

    @Test
    fun `sine wave level is three dB under a square wave of the same amplitude`() {
        val sine = AudioLevelMeter.levelDb(sineFrame(8_000))
        val square = AudioLevelMeter.levelDb(constantFrame(8_000))
        assertEquals(3.0103f, square - sine, 0.01f)
    }

    @Test
    fun `every level stays within zero to ninety`() {
        for (amplitude in listOf(0, 1, 7, 50, 333, 2_500, 12_000, 32_767)) {
            val db = AudioLevelMeter.levelDb(sineFrame(amplitude))
            assertTrue("amplitude=$amplitude db=$db", db >= AudioLevelMeter.MIN_DB)
            assertTrue("amplitude=$amplitude db=$db", db <= AudioLevelMeter.MAX_DB)
        }
    }

    @Test
    fun `frame constants describe fifty milliseconds at sixteen kilohertz`() {
        assertEquals(16_000, AudioLevelMeter.SAMPLE_RATE_HZ)
        assertEquals(50, AudioLevelMeter.FRAME_MS)
        assertEquals(800, AudioLevelMeter.FRAME_SAMPLES)
    }

    // endregion

    // region 72 dB noise threshold

    @Test
    fun `noise threshold is seventy two dB and strictly greater than`() {
        assertEquals(72f, AudioLevelMeter.NOISE_THRESHOLD_DB, 0f)
        assertFalse(AudioLevelMeter.isNoisy(71.9f))
        assertFalse(AudioLevelMeter.isNoisy(72f))
        assertTrue(AudioLevelMeter.isNoisy(72.01f))
        assertTrue(AudioLevelMeter.isNoisy(90f))
    }

    @Test
    fun `pcm just under and just over the noise threshold`() {
        // 10^(72/20) = 3981.07, so rms 3981 is a hair under 72 dB and rms 3982 a hair over.
        val under = AudioLevelMeter.levelDb(constantFrame(3_981))
        val over = AudioLevelMeter.levelDb(constantFrame(3_982))
        assertTrue("under=$under", under < 72f)
        assertTrue("over=$over", over > 72f)
        assertFalse(AudioLevelMeter.isNoisy(under))
        assertTrue(AudioLevelMeter.isNoisy(over))
    }

    @Test
    fun `a normal speaking voice sits well below the noise threshold`() {
        // Speech close to the mic on the VOICE_RECOGNITION source: rms of a few hundred to ~1500.
        val soft = AudioLevelMeter.levelDb(sineFrame(400))
        val firm = AudioLevelMeter.levelDb(sineFrame(2_000))
        assertTrue("soft=$soft", soft > AudioLevelMeter.SILENCE_THRESHOLD_DB)
        assertTrue("firm=$firm", firm < AudioLevelMeter.NOISE_THRESHOLD_DB - 8f)
        assertFalse(AudioLevelMeter.isNoisy(firm))
    }

    @Test
    fun `meter tracks the latest frame for level and noise`() {
        val meter = AudioLevelMeter(FakeClock())
        assertEquals(0f, meter.levelDb, 0f)
        assertFalse(meter.isNoisy)

        meter.onFrame(constantFrame(20_000))
        assertEquals(86.02f, meter.levelDb, 0.01f)
        assertTrue(meter.isNoisy)

        meter.onFrame(constantFrame(1_000))
        assertEquals(60f, meter.levelDb, 0.001f)
        assertFalse(meter.isNoisy)
    }

    @Test
    fun `meter clamps levels it is handed`() {
        val meter = AudioLevelMeter(FakeClock())
        meter.onLevel(140f)
        assertEquals(AudioLevelMeter.MAX_DB, meter.levelDb, 0f)
        meter.onLevel(-12f)
        assertEquals(0f, meter.levelDb, 0f)
        meter.onLevel(Float.NaN)
        assertEquals(0f, meter.levelDb, 0f)
    }

    // endregion

    // region silence timer

    @Test
    fun `silence timer fires after 4000 ms of sub-threshold audio`() {
        val clock = FakeClock()
        val meter = AudioLevelMeter(clock)
        meter.start()
        val quiet = constantFrame(20) // 26 dB

        var firedAtMs = -1L
        var elapsed = 0L
        while (elapsed < 6_000L) {
            clock.advance(50)
            elapsed += 50
            if (meter.onFrame(quiet)) {
                assertEquals("fired twice", -1L, firedAtMs)
                firedAtMs = elapsed
            }
        }
        assertEquals(4_000L, firedAtMs)
    }

    @Test
    fun `silence timer does not fire before the timeout`() {
        val clock = FakeClock()
        val meter = AudioLevelMeter(clock)
        meter.start()

        clock.advance(3_999)
        assertFalse(meter.onLevel(10f))
        assertEquals(3_999L, meter.silenceMs())
        assertEquals(1L, meter.remainingSilenceMs())

        clock.advance(1)
        assertTrue(meter.onLevel(10f))
        assertEquals(0L, meter.remainingSilenceMs())
    }

    @Test
    fun `sound restarts the silence run`() {
        val clock = FakeClock()
        val meter = AudioLevelMeter(clock)
        meter.start()

        clock.advance(3_900)
        assertFalse(meter.onFrame(constantFrame(20)))

        // Speech at 60 dB, 100 ms before the timeout.
        assertFalse(meter.onFrame(constantFrame(1_000)))
        assertEquals(0L, meter.silenceMs())

        clock.advance(3_999)
        assertFalse(meter.onFrame(constantFrame(20)))
        clock.advance(1)
        assertTrue(meter.onFrame(constantFrame(20)))
    }

    @Test
    fun `continuous speech never times out`() {
        val clock = FakeClock()
        val meter = AudioLevelMeter(clock)
        meter.start()
        repeat(400) { // 20 seconds
            clock.advance(50)
            assertFalse(meter.onFrame(sineFrame(1_500)))
        }
    }

    @Test
    fun `a level exactly at the silence threshold counts as sound`() {
        val clock = FakeClock()
        val meter = AudioLevelMeter(clock)
        meter.start()

        clock.advance(10_000)
        assertFalse(meter.onFrame(constantFrame(100))) // exactly 40 dB
        assertEquals(0L, meter.silenceMs())

        clock.advance(10_000)
        assertTrue(meter.onFrame(constantFrame(99))) // 39.9 dB
    }

    @Test
    fun `timer fires once per silence run and again after new sound`() {
        val clock = FakeClock()
        val meter = AudioLevelMeter(clock)
        meter.start()

        clock.advance(4_000)
        assertTrue(meter.onLevel(0f))
        clock.advance(4_000)
        assertFalse(meter.onLevel(0f))
        assertFalse(meter.checkSilenceTimeout())

        assertFalse(meter.onLevel(65f))
        clock.advance(4_000)
        assertTrue(meter.onLevel(0f))
    }

    @Test
    fun `timeout can be polled when no audio arrives at all`() {
        val clock = FakeClock()
        val meter = AudioLevelMeter(clock)
        meter.start()

        clock.advance(2_500)
        assertFalse(meter.checkSilenceTimeout())
        assertEquals(1_500L, meter.remainingSilenceMs())

        clock.advance(1_500)
        assertTrue(meter.checkSilenceTimeout())
        assertFalse(meter.checkSilenceTimeout())
    }

    @Test
    fun `start begins a fresh session`() {
        val clock = FakeClock()
        val meter = AudioLevelMeter(clock)
        meter.start()
        clock.advance(4_000)
        assertTrue(meter.onLevel(30f))

        clock.advance(60_000)
        meter.start()
        assertEquals(0f, meter.levelDb, 0f)
        assertEquals(0L, meter.silenceMs())
        assertEquals(AudioLevelMeter.SILENCE_TIMEOUT_MS, meter.remainingSilenceMs())

        clock.advance(3_999)
        assertFalse(meter.onLevel(30f))
        clock.advance(1)
        assertTrue(meter.onLevel(30f))
    }

    @Test
    fun `silence run starts at construction when start is never called`() {
        val clock = FakeClock()
        val meter = AudioLevelMeter(clock)
        clock.advance(4_000)
        assertTrue(meter.checkSilenceTimeout())
    }

    @Test
    fun `a clock that steps backwards never produces negative silence`() {
        val clock = FakeClock(nowMs = 5_000L)
        val meter = AudioLevelMeter(clock)
        meter.start()
        clock.nowMs = 4_000L
        assertEquals(0L, meter.silenceMs())
        assertFalse(meter.onLevel(0f))
    }

    @Test
    fun `threshold and timeout are configurable`() {
        val clock = FakeClock()
        val meter = AudioLevelMeter(clock, silenceThresholdDb = 55f, silenceTimeoutMs = 1_000L)
        meter.start()

        clock.advance(1_000)
        assertTrue(meter.onLevel(50f)) // sound for the default threshold, silence for this one
    }

    @Test
    fun `defaults match the product rules`() {
        assertEquals(4_000L, AudioLevelMeter.SILENCE_TIMEOUT_MS)
        assertTrue(AudioLevelMeter.SILENCE_THRESHOLD_DB < AudioLevelMeter.NOISE_THRESHOLD_DB)
    }

    // endregion

    // region recogniser RMS mapping

    @Test
    fun `recogniser range maps linearly onto the meter scale`() {
        assertEquals(20f, AudioLevelMeter.recognizerRmsToDb(-2f), 0.001f)
        assertEquals(47.5f, AudioLevelMeter.recognizerRmsToDb(4f), 0.001f)
        assertEquals(75f, AudioLevelMeter.recognizerRmsToDb(10f), 0.001f)
    }

    @Test
    fun `recogniser values outside the range are clamped`() {
        assertEquals(20f, AudioLevelMeter.recognizerRmsToDb(-40f), 0.001f)
        assertEquals(75f, AudioLevelMeter.recognizerRmsToDb(60f), 0.001f)
        assertEquals(0f, AudioLevelMeter.recognizerRmsToDb(Float.NaN), 0f)
    }

    @Test
    fun `recogniser mapping is monotonic and stays on the scale`() {
        var previous = -1f
        var rms = -5f
        while (rms <= 15f) {
            val db = AudioLevelMeter.recognizerRmsToDb(rms)
            assertTrue("rms=$rms db=$db", db >= previous)
            assertTrue(db in AudioLevelMeter.MIN_DB..AudioLevelMeter.MAX_DB)
            previous = db
            rms += 0.25f
        }
    }

    @Test
    fun `recogniser silence is silent and only a pinned level is noisy`() {
        val silence = AudioLevelMeter.recognizerRmsToDb(-2f)
        val speech = AudioLevelMeter.recognizerRmsToDb(6f)
        val pinned = AudioLevelMeter.recognizerRmsToDb(10f)

        assertTrue(silence < AudioLevelMeter.SILENCE_THRESHOLD_DB)
        assertTrue(speech > AudioLevelMeter.SILENCE_THRESHOLD_DB)
        assertFalse(AudioLevelMeter.isNoisy(speech))
        assertTrue(AudioLevelMeter.isNoisy(pinned))
    }

    @Test
    fun `recogniser silence trips the same silence timer`() {
        val clock = FakeClock()
        val meter = AudioLevelMeter(clock)
        meter.start()

        clock.advance(2_000)
        assertFalse(meter.onLevel(AudioLevelMeter.recognizerRmsToDb(7f)))
        clock.advance(3_999)
        assertFalse(meter.onLevel(AudioLevelMeter.recognizerRmsToDb(-1.5f)))
        clock.advance(1)
        assertTrue(meter.onLevel(AudioLevelMeter.recognizerRmsToDb(-1.5f)))
    }

    // endregion
}
