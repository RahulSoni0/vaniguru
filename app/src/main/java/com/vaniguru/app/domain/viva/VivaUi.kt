package com.vaniguru.app.domain.viva

/**
 * The viva item on screen (docs/VIVA_SPEC.md §9.1), published in
 * [com.vaniguru.app.domain.OrchestratorState.vivaItem]. Taps answer with
 * `chooseVivaOption("${OPTION_PREFIX}<index>")`, or [DONT_KNOW]. RAM only.
 *
 * @param correctIndex and [chosenIndex] are filled once the answer is graded, with [feedback].
 */
data class VivaItemUi(
    val k: Int,
    val total: Int,
    /** `mcq`, `tf`, `fill`, `short` or `long`. */
    val type: String,
    val stem: String,
    val options: List<String>,
    val citation: String,
    val chosenIndex: Int? = null,
    val correctIndex: Int? = null,
    val band: Band? = null,
    val feedback: String? = null,
) {
    companion object {
        const val OPTION_PREFIX = "viva_opt:"
        const val DONT_KNOW = "viva_dont_know"
    }
}
