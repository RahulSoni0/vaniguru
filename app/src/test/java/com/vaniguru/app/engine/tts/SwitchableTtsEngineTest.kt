package com.vaniguru.app.engine.tts

import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.FakeTtsEngine
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Text-only mode as a decorator (docs/REVAMP_SPEC.md §5.7, §7.4). */
class SwitchableTtsEngineTest {

    private val delegate = FakeTtsEngine()
    private val engine = SwitchableTtsEngine(delegate)

    @Test
    fun `unmuted, every call reaches the delegate`() = runTest {
        engine.speak("Namaste.")
        engine.appendToken("Ohm ")
        engine.flush()
        engine.stop()
        engine.playListenChime()
        assertEquals(listOf("speak:Namaste.", "token:Ohm ", "flush", "stop", "chime"), delegate.calls)
    }

    @Test
    fun `muted drops speech and awaitIdle returns at once`() = runTest {
        engine.muted = true
        engine.speak("Namaste.")
        engine.appendToken("Ohm ")
        engine.flush()
        engine.awaitIdle()
        assertTrue(delegate.spoken.isEmpty())
        assertTrue(delegate.tokens.isEmpty())
        assertEquals(0, delegate.flushCount)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun `muting silences what is playing, once`() {
        engine.speak("Ek lamba jawab.")
        engine.muted = true
        engine.muted = true
        assertEquals(1, delegate.stopCount)
    }

    @Test
    fun `speakNextOnce lets exactly one speak through while muted`() = runTest {
        engine.muted = true
        engine.speakNextOnce()
        engine.speak("Dobara.")
        engine.speak("Phir se.")
        assertEquals(listOf("Dobara."), delegate.spoken)
        // The replay is waited for like any speech.
        engine.awaitIdle()
        assertEquals(delegate.speechMs, testScheduler.currentTime)
    }

    @Test
    fun `progress and voices are forwarded from the delegate`() {
        assertNull(engine.spokenChunk.value)
        delegate.emitChunk(2, "Voltage pressure hai.")
        assertEquals(SpokenChunk(2, "Voltage pressure hai."), engine.spokenChunk.value)
        delegate.voiceless += AppLanguage.TAMIL
        assertFalse(engine.hasVoice(AppLanguage.TAMIL))
        assertTrue(engine.hasVoice(AppLanguage.HINDI))
    }

    @Test
    fun `settings and lifecycle pass through even while muted`() = runTest {
        engine.muted = true
        engine.setLanguage(AppLanguage.TAMIL)
        engine.setSpeed(0.85f)
        engine.initialize()
        engine.close()
        assertEquals(listOf(AppLanguage.TAMIL), delegate.languages)
        assertEquals(listOf(0.85f), delegate.speeds)
        assertEquals(1, delegate.initializeCount)
        assertEquals(1, delegate.closeCount)
    }
}
