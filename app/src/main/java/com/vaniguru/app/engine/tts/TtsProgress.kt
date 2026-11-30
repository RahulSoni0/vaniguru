package com.vaniguru.app.engine.tts

import com.vaniguru.app.domain.AppLanguage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Speech progress, beside the [TtsEngine] contract rather than inside it (docs/REVAMP_SPEC.md
 * §7.1, R10). Pure Kotlin.
 *
 * The UI highlights the sentence being spoken by matching [SpokenChunk.text] against its own
 * sentences (R11): chunk indices are not UI sentence indices, because text reaches TTS in pieces,
 * the meta-sentence filter drops sentences and long sentences are cut differently while streaming.
 */
interface TtsProgress {
    /** The chunk being spoken right now; null between responses and after a stop. */
    val spokenChunk: StateFlow<SpokenChunk?>

    /**
     * True when the platform has an installed voice for the language's first TTS tag. False before
     * the engine is bound, so callers treat "unknown" as "no voice".
     */
    fun hasVoice(language: AppLanguage): Boolean
}

/**
 * @param index 0-based position of the chunk within the current response.
 * @param text the chunk exactly as it was handed to the platform engine.
 */
data class SpokenChunk(val index: Int, val text: String)

/** For engines that report nothing: no progress, and every voice assumed present. */
object NoTtsProgress : TtsProgress {
    private val none = MutableStateFlow<SpokenChunk?>(null).asStateFlow()
    override val spokenChunk: StateFlow<SpokenChunk?> = none
    override fun hasVoice(language: AppLanguage): Boolean = true
}
