package com.vaniguru.app.engine.stt

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** docs/VOICE_PLAN.md A3: VAD end-of-speech during capture. */
class VadEndpointerTest {

    /** Speech for [speechMs], then silence for [pauseMs], fed in 50 ms frames. */
    private fun run(endMs: Long, vararg pattern: Pair<Boolean, Long>): Boolean {
        val probs = ArrayDeque<Float>()
        for ((speech, ms) in pattern) repeat((ms / VadEndpointer.WINDOW_MS).toInt()) { probs.addLast(if (speech) 0.9f else 0.05f) }
        val probe = object : VadProbe {
            override fun probability(window: FloatArray): Float = probs.removeFirstOrNull() ?: 0.05f
        }
        val endpointer = VadEndpointer(probe, endMs)
        val frame = ShortArray(800)
        var total = pattern.sumOf { it.second }
        var ended = false
        while (total > 0 && !ended) {
            ended = endpointer.accept(frame, frame.size)
            total -= 50
        }
        return ended
    }

    @Test fun `the question wait of silence after speech ends the utterance`() =
        assertTrue(run(VadEndpointer.END_SILENCE_MS, true to 1_000L, false to VadEndpointer.END_SILENCE_MS + 100))

    @Test fun `a 0_7 s mid-question pause does not end a question`() =
        assertFalse(run(VadEndpointer.END_SILENCE_MS, true to 1_000L, false to 700L, true to 500L))

    @Test fun `a 0_6 s pause does not`() =
        assertFalse(run(800, true to 1_000L, false to 600L, true to 500L))

    @Test fun `viva answers wait 1_2 s`() {
        assertFalse(run(1_200, true to 1_000L, false to 900L))
        assertTrue(run(1_200, true to 1_000L, false to 1_300L))
    }

    @Test fun `silence alone never ends it`() = assertFalse(run(800, false to 3_000L))

    @Test fun `a cough under 300 ms is not speech`() = assertFalse(run(800, true to 200L, false to 1_000L))
}
