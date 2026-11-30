package com.vaniguru.app.domain.lesson

/** The lesson card's buttons and voice commands (docs/LESSON_SPEC.md §6, §10.1). */
enum class LessonAction { CONTINUE, DOUBT, STOP, REPEAT, SKIP, BACK, END }

/** Where a guided lesson stands (docs/LESSON_SPEC.md §6.4). */
enum class LessonPhase { OUTLINE, PART, CHECKPOINT, DOUBT, PAUSED, DONE }

/**
 * The guided lesson on screen, published in
 * [com.vaniguru.app.domain.OrchestratorState.lesson]. RAM only; cleared with the session.
 */
data class LessonUi(
    val chapter: String,
    val citation: String,
    val titles: List<String>,
    /** 1-based part being taught or just taught. */
    val k: Int,
    val n: Int,
    val phase: LessonPhase,
    /** Parts spoken to the end (1-based). */
    val done: Set<Int> = emptySet(),
    val skipped: Set<Int> = emptySet(),
)
