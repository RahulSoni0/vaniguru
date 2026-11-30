package com.vaniguru.app.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure decisions behind the mic gesture and the amplitude ring. */
class PushToTalkMicButtonTest {

    @Test
    fun `hold threshold is 400 ms`() {
        assertEquals(400L, MIC_HOLD_THRESHOLD_MS)
    }

    @Test
    fun `a press shorter than the threshold is a tap`() {
        assertFalse(isHoldRelease(0L))
        assertFalse(isHoldRelease(120L))
        assertFalse(isHoldRelease(399L))
    }

    @Test
    fun `a press of the threshold or longer is hold-to-talk`() {
        assertTrue(isHoldRelease(400L))
        assertTrue(isHoldRelease(401L))
        assertTrue(isHoldRelease(6_000L))
    }

    @Test
    fun `ring is flat at or below a quiet room`() {
        assertEquals(0f, micRingFraction(0f), 0f)
        assertEquals(0f, micRingFraction(35f), 0f)
        assertEquals(0f, micRingFraction(-20f), 0f)
    }

    @Test
    fun `ring is fully extended at or above loud speech`() {
        assertEquals(1f, micRingFraction(80f), 0f)
        assertEquals(1f, micRingFraction(90f), 0f)
        assertEquals(1f, micRingFraction(Float.POSITIVE_INFINITY), 0f)
    }

    @Test
    fun `ring grows linearly in between`() {
        assertEquals(0.5f, micRingFraction(57.5f), 1e-4f)
        assertTrue(micRingFraction(50f) < micRingFraction(60f))
        assertTrue(micRingFraction(60f) < micRingFraction(72f))
    }

    @Test
    fun `a broken level reading counts as silence`() {
        assertEquals(0f, micRingFraction(Float.NaN), 0f)
    }
}
