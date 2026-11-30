package com.vaniguru.app.ui.main

import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.AppMode
import com.vaniguru.app.domain.Languages
import com.vaniguru.app.domain.fill
import com.vaniguru.app.ui.copy.UiStrings

/**
 * Every label on the Main screen, the answer card and the Settings sheet, in every offered
 * language (docs/REVAMP_SPEC.md §4, §5, §00.5, §00.6.3). Pure Kotlin. The words live in one
 * [UiStrings] table per language; this object picks and fills them.
 *
 * Labels are also the elements' content descriptions, so `ui.py tap` and TalkBack find them by
 * the same text.
 */
object MainCopy {
    private fun ui(l: AppLanguage) = UiStrings.of(l)

    // --- Mic states (§4.2) -------------------------------------------------------------------

    fun micLabel(l: AppLanguage, state: MicState): String = when (state) {
        MicState.WARMING -> ui(l).micWarming
        MicState.IDLE -> ui(l).micIdle
        MicState.LISTENING -> ui(l).micListening
        MicState.TRANSCRIBING -> ui(l).micTranscribing
        MicState.THINKING -> ui(l).micThinking
        MicState.SPEAKING -> ui(l).micSpeaking
        // Only inside a viva intake or a viva question (§00.3): answers ask nothing back.
        MicState.FOLLOW_UP -> sayYourAnswer(l)
        MicState.DENIED -> ui(l).micDenied
    }

    /** The mic's content description: what it is, not what state it is in. */
    fun mic(l: AppLanguage) = ui(l).mic

    /** The mic at FOLLOW_UP, used only during a viva (§00.5): "Jawab boliye". */
    fun sayYourAnswer(l: AppLanguage) = ui(l).micAnswer

    fun noisy(l: AppLanguage) = ui(l).noisy

    // --- Dock and card controls (§4.1, O-5: the same labels in both places) ------------------

    fun again(l: AppLanguage) = ui(l).again
    fun slow(l: AppLanguage) = ui(l).slow
    fun viva(l: AppLanguage) = ui(l).viva

    // --- Top bar (§4.1) ----------------------------------------------------------------------

    fun settings(l: AppLanguage) = ui(l).settings
    fun statusReady(l: AppLanguage) = ui(l).statusReady
    fun statusBasic(l: AppLanguage) = ui(l).statusBasic

    /** The language's own name ("Hinglish", "हिंदी", "বাংলা"). */
    fun languageName(l: AppLanguage) = Languages.nativeName(l)

    /** "Student · Hinglish" / "स्टूडेंट · हिंदी": the top bar's one text button (§0.7, §00.5). */
    fun roleAndLanguage(l: AppLanguage, role: AppMode) =
        "${if (role == AppMode.TEACHER) teacherShort(l) else studentShort(l)} · ${languageName(l)}"

    /** The status description: "Language: Hinglish. Tap to change." (§00.5). */
    fun languageStatus(l: AppLanguage) = ui(l).languageStatus.fill("name" to languageName(l))

    fun newSession(l: AppLanguage) = ui(l).newSession

    /** The first back on Main with an answer on screen (§0.4). */
    fun backAgainToEnd(l: AppLanguage) = ui(l).backAgainToEnd

    /** The muted line on a card that continues the session's topic (§0.6.5). */
    fun continues(l: AppLanguage, topic: String) = ui(l).continues.fill("topic" to topic)

    // --- Answer card (§5.2, §5.4, §5.5) ------------------------------------------------------

    fun youAsked(l: AppLanguage) = ui(l).youAsked
    fun iHeard(l: AppLanguage) = ui(l).iHeard
    fun sayAgain(l: AppLanguage) = ui(l).sayAgain
    fun curatedSource(l: AppLanguage) = ui(l).curatedSource
    fun generalSource(l: AppLanguage) = ui(l).generalSource
    fun stopped(l: AppLanguage) = ui(l).stopped
    fun newAnswer(l: AppLanguage) = ui(l).newAnswer
    fun correct(l: AppLanguage) = ui(l).correct
    fun letsLook(l: AppLanguage) = ui(l).letsLook

    fun forYourClass(l: AppLanguage) = ui(l).forYourClass
    fun askTheClass(l: AppLanguage) = ui(l).askTheClass

    fun vivaQuestion(l: AppLanguage, n: Int, total: Int) = ui(l).vivaQuestion.fill("n" to n, "total" to total)
    fun vivaScore(l: AppLanguage, score: Int, total: Int) = ui(l).vivaScore.fill("score" to score, "total" to total)
    fun vivaAgain(l: AppLanguage) = ui(l).vivaAgain
    fun newQuestion(l: AppLanguage) = ui(l).newQuestion

    fun sayItAgain(l: AppLanguage) = ui(l).sayItAgain
    fun seeQuestions(l: AppLanguage) = ui(l).seeQuestions

    // --- Viva intake card (§00.4.2) ----------------------------------------------------------

    fun cancel(l: AppLanguage) = ui(l).cancel
    fun skip(l: AppLanguage) = ui(l).skip
    fun offerYes(l: AppLanguage) = ui(l).offerYes
    fun offerNo(l: AppLanguage) = ui(l).offerNo

    /** "Ch 11" for a chapter whose title is only the builder's fallback. */
    fun chapterShort(l: AppLanguage, n: Int) = ui(l).chapterShort.fill("n" to n)

    // --- Settings sheet (§4.3, §00.5) --------------------------------------------------------

    fun languageHeader(l: AppLanguage) = ui(l).languageHeader
    fun studentShort(l: AppLanguage) = ui(l).student
    fun teacherShort(l: AppLanguage) = ui(l).teacher

    // --- Output modes (§5.7) -----------------------------------------------------------------

    fun answersHeader(l: AppLanguage) = ui(l).answersHeader
    fun voiceAndText(l: AppLanguage) = ui(l).voiceAndText
    fun textOnly(l: AppLanguage) = ui(l).textOnly

    /** The inline row when media volume is 0 as a turn starts. */
    fun volumeZero(l: AppLanguage) = ui(l).volumeZero

    /** The one-time notice when the phone has no TTS voice for [missing] (O-9), in [l]. */
    fun noVoice(l: AppLanguage, missing: AppLanguage): String = ui(l).noVoice.fill("name" to languageName(l, missing))

    /** [of]'s name as a Roman-script UI writes it (Hinglish speaks with a Hindi voice), else in its own script. */
    private fun languageName(l: AppLanguage, of: AppLanguage): String = when {
        Languages.script(l) != Languages.Script.LATIN -> Languages.nativeName(of)
        of == AppLanguage.HINGLISH -> AppLanguage.HINDI.label
        else -> of.label
    }

    fun slowSpeech(l: AppLanguage) = ui(l).slowSpeech
    fun close(l: AppLanguage) = ui(l).close
    fun demo(l: AppLanguage) = ui(l).demo
    fun aiReady(l: AppLanguage) = ui(l).aiReady
    fun aiMissing(l: AppLanguage) = ui(l).aiMissing
    fun packReady(@Suppress("UNUSED_PARAMETER") l: AppLanguage) = "NCERT 6–12"
    fun packMissing(l: AppLanguage) = ui(l).packMissing
    fun sttReady(l: AppLanguage) = when (l) {
        AppLanguage.HINDI, AppLanguage.HINGLISH -> "Hindi STT"
        else -> "${l.label} STT"
    }
    fun sttMissing(l: AppLanguage) = ui(l).sttMissing

    /** Settings voice row (§00.6.2): installed offline voice or not, and the install button. */
    fun voiceInstalled(l: AppLanguage) = ui(l).voiceInstalled
    fun voiceNeedsInstall(l: AppLanguage) = ui(l).voiceNeedsInstall
    fun installVoice(l: AppLanguage) = ui(l).installVoice

    /** Spoken in the *new* language after a change (§4.3). */
    fun languageChanged(l: AppLanguage) = ui(l).languageChanged.fill("name" to languageName(l))

    fun roleChanged(l: AppLanguage, role: AppMode) = if (role == AppMode.TEACHER) ui(l).teacherMode else ui(l).studentMode
}
