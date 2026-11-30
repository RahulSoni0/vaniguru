package com.vaniguru.app.domain

/**
 * CONTRACT FILE — owned by the foundation. Do not change signatures.
 * Pure Kotlin: no Android imports allowed in this file.
 */

enum class AppMode { STUDENT, TEACHER }

/**
 * @param sttTag BCP-47 tag handed to the speech recogniser.
 * @param ttsTags BCP-47 tags tried in order until the TTS engine reports one as available.
 */
enum class AppLanguage(val label: String, val sttTag: String, val ttsTags: List<String>) {
    HINGLISH("Hinglish", "hi-IN", listOf("hi-IN", "en-IN", "en-US")),
    HINDI("Hindi", "hi-IN", listOf("hi-IN", "en-IN", "en-US")),
    TAMIL("Tamil", "ta-IN", listOf("ta-IN", "en-IN", "en-US")),
    ENGLISH("English", "en-IN", listOf("en-IN", "en-US")),

    // Owner revision 2 (docs/REVAMP_SPEC.md §00.6): ten more Indian languages. Each has only its
    // own voice tag: a Hindi voice misreads Marathi and cannot read Bengali script at all.
    BENGALI("Bengali", "bn-IN", listOf("bn-IN")),
    MARATHI("Marathi", "mr-IN", listOf("mr-IN")),
    TELUGU("Telugu", "te-IN", listOf("te-IN")),
    GUJARATI("Gujarati", "gu-IN", listOf("gu-IN")),
    URDU("Urdu", "ur-IN", listOf("ur-IN", "ur-PK")),
    KANNADA("Kannada", "kn-IN", listOf("kn-IN")),
    ODIA("Odia", "or-IN", listOf("or-IN")),
    MALAYALAM("Malayalam", "ml-IN", listOf("ml-IN")),
    PUNJABI("Punjabi", "pa-IN", listOf("pa-IN")),
    ASSAMESE("Assamese", "as-IN", listOf("as-IN")),
}

data class VivaQuestion(
    val question: String,
    /** Lower-case keywords; an answer containing any one of them counts as correct. */
    val expectedKeywords: List<String>,
    /** Short model answer spoken when the learner gets it wrong. */
    val answer: String,
)

/** Domain view of one NCERT topic. The Room entity maps to and from this. */
data class Topic(
    val id: String,
    val grade: String,
    val subject: String,
    val title: String,
    val keywords: String,
    val hinglishExplanation: String,
    val socraticQuestion: String,
    val socraticExpectedKeywords: List<String>,
    val socraticPraise: String,
    val socraticCorrection: String,
    val vivaQuestions: List<VivaQuestion>,
    val teacherAnalogy: String,
)

/**
 * Offline curriculum lookup. Implemented by data/db/RoomCurriculumRepository; faked in unit tests.
 */
interface CurriculumRepository {
    /** Suspends until the first-launch seed has been written. Safe to call repeatedly. */
    suspend fun awaitSeeded()

    /**
     * Resolve free-form speech to a topic: phonetic alias map → exact id → FTS4 MATCH.
     * Returns null when nothing in the offline pack matches.
     */
    suspend fun findTopic(query: String): Topic?

    suspend fun getTopic(id: String): Topic?

    /** A random topic for a viva when no topic is active. */
    suspend fun randomTopic(): Topic

    /** Titles of every topic, for clarifying prompts. */
    suspend fun allTitles(): List<String>
}
