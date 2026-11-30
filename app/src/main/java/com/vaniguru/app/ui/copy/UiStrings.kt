package com.vaniguru.app.ui.copy

import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.ui.copy.strings.AssameseUi
import com.vaniguru.app.ui.copy.strings.BengaliUi
import com.vaniguru.app.ui.copy.strings.EnglishUi
import com.vaniguru.app.ui.copy.strings.GujaratiUi
import com.vaniguru.app.ui.copy.strings.HindiUi
import com.vaniguru.app.ui.copy.strings.HinglishUi
import com.vaniguru.app.ui.copy.strings.KannadaUi
import com.vaniguru.app.ui.copy.strings.MalayalamUi
import com.vaniguru.app.ui.copy.strings.MarathiUi
import com.vaniguru.app.ui.copy.strings.OdiaUi
import com.vaniguru.app.ui.copy.strings.PunjabiUi
import com.vaniguru.app.ui.copy.strings.TamilUi
import com.vaniguru.app.ui.copy.strings.TeluguUi
import com.vaniguru.app.ui.copy.strings.UrduUi

/**
 * Every fixed label of the start flow, Main, the answer cards and Settings, in one language
 * (docs/REVAMP_SPEC.md §00.6.3). `MainCopy` and `StartCopy` read from it. Placeholders are
 * written `{name}` and filled with `com.vaniguru.app.domain.fill`.
 *
 * Plain labels (§00.5): Student/Teacher in Roman-script UIs and the everyday word in others;
 * Hinglish chrome uses the plain English word, spoken sentences stay natural Hinglish.
 * The ten languages added in revision 2 are machine-written [MT] and need native review.
 */
data class UiStrings(
    val micWarming: String,
    val micIdle: String,
    val micListening: String,
    val micTranscribing: String,
    val micThinking: String,
    val micSpeaking: String,
    val micAnswer: String,
    val micDenied: String,
    val mic: String,
    val noisy: String,
    val again: String,
    val slow: String,
    val viva: String,
    val settings: String,
    val statusReady: String,
    val statusBasic: String,
    val student: String,
    val teacher: String,
    val newSession: String,
    val backAgainToEnd: String,
    val continues: String,
    val youAsked: String,
    val iHeard: String,
    val sayAgain: String,
    val curatedSource: String,
    val generalSource: String,
    val stopped: String,
    val newAnswer: String,
    val correct: String,
    val letsLook: String,
    val forYourClass: String,
    val askTheClass: String,
    val vivaQuestion: String,
    val vivaScore: String,
    val vivaAgain: String,
    val newQuestion: String,
    val sayItAgain: String,
    val seeQuestions: String,
    val languageHeader: String,
    val answersHeader: String,
    val voiceAndText: String,
    val textOnly: String,
    val volumeZero: String,
    val noVoice: String,
    val slowSpeech: String,
    val close: String,
    val demo: String,
    val aiReady: String,
    val aiMissing: String,
    val packMissing: String,
    val sttMissing: String,
    val languageChanged: String,
    val studentMode: String,
    val teacherMode: String,
    val languageStatus: String,
    val voiceInstalled: String,
    val voiceNeedsInstall: String,
    val installVoice: String,
    val cancel: String,
    val skip: String,
    val offerYes: String,
    val offerNo: String,
    val chapterShort: String,
    val back: String,
    val replay: String,
    val sayIt: String,
    val listening: String,
    val next: String,
    val languageTitle: String,
    val languageSample: String,
    val languageTour: String,
    val languageConfirm: String,
    val noVoiceBadge: String,
    val moreLanguages: String,
    val roleTitle: String,
    val rolePrompt: String,
    val micTitle: String,
    val micPrivacy: String,
    val micAllow: String,
    val micNotNow: String,
    val micRetry: String,
    val micSettings: String,
    val micDeniedBody: String,
    val micPrompt: String,
) {
    companion object {
        fun of(language: AppLanguage): UiStrings = when (language) {
            AppLanguage.HINGLISH -> HinglishUi
            AppLanguage.HINDI -> HindiUi
            AppLanguage.TAMIL -> TamilUi
            AppLanguage.ENGLISH -> EnglishUi
            AppLanguage.BENGALI -> BengaliUi
            AppLanguage.MARATHI -> MarathiUi
            AppLanguage.TELUGU -> TeluguUi
            AppLanguage.GUJARATI -> GujaratiUi
            AppLanguage.URDU -> UrduUi
            AppLanguage.KANNADA -> KannadaUi
            AppLanguage.ODIA -> OdiaUi
            AppLanguage.MALAYALAM -> MalayalamUi
            AppLanguage.PUNJABI -> PunjabiUi
            AppLanguage.ASSAMESE -> AssameseUi
        }
    }
}
