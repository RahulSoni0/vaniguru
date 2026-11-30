package com.vaniguru.app.domain.lesson

import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.IntentRouter

/**
 * Lesson requests and the words spoken at a lesson checkpoint (docs/LESSON_SPEC.md §3.1, §6.1).
 * "samjhao / explain" alone stays a doubt; a question form is always a doubt. Pure Kotlin.
 */
object LessonCues {

    private val CUES = listOf(
        "padhao", "padhaiye", "padha do", "padhaao", "sikhao", "sikhaiye", "revise", "revision", "dohrao", "dohra do",
        "lesson", "chapter padhna", "poora chapter", "pura chapter", "shuru se samjhao", "teach me", "teach",
        "take me through", "go through chapter", "whole chapter", "study chapter",
        "पढ़ाओ", "पढ़ाइए", "पढाओ", "सिखाओ", "रिवीजन", "दोहराओ", "पूरा अध्याय", "लेसन",
    )

    fun isLessonRequest(transcript: String): Boolean {
        val text = " ${IntentRouter.normalize(transcript)} "
        if (transcript.trim().endsWith("?")) return false
        return CUES.any { cue -> " ${IntentRouter.normalize(cue)} ".let { text.contains(it) } }
    }

    enum class Choice { CONTINUE, DOUBT_INTENT, STOP, REPEAT, SKIP, BACK, END, PROGRESS, QUESTION }

    private val CONTINUE = setOf(
        "haan", "han", "ha", "aage", "age", "continue", "next", "chalo", "chaliye", "ok", "okay", "theek", "thik",
        "hmm", "yes", "badhiye", "badho", "badhein", "aage badhiye", "aage badho", "ji", "हाँ", "हां", "आगे", "चलो", "ठीक",
    )
    private val STOP = setOf("ruko", "rukiye", "bas", "stop", "band", "baad", "pause", "रुको", "बस")
    private val END = setOf("khatam", "end", "finish", "lesson band", "खत्म")
    private val REPEAT = setOf("dobara", "repeat", "phir se", "fir se", "samjha nahi", "again", "दोबारा")
    private val SKIP = setOf("skip", "chhodo", "agla hissa", "agla")
    private val BACK = setOf("pichhla", "peeche", "go back", "previous", "पिछला")
    private val DOUBT = setOf("doubt", "sawal", "question", "poochna", "puchna", "डाउट", "सवाल")
    private val PROGRESS = listOf("kitna baaki", "how much is left", "kitne baaki")

    /** What the learner's words at a checkpoint mean. */
    fun choiceOf(transcript: String): Choice {
        val text = IntentRouter.normalize(transcript)
        val words = text.split(' ').filter { it.isNotEmpty() }
        if (PROGRESS.any { text.contains(it) }) return Choice.PROGRESS
        val questionShaped = transcript.trim().endsWith("?") ||
            words.any { it in QUESTION_WORDS }
        if (words.size <= 4 && !questionShaped) {
            val joined = words.joinToString(" ")
            fun has(set: Set<String>) = set.any { cue -> cue in words || (cue.contains(' ') && joined.contains(cue)) }
            when {
                has(END) -> return Choice.END
                has(STOP) -> return Choice.STOP
                has(REPEAT) -> return Choice.REPEAT
                has(BACK) -> return Choice.BACK
                has(SKIP) -> return Choice.SKIP
                has(DOUBT) -> return Choice.DOUBT_INTENT
                has(CONTINUE) -> return Choice.CONTINUE
            }
        }
        return Choice.QUESTION
    }

    private val QUESTION_WORDS = setOf(
        "kya", "kyun", "kyon", "kaise", "kaun", "kitna", "kitni", "what", "why", "how", "which", "who", "explain",
        "samjhao", "batao", "क्या", "क्यों", "कैसे",
    )

    // --- Spoken lines (Hinglish, Hindi, English; others English until native review) ---

    fun outline(language: AppLanguage, chapter: String, n: Int, firstTitle: String): String = when {
        language == AppLanguage.HINGLISH -> "$chapter ka lesson: $n hisse. Pehla hissa: $firstTitle."
        language == AppLanguage.HINDI -> "$chapter का लेसन: $n हिस्से। पहला हिस्सा: $firstTitle।"
        else -> "$chapter lesson: $n parts. Part one: $firstTitle."
    }

    fun partLead(language: AppLanguage, k: Int, title: String): String = when {
        language == AppLanguage.HINGLISH -> "Hissa $k: $title."
        language == AppLanguage.HINDI -> "हिस्सा $k: $title।"
        else -> "Part $k: $title."
    }

    fun checkpoint(language: AppLanguage): String = when {
        language == AppLanguage.HINGLISH -> "Aage badhein, ya koi doubt hai?"
        language == AppLanguage.HINDI -> "आगे बढ़ें, या कोई डाउट है?"
        else -> "Shall we continue, or do you have a doubt?"
    }

    fun afterDoubt(language: AppLanguage): String = when {
        language == AppLanguage.HINGLISH -> "Aur koi doubt, ya aage badhein?"
        language == AppLanguage.HINDI -> "और कोई डाउट, या आगे बढ़ें?"
        else -> "Any other doubt, or shall we continue?"
    }

    fun askDoubt(language: AppLanguage): String = when {
        language == AppLanguage.HINGLISH -> "Poochiye."
        language == AppLanguage.HINDI -> "पूछिए।"
        else -> "Go ahead."
    }

    fun paused(language: AppLanguage): String = when {
        language == AppLanguage.HINGLISH -> "Theek hai, rukte hain. Jab tayyar hon, Aage boliye."
        language == AppLanguage.HINDI -> "ठीक है, रुकते हैं। जब तैयार हों, आगे बोलिए।"
        else -> "Okay, paused. Say continue when you are ready."
    }

    fun bridge(language: AppLanguage, title: String): String = when {
        language == AppLanguage.HINGLISH -> "Agla hissa: $title."
        language == AppLanguage.HINDI -> "अगला हिस्सा: $title।"
        else -> "Next part: $title."
    }

    fun progress(language: AppLanguage, done: Int, n: Int): String = when {
        language == AppLanguage.HINGLISH -> "$n mein se $done ho gaye, ${n - done} baaki."
        language == AppLanguage.HINDI -> "$n में से $done हो गए, ${n - done} बाकी।"
        else -> "$done of $n done, ${n - done} left."
    }

    fun end(language: AppLanguage, chapter: String, done: Int, n: Int, name: String?, summary: String?): String {
        val who = name?.let { "$it, " } ?: ""
        val line = when {
            language == AppLanguage.HINGLISH -> "$who$chapter ka lesson poora! $n mein se $done hisse."
            language == AppLanguage.HINDI -> "$who$chapter का लेसन पूरा! $n में से $done हिस्से।"
            else -> "$who$chapter lesson done! $done of $n parts."
        }
        val remember = summary?.trim()?.trimEnd('.')?.takeIf { it.isNotEmpty() }
        return if (remember != null) "$line $remember." else line
    }

    fun stopped(language: AppLanguage): String = when {
        language == AppLanguage.HINGLISH -> "Theek hai, lesson band."
        language == AppLanguage.HINDI -> "ठीक है, लेसन बंद।"
        else -> "Okay, lesson stopped."
    }

    fun notInPack(language: AppLanguage): String = when {
        language == AppLanguage.HINGLISH -> "Is chapter ka lesson mere paas nahi hai. List se chuniye."
        language == AppLanguage.HINDI -> "इस अध्याय का लेसन मेरे पास नहीं है। सूची से चुनिए।"
        else -> "I don't have a lesson for this chapter. Pick one from the list."
    }
}
