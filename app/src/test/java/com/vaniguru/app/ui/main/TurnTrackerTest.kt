package com.vaniguru.app.ui.main

import com.vaniguru.app.domain.AppMode
import com.vaniguru.app.domain.FallbackKind
import com.vaniguru.app.domain.LearningEvent
import com.vaniguru.app.domain.OrchestratorState
import com.vaniguru.app.domain.SourceKind
import com.vaniguru.app.domain.Verdict
import com.vaniguru.app.domain.VivaProgress
import com.vaniguru.app.domain.VoiceState
import com.vaniguru.app.ui.answer.LayoutDecision
import com.vaniguru.app.ui.answer.PlainReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The session history built from the orchestrator's latest-exchange state (§5.1, §5.4, §6.4). */
class TurnTrackerTest {

    private val tracker = TurnTracker()
    private var s = OrchestratorState(ready = true)
    private val notes = mutableListOf<TurnNote>()

    private fun step(change: OrchestratorState.() -> OrchestratorState) {
        s = s.change()
        notes += tracker.onState(s)
    }

    private fun greeting() {
        step { copy(voiceState = VoiceState.SPEAKING, spokenText = "Namaste! Mic dabakar sawal poochiye.") }
        step { copy(voiceState = VoiceState.IDLE, answerDone = true) }
    }

    /** An injected NCERT answer, streamed in two pieces, ending with a check question. */
    private fun ncertAnswer(question: String = "Ohm's law samjhao") {
        step { copy(heardText = question, voiceState = VoiceState.THINKING, answerDone = false) }
        step { copy(sources = listOf("NCERT Class 10 Science · Ch 11 Electricity"), voiceState = VoiceState.SPEAKING, spokenText = "") }
        step { copy(sourceKind = SourceKind.NCERT, spokenText = "V = I × R hota hai.") }
        step { copy(spokenText = "V = I × R hota hai. Paani ke pipe ko socho. Resistance double ho toh current?") }
        step { copy(checkQuestion = "Resistance double ho toh current?") }
        step { copy(answerDone = true, voiceState = VoiceState.FOLLOW_UP) }
    }

    @Test
    fun `the greeting is a system turn and the screen stays empty`() {
        greeting()

        val turns = tracker.turns
        assertEquals(1, turns.size)
        assertEquals(CardKind.SYSTEM, turns[0].kind)
        assertTrue(turns[0].ended)
    }

    @Test
    fun `an answer becomes its own turn with sources, kind, check question and a layout`() {
        greeting()
        ncertAnswer()

        val answer = tracker.turns.last()
        assertEquals(2, tracker.turns.size)
        assertEquals(CardKind.ANSWER, answer.kind)
        assertEquals("Ohm's law samjhao", answer.question)
        assertEquals(listOf("NCERT Class 10 Science · Ch 11 Electricity"), answer.sources)
        assertEquals(SourceKind.NCERT, answer.sourceKind)
        assertEquals("Resistance double ho toh current?", answer.checkQuestion)
        assertEquals(LayoutDecision.KeyFact, answer.layout)
        assertTrue(answer.ended)
        assertEquals(TurnNote.Built(keyFact = true, check = true, source = SourceKind.NCERT), notes.last())
        val view = TurnView.of(answer)
        assertEquals("V = I × R hota hai.", view.sections?.keyFact)
        assertEquals(listOf("Paani ke pipe ko socho."), view.sections?.explanation)
        assertEquals(listOf("V = I × R hota hai.", "Paani ke pipe ko socho.", "Resistance double ho toh current?"), view.displayed)
    }

    @Test
    fun `the layout is decided once and a plain decision is reported with its reason`() {
        step { copy(heardText = "Ohm's law kya hai?", voiceState = VoiceState.THINKING) }
        step { copy(voiceState = VoiceState.SPEAKING, spokenText = "Achha sawal!") }
        assertNull(tracker.turns.last().layout)
        step { copy(spokenText = "Achha sawal! Ohm") }
        assertEquals(LayoutDecision.Plain(PlainReason.FILLER), tracker.turns.last().layout)
        step { copy(spokenText = "Achha sawal! Ohm ka niyam V = I × R hai. Yeh bahut kaam ka hai.") }
        step { copy(voiceState = VoiceState.IDLE, answerDone = true) }

        assertEquals(LayoutDecision.Plain(PlainReason.FILLER), tracker.turns.last().layout)
        assertEquals(1, notes.count { it is TurnNote.Plain })
        assertEquals(1, notes.count { it is TurnNote.Built })
    }

    @Test
    fun `a value left from the previous exchange is not stamped on the next one`() {
        ncertAnswer()
        // A general-knowledge question. respondTo clears the old sources in the same main-thread
        // run as the transcript, so they arrive together.
        step { copy(heardText = "Chand kitna door hai?", voiceState = VoiceState.THINKING, checkQuestion = null, sources = emptyList(), sourceKind = SourceKind.NONE) }
        step { copy(voiceState = VoiceState.SPEAKING, spokenText = "") }
        step { copy(sourceKind = SourceKind.KHUD, spokenText = "Chand lagbhag 3.8 lakh km door hai. Yeh ek anumaan hai.") }
        step { copy(voiceState = VoiceState.IDLE, answerDone = true) }

        val khud = tracker.turns.last()
        assertTrue(khud.sources.isEmpty())
        assertNull(khud.checkQuestion)
        assertEquals(SourceKind.KHUD, khud.sourceKind)
        // The earlier card keeps what it showed.
        assertEquals(1, tracker.turns.first().sources.size)
        assertEquals("Resistance double ho toh current?", tracker.turns.first().checkQuestion)
    }

    @Test
    fun `listening starts a new turn and partial transcripts update its question`() {
        ncertAnswer()
        step { copy(voiceState = VoiceState.LISTENING, heardText = "") }
        assertEquals(1, tracker.turns.size)
        step { copy(heardText = "kam") }
        step { copy(heardText = "kam hoga") }

        assertEquals(2, tracker.turns.size)
        assertEquals("kam hoga", tracker.turns.last().question)
        assertFalse("the answer had finished", tracker.turns.first().interrupted)
    }

    @Test
    fun `a barge-in freezes the card as stopped`() {
        step { copy(heardText = "Photosynthesis samjhao", voiceState = VoiceState.THINKING) }
        step { copy(voiceState = VoiceState.SPEAKING, spokenText = "Paudhe dhoop se khana banate hain. Patte") }
        step { copy(voiceState = VoiceState.LISTENING, heardText = "") }

        assertTrue(tracker.turns.first().interrupted)
        assertFalse(tracker.turns.first().ended)
    }

    @Test
    fun `dobara replays in the same turn`() {
        ncertAnswer()
        val before = tracker.turns.size
        step { copy(voiceState = VoiceState.SPEAKING, spokenText = "", answerDone = false) }
        step { copy(spokenText = "V = I × R hota hai. Paani ke pipe ko socho. Resistance double ho toh current?") }

        assertEquals(before, tracker.turns.size)
        assertFalse(tracker.turns.last().ended)
    }

    @Test
    fun `a viva started from the card is a new turn without a question`() {
        ncertAnswer()
        step { copy(voiceState = VoiceState.THINKING) }
        step { copy(voiceState = VoiceState.SPEAKING, spokenText = "") }
        step {
            copy(
                viva = VivaProgress("Electricity", 1, 3, 0),
                spokenText = "Viva shuru. Sawal 1: Current ki unit kya hai?",
            )
        }

        val viva = tracker.turns.last()
        assertEquals(2, tracker.turns.size)
        assertEquals(CardKind.VIVA, viva.kind)
        assertEquals("", viva.question)
        assertEquals(CardKind.ANSWER, tracker.turns.first().kind)
    }

    @Test
    fun `the viva score arrives as an event and the verdict is kept per turn`() {
        step { copy(viva = VivaProgress("Electricity", 3, 3, 1), voiceState = VoiceState.SPEAKING, spokenText = "Sawal 3: Ohm ki unit?") }
        step { copy(voiceState = VoiceState.FOLLOW_UP) }
        step { copy(voiceState = VoiceState.LISTENING, heardText = "") }
        step { copy(heardText = "ohm", voiceState = VoiceState.THINKING) }
        step { copy(lastVerdict = Verdict.SAHI, viva = VivaProgress("Electricity", 3, 3, 2)) }
        step { copy(voiceState = VoiceState.SPEAKING, spokenText = "Sahi! 3 mein se 2 pakke!") }
        tracker.onEvent(LearningEvent.VivaFinished("ohms_law", 2, 3))

        val last = tracker.turns.last()
        assertEquals(Verdict.SAHI, last.verdict)
        assertEquals(VivaScore(2, 3), last.vivaScore)
        assertEquals(CardKind.VIVA, last.kind)
    }

    @Test
    fun `a fallback marks the turn as an I-cant card`() {
        step { copy(heardText = "Aaj ka cricket score kya hai?", voiceState = VoiceState.THINKING) }
        step { copy(voiceState = VoiceState.SPEAKING, spokenText = "Yeh meri kitaabon mein nahi hai.") }
        tracker.onEvent(LearningEvent.Fallback(FallbackKind.LIVE))

        assertEquals(CardKind.CANNOT, tracker.turns.last().kind)
        assertEquals(FallbackKind.LIVE, tracker.turns.last().fallback)
    }

    @Test
    fun `a fallback that arrives before its text opens the next turn`() {
        ncertAnswer()
        tracker.onEvent(LearningEvent.Fallback(FallbackKind.NOISE))
        step { copy(voiceState = VoiceState.SPEAKING, spokenText = "") }
        step { copy(spokenText = "Maaf kijiye, phir se boliye.") }

        assertEquals(CardKind.ANSWER, tracker.turns.first().kind)
        assertEquals(FallbackKind.NOISE, tracker.turns.last().fallback)
    }

    @Test
    fun `teacher answers become teacher cards`() {
        step { copy(mode = AppMode.TEACHER, heardText = "Photosynthesis kaise samjhau?", voiceState = VoiceState.THINKING) }
        step { copy(voiceState = VoiceState.SPEAKING, spokenText = "Paudha rasoi jaisa hai. Paudhe ko kya chahiye?") }

        val turn = tracker.turns.last()
        assertEquals(CardKind.TEACHER, turn.kind)
        assertNull("no key-fact decision for teachers", turn.layout)
        assertEquals(listOf("Paudhe ko kya chahiye?"), TurnView.of(turn).teacher?.questions)
    }

    @Test
    fun `KHUD answers never show a check block`() {
        step { copy(heardText = "Chand kitna door hai?", voiceState = VoiceState.THINKING) }
        step { copy(voiceState = VoiceState.SPEAKING, sourceKind = SourceKind.KHUD, spokenText = "Chand door hai. Kya aap jaante ho?") }
        step { copy(checkQuestion = "Kya aap jaante ho?") }

        assertFalse(TurnView.of(tracker.turns.last()).checkShown)
    }

    @Test
    fun `reset drops the history but keeps what is already speaking`() {
        ncertAnswer()
        s = OrchestratorState(ready = true, voiceState = VoiceState.SPEAKING, spokenText = "Namaste! Pichhli baar")
        tracker.reset(s)

        assertEquals(1, tracker.turns.size)
        assertEquals(CardKind.SYSTEM, tracker.turns[0].kind)
        assertEquals("Namaste! Pichhli baar", tracker.turns[0].response)
    }

    @Test
    fun `an empty listen leaves no empty card behind`() {
        greeting()
        step { copy(voiceState = VoiceState.LISTENING, heardText = "") }
        step { copy(voiceState = VoiceState.IDLE) }
        step { copy(voiceState = VoiceState.LISTENING) }

        assertEquals(1, tracker.turns.size)
    }

    @Test
    fun `the history is capped`() {
        val small = TurnTracker(maxTurns = 3)
        var st = OrchestratorState(ready = true)
        repeat(5) { n ->
            st = st.copy(heardText = "sawal $n", voiceState = VoiceState.THINKING)
            small.onState(st)
            st = st.copy(voiceState = VoiceState.SPEAKING, spokenText = "jawab $n hai.")
            small.onState(st)
            st = st.copy(voiceState = VoiceState.IDLE)
            small.onState(st)
        }

        assertEquals(listOf("sawal 2", "sawal 3", "sawal 4"), small.turns.map { it.question })
    }

    @Test
    fun `a verdict equal to the last one still lands on the new reply turn (conflated state)`() {
        // Socratic verdict SAHI, then a viva answer judged SAHI in the same run as its transcript.
        step { copy(heardText = "kam hoga", voiceState = VoiceState.THINKING, lastVerdict = Verdict.SAHI) }
        step { copy(voiceState = VoiceState.SPEAKING, spokenText = "Bilkul sahi!") }
        step { copy(voiceState = VoiceState.SPEAKING, spokenText = "", viva = VivaProgress("Ohm", 1, 3, 0)) }
        step { copy(spokenText = "Viva shuru. Current ki unit?") }
        step { copy(voiceState = VoiceState.FOLLOW_UP) }
        step { copy(heardText = "ampere", voiceState = VoiceState.THINKING, viva = VivaProgress("Ohm", 2, 3, 1)) }

        val reply = tracker.turns.last()
        assertEquals("ampere", reply.question)
        assertEquals(Verdict.SAHI, reply.verdict)
        assertEquals(CardKind.VIVA, reply.kind)
    }

    @Test
    fun `a stale verdict is not taken while the learner is still speaking`() {
        step { copy(heardText = "kam hoga", voiceState = VoiceState.THINKING, lastVerdict = Verdict.SAHI) }
        step { copy(voiceState = VoiceState.SPEAKING, spokenText = "Bilkul sahi!") }
        step { copy(voiceState = VoiceState.IDLE) }
        step { copy(voiceState = VoiceState.LISTENING, heardText = "") }
        step { copy(heardText = "photosynthesis") }

        assertNull(tracker.turns.last().verdict)
    }

    @Test
    fun `the same sources twice in a row are kept on both answers`() {
        ncertAnswer("Ohm's law samjhao")
        step { copy(heardText = "Resistance kya hai?", voiceState = VoiceState.THINKING) }

        assertEquals(1, tracker.turns.last().sources.size)
    }

    // --- The chain link line (docs/REVAMP_SPEC.md §0.6.5) ------------------------------------

    @Test
    fun `a chained turn carries its topic label, a new topic does not`() {
        ncertAnswer("Ohm's law samjhao")
        step { copy(heardText = "Iski unit kya hai?", voiceState = VoiceState.THINKING, answerDone = false, checkQuestion = null) }
        tracker.onEvent(LearningEvent.ChainLinked("Ohm's Law"))
        step { copy(voiceState = VoiceState.SPEAKING, spokenText = "Resistance ki unit ohm hai.") }
        step { copy(voiceState = VoiceState.IDLE, answerDone = true) }
        step { copy(heardText = "Bharat ki rajdhani kya hai?", voiceState = VoiceState.THINKING, answerDone = false) }
        step { copy(voiceState = VoiceState.SPEAKING, spokenText = "Nayi Dilli.") }

        val turns = tracker.turns
        assertEquals(null, turns[0].chainLabel)
        assertEquals("Ohm's Law", turns[1].chainLabel)
        assertEquals(null, turns[2].chainLabel)
    }

    @Test
    fun `a link that arrives before its question waits for it`() {
        ncertAnswer("Ohm's law samjhao")
        tracker.onEvent(LearningEvent.ChainLinked("Ohm's Law"))
        assertEquals("the answered turn is not relabelled", null, tracker.turns.last().chainLabel)
        step { copy(heardText = "Iski unit kya hai?", voiceState = VoiceState.THINKING, answerDone = false) }
        assertEquals("Ohm's Law", tracker.turns.last().chainLabel)
    }

    @Test
    fun `reset forgets a pending link`() {
        ncertAnswer("Ohm's law samjhao")
        tracker.onEvent(LearningEvent.ChainLinked("Ohm's Law"))
        tracker.reset(OrchestratorState())
        step { copy(heardText = "Iski unit kya hai?", voiceState = VoiceState.THINKING) }
        assertEquals(null, tracker.turns.last().chainLabel)
    }
}
