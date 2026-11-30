package com.vaniguru.app.domain

/**
 * In-RAM UI events from the orchestrator (docs/REVAMP_SPEC.md §0.8.2). Nothing is ever written
 * anywhere: the answer cards on Main use them, and they are lost with the session. The name stays
 * because the contract file `VoiceController.kt` refers to it.
 */
sealed class LearningEvent {

    /** The viva score line was spoken. */
    data class VivaFinished(
        val topicKey: String,
        val score: Int,
        val total: Int,
    ) : LearningEvent()

    /** A fixed fallback line was spoken (mirrors the `fallback kind=` marker). */
    data class Fallback(val kind: FallbackKind) : LearningEvent()

    /**
     * The question being answered continues the session's topic thread (a follow-up or the same
     * thread, §0.6.5): its card shows "<label> se juda". Emitted at the start of the turn.
     */
    data class ChainLinked(val threadLabel: String) : LearningEvent()

    /**
     * The questions of a finished viva with their right answers (docs/REVAMP_SPEC.md §00.4.5):
     * the end card lists them under the score. RAM only, like everything here.
     */
    data class VivaReview(val title: String, val pairs: List<VivaPair>) : LearningEvent()
}
