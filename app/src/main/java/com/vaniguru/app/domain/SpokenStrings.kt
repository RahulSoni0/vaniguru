package com.vaniguru.app.domain

import com.vaniguru.app.domain.spoken.AssameseSpoken
import com.vaniguru.app.domain.spoken.BengaliSpoken
import com.vaniguru.app.domain.spoken.EnglishSpoken
import com.vaniguru.app.domain.spoken.GujaratiSpoken
import com.vaniguru.app.domain.spoken.HindiSpoken
import com.vaniguru.app.domain.spoken.HinglishSpoken
import com.vaniguru.app.domain.spoken.KannadaSpoken
import com.vaniguru.app.domain.spoken.MalayalamSpoken
import com.vaniguru.app.domain.spoken.MarathiSpoken
import com.vaniguru.app.domain.spoken.OdiaSpoken
import com.vaniguru.app.domain.spoken.PunjabiSpoken
import com.vaniguru.app.domain.spoken.TamilSpoken
import com.vaniguru.app.domain.spoken.TeluguSpoken
import com.vaniguru.app.domain.spoken.UrduSpoken

/**
 * Every fixed line VaniGuru says, in one language (docs/REVAMP_SPEC.md §00.6.3): the greetings
 * and the intro, the fallbacks, the viva and its intake, the starter chips. [Phrases] reads them.
 *
 * Placeholders are written `{name}` and filled by [fill]. Everything is plain spoken text for the
 * TTS voice of that language: no markdown and no symbols. The four original languages were moved
 * here verbatim (plus the §00.5 and §00.7 changes); the ten others are machine-written [MT] and
 * need native review before release to users of that language.
 */
data class SpokenStrings(
    // --- Greetings (§00.7) -----------------------------------------------------------------
    /** The whole intro, 50–70 words; `{how}` is [howMicOn] or [howMicOff], `{example}` a question. */
    val intro: String,
    val howMicOn: String,
    val howMicOff: String,
    /** The example question when no starter chip is given. */
    val exampleDefault: String,
    /** "New session. " (with its trailing space) before [plain]. */
    val newSession: String,
    val plain: String,
    val plainMicOff: String,

    // --- Fallbacks (docs/KRD.md §5) --------------------------------------------------------
    val noise: String,
    val vague: String,
    val offlineLive: String,
    val outOfSyllabus: String,
    val micDenied: String,
    val followUpNotHeard: String,

    // --- Viva (§00.4.5) --------------------------------------------------------------------
    /** `{topic}`, `{total}`. */
    val vivaIntro: String,
    val vivaCorrect: String,
    /** `{answer}`. */
    val vivaIncorrect: String,
    /** "Pehla sawal." … "Paanchva sawal.": five, 1-based by position. */
    val ordinals: List<String>,
    /** Beyond the ordinals: `{n}`. */
    val questionN: String,
    val scoreAll: String,
    /** `{score}`, `{total}`. */
    val scoreSome: String,
    val scoreNone: String,
    /** Before a score line when the student gave a name: `{name}`. */
    val namePrefix: String,

    // --- Viva intake (§00.4.2) -------------------------------------------------------------
    val askName: String,
    val askNameAgain: String,
    /** `{name}`. */
    val askClass: String,
    val askClassNoName: String,
    val askSubject: String,
    val askChapter: String,
    /** `{chapter}`: "Class 10 Science, Electricity". */
    val offerChapter: String,
    val chapterNotFound: String,
    val chapterNoText: String,
    val classEmpty: String,
    val vivaCancelled: String,
    /** "Theek hai Riya.": `{name}`. */
    val okName: String,
    val ok: String,
    /** `{lead}` is [okName] or [ok], `{chapter}`, `{total}`. */
    val vivaGenerating: String,
    val vivaNoQuestions: String,
    val vivaNeedsModel: String,
    /** Teacher list lead-in: `{total}`. */
    val teacherList: String,
    /** "Jawab": before each answer in the teacher list. */
    val answerWord: String,

    // --- Starter chips (§4.4, §00.8 F12) ---------------------------------------------------
    val starterOhm: String,
    val starterPlants: String,
    val starterViva: String,
    val starterVillage: String,
    /** `{grade}`. */
    val starterClassViva: String,
    /** "Ask the class:" lead-in the teacher prompt asks the model to use (§00.3). */
    val askTheClassLead: String,

    /** Names of the 15 common subjects, by the pack's English name; others show as stored. */
    val subjects: Map<String, String>,
) {
    companion object {
        fun of(language: AppLanguage): SpokenStrings = when (language) {
            AppLanguage.HINGLISH -> HinglishSpoken
            AppLanguage.HINDI -> HindiSpoken
            AppLanguage.TAMIL -> TamilSpoken
            AppLanguage.ENGLISH -> EnglishSpoken
            AppLanguage.BENGALI -> BengaliSpoken
            AppLanguage.MARATHI -> MarathiSpoken
            AppLanguage.TELUGU -> TeluguSpoken
            AppLanguage.GUJARATI -> GujaratiSpoken
            AppLanguage.URDU -> UrduSpoken
            AppLanguage.KANNADA -> KannadaSpoken
            AppLanguage.ODIA -> OdiaSpoken
            AppLanguage.MALAYALAM -> MalayalamSpoken
            AppLanguage.PUNJABI -> PunjabiSpoken
            AppLanguage.ASSAMESE -> AssameseSpoken
        }

        /** The 15 common subjects whose names are translated (§00.4.4), in chip order. */
        val COMMON_SUBJECTS = listOf(
            "Science", "Mathematics", "Social Science", "English", "Hindi", "Physics", "Chemistry",
            "Biology", "Accountancy", "Business Studies", "Economics", "History", "Geography",
            "Political Science", "Sanskrit",
        )
    }
}

/** Replaces each `{key}` in this template with its value. */
fun String.fill(vararg values: Pair<String, Any?>): String {
    var out = this
    for ((key, value) in values) out = out.replace("{$key}", value?.toString().orEmpty())
    return out
}
