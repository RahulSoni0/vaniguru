package com.vaniguru.app.ui.onboarding

import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.Languages
import com.vaniguru.app.ui.copy.UiStrings

/**
 * Every word of the start flow, shown and spoken (docs/REVAMP_SPEC.md §0.3, §3.2, §00.5, §00.6),
 * in every offered language. Pure Kotlin, so the onboarding logic is testable on the JVM.
 *
 * Spoken prompts are plain text for the TTS voice of that language: no symbols, no markup. The
 * English glosses stay only where the user has not chosen a language yet, or on the mic step.
 */
object StartCopy {

    private fun ui(l: AppLanguage) = UiStrings.of(l)

    const val APP_NAME = "VaniGuru"

    // --- Common frame ---------------------------------------------------------------------
    fun back(l: AppLanguage) = ui(l).back
    fun replay(l: AppLanguage) = ui(l).replay
    fun sayIt(l: AppLanguage) = ui(l).sayIt
    const val SAY_IT_GLOSS = "You can also say it"
    fun listening(l: AppLanguage) = ui(l).listening

    // --- L. Language (§00.5, §00.6.1) -----------------------------------------------------
    /** The English title, used when the phone's language is English or not offered. */
    const val LANGUAGE_GLOSS = "Choose your language"

    /** The Hindi line under an English title. */
    val LANGUAGE_HINDI_GLOSS: String get() = ui(AppLanguage.HINDI).languageTitle

    /**
     * The title and its gloss line (§00.5): the title in the phone's system language if offered,
     * else English; the gloss is the same line in Hindi when the title is English, else English.
     */
    fun languageTitle(system: AppLanguage?): Pair<String, String> {
        val own = system?.takeIf { it != AppLanguage.ENGLISH && it != AppLanguage.HINGLISH }
        return if (own == null) {
            LANGUAGE_GLOSS to LANGUAGE_HINDI_GLOSS
        } else {
            ui(own).languageTitle to LANGUAGE_GLOSS
        }
    }

    /** The language's name in its own script: what its tile shows and what `ui.py tap` matches. */
    fun languageName(l: AppLanguage) = Languages.nativeName(l)

    /** The small English name under it on a tile. */
    fun languageEnglishName(l: AppLanguage) = Languages.englishName(l)

    fun languageSample(l: AppLanguage) = ui(l).languageSample

    /** The guided tour's line for one tile, spoken in that tile's own language (§3.2 L). */
    fun languageTour(l: AppLanguage) = ui(l).languageTour

    /** After the 4-tile tour (§00.6.1): "More languages below", in the first tile's language. */
    fun moreLanguages(l: AppLanguage) = ui(l).moreLanguages

    fun languageConfirm(l: AppLanguage) = ui(l).languageConfirm

    /** The badge on a tile whose language has no installed offline voice (§00.5). */
    fun noVoice(l: AppLanguage) = ui(l).noVoiceBadge

    // --- R. Role (§00.5: plain labels, no gloss) ------------------------------------------
    fun roleTitle(l: AppLanguage) = ui(l).roleTitle
    fun student(l: AppLanguage) = ui(l).student
    fun teacher(l: AppLanguage) = ui(l).teacher
    fun rolePrompt(l: AppLanguage) = ui(l).rolePrompt

    fun next(l: AppLanguage) = ui(l).next

    // --- P. Mic ---------------------------------------------------------------------------
    fun micTitle(l: AppLanguage) = ui(l).micTitle
    const val MIC_GLOSS = "VaniGuru needs to hear you"
    fun micPrivacy(l: AppLanguage) = ui(l).micPrivacy
    const val MIC_PRIVACY_GLOSS = "Your voice never leaves the phone."
    fun micAllow(l: AppLanguage) = ui(l).micAllow
    fun micNotNow(l: AppLanguage) = ui(l).micNotNow
    fun micRetry(l: AppLanguage) = ui(l).micRetry
    fun micSettings(l: AppLanguage) = ui(l).micSettings
    fun micDeniedBody(l: AppLanguage) = ui(l).micDeniedBody

    /** R4: on Android 11+ the grant option is the top button, and its text is in the system language. */
    fun micPrompt(l: AppLanguage) = ui(l).micPrompt
}
