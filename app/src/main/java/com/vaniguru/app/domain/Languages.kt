package com.vaniguru.app.domain

import java.util.Locale

/**
 * Facts about every offered language (docs/REVAMP_SPEC.md §00.6): display names, order, the
 * script each one is written in, how speech is recognised, and which languages are released.
 * Pure Kotlin.
 */
object Languages {

    /**
     * The fixed order on the Language step and in Settings (§00.6.1): the three ready on the owner's
     * phone first, then by number of speakers in India (Census 2011 order).
     */
    val ORDER: List<AppLanguage> = listOf(
        AppLanguage.HINGLISH, AppLanguage.HINDI, AppLanguage.ENGLISH, AppLanguage.BENGALI,
        AppLanguage.MARATHI, AppLanguage.TELUGU, AppLanguage.TAMIL, AppLanguage.GUJARATI,
        AppLanguage.URDU, AppLanguage.KANNADA, AppLanguage.ODIA, AppLanguage.MALAYALAM,
        AppLanguage.PUNJABI, AppLanguage.ASSAMESE,
    )

    /** The four languages whose fixed strings existed before revision 2 (reviewed or under review). */
    val ORIGINAL: Set<AppLanguage> = setOf(AppLanguage.HINGLISH, AppLanguage.HINDI, AppLanguage.TAMIL, AppLanguage.ENGLISH)

    /** Strings for these were machine-written from the English master: native review pending [MT]. */
    val MACHINE_WRITTEN: Set<AppLanguage> = AppLanguage.entries.toSet() - ORIGINAL

    /**
     * Languages offered in release builds (§00.6.2 gate): a new language joins only once its eval
     * items pass the script check on at least 80%. Debug builds offer every language.
     * From two eval runs of 28 Nov 2026 (artifacts/eval-20261128-184222 and -191807, 2 items a
     * language): only Marathi, Urdu, Kannada and Punjabi passed the script and fact gates in both.
     * Bengali, Telugu, Gujarati, Odia, Malayalam and Assamese stay debug-only for now.
     */
    val RELEASED: Set<AppLanguage> = ORIGINAL + setOf(
        AppLanguage.MARATHI, AppLanguage.URDU, AppLanguage.KANNADA, AppLanguage.PUNJABI,
    )

    /** What a release build offers; a debug build offers all of [ORDER]. */
    fun offered(debug: Boolean): List<AppLanguage> = if (debug) ORDER else ORDER.filter { it in RELEASED }

    /**
     * The order shown (§00.6.1): the phone's system language first when it is offered and is not
     * English, then [ORDER]. The system language is read, never stored.
     */
    fun order(system: AppLanguage?, offered: List<AppLanguage> = ORDER): List<AppLanguage> =
        if (system == null || system == AppLanguage.ENGLISH || system !in offered) offered else listOf(system) + (offered - system)

    /** The phone locale's language, if VaniGuru offers it ("hi" → Hindi, "en" → English, …). */
    fun ofLocale(locale: Locale): AppLanguage? = when (locale.language) {
        "hi" -> AppLanguage.HINDI
        "en" -> AppLanguage.ENGLISH
        "bn" -> AppLanguage.BENGALI
        "mr" -> AppLanguage.MARATHI
        "te" -> AppLanguage.TELUGU
        "ta" -> AppLanguage.TAMIL
        "gu" -> AppLanguage.GUJARATI
        "ur" -> AppLanguage.URDU
        "kn" -> AppLanguage.KANNADA
        "or" -> AppLanguage.ODIA
        "ml" -> AppLanguage.MALAYALAM
        "pa" -> AppLanguage.PUNJABI
        "as" -> AppLanguage.ASSAMESE
        else -> null
    }

    /** The name in the language's own script: what its tile shows and what `ui.py tap` matches. */
    fun nativeName(language: AppLanguage): String = when (language) {
        AppLanguage.HINGLISH -> "Hinglish"
        AppLanguage.HINDI -> "हिंदी"
        AppLanguage.ENGLISH -> "English"
        AppLanguage.BENGALI -> "বাংলা"
        AppLanguage.MARATHI -> "मराठी"
        AppLanguage.TELUGU -> "తెలుగు"
        AppLanguage.TAMIL -> "தமிழ்"
        AppLanguage.GUJARATI -> "ગુજરાતી"
        AppLanguage.URDU -> "اردو"
        AppLanguage.KANNADA -> "ಕನ್ನಡ"
        AppLanguage.ODIA -> "ଓଡ଼ିଆ"
        AppLanguage.MALAYALAM -> "മലയാളം"
        AppLanguage.PUNJABI -> "ਪੰਜਾਬੀ"
        AppLanguage.ASSAMESE -> "অসমীয়া"
    }

    /** The small English name under the native one on a tile. */
    fun englishName(language: AppLanguage): String = language.label

    /** The script a language is written in (Hinglish and English: Latin). */
    enum class Script(val ranges: List<IntRange>) {
        LATIN(listOf(0x0041..0x024F)),
        DEVANAGARI(listOf(0x0900..0x097F)),
        BENGALI(listOf(0x0980..0x09FF)),
        GURMUKHI(listOf(0x0A00..0x0A7F)),
        GUJARATI(listOf(0x0A80..0x0AFF)),
        ODIA(listOf(0x0B00..0x0B7F)),
        TAMIL(listOf(0x0B80..0x0BFF)),
        TELUGU(listOf(0x0C00..0x0C7F)),
        KANNADA(listOf(0x0C80..0x0CFF)),
        MALAYALAM(listOf(0x0D00..0x0D7F)),
        ARABIC(listOf(0x0600..0x06FF, 0x0750..0x077F, 0xFB50..0xFDFF, 0xFE70..0xFEFF)),
        ;

        fun contains(ch: Char): Boolean = ranges.any { ch.code in it }
    }

    fun script(language: AppLanguage): Script = when (language) {
        AppLanguage.HINGLISH, AppLanguage.ENGLISH -> Script.LATIN
        AppLanguage.HINDI, AppLanguage.MARATHI -> Script.DEVANAGARI
        AppLanguage.BENGALI, AppLanguage.ASSAMESE -> Script.BENGALI
        AppLanguage.PUNJABI -> Script.GURMUKHI
        AppLanguage.GUJARATI -> Script.GUJARATI
        AppLanguage.ODIA -> Script.ODIA
        AppLanguage.TAMIL -> Script.TAMIL
        AppLanguage.TELUGU -> Script.TELUGU
        AppLanguage.KANNADA -> Script.KANNADA
        AppLanguage.MALAYALAM -> Script.MALAYALAM
        AppLanguage.URDU -> Script.ARABIC
    }

    /** True when most letters of [text] are in [language]'s script (digits and Latin acronyms aside). */
    fun inScript(text: String, language: AppLanguage, minShare: Double = 0.6): Boolean {
        val script = script(language)
        val letters = text.filter { it.isLetter() }
        if (letters.isEmpty()) return false
        if (script == Script.LATIN) return letters.count { script.contains(it) }.toDouble() / letters.length >= minShare
        // Native-script text may carry Latin acronyms (NCERT, AI): count only non-Latin letters.
        val native = letters.filterNot { Script.LATIN.contains(it) }
        if (native.isEmpty()) return false
        return native.count { script.contains(it) }.toDouble() / native.length >= minShare
    }

    /** Right-to-left (Urdu). */
    fun isRtl(language: AppLanguage): Boolean = language == AppLanguage.URDU

    /** How speech in a language is recognised first (§00.6.2), for `lang.selected stt=`. */
    enum class SttPath(val marker: String) { SHERPA("sherpa"), GEMMA("gemma"), ANDROID("android") }

    /**
     * The ten newer languages ask the Android recogniser before Gemma audio: Gemma's encoder is
     * untested on them and costs seconds per utterance on the phone (§00.6.2).
     */
    fun prefersAndroidStt(language: AppLanguage): Boolean = language !in ORIGINAL

    /** The expected first path given what is installed. */
    fun sttPath(language: AppLanguage, sherpaInstalled: Boolean, modelHearsAudio: Boolean): SttPath = when {
        sherpaInstalled -> SttPath.SHERPA
        prefersAndroidStt(language) -> SttPath.ANDROID
        modelHearsAudio -> SttPath.GEMMA
        else -> SttPath.ANDROID
    }
}
